package com.kuroshimira.nyanpasu.network

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/** Applies only to the API listings/resolvers of one foreground search phase. Concurrent providers share it. */
internal class ApiCallBudget(
    private val maxCalls: Int,
    private val maxPerHost: Int = 2,
    private val callTimeoutMs: Long = 3_500L,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ApiCallBudget>

    private val counts = mutableMapOf<String, Int>()
    private var used = 0
    @Volatile var timedOut = false
        private set

    private data class Reply(val text: String?)

    private fun reserve(host: String): Boolean = synchronized(counts) {
        val count = counts[host] ?: 0
        if (used >= maxCalls || count >= maxPerHost) return@synchronized false
        counts[host] = count + 1
        used++
        true
    }

    suspend fun request(host: String, fetch: suspend () -> String?): String? {
        if (!reserve(host)) return null
        val reply = withTimeoutOrNull(callTimeoutMs) { Reply(fetch()) }
        if (reply == null) timedOut = true
        return reply?.text
    }
}
