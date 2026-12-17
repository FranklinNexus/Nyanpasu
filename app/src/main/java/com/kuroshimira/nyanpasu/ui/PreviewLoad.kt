package com.kuroshimira.nyanpasu.ui

import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import java.io.File

class WallpaperPreviewState(
    var homeState: Int,
    var lockState: Int,
    isPreviewingHome: Boolean = true,
) {
    var isPreviewingHome = isPreviewingHome
        get() = when {
            homeState == 0 && lockState > 0 -> false
            WallpaperTargetMode.isDualMode(homeState, lockState) -> field
            else -> true
        }
}

internal data class PreviewSource(val file: File, val modified: Long, val length: Long) {
    companion object {
        fun read(file: File): PreviewSource? {
            val length = file.length()
            return if (length > 0) PreviewSource(file, file.lastModified(), length) else null
        }
    }
}

/** Main-thread state. A late decode must not replace the newly selected preview. */
internal class PreviewLoad {
    internal class Request(val source: PreviewSource)
    private var pending: Request? = null
    var displayed: PreviewSource? = null
        private set

    fun begin(source: PreviewSource): Request? {
        if (pending?.source == source) return null
        if (displayed == source) {
            pending = null
            return null
        }
        return Request(source).also { pending = it }
    }

    fun finish(request: Request, success: Boolean): Boolean {
        if (pending !== request) return false
        pending = null
        if (success) displayed = request.source
        return true
    }

    fun clear() {
        pending = null
        displayed = null
    }
}
