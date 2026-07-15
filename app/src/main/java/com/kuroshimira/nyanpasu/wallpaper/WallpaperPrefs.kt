package com.kuroshimira.nyanpasu.wallpaper
import com.kuroshimira.nyanpasu.R

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 自动任务与 Worker 共用的偏好读写，避免 InputData 快照过期。 */
object WallpaperPrefs {

    const val PREFS_NAME = "ACG_PREFS"

    const val KEY_HOME_STATE = "HOME_STATE"
    const val KEY_LOCK_STATE = "LOCK_STATE"
    const val KEY_DAILY_ENABLED = "DAILY_ENABLED"
    const val KEY_SCHEDULE_INDEX = "SCHEDULE_INDEX"
    /** 已提交给系统调度器的模式；用于避免冷启动/普通偏好变化重置周期计时。 */
    const val KEY_SCHEDULED_INDEX = "SCHEDULED_INDEX"
    const val KEY_SAVED_TAGS = "SAVED_TAGS_V2"
    const val KEY_SAVED_TAGS_ORDERED = "SAVED_TAGS_V3_ORDERED"
    const val KEY_R18_MODE = "R18_MODE"
    const val KEY_STYLE = "STYLE"

    /** 默认最左（偏萌/保守），避免新用户首屏过多擦边内容。 */
    const val DEFAULT_STYLE = 0
    const val KEY_LAST_FETCHED_URL = "LAST_FETCHED_URL"
    const val KEY_RECENT_FETCHED_URLS = "RECENT_FETCHED_URLS"
    /** 当前主屏图对应的图源 URL，锁屏去重/complement 依赖此项。 */
    const val KEY_HOME_SOURCE_URL = "HOME_SOURCE_URL"
    const val KEY_BUFFER_URL_A = "BUFFER_URL_A"
    const val KEY_BUFFER_URL_B = "BUFFER_URL_B"
    const val KEY_BUFFER_FP_A = "BUFFER_FP_A"
    const val KEY_BUFFER_FP_B = "BUFFER_FP_B"
    const val RECENT_URL_MAX = 8
    const val MAX_TAG_COUNT = 12
    const val MAX_TAG_LENGTH = 80
    const val KEY_FIRST_LAUNCH = "IS_FIRST_LAUNCH"
    const val KEY_PENDING_AUTO_FAILURE = "PENDING_AUTO_FAILURE"
    const val KEY_DUAL_COMPLEMENT_COOLDOWN_UNTIL = "DUAL_COMPLEMENT_COOLDOWN_UNTIL"
    const val KEY_LAST_HANDLED_URGENT_WORK_ID = "LAST_HANDLED_URGENT_WORK_ID"
    const val KEY_ACTIVE_MANUAL_WORK_ID = "ACTIVE_MANUAL_WORK_ID"
    const val KEY_ACTIVE_MANUAL_STARTED_AT = "ACTIVE_MANUAL_STARTED_AT"
    const val KEY_LAST_HANDLED_COMPLEMENT_WORK_ID = "LAST_HANDLED_COMPLEMENT_WORK_ID"
    const val KEY_ACTIVE_COMPLEMENT_WORK_ID = "ACTIVE_COMPLEMENT_WORK_ID"
    const val KEY_ACTIVE_COMPLEMENT_STARTED_AT = "ACTIVE_COMPLEMENT_STARTED_AT"
    const val KEY_LAST_SYSTEM_APPLY_STAMP = "LAST_SYSTEM_APPLY_STAMP"
    const val KEY_LAST_SYSTEM_TARGET_FINGERPRINT = "LAST_SYSTEM_TARGET_FINGERPRINT"
    const val KEY_MANUAL_REFRESH_GENERATION = "MANUAL_REFRESH_GENERATION"
    const val KEY_AUTO_SCHEDULE_GENERATION = "AUTO_SCHEDULE_GENERATION"
    private const val DUAL_COMPLEMENT_COOLDOWN_MS = 120_000L
    private const val ACTIVE_MANUAL_STALE_MS = 2 * 60_000L

    /** Tag 名与 strict 标记分隔符（避免 tag 含 `|` 时解析错位）。 */
    const val TAG_ENTRY_SEP = "\u001F"

    const val SCHEDULE_COUNT = 4

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun coerceScheduleIndex(index: Int): Int =
        index.coerceIn(0, SCHEDULE_COUNT - 1)

    fun readScheduleIndex(prefs: SharedPreferences): Int =
        coerceScheduleIndex(prefs.getInt(KEY_SCHEDULE_INDEX, 0))

    fun readScheduledIndex(prefs: SharedPreferences): Int? =
        if (prefs.contains(KEY_SCHEDULED_INDEX)) {
            coerceScheduleIndex(prefs.getInt(KEY_SCHEDULED_INDEX, 0))
        } else {
            null
        }

    fun markScheduledIndex(prefs: SharedPreferences, index: Int) {
        prefs.edit().putInt(KEY_SCHEDULED_INDEX, coerceScheduleIndex(index)).apply()
    }

    fun clearScheduledIndex(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_SCHEDULED_INDEX).apply()
    }

    fun readAutoScheduleGeneration(prefs: SharedPreferences): Long =
        prefs.getLong(KEY_AUTO_SCHEDULE_GENERATION, 0L)

    /** Invalidates ticker/apply work that was created for an earlier scheduling session. */
    fun advanceAutoScheduleGeneration(prefs: SharedPreferences): Long {
        val current = readAutoScheduleGeneration(prefs)
        val next = if (current == Long.MAX_VALUE) 1L else current + 1L
        prefs.edit().putLong(KEY_AUTO_SCHEDULE_GENERATION, next).apply()
        return next
    }

    fun readManualRefreshGeneration(prefs: SharedPreferences): Long =
        prefs.getLong(KEY_MANUAL_REFRESH_GENERATION, 0L)

    /** 自动任务用此代数判断自己运行期间是否出现了更新的手动请求。 */
    fun markManualRefreshRequested(prefs: SharedPreferences): Long {
        val current = readManualRefreshGeneration(prefs)
        val next = if (current == Long.MAX_VALUE) 1L else current + 1L
        prefs.edit().putLong(KEY_MANUAL_REFRESH_GENERATION, next).apply()
        return next
    }

    fun readHomeLockState(prefs: SharedPreferences): Pair<Int, Int> =
        prefs.getInt(KEY_HOME_STATE, 1) to prefs.getInt(KEY_LOCK_STATE, 0)

    fun scheduleLabel(context: Context, index: Int): String {
        val i = coerceScheduleIndex(index)
        return when (i) {
            0 -> context.getString(R.string.schedule_daily_7am)
            1 -> context.getString(R.string.schedule_6h)
            2 -> context.getString(R.string.schedule_12h)
            else -> context.getString(R.string.schedule_24h)
        }
    }

    fun readTags(prefs: SharedPreferences): Pair<Array<String>, Array<String>> {
        val saved = readTagEntries(prefs)
        val strict = mutableListOf<String>()
        val soft = mutableListOf<String>()
        saved.forEach { entry ->
            if (entry.isStrict) strict.add(entry.name) else soft.add(entry.name)
        }
        return strict.toTypedArray() to soft.toTypedArray()
    }

    data class TagEntry(val name: String, val isStrict: Boolean)

    /** V3 使用 JSON 数组保留插入顺序；首次读取时兼容无序的 V2 StringSet。 */
    fun readTagEntries(prefs: SharedPreferences): List<TagEntry> {
        val orderedJson = prefs.getString(KEY_SAVED_TAGS_ORDERED, null)
        if (orderedJson != null) {
            runCatching {
                val array = JSONArray(orderedJson)
                val entries = mutableListOf<TagEntry>()
                val seen = mutableSetOf<String>()
                for (i in 0 until array.length()) {
                    if (entries.size >= MAX_TAG_COUNT) break
                    val item = array.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").trim()
                    val key = normalizeTagKey(name)
                    if (name.isNotEmpty() && name.length <= MAX_TAG_LENGTH && seen.add(key)) {
                        entries.add(TagEntry(name, item.optBoolean("strict", false)))
                    }
                }
                entries
            }.getOrNull()?.let { return it }
        }

        val legacy = prefs.getStringSet(KEY_SAVED_TAGS, emptySet()) ?: emptySet()
        val seen = mutableSetOf<String>()
        return legacy.mapNotNull { raw ->
            val parsed = parseTagEntry(raw)
            val name = (parsed?.first ?: raw).trim()
            if (name.isEmpty() || name.length > MAX_TAG_LENGTH || !seen.add(normalizeTagKey(name))) null
            else TagEntry(name, parsed?.second ?: false)
        }.take(MAX_TAG_COUNT)
    }

    fun saveTagEntries(prefs: SharedPreferences, entries: Iterable<TagEntry>) {
        val normalized = mutableListOf<TagEntry>()
        val seen = mutableSetOf<String>()
        entries.forEach { entry ->
            if (normalized.size >= MAX_TAG_COUNT) return@forEach
            val name = entry.name.trim()
            if (name.isNotEmpty() && name.length <= MAX_TAG_LENGTH && seen.add(normalizeTagKey(name))) {
                normalized.add(TagEntry(name, entry.isStrict))
            }
        }
        val json = JSONArray()
        normalized.forEach { entry ->
            json.put(
                JSONObject()
                    .put("name", entry.name)
                    .put("strict", entry.isStrict),
            )
        }
        prefs.edit()
            .putString(KEY_SAVED_TAGS_ORDERED, json.toString())
            .putStringSet(
                KEY_SAVED_TAGS,
                normalized.map { formatTagEntry(it.name, it.isStrict) }.toSet(),
            )
            .apply()
    }

    fun normalizeTagKey(tag: String): String =
        tag.trim()
            .removePrefix("#")
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), "_")

    fun formatTagEntry(tagName: String, isStrict: Boolean): String =
        "$tagName$TAG_ENTRY_SEP$isStrict"

    /** 解析标签条目；兼容旧版 `name|true` 格式。 */
    fun parseTagEntry(entry: String): Pair<String, Boolean>? {
        val sepIndex = entry.indexOf(TAG_ENTRY_SEP)
        if (sepIndex > 0) {
            val name = entry.substring(0, sepIndex)
            val flag = entry.substring(sepIndex + 1).toBooleanStrictOrNull() ?: return null
            return name to flag
        }
        val legacy = entry.split("|", limit = 2)
        if (legacy.size == 2) {
            return legacy[0] to legacy[1].toBoolean()
        }
        return null
    }

    fun isFirstLaunch(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_FIRST_LAUNCH, true)

    fun markFirstLaunchComplete(prefs: SharedPreferences) {
        prefs.edit().putBoolean(KEY_FIRST_LAUNCH, false).apply()
    }

    /** 按写入顺序保留的 recent URL 列表（最旧 → 最新）。 */
    fun readRecentFetchedUrlsList(prefs: SharedPreferences): List<String> {
        val list =
            prefs.getString(KEY_RECENT_FETCHED_URLS, "")
                ?.split('|')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toMutableList()
                ?: mutableListOf()
        val legacy = prefs.getString(KEY_LAST_FETCHED_URL, "")?.trim().orEmpty()
        if (legacy.isNotEmpty() && legacy !in list) list.add(legacy)
        return list
    }

    fun readRecentFetchedUrls(prefs: SharedPreferences): Set<String> =
        readRecentFetchedUrlsList(prefs).toSet()

    /** Refresh / 自动换壁纸搜索时排除近期已用过的图源（含当前主屏 URL）。 */
    fun recentUrlsForDedup(prefs: SharedPreferences): Set<String> {
        val recent = readRecentFetchedUrlsList(prefs).toMutableSet()
        readHomeSourceUrl(prefs).takeIf { it.isNotEmpty() }?.let { recent.add(it) }
        return recent
    }

    fun readHomeSourceUrl(prefs: SharedPreferences): String =
        prefs.getString(KEY_HOME_SOURCE_URL, "")?.trim().orEmpty()

    fun saveHomeSourceUrl(prefs: SharedPreferences, url: String) {
        if (url.isBlank()) return
        prefs.edit().putString(KEY_HOME_SOURCE_URL, url.trim()).apply()
    }

    fun clearHomeSourceUrl(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_HOME_SOURCE_URL).apply()
    }

    fun appendRecentFetchedUrl(prefs: SharedPreferences, url: String) {
        if (url.isBlank()) return
        val list = readRecentFetchedUrlsList(prefs).toMutableList()
        list.remove(url)
        list.add(url)
        while (list.size > RECENT_URL_MAX) list.removeAt(0)
        prefs.edit()
            .putString(KEY_RECENT_FETCHED_URLS, list.joinToString("|"))
            .remove(KEY_LAST_FETCHED_URL)
            .apply()
    }

    fun clearRecentFetchedUrls(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_RECENT_FETCHED_URLS)
            .remove(KEY_LAST_FETCHED_URL)
            .remove(KEY_HOME_SOURCE_URL)
            .apply()
    }

    fun prefetchSnapshotFingerprint(
        styleValue: Int,
        r18Mode: Int,
        homeState: Int,
        lockState: Int,
        strictTags: Array<String>,
        softTags: Array<String>,
    ): String {
        val canonical = buildString {
            appendFingerprintField(PREFETCH_SCHEMA_VERSION.toString())
            appendFingerprintField(styleValue.toString())
            appendFingerprintField(r18Mode.toString())
            appendFingerprintField(homeState.toString())
            appendFingerprintField(lockState.toString())
            strictTags.mapNotNull(::normalizedFingerprintTag).forEach { appendFingerprintField(it) }
            appendFingerprintField("--preferred--")
            softTags.mapNotNull(::normalizedFingerprintTag).forEach { appendFingerprintField(it) }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return "v$PREFETCH_SCHEMA_VERSION:" + digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun prefetchSnapshotFingerprint(prefs: SharedPreferences): String {
        val (strict, soft) = readTags(prefs)
        return prefetchSnapshotFingerprint(
            styleValue = prefs.getInt(KEY_STYLE, DEFAULT_STYLE),
            r18Mode = prefs.getInt(KEY_R18_MODE, 0),
            homeState = prefs.getInt(KEY_HOME_STATE, 1),
            lockState = prefs.getInt(KEY_LOCK_STATE, 0),
            strictTags = strict,
            softTags = soft,
        )
    }

    fun saveBufferSourceUrl(
        prefs: SharedPreferences,
        slot: String,
        url: String,
        fingerprint: String? = null,
    ) {
        if (url.isBlank()) return
        val editor = prefs.edit().putString(bufferUrlKey(slot), url)
        if (fingerprint != null) {
            editor.putString(bufferFingerprintKey(slot), fingerprint)
        }
        editor.apply()
    }

    fun readBufferSourceUrl(prefs: SharedPreferences, slot: String): String? =
        prefs.getString(bufferUrlKey(slot), null)?.takeIf { it.isNotBlank() }

    fun readBufferFingerprint(prefs: SharedPreferences, slot: String): String? =
        prefs.getString(bufferFingerprintKey(slot), null)?.takeIf { it.isNotBlank() }

    fun clearBufferSourceUrls(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_BUFFER_URL_A)
            .remove(KEY_BUFFER_URL_B)
            .remove(KEY_BUFFER_FP_A)
            .remove(KEY_BUFFER_FP_B)
            .apply()
    }

    fun clearBufferSourceUrl(prefs: SharedPreferences, slot: String) {
        prefs.edit()
            .remove(bufferUrlKey(slot))
            .remove(bufferFingerprintKey(slot))
            .apply()
    }

    private fun bufferUrlKey(slot: String): String =
        if (slot == "b") KEY_BUFFER_URL_B else KEY_BUFFER_URL_A

    private fun bufferFingerprintKey(slot: String): String =
        if (slot == "b") KEY_BUFFER_FP_B else KEY_BUFFER_FP_A

    private fun StringBuilder.appendFingerprintField(value: String) {
        append(value.length).append(':').append(value).append('|')
    }

    private fun normalizedFingerprintTag(value: String): String? =
        normalizeTagKey(value).takeIf { it.isNotEmpty() }

    fun isAutoUpdateEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_DAILY_ENABLED, false)

    fun canApplyWallpaper(prefs: SharedPreferences): Boolean {
        val (home, lock) = readHomeLockState(prefs)
        return home > 0 || lock > 0
    }

    private const val PREFETCH_SCHEMA_VERSION = 4

    fun setPendingAutoFailure(prefs: SharedPreferences, pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_AUTO_FAILURE, pending).apply()
    }

    /** 读取并清除「自动换壁纸失败待提示」标志。 */
    fun consumePendingAutoFailure(prefs: SharedPreferences): Boolean {
        if (!prefs.getBoolean(KEY_PENDING_AUTO_FAILURE, false)) return false
        prefs.edit().remove(KEY_PENDING_AUTO_FAILURE).apply()
        return true
    }

    fun isDualComplementCooldown(prefs: SharedPreferences): Boolean =
        System.currentTimeMillis() < prefs.getLong(KEY_DUAL_COMPLEMENT_COOLDOWN_UNTIL, 0L)

    fun setDualComplementCooldown(prefs: SharedPreferences) {
        prefs.edit()
            .putLong(
                KEY_DUAL_COMPLEMENT_COOLDOWN_UNTIL,
                System.currentTimeMillis() + DUAL_COMPLEMENT_COOLDOWN_MS,
            )
            .apply()
    }

    fun clearDualComplementCooldown(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_DUAL_COMPLEMENT_COOLDOWN_UNTIL).apply()
    }

    fun readLastHandledUrgentWorkId(prefs: SharedPreferences): String? =
        prefs.getString(KEY_LAST_HANDLED_URGENT_WORK_ID, null)?.takeIf { it.isNotBlank() }

    fun saveLastHandledUrgentWorkId(prefs: SharedPreferences, workId: java.util.UUID) {
        prefs.edit().putString(KEY_LAST_HANDLED_URGENT_WORK_ID, workId.toString()).apply()
    }

    fun readActiveManualWorkId(prefs: SharedPreferences): String? =
        prefs.getString(KEY_ACTIVE_MANUAL_WORK_ID, null)?.takeIf { it.isNotBlank() }

    fun saveActiveManualWorkId(prefs: SharedPreferences, workId: java.util.UUID) {
        prefs.edit()
            .putString(KEY_ACTIVE_MANUAL_WORK_ID, workId.toString())
            .putLong(KEY_ACTIVE_MANUAL_STARTED_AT, System.currentTimeMillis())
            .apply()
    }

    fun isActiveManualWorkStale(prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()): Boolean {
        val startedAt = prefs.getLong(KEY_ACTIVE_MANUAL_STARTED_AT, 0L)
        return startedAt <= 0L || nowMs < startedAt || nowMs - startedAt > ACTIVE_MANUAL_STALE_MS
    }

    fun clearActiveManualWorkId(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_ACTIVE_MANUAL_WORK_ID)
            .remove(KEY_ACTIVE_MANUAL_STARTED_AT)
            .apply()
    }

    fun readLastHandledComplementWorkId(prefs: SharedPreferences): String? =
        prefs.getString(KEY_LAST_HANDLED_COMPLEMENT_WORK_ID, null)?.takeIf { it.isNotBlank() }

    fun saveLastHandledComplementWorkId(prefs: SharedPreferences, workId: java.util.UUID) {
        prefs.edit().putString(KEY_LAST_HANDLED_COMPLEMENT_WORK_ID, workId.toString()).apply()
    }

    fun readActiveComplementWorkId(prefs: SharedPreferences): String? =
        prefs.getString(KEY_ACTIVE_COMPLEMENT_WORK_ID, null)?.takeIf { it.isNotBlank() }

    fun saveActiveComplementWorkId(prefs: SharedPreferences, workId: java.util.UUID) {
        prefs.edit()
            .putString(KEY_ACTIVE_COMPLEMENT_WORK_ID, workId.toString())
            .putLong(KEY_ACTIVE_COMPLEMENT_STARTED_AT, System.currentTimeMillis())
            .apply()
    }

    fun isActiveComplementWorkStale(prefs: SharedPreferences, nowMs: Long = System.currentTimeMillis()): Boolean {
        val startedAt = prefs.getLong(KEY_ACTIVE_COMPLEMENT_STARTED_AT, 0L)
        return startedAt <= 0L || nowMs < startedAt || nowMs - startedAt > ACTIVE_MANUAL_STALE_MS
    }

    fun clearActiveComplementWorkId(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_ACTIVE_COMPLEMENT_WORK_ID)
            .remove(KEY_ACTIVE_COMPLEMENT_STARTED_AT)
            .apply()
    }

    fun needsSystemSync(context: Context): Boolean {
        val prefs = prefs(context)
        val (homeState, lockState) = readHomeLockState(prefs)
        if (!WallpaperTargetMode.isEnabled(homeState) && !WallpaperTargetMode.isEnabled(lockState)) {
            return false
        }
        val expectedTarget = systemTargetFingerprint(homeState, lockState)
        if (prefs.getString(KEY_LAST_SYSTEM_TARGET_FINGERPRINT, null) != expectedTarget) {
            return true
        }
        val appliedStamp = prefs.getLong(KEY_LAST_SYSTEM_APPLY_STAMP, 0L)
        val home = WallpaperFiles.homeFile(context)
        val lock = WallpaperFiles.lockFile(context)
        val latest =
            maxOf(
                if (home.exists()) home.lastModified() else 0L,
                if (lock.exists()) lock.lastModified() else 0L,
            )
        return latest > appliedStamp
    }

    fun systemTargetFingerprint(homeState: Int, lockState: Int): String =
        "v1:${homeState.coerceIn(0, 2)}:${lockState.coerceIn(0, 2)}"

    fun markSystemSynced(context: Context, homeState: Int, lockState: Int) {
        prefs(context).edit()
            .putLong(KEY_LAST_SYSTEM_APPLY_STAMP, System.currentTimeMillis())
            .putString(
                KEY_LAST_SYSTEM_TARGET_FINGERPRINT,
                systemTargetFingerprint(homeState, lockState),
            )
            .apply()
    }

    /** 仅当当前模式要求的 apply 目标全部成功时才标记已同步。 */
    fun markSystemSyncedIfComplete(
        context: Context,
        homeState: Int,
        lockState: Int,
        result: WallpaperApplyResult,
    ) {
        if (!applyOutcomeComplete(homeState, lockState, result)) return
        markSystemSynced(context, homeState, lockState)
    }

    fun applyOutcomeComplete(
        homeState: Int,
        lockState: Int,
        result: WallpaperApplyResult,
    ): Boolean {
        if (WallpaperTargetMode.isDualMode(homeState, lockState)) {
            return result.fullySucceeded
        }
        if (WallpaperTargetMode.isSyncMode(homeState, lockState) &&
            homeState > 0 &&
            lockState > 0
        ) {
            return result.fullySucceeded
        }
        if (homeState > 0 && lockState > 0) {
            return result.homeOk && result.lockOk
        }
        if (homeState > 0) return result.homeOk
        if (lockState > 0) return result.lockOk
        return true
    }
}
