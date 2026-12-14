package com.kuroshimira.nyanpasu.search

/**
 * Lolicon / 图源链 R18 策略：与 MainActivity 三档口味一致（0=PURE，1=NSFW，2=MIX）。
 */
internal object SearchR18Policy {

    fun tierEscalations(appMode: Int): List<Int> =
        when (appMode) {
            0 -> emptyList()
            1 -> listOf(2)
            // Lolicon r18=1 is the NSFW-only tier. Mix can use its own mixed tier
            // and then fall back to pure; it must never cross into NSFW-only.
            2 -> listOf(0)
            else -> emptyList()
        }

    fun fallbackLoliconChain(appMode: Int): List<Int> =
        when (appMode) {
            0 -> listOf(0)
            1 -> listOf(1, 2)
            // Keep every Mix fallback at a content level that excludes explicit.
            2 -> listOf(2, 0)
            else -> listOf(0)
        }

    fun skipLoliconItemsMarkedR18(appMode: Int): Boolean = appMode != 1
}
