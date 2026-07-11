package com.kuroshimira.nyanpasu.network

import java.net.URI

/** 当前网络会话内的 host 健康度；只存内存，不推断或记录用户地理位置。 */
object EndpointHealthTracker {

    private data class Stats(
        var consecutiveFailures: Int = 0,
        var latencyEwmaMs: Double = 0.0,
        var reliabilityEwma: Double = 0.5,
        var samples: Int = 0,
        var openUntilMs: Long = 0L,
    )

    private val lock = Any()
    private val statsByHost = mutableMapOf<String, Stats>()
    private var sessionKey: String? = null

    fun switchSession(key: String) {
        synchronized(lock) {
            if (sessionKey == key) return
            sessionKey = key
            statsByHost.clear()
        }
    }

    fun record(url: String, success: Boolean, elapsedMs: Long) {
        val host = host(url) ?: return
        synchronized(lock) {
            val stats = statsByHost.getOrPut(host) { Stats() }
            stats.reliabilityEwma =
                if (stats.samples == 0) {
                    if (success) 1.0 else 0.0
                } else {
                    stats.reliabilityEwma * 0.72 + (if (success) 1.0 else 0.0) * 0.28
                }
            stats.samples += 1
            if (elapsedMs > 0L) {
                stats.latencyEwmaMs =
                    if (stats.latencyEwmaMs == 0.0) elapsedMs.toDouble()
                    else stats.latencyEwmaMs * 0.7 + elapsedMs * 0.3
            }
            if (success) {
                stats.consecutiveFailures = 0
                stats.openUntilMs = 0L
            } else {
                stats.consecutiveFailures += 1
                if (stats.consecutiveFailures >= FAILURE_THRESHOLD) {
                    val exponent = (stats.consecutiveFailures - FAILURE_THRESHOLD).coerceAtMost(3)
                    stats.openUntilMs =
                        System.currentTimeMillis() + BASE_OPEN_MS * (1L shl exponent)
                }
            }
        }
    }

    /** 未知 host 保持传入顺序；熔断 host 在尚有可用候选时不会继续消耗超时。 */
    fun rank(urls: List<String>): List<String> {
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val indexed = urls.distinct().withIndex().toList()
            val available =
                indexed.filter { item ->
                    val stats = statsByHost[host(item.value)]
                    stats == null || stats.openUntilMs <= now
                }
            val candidates =
                if (available.isNotEmpty()) {
                    available
                } else {
                    // All routes are open: allow one half-open probe instead of hammering all.
                    indexed.minByOrNull { item ->
                        statsByHost[host(item.value)]?.openUntilMs ?: 0L
                    }?.let(::listOf).orEmpty()
                }
            candidates
                .sortedWith(
                    compareByDescending<IndexedValue<String>> {
                        val stats = statsByHost[host(it.value)] ?: return@compareByDescending 0.0
                        (stats.reliabilityEwma - 0.5) * 200.0 -
                            stats.latencyEwmaMs / 250.0 -
                            stats.consecutiveFailures * 15.0
                    }.thenBy { it.index },
                )
                .map { it.value }
        }
    }

    internal fun resetForTests() {
        synchronized(lock) {
            sessionKey = null
            statsByHost.clear()
        }
    }

    private fun host(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    private const val FAILURE_THRESHOLD = 3
    private const val BASE_OPEN_MS = 30_000L
}
