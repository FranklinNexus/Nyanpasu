package com.kuroshimira.nyanpasu.search

import android.content.Context
import android.content.SharedPreferences
import com.kuroshimira.nyanpasu.network.AppHttpClient
import java.util.UUID
import org.json.JSONArray

// Keep numbered requests within the public APIs' limits, then revisit recent uploads.
private const val MAX_PAGE_OFFSET = 999

/** One extra list request across all sites and tag alternatives in this lookup. */
internal class BooruPageSearch(
    private val fetchPosts: suspend (String) -> String? = { AppHttpClient.getString(it) },
    private val cursors: BooruPageCursors = BooruPageCursors.shared,
) {
    private var followUpAvailable = true

    suspend fun find(
        baseUrl: String,
        pageParameter: String,
        firstPage: Int,
        pageSize: Int,
        selection: String = "",
        readPosts: (String) -> JSONArray = ::JSONArray,
        pick: suspend (JSONArray) -> String?,
    ): String? {
        val key = UUID.nameUUIDFromBytes("$baseUrl\n$selection".toByteArray(Charsets.UTF_8)).toString()
        val start = cursors.page(key)
        var page = start
        while (true) {
            val body = fetchPosts("$baseUrl&$pageParameter=${firstPage + page}") ?: return null
            val posts = readPosts(body)
            val next = if (posts.length() >= pageSize && page < MAX_PAGE_OFFSET) page + 1 else 0
            val hit = pick(posts)
            cursors.advance(key, from = page, to = next)
            if (!hit.isNullOrEmpty()) return hit
            if (next == start || !followUpAvailable) return null
            followUpAvailable = false
            page = next
        }
    }
}

/** Store only a hashed query key and the next offset. Automatic jobs can resume after process death. */
internal class BooruPageCursors(private val prefs: SharedPreferences? = null) {
    private val pages = LinkedHashMap<String, Int>(16, 0.75f, true).apply {
        prefs?.all?.forEach { (key, value) -> if (value is Int && value in 1..MAX_PAGE_OFFSET) put(key, value) }
    }

    @Synchronized
    fun page(key: String): Int = pages[key] ?: 0

    @Synchronized
    fun advance(key: String, from: Int, to: Int) {
        // A slower overlapping search must not rewind progress saved by a newer one.
        if (from == to || (pages[key] ?: 0) != from) return
        val edit = prefs?.edit()
        if (to == 0) {
            pages.remove(key)
            edit?.remove(key)
        } else {
            pages[key] = to
            edit?.putInt(key, to)
            if (pages.size > MAX_QUERIES) {
                val oldest = pages.keys.first()
                pages.remove(oldest)
                edit?.remove(oldest)
            }
        }
        edit?.apply()
    }

    companion object {
        private const val MAX_QUERIES = 128
        @Volatile
        var shared = BooruPageCursors()
            private set

        @Synchronized
        fun attach(context: Context) {
            if (shared.prefs == null) {
                val prefs = context.applicationContext.getSharedPreferences("booru_pages", Context.MODE_PRIVATE)
                shared = BooruPageCursors(prefs)
            }
        }
    }
}
