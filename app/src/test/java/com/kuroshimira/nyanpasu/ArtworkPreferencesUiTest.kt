package com.kuroshimira.nyanpasu

import androidx.appcompat.app.AppCompatActivity
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.ui.WallpaperPreviewState
import com.kuroshimira.nyanpasu.ui.WallpaperUiController
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkPreferencesUiTest {
    @Test fun currentButtonAndSummaryAgreeAcrossModesAndActualSearchBandBoundaries() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val scope = MainScope()
        try {
            val ui = WallpaperUiController(activity, binding, scope, WallpaperPreviewState(1, 0),
                preview = { error("displaying settings must not touch the wallpaper") }, onFirstLaunchComplete = {})
            val buttons = listOf(binding.btnModeSafe, binding.btnModeMix, binding.btnModeR18)
            val group = binding.toggleGroupMode
            group.addOnButtonCheckedListener { _, _, checked ->
                if (checked) ui.showArtworkPreferences(binding.seekBarStyle.progress)
            }
            for ((button, value, band) in listOf(
                Triple(binding.btnModeR18, 78, R.string.style_large),
                Triple(binding.btnModeMix, 34, R.string.style_small),
                Triple(binding.btnModeSafe, 35, R.string.style_neutral),
                Triple(binding.btnModeR18, 65, R.string.style_neutral),
                Triple(binding.btnModeMix, 66, R.string.style_large),
            )) {
                binding.seekBarStyle.progress = value
                group.check(button.id)
                assertEquals(listOf(button), buttons.filter { it.isChecked })
                assertEquals(listOf(button), buttons.filter { it.icon != null })
                assertEquals(activity.getString(R.string.artwork_preferences,
                    button.text, activity.getString(band), value), binding.tvStyleDesc.text.toString())
                val tint = requireNotNull(button.backgroundTintList)
                assertNotEquals(tint.defaultColor, tint.getColorForState(intArrayOf(android.R.attr.state_checked), tint.defaultColor))
                assertEquals(value, binding.seekBarStyle.progress)
            }
        } finally {
            scope.cancel()
        }
    }
}
