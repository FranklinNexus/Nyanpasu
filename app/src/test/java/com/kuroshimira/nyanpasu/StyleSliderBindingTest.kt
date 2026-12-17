package com.kuroshimira.nyanpasu

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import com.kuroshimira.nyanpasu.ui.StyleSliderBinding
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class StyleSliderBindingTest {
    @Test
    fun keyboardAndAccessibilityPersistImmediatelyAndShareOneRefresh() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = WallpaperPrefs.prefs(activity)
        prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, 50).commit()
        val slider = SeekBar(activity).apply { max = 100; progress = 50; keyProgressIncrement = 1 }
        activity.setContentView(slider)
        var refreshes = 0
        val binding = StyleSliderBinding(slider, prefs, {}, { refreshes++ })
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(slider.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
        assertEquals(51, prefs.getInt(WallpaperPrefs.KEY_STYLE, -1))
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 84f) }
        assertTrue(slider.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
        assertEquals(84, prefs.getInt(WallpaperPrefs.KEY_STYLE, -1))
        assertEquals(0, refreshes)
        // Leaving before the delay flushes once. The old delayed callback must not run twice.
        binding.flush()
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, refreshes)
        slider.progress = 12
        assertEquals(84, prefs.getInt(WallpaperPrefs.KEY_STYLE, -1))
    }
}
