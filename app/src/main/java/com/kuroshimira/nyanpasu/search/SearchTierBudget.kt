package com.kuroshimira.nyanpasu.search

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** 分层搜索子超时：避免单层 HTTP 风暴占满交互请求的总预算。 */
internal class SearchTierBudget(totalMs: Long) {

    private val deadlineMs = (System.nanoTime() / 1_000_000L) + totalMs
    private var timedOut = false

    fun hasTime(): Boolean = (System.nanoTime() / 1_000_000L) < deadlineMs
    fun didTimeOut(): Boolean = timedOut || !hasTime()

    suspend fun <T> run(tierCapMs: Long, block: suspend () -> T?): T? {
        if (!hasTime()) return null
        val remaining = deadlineMs - (System.nanoTime() / 1_000_000L)
        if (remaining <= 0L) return null
        val cap = minOf(tierCapMs, remaining).coerceAtLeast(1L)
        return try {
            withTimeout(cap) { block() }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            timedOut = true
            null
        }
    }

    companion object {
        // 交互请求必须在可感知的时间内结束；Required Tag 超时返回 no-match，Preferred 才允许无标签回退。
        const val TOTAL_MS = 28_000L
        const val PREFERRED_FRESH_MS = 8_000L
        const val PREFERRED_ANY_MS = 6_000L
        const val TIER1_MS = 8_000L
        const val TIER1A_MS = 3_000L
        const val TIER1B_MS = 4_000L
        const val TIER2_MS = 4_000L
        const val TIER3_MS = 3_000L
        const val TIER4_MS = 4_000L
    }
}
