package com.kuroshimira.nyanpasu.ui

import android.view.View
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding

/** 底部 Refresh 上方的内联提示，避免 Toast 遮挡按钮。 */
internal class StatusHintController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
) {

    private val prefs = activity.getSharedPreferences("manual_refresh_ui", android.content.Context.MODE_PRIVATE)
    // 1.2.17 stored only the long explanation. Keep it behind details on the first launch after upgrade.
    private var lastFailure = prefs.getString("last_failure", null)?.let { detail ->
        RefreshHint(prefs.getString("last_summary", null) ?: activity.legacyRefreshSummary(detail), detail)
    }

    init { clear() }

    fun showManualFailure(message: RefreshHint) {
        lastFailure = message
        prefs.edit().putString("last_failure", message.detail).putString("last_summary", message.summary).apply()
        clear()
    }

    fun beginManualRefresh() {
        lastFailure = null
        prefs.edit().remove("last_failure").remove("last_summary").apply()
        clear()
    }

    fun show(message: String) = render(message, null)
    fun show(message: RefreshHint) = render(message.summary, message.detail)
    fun clear() = render(null, null)

    private fun render(hint: String?, detail: String?) {
        if (activity.isFinishing || activity.isDestroyed) return
        val text = lastFailure?.summary ?: hint
        val explanation = lastFailure?.detail ?: detail
        with(binding.tvStatusHint) {
            if (text != null && this.text.toString() != text) this.text = text
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (explanation != null) R.drawable.ic_hint_more else 0, 0)
            setOnClickListener(if (explanation == null) null else View.OnClickListener {
                MaterialAlertDialogBuilder(activity)
                    .setTitle(text)
                    .setMessage(explanation)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            })
            isClickable = explanation != null
            isFocusable = explanation != null
            contentDescription = if (explanation != null) activity.getString(R.string.hint_see_details, text) else null
            visibility = if (text == null) View.GONE else View.VISIBLE
        }
    }
}
