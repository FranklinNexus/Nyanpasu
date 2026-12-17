package com.kuroshimira.nyanpasu

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import org.robolectric.shadows.ShadowDialog
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.ui.PreviewController
import com.kuroshimira.nyanpasu.ui.StatusHintController
import com.kuroshimira.nyanpasu.ui.WallpaperPreviewState
import com.kuroshimira.nyanpasu.ui.refreshFailureMessage
import com.kuroshimira.nyanpasu.ui.restoreRefreshHint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualRefreshFeedbackTest {
    @Test fun lastManualFailureSurvivesBackgroundHintsAndReopeningUntilNextRefresh() {
        fun newActivity() = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val activity = newActivity()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val status = StatusHintController(activity, binding)
        val timeout = activity.refreshFailureMessage(WallpaperJobOutcome.searchTimedOut())
        status.showManualFailure(timeout)
        status.clear()
        status.show("Checking lock screen")
        assertTrue(timeout.detail.contains(activity.getString(R.string.refresh_source_timeout)))
        assertEquals(View.VISIBLE, binding.tvStatusHint.visibility)
        assertEquals(activity.getString(R.string.hint_timeout), binding.tvStatusHint.text.toString())
        binding.tvStatusHint.performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(timeout.detail, dialog.findViewById<android.widget.TextView>(android.R.id.message)?.text.toString())
        dialog.dismiss()
        val next = newActivity()
        val nextBinding = ActivityMainBinding.inflate(next.layoutInflater)
        val reopened = StatusHintController(next, nextBinding)
        assertEquals(binding.tvStatusHint.text.toString(), nextBinding.tvStatusHint.text.toString())
        reopened.beginManualRefresh()
        assertEquals(View.GONE, nextBinding.tvStatusHint.visibility)
        reopened.show("Checking lock screen")
        assertEquals("Checking lock screen", nextBinding.tvStatusHint.text.toString())
        assertFalse(nextBinding.tvStatusHint.isClickable)
    }

    @Test fun previousVersionLongMessageIsOnlyShownInDetails() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val legacy = "壁纸未更新。图源响应超时，请稍后点 Refresh 重试。"
        activity.getSharedPreferences("manual_refresh_ui", 0).edit().putString("last_failure", legacy).commit()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        StatusHintController(activity, binding)
        assertEquals(activity.getString(R.string.hint_timeout), binding.tvStatusHint.text.toString())
        binding.tvStatusHint.performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(activity.refreshFailureMessage(WallpaperJobOutcome.searchTimedOut()).detail,
            dialog.findViewById<android.widget.TextView>(android.R.id.message)?.text.toString())
    }

    @Test fun reasonsAndAcceptedScreensAreReportedIndependently() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        fun check(outcome: WallpaperJobOutcome, screen: Int, cause: Int) {
            val expected = activity.getString(R.string.refresh_result_reason, activity.getString(screen), activity.getString(cause))
            val message = activity.refreshFailureMessage(outcome)
            assertEquals(expected, message.detail)
            if (outcome.hasAcceptedTarget) assertEquals(activity.getString(screen), message.summary)
        }
        check(WallpaperJobOutcome.networkUnavailable(), R.string.refresh_result_neither, R.string.refresh_offline)
        check(WallpaperJobOutcome.downloadFailed(), R.string.refresh_result_neither, R.string.refresh_download_failed)
        check(WallpaperJobOutcome(false, WallpaperApplyResult(false, false), lockDownloadFailed = true,
            failureKind = WallpaperFailureKind.DOWNLOAD), R.string.refresh_result_neither, R.string.refresh_lock_download_failed)
        check(WallpaperJobOutcome(false, WallpaperApplyResult(true, false)), R.string.refresh_result_home, R.string.refresh_lock_rejected)
        check(WallpaperJobOutcome(false, WallpaperApplyResult(false, true)), R.string.refresh_result_lock, R.string.refresh_home_rejected)
        check(WallpaperJobOutcome.previewFailed(WallpaperApplyResult(false, true)), R.string.refresh_result_lock, R.string.refresh_preview_failed)
    }

    @Test fun previousChineseReceiptKeepsTheSuccessfulScreenWhenTranslated() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val restored = activity.restoreRefreshHint("仅锁屏已更新", "仅锁屏已更新。请检查系统是否允许更换主屏壁纸。")
        val expected = activity.refreshFailureMessage(WallpaperJobOutcome(false, WallpaperApplyResult(false, true)))
        assertEquals(expected, restored)
        val unknown = activity.restoreRefreshHint("上次刷新结果", "无法识别的历史记录")
        assertEquals(activity.getString(R.string.hint_past_detail), unknown.detail)
    }

    @Test fun oneConfirmedTapOnThePhotoSwitchesExactlyOnce() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val scope = MainScope()
        try {
            val preview = PreviewController(activity, binding, scope, WallpaperPreviewState(1, 2))
            var switches = 0
            preview.bindPreviewSwitch { switches++ }
            val photo = binding.ivPreview
            photo.layout(0, 0, 200, 320)
            photo.setImageDrawable(object : ColorDrawable(Color.BLUE) {
                override fun getIntrinsicWidth() = 200
                override fun getIntrinsicHeight() = 320
            })
            val t = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, 100f, 150f, 0)
                photo.dispatchTouchEvent(event)
                event.recycle()
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            assertEquals(1, switches)
            binding.tvViewIndicator.performClick()
            assertEquals(2, switches)
        } finally {
            scope.cancel()
        }
    }

    @Test fun tappingHomePreviewDoesNotSwitchTargetsUntilRefreshEnds() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val scope = MainScope()
        try {
            val state = WallpaperPreviewState(1, 2)
            val preview = PreviewController(activity, binding, scope, state)
            preview.bindPreviewSwitch { preview.toggleDualPreviewIfPossible() }
            val id = UUID.randomUUID()
            val prefs = WallpaperPrefs.prefs(activity)
            val generation = WallpaperPrefs.markManualRefreshRequested(prefs)
            WallpaperPrefs.saveActiveManualWorkId(prefs, id)
            preview.beginManualPreview(id, generation)

            assertTrue(binding.tvViewIndicator.performClick())
            assertTrue(state.isPreviewingHome)
            assertEquals(activity.getString(R.string.indicator_home), binding.tvViewIndicator.text)

            preview.finishManualPreview(id, accepted = false)
            assertTrue(binding.tvViewIndicator.performClick())
            assertFalse(state.isPreviewingHome)
            assertEquals(activity.getString(R.string.indicator_lock), binding.tvViewIndicator.text)
        } finally {
            scope.cancel()
        }
    }
}
