package com.kuroshimira.nyanpasu.ui

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.SeekBar
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs

/** Touch has an end event; keyboard and accessibility actions only report progress. */
internal class StyleSliderBinding(
    seekBar: SeekBar,
    private val prefs: SharedPreferences,
    private val showValue: (Int) -> Unit,
    private val refreshPrefetch: () -> Unit,
) : SeekBar.OnSeekBarChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private var dragging = false
    private var dragValue: Int? = null
    private var refreshPending = false
    private val refresh = Runnable {
        if (refreshPending) {
            refreshPending = false
            refreshPrefetch()
        }
    }

    init { seekBar.setOnSeekBarChangeListener(this) }

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        showValue(progress)
        if (!fromUser) return
        if (dragging) {
            dragValue = progress
        } else if (saveIfChanged(progress)) {
            main.removeCallbacks(refresh)
            main.postDelayed(refresh, 300L)
        }
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) {
        main.removeCallbacks(refresh)
        dragging = true
    }

    override fun onStopTrackingTouch(seekBar: SeekBar) = flush()

    /** Handle leaving the app before the end of a gesture or the delayed refresh. */
    fun flush() {
        main.removeCallbacks(refresh)
        dragging = false
        dragValue?.let(::saveIfChanged)
        dragValue = null
        refresh.run()
    }

    private fun saveIfChanged(value: Int): Boolean {
        if (prefs.getInt(WallpaperPrefs.KEY_STYLE, WallpaperPrefs.DEFAULT_STYLE) == value) return false
        prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, value).apply()
        refreshPending = true
        return true
    }
}
