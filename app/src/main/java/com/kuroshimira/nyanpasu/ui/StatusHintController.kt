package com.kuroshimira.nyanpasu.ui

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding

/** 底部 Refresh 上方的内联提示，避免 Toast 遮挡按钮。 */
class StatusHintController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
) {

    private val prefs = activity.getSharedPreferences("manual_refresh_ui", android.content.Context.MODE_PRIVATE)
    private var lastFailure = prefs.getString("last_failure", null)

    init { clear() }

    fun showManualFailure(message: String) {
        lastFailure = message
        prefs.edit().putString("last_failure", message).apply()
        render(null)
    }

    fun beginManualRefresh() {
        lastFailure = null
        prefs.edit().remove("last_failure").apply()
        render(null)
    }

    fun show(message: String) = render(message)
    fun clear() = render(null)

    private fun render(hint: String?) {
        if (activity.isFinishing || activity.isDestroyed) return
        val text = lastFailure?.let { activity.getString(R.string.refresh_last_attempt, it) } ?: hint
        if (text != null && binding.tvStatusHint.text.toString() != text) binding.tvStatusHint.text = text
        binding.tvStatusHint.visibility = if (text == null) View.GONE else View.VISIBLE
    }
}
