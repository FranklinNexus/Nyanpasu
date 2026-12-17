package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import coil.request.SuccessResult
import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkStatus
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Try the exact original for each selected work, concurrently. No second OS write or network access under the write mutex. */
internal object SameArtworkUpgrade {
    private const val MAX_WAIT_MS = 4_000L
    // Two screens, with two mirrors each. A stuck call retains its permit until it really exits.
    private val work = CoroutineScope(SupervisorJob() + Executors.newFixedThreadPool(6) { runnable ->
        Thread(runnable, "WallpaperHD").apply { isDaemon = true }
    }.asCoroutineDispatcher())
    private val imageSlots = Semaphore(2)
    private val mirrorSlots = Semaphore(4)
    private val cancellation = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal data class Request(val artwork: String, val spec: WallpaperRenditions.Upgrade, val target: String)

    internal suspend fun fetch(context: Context, url: String): Bitmap? {
        if (!NetworkStatus.shouldAttemptNetworkWork(context)) return null
        val route = NetworkEnvironment.classify(context)
        val choices = WallpaperRenditions.originalCandidates(url, NetworkEnvironment.preferPixivMirrorFirst(route))
        val loader = WallpaperWorker.imageLoader(context)
        return raceOriginals(choices) { candidate ->
            val request = wallpaperDecodeRequest(context, candidate, ImageProcessor.maxDownloadDimension(context))
            ((loader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
        }
    }

    /** Both exact originals share the caller's cutoff. A stuck first CDN cannot starve its mirror. */
    internal suspend fun raceOriginals(choices: List<String>, headStartMs: Long = 300L,
        load: suspend (String) -> Bitmap?): Bitmap? {
        val routes = choices.distinct().take(2)
        if (routes.isEmpty()) return null
        val primaryFinished = CompletableDeferred<Unit>()
        val ready = withinDeadline(routes, MAX_WAIT_MS, firstOnly = true, slots = mirrorSlots) { route ->
            val first = route == routes.first()
            if (!first) withTimeoutOrNull(headStartMs) { primaryFinished.await() }
            try { load(route) } finally { if (first) primaryFinished.complete(Unit) }
        }
        return ready.images.values.firstOrNull()
    }

    /** Only the lock is missing or needs reselecting. The caller retains the sample and owns any returned HD. */
    internal suspend fun verifiedLock(context: Context, url: String, sample: WallpaperImageFingerprint,
        spec: WallpaperRenditions.Upgrade?, fetchOriginal: (suspend (String) -> Bitmap?)?): Bitmap? {
        if (spec == null || fetchOriginal == null) return null
        val hd = collect(context, listOf(Request(url, spec, "lock")), "network", fetchOriginal)[url] ?: return null
        return if (verified(hd, sample)) hd else { hd.recycle(); null }
    }

    /** The caller owns every bitmap returned (already cropped to the same screen as the sample). */
    internal suspend fun collect(
        context: Context, requests: List<Request>, origin: String, fetch: suspend (String) -> Bitmap?,
        budgetMs: Long = MAX_WAIT_MS,
    ): Map<String, Bitmap> {
        val start = System.nanoTime()
        val selected = requests.distinctBy { it.artwork }
        val ready = withinDeadline(selected, budgetMs, firstOnly = false, slots = imageSlots) { request ->
            val raw = fetch(request.spec.url) ?: return@withinDeadline null
            try {
                val larger = raw.width >= request.spec.sampleWidth && raw.height >= request.spec.sampleHeight &&
                    (raw.width > request.spec.sampleWidth || raw.height > request.spec.sampleHeight)
                if (!currentCoroutineContext().isActive || !larger) {
                    raw.recycle()
                    null
                } else ImageProcessor.centerCrop(context, raw, recycleSource = true)
            } catch (error: Throwable) {
                if (!raw.isRecycled) raw.recycle()
                throw error
            }
        }
        val elapsed = (System.nanoTime() - start) / 1_000_000
        selected.forEach { request ->
            val state = when (request) {
                in ready.images -> "decoded"
                in ready.finished -> "unavailable"
                else -> "timeout"
            }
            trace(request.target, origin, "medium", state, elapsed)
        }
        return ready.images.mapKeys { it.key.artwork }
    }

    private data class Batch<K>(val images: Map<K, Bitmap>, val finished: Set<K>)

    /** All transfers publish into this short-lived window. Closing it hands ownership to the
     * caller. Late completions dispose of their own pixels and can never affect an applied target. */
    private suspend fun <K> withinDeadline(
        inputs: List<K>, budgetMs: Long, firstOnly: Boolean, slots: Semaphore, load: suspend (K) -> Bitmap?,
    ): Batch<K> {
        if (inputs.isEmpty()) return Batch(emptyMap(), emptySet())
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        val signal = CompletableDeferred<Unit>()
        val guard = Any()
        val images = mutableMapOf<K, Bitmap>()
        val finished = mutableSetOf<K>()
        var open = true

        fun publish(key: K, bitmap: Bitmap?) {
            val keep = synchronized(guard) {
                val onTime = open && System.nanoTime() < deadline
                if (onTime) finished.add(key)
                val keep = onTime && bitmap != null && (!firstOnly || images.isEmpty())
                if (keep) images[key] = checkNotNull(bitmap)
                keep
            }
            if (!keep && bitmap != null && !bitmap.isRecycled) bitmap.recycle()
            val done = synchronized(guard) { finished.size == inputs.size || (firstOnly && images.isNotEmpty()) }
            if (done) signal.complete(Unit)
        }

        val jobs = mutableListOf<Job>()
        try {
            inputs.forEach { key ->
                if (slots.tryAcquire()) {
                    val job = work.async {
                        val image = try { load(key) } catch (_: Exception) { null }
                        publish(key, image)
                    }
                    job.invokeOnCompletion { slots.release() }
                    jobs.add(job)
                } else publish(key, null)
            }
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remaining > 0) withTimeoutOrNull(remaining) { signal.await() }
            currentCoroutineContext().ensureActive()
            return synchronized(guard) {
                open = false
                Batch(images.toMap(), finished.toSet()).also { images.clear() }
            }
        } finally {
            synchronized(guard) {
                open = false
                images.values.forEach { if (!it.isRecycled) it.recycle() }
                images.clear()
            }
            // Cancellation handlers can themselves block in DNS, TLS, native decode, or Coil.
            // Only the isolated workers wait for cleanup; do not join them on the apply path.
            jobs.filterNot { it.isCompleted }.forEach { job -> cancellation.launch { job.cancel() } }
        }
    }

    internal fun verified(hd: Bitmap?, sample: WallpaperImageFingerprint): Boolean =
        hd != null && !hd.isRecycled && WallpaperImageFingerprint.fromBitmap(hd).isNear(sample)

    internal fun trace(target: String, origin: String, tier: String, upgrade: String, elapsedMs: Long = 0L) {
        // Release R8 strips Log.i; this narrow event intentionally contains no URL, tags or artwork id.
        Log.println(Log.INFO, "NyanpasuRefresh", "target=$target origin=$origin tier=$tier upgrade=$upgrade elapsedMs=$elapsedMs")
    }
}
