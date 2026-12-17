package com.kuroshimira.nyanpasu.ui

import android.graphics.drawable.Drawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/** All state belongs to this foreground refresh. The thumbnail is never a stored preview source. */
internal class ManualRefreshPreview(
    private val scope: CoroutineScope,
    private val isCurrent: (UUID, Long, String) -> Boolean,
    private val selectedSource: () -> PreviewSource?,
    private val fetch: suspend (String) -> Drawable?,
    private val render: (Drawable?) -> Unit,
) {
    private class Session(val id: UUID, val generation: Long, val settings: String, val before: PreviewSource?)
    private var session: Session? = null
    private var candidate: String? = null
    private var fetchJob: Job? = null
    private var awaitingDecode: PreviewSource? = null
    val isActive: Boolean
        get() = session != null || awaitingDecode != null

    var showing = false
        private set

    fun begin(id: UUID, generation: Long, settings: String) {
        dismiss()
        session = Session(id, generation, settings, selectedSource())
    }

    fun offer(id: UUID, generation: Long, settings: String?, url: String, load: suspend () -> Drawable? = { fetch(url) }) {
        val active = session ?: return
        if (id != active.id || generation != active.generation || settings != active.settings) return
        if (!isCurrent(id, generation, active.settings)) {
            dismiss()
            return
        }
        if (candidate == url || (url.isNotBlank() && selectedSource() != active.before)) return
        fetchJob?.cancel()
        hide()
        candidate = url
        if (url.isBlank()) return
        fetchJob = scope.launch {
            val drawable = load() ?: return@launch
            if (session === active && candidate == url && selectedSource() == active.before &&
                isCurrent(id, generation, active.settings) && currentCoroutineContext().isActive
            ) {
                showing = true
                render(drawable)
            }
        }
    }

    fun discardPrepared(id: UUID) {
        if (session?.id != id || candidate != "prepared:$id") return
        fetchJob?.cancel()
        candidate = null
        hide()
    }

    /** True only when a confirmed change still has the candidate thumbnail on screen. */
    fun finish(id: UUID, accepted: Boolean, displayed: PreviewSource?): Boolean {
        val active = session ?: return false
        if (active.id != id) return false
        val final = selectedSource()
        session = null
        fetchJob?.cancel()
        candidate = null
        // Keep the thumbnail up only while the newly committed file is being decoded.
        if (accepted && showing && final != null && final != displayed && final != active.before) {
            awaitingDecode = final
            return true
        } else {
            dismiss()
            return false
        }
    }

    fun onSelection(source: PreviewSource?) {
        if (awaitingDecode != null && awaitingDecode != source) dismiss()
    }

    fun onStoredDecode(source: PreviewSource): Boolean {
        if (awaitingDecode != source && session?.let { it.before != source } != true) return false
        val wasShowing = showing
        dismiss()
        return wasShowing
    }

    fun dismiss() {
        session = null
        awaitingDecode = null
        candidate = null
        fetchJob?.cancel()
        fetchJob = null
        hide()
    }

    private fun hide() {
        if (showing) {
            showing = false
            render(null)
        }
    }
}
