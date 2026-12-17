package com.kuroshimira.nyanpasu.ui

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import android.view.View
import android.content.res.ColorStateList
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.work.Data
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.kuroshimira.nyanpasu.network.NetworkImageLoader
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * 预览框比例、双屏切换指示、解码显示与可见区域裁剪设壁纸。
 */
class PreviewController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val scope: CoroutineScope,
    private val state: WallpaperPreviewState,
) {

    private val loads = PreviewLoad()
    private val imageLoader by lazy { NetworkImageLoader.forApp(activity) }
    private val quickPreview = ManualRefreshPreview(
        scope = scope,
        selectedSource = ::selectedSource,
        isCurrent = { id, generation, settings ->
            val prefs = WallpaperPrefs.prefs(activity)
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !activity.isFinishing && state.isPreviewingHome == (state.homeState > 0) &&
                WallpaperPrefs.readActiveManualWorkId(prefs) == id.toString() &&
                WallpaperPrefs.readManualRefreshGeneration(prefs) == generation &&
                WallpaperPrefs.prefetchSnapshotFingerprint(prefs) == settings
        },
        fetch = { url ->
            if (!WallpaperUrlPolicy.isImageRequestAllowed(url)) null else withTimeoutOrNull(12_000L) {
                val request = ImageRequest.Builder(activity)
                    .data(withContext(Dispatchers.IO) { com.kuroshimira.nyanpasu.network.BundledArtwork.source(activity, url) })
                    .size(720, 720)
                    .scale(coil.size.Scale.FIT)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
                (imageLoader.execute(request) as? SuccessResult)?.drawable
            }
        },
        render = { drawable ->
            val visible = drawable != null
            if (visible) binding.tvQuickPreviewStatus.setText(R.string.status_quick_preview)
            binding.ivQuickPreview.setImageDrawable(drawable)
            binding.quickPreviewLayer.visibility = if (visible) View.VISIBLE else View.GONE
            binding.ivPreview.visibility = if (visible) View.INVISIBLE else View.VISIBLE
            binding.btnSave.isEnabled = !visible
            binding.btnUndo.isEnabled = !visible
            if (visible) Log.println(Log.INFO, "NyanpasuRefresh", "preview visible")
        },
    )

    fun beginManualPreview(id: UUID, generation: Long) {
        // The first download belongs to Home in dual mode, and Lock in lock-only mode.
        state.isPreviewingHome = state.homeState > 0
        loadPreview()
        val settings = WallpaperPrefs.prefetchSnapshotFingerprint(WallpaperPrefs.prefs(activity))
        quickPreview.begin(id, generation, settings)
        quickPreview.offer(id, generation, settings, "prepared:$id") {
            PreparedPreview.load(activity.applicationContext, settings, generation)?.let {
                BitmapDrawable(activity.resources, it)
            }
        }
    }

    fun manualPreviewProgress(id: UUID, data: Data) {
        // The worker rejected or missed the prepared slots and switched to a network search.
        if (data.getString(WallpaperWorker.PROGRESS_PHASE) == WallpaperWorker.PHASE_SEARCHING &&
            data.getString(WallpaperWorker.PROGRESS_PREVIEW_URL).isNullOrEmpty()) quickPreview.discardPrepared(id)
        val url = data.getString(WallpaperWorker.PROGRESS_PREVIEW_URL) ?: return
        quickPreview.offer(id, data.getLong(WallpaperWorker.PROGRESS_PREVIEW_GENERATION, -1L),
            data.getString(WallpaperWorker.PROGRESS_PREVIEW_FINGERPRINT), url)
    }

    fun finishManualPreview(id: UUID, accepted: Boolean) {
        if (quickPreview.finish(id, accepted, loads.displayed)) {
            binding.tvQuickPreviewStatus.setText(if (state.isPreviewingHome) R.string.status_quick_preview_home else R.string.status_quick_preview_lock)
        }
    }

    fun dismissManualPreview() = quickPreview.dismiss()

    private fun selectedSource(): PreviewSource? {
        val file = if (state.isPreviewingHome) WallpaperFiles.homeFile(activity) else WallpaperFiles.lockFile(activity)
        return PreviewSource.read(file)
    }

    /** Saving and cropping must use the file that actually produced the current preview. */
    fun displayedFile(): File? =
        if (quickPreview.showing) null else loads.displayed?.takeIf { it == selectedSource() }?.file

    fun setupAspectRatio() {
        val metrics = activity.resources.displayMetrics
        val ratioString = "${metrics.widthPixels}:${metrics.heightPixels}"
        val params = binding.previewCard.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        params.dimensionRatio = ratioString
        binding.previewCard.layoutParams = params
    }

    fun loadPreview() {
        updateIndicator()
        val source = selectedSource()
        quickPreview.onSelection(source)
        if (source == null) {
            clearPreviewBitmap()
            binding.tvPreviewUnavailable.setText(R.string.no_wallpaper_yet)
            binding.tvPreviewUnavailable.visibility = View.VISIBLE
            return
        }
        val previousFile = loads.displayed?.file
        if (previousFile != null && previousFile != source.file) {
            clearPreviewBitmap()
        }
        val request = loads.begin(source) ?: return
        binding.tvPreviewUnavailable.visibility = View.GONE
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { PreviewHelpers.decode(source.file) }
            val stillSelected = source == selectedSource()
            if (!loads.finish(request, bitmap != null && stillSelected) || activity.isFinishing) {
                bitmap?.recycle()
                return@launch
            }
            if (!stillSelected) {
                bitmap?.recycle()
                loadPreview()
                return@launch
            }
            if (bitmap != null) {
                binding.ivPreview.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                setPreviewBitmap(bitmap)
            } else {
                // A transient decode failure (including memory pressure) does not prove corruption.
                Log.w("PreviewController", "Could not decode preview ${source.file.name}")
                clearPreviewBitmap()
                binding.tvPreviewUnavailable.setText(R.string.preview_decode_failed)
                binding.tvPreviewUnavailable.visibility = View.VISIBLE
            }
            if (quickPreview.onStoredDecode(source) && bitmap != null) {
                Log.i("NyanpasuRefresh", "preview replaced by stored wallpaper")
            }
        }
    }

    fun toggleDualPreviewIfPossible(): Boolean {
        // The provisional image belongs to the refresh target until the stored image takes over.
        if (quickPreview.isActive) return false
        if (!WallpaperTargetMode.isDualMode(state.homeState, state.lockState)) return false
        state.isPreviewingHome = !state.isPreviewingHome
        binding.ivPreview.setScale(1f, false)
        loadPreview()
        return true
    }

    fun bindPreviewSwitch(onToggle: () -> Unit) {
        binding.tvViewIndicator.isClickable = true
        binding.tvViewIndicator.isFocusable = true
        binding.tvViewIndicator.setOnClickListener { onToggle() }

        // PhotoView calls both the view and photo callbacks for a tap inside the image.
        binding.ivPreview.setOnViewTapListener { _, _, _ -> onToggle() }
        binding.quickPreviewLayer.setOnClickListener { onToggle() }
    }

    fun applyCurrentVisibleToTarget(flag: Int): Boolean {
        if (quickPreview.showing) return false
        val targetSnapshot = TargetSnapshot(state.homeState, state.lockState)
        val photoView = binding.ivPreview
        val previewBitmap = (photoView.drawable as? BitmapDrawable)?.bitmap ?: return false
        val source = loads.displayed?.takeIf { it == selectedSource() } ?: return false
        val refW = previewBitmap.width
        val refH = previewBitmap.height
        val cropRect = PreviewHelpers.visibleCropRect(photoView, refW, refH)
        if (cropRect == null) {
            scope.launch {
                WallpaperWriteGuard.withWriteLock { applyFromFileLocked(flag, targetSnapshot, source) }
            }
            return true
        }
        scope.launch {
            WallpaperWriteGuard.withWriteLock {
                if (!isTargetSnapshotCurrent(targetSnapshot) || source != selectedSource()) return@withWriteLock
                try {
                    var sourceBitmap: Bitmap? = null
                    val croppedBitmap = withContext(Dispatchers.IO) {
                        sourceBitmap = PreviewHelpers.decodeForApply(source.file) ?: return@withContext null
                        PreviewHelpers.cropFromRect(sourceBitmap!!, cropRect, refW, refH)
                    }
                    sourceBitmap?.takeIf { it !== croppedBitmap && !it.isRecycled }?.recycle()
                    if (croppedBitmap == null) {
                        applyFromFileLocked(flag, targetSnapshot, source)
                        return@withWriteLock
                    }
                    val displayMetrics = activity.resources.displayMetrics
                    val finalBitmap = withContext(Dispatchers.Default) {
                        Bitmap.createScaledBitmap(
                            croppedBitmap,
                            displayMetrics.widthPixels,
                            displayMetrics.heightPixels,
                            true,
                        ).also { scaled ->
                            if (scaled !== croppedBitmap) croppedBitmap.recycle()
                        }
                    }
                    try {
                        if (!isTargetSnapshotCurrent(targetSnapshot)) return@withWriteLock
                        val result = applyBitmapForToggle(finalBitmap, flag, targetSnapshot)
                        showToggleResult(flag, result, targetSnapshot)
                    } finally {
                        if (!finalBitmap.isRecycled) finalBitmap.recycle()
                    }
                } catch (e: Exception) {
                    Log.e("PreviewController", "Visible crop apply failed; using stored file", e)
                    applyFromFileLocked(flag, targetSnapshot, source)
                }
            }
        }
        return true
    }

    fun clearPreviewBitmap() {
        loads.clear()
        binding.tvPreviewUnavailable.visibility = View.GONE
        val old = (binding.ivPreview.drawable as? BitmapDrawable)?.bitmap
        binding.ivPreview.setImageDrawable(null)
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun updateIndicator() {
        val isDualMode = WallpaperTargetMode.isDualMode(state.homeState, state.lockState)
        if (!isDualMode) {
            binding.tvViewIndicator.visibility = View.GONE
            return
        }
        binding.tvViewIndicator.visibility = View.VISIBLE
        val home = state.isPreviewingHome
        val group = WallpaperGroupStyle.forState(if (home) state.homeState else state.lockState)
        binding.tvViewIndicator.apply {
            setText(if (home) R.string.indicator_home else R.string.indicator_lock)
            backgroundTintList = ColorStateList.valueOf(activity.getColor(group.fill))
            setCompoundDrawablesRelativeWithIntrinsicBounds(group.mark, 0, 0, 0)
        }
    }

    private suspend fun applyFromFileLocked(flag: Int, targetSnapshot: TargetSnapshot, source: PreviewSource) {
        if (!isTargetSnapshotCurrent(targetSnapshot) || source != selectedSource()) return
        var bitmap: Bitmap? = null
        try {
            bitmap = withContext(Dispatchers.IO) { PreviewHelpers.decode(source.file) } ?: return
            if (!isTargetSnapshotCurrent(targetSnapshot)) return
            val result = applyBitmapForToggle(bitmap, flag, targetSnapshot)
            showToggleResult(flag, result, targetSnapshot)
        } catch (e: Exception) {
            Log.e("PreviewController", "Stored wallpaper apply failed", e)
        } finally {
            bitmap?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    /** 与 Worker 一致：sync 模式双写锁屏，避免只写单 flag 导致 OEM 锁屏重置。 */
    private suspend fun applyBitmapForToggle(
        bitmap: Bitmap,
        flag: Int,
        targetSnapshot: TargetSnapshot,
    ): WallpaperApplyResult {
        if (activity.isFinishing) {
            return WallpaperApplyResult(homeOk = false, lockOk = false)
        }
        val dual = WallpaperTargetMode.isDualMode(
            targetSnapshot.homeState,
            targetSnapshot.lockState,
        )
        val lockBitmap =
            if (dual && flag == WallpaperManager.FLAG_LOCK) {
                bitmap
            } else {
                null
            }
        return WallpaperApplier.applyForStates(
            context = activity,
            homeBitmap = bitmap,
            homeState = targetSnapshot.homeState,
            lockState = targetSnapshot.lockState,
            lockBitmap = lockBitmap,
        )
    }

    private suspend fun showToggleResult(
        flag: Int,
        result: WallpaperApplyResult,
        targetSnapshot: TargetSnapshot,
    ) {
        withContext(Dispatchers.Main) {
            if (isTargetSnapshotCurrent(targetSnapshot)) {
                WallpaperPrefs.markSystemSyncedIfComplete(
                    activity,
                    targetSnapshot.homeState,
                    targetSnapshot.lockState,
                    result,
                )
            }
            if (activity.isFinishing) return@withContext
            val target =
                if (flag == WallpaperManager.FLAG_SYSTEM) {
                    activity.getString(R.string.target_home)
                } else {
                    activity.getString(R.string.target_lock)
                }
            val ok =
                if (WallpaperApplier.isSyncMode(
                        targetSnapshot.homeState,
                        targetSnapshot.lockState,
                    )
                ) {
                    result.fullySucceeded
                } else if (flag == WallpaperManager.FLAG_SYSTEM) {
                    result.homeOk
                } else {
                    result.lockOk
                }
            if (ok) {
                android.widget.Toast.makeText(
                    activity,
                    activity.getString(R.string.toast_target_updated, target),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            } else {
                android.widget.Toast.makeText(
                    activity,
                    activity.getString(R.string.toast_target_apply_failed, target),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun isTargetSnapshotCurrent(snapshot: TargetSnapshot): Boolean {
        if (state.homeState != snapshot.homeState || state.lockState != snapshot.lockState) {
            return false
        }
        return WallpaperPrefs.readHomeLockState(WallpaperPrefs.prefs(activity)) ==
            (snapshot.homeState to snapshot.lockState)
    }

    private data class TargetSnapshot(
        val homeState: Int,
        val lockState: Int,
    )

    private fun setPreviewBitmap(bitmap: Bitmap) {
        val old = (binding.ivPreview.drawable as? BitmapDrawable)?.bitmap
        binding.ivPreview.setImageBitmap(bitmap)
        if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
    }
}
