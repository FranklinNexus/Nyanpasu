package com.kuroshimira.nyanpasu.ui

import android.content.ContentValues
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.search.SearchScoring
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** 主屏/锁屏切换 UI、撤销、保存相册、首次引导。 */
class WallpaperUiController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val scope: CoroutineScope,
    private val previewState: WallpaperPreviewState,
    private val preview: () -> PreviewController,
    private val onFirstLaunchComplete: () -> Unit,
) {

    private var undoInProgress = false

    fun bounceAnimate(view: View) {
        view.scaleX = 0.9f
        view.scaleY = 0.9f
        view.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .setDuration(300)
            .setInterpolator(OvershootInterpolator())
            .start()
    }

    /** 点击前即时缩放，ACTION_UP 后的 click 动画不再是用户看到的第一帧反馈。 */
    @SuppressLint("ClickableViewAccessibility")
    fun installPressFeedback(vararg views: View) {
        views.forEach { view ->
            view.setOnTouchListener { touched, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN ->
                        touched.animate().scaleX(0.94f).scaleY(0.94f).setDuration(70L).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        touched.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                }
                false
            }
        }
    }

    fun showArtworkPreferences(progress: Int) {
        val selectedId = binding.toggleGroupMode.checkedButtonId
        val choices = listOf(binding.btnModeSafe, binding.btnModeMix, binding.btnModeR18)
        val selected = choices.firstOrNull { it.id == selectedId } ?: return
        for (button in choices) {
            val checked = button === selected
            if (checked != (button.icon != null)) button.setIconResource(if (checked) R.drawable.ic_check_bold else 0)
        }
        val style = when (SearchScoring.styleBand(progress)) {
            SearchScoring.StyleBand.SMALL -> R.string.style_small
            SearchScoring.StyleBand.NEUTRAL -> R.string.style_neutral
            SearchScoring.StyleBand.LARGE -> R.string.style_large
        }
        binding.tvStyleDesc.text = activity.getString(R.string.artwork_preferences, activity.getString(style), progress)
    }

    fun updateToggleButtons() {
        val pink = ColorStateList.valueOf(activity.getColor(R.color.brand_pink))
        val blue = ColorStateList.valueOf(activity.getColor(R.color.brand_blue))
        val inactive = ColorStateList.valueOf(activity.getColor(R.color.control_inactive))
        val inactiveText = activity.getColor(R.color.text_secondary)
        when (previewState.homeState) {
            1 -> setupButton(binding.btnToggleHome, pink, R.drawable.ic_check_bold, activity.getColor(R.color.button_on_text))
            2 -> setupButton(binding.btnToggleHome, blue, R.drawable.ic_check_bold, activity.getColor(R.color.button_on_text))
            else -> setupButton(binding.btnToggleHome, inactive, android.R.drawable.checkbox_off_background, inactiveText)
        }
        when (previewState.lockState) {
            1 -> setupButton(binding.btnToggleLock, pink, R.drawable.ic_check_bold, activity.getColor(R.color.button_on_text))
            2 -> setupButton(binding.btnToggleLock, blue, R.drawable.ic_check_bold, activity.getColor(R.color.button_on_text))
            else -> setupButton(binding.btnToggleLock, inactive, android.R.drawable.checkbox_off_background, inactiveText)
        }
        updateTargetButtonAccessibility(
            binding.btnToggleHome,
            R.string.accessibility_home_btn,
            previewState.homeState,
        )
        updateTargetButtonAccessibility(
            binding.btnToggleLock,
            R.string.accessibility_lock_btn,
            previewState.lockState,
        )
        preview().loadPreview()
    }

    fun undoWallpaper() {
        if (undoInProgress) return
        undoInProgress = true
        scope.launch {
            try {
                when (WallpaperHistory.undo(activity)) {
                    WallpaperHistory.UndoResult.Restored -> {
                        preview().loadPreview()
                        toast(R.string.wallpaper_restored, Toast.LENGTH_SHORT)
                    }
                    WallpaperHistory.UndoResult.FileMissing ->
                        toast(R.string.toast_history_missing, Toast.LENGTH_SHORT)
                    WallpaperHistory.UndoResult.ApplyFailed -> {
                        preview().loadPreview()
                        toast(R.string.toast_undo_apply_failed, Toast.LENGTH_LONG)
                    }
                    WallpaperHistory.UndoResult.Empty ->
                        toast(R.string.toast_history_empty, Toast.LENGTH_SHORT)
                }
            } finally {
                undoInProgress = false
            }
        }
    }

    fun saveCurrentToGallery() {
        val file = preview().displayedFile()
        if (file == null) {
            toast(R.string.toast_nothing_to_save, Toast.LENGTH_SHORT)
            return
        }
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    WallpaperGallerySaver.save(activity, file)
                }
            when (result) {
                GallerySaveResult.Ok -> toast(R.string.wallpaper_saved, Toast.LENGTH_SHORT)
                GallerySaveResult.PermissionDenied -> toast(R.string.toast_save_permission, Toast.LENGTH_LONG)
                GallerySaveResult.Failed -> toast(R.string.toast_save_failed, Toast.LENGTH_LONG)
            }
        }
    }

    fun showWelcomeDialogIfNeeded() {
        val prefs = WallpaperPrefs.prefs(activity)
        if (!WallpaperPrefs.isFirstLaunch(prefs)) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.welcome_title)
            .setMessage(R.string.welcome_message)
            .setPositiveButton(R.string.welcome_btn_start) { _, _ ->
                WallpaperPrefs.markFirstLaunchComplete(prefs)
                onFirstLaunchComplete()
            }
            .setCancelable(false)
            .setIcon(R.mipmap.ic_launcher)
            .show()
    }

    fun cleanExpiredHistory() {
        scope.launch(Dispatchers.IO) {
            WallpaperHistory.cleanExpired(activity)
        }
    }

    private fun setupButton(button: MaterialButton, tint: ColorStateList, icon: Int, textColor: Int) {
        button.backgroundTintList = tint
        button.setTextColor(textColor)
        button.iconTint = ColorStateList.valueOf(textColor)
        button.setIconResource(icon)
    }

    private fun updateTargetButtonAccessibility(
        button: MaterialButton,
        labelRes: Int,
        state: Int,
    ) {
        button.contentDescription = activity.getString(labelRes)
        ViewCompat.setStateDescription(
            button,
            activity.getString(wallpaperTargetStateDescriptionRes(state)),
        )
    }

    private fun toast(resId: Int, duration: Int) {
        Toast.makeText(activity, activity.getString(resId), duration).show()
    }
}

internal fun wallpaperTargetStateDescriptionRes(state: Int): Int =
    when (state) {
        1 -> R.string.accessibility_wallpaper_group_pink
        2 -> R.string.accessibility_wallpaper_group_blue
        else -> R.string.accessibility_wallpaper_off
    }

internal enum class GallerySaveResult { Ok, PermissionDenied, Failed }

/** API 29+ 使用 pending MediaStore 行；旧系统在公开 Pictures 目录写入后触发媒体扫描。 */
internal object WallpaperGallerySaver {
    fun save(context: Context, source: File): GallerySaveResult {
        val displayName = "Nyanpasu_${System.currentTimeMillis()}.png"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            saveScoped(
                source = source,
                displayName = displayName,
                insert = { values ->
                    resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                },
                openOutput = { uri -> resolver.openOutputStream(uri) },
                finalize = { uri, values -> resolver.update(uri, values, null, null) },
                delete = { uri -> resolver.delete(uri, null, null) },
            )
        } else {
            saveLegacy(context, source, displayName)
        }
    }

    internal fun scopedInsertValues(displayName: String): ContentValues =
        ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/Nyanpasu",
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

    internal fun saveScoped(
        source: File,
        displayName: String,
        insert: (ContentValues) -> Uri?,
        openOutput: (Uri) -> java.io.OutputStream?,
        finalize: (Uri, ContentValues) -> Int,
        delete: (Uri) -> Int,
    ): GallerySaveResult {
        var insertedUri: Uri? = null
        return try {
            val uri = insert(scopedInsertValues(displayName)) ?: return GallerySaveResult.Failed
            insertedUri = uri
            FileInputStream(source).use { input ->
                val output = openOutput(uri) ?: throw IOException("MediaStore output stream is unavailable")
                output.use { input.copyTo(it) }
            }
            val finalized =
                finalize(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                )
            if (finalized <= 0) throw IOException("MediaStore row could not be finalized")
            GallerySaveResult.Ok
        } catch (_: SecurityException) {
            insertedUri?.let { uri -> runCatching { delete(uri) } }
            GallerySaveResult.PermissionDenied
        } catch (_: Exception) {
            insertedUri?.let { uri -> runCatching { delete(uri) } }
            GallerySaveResult.Failed
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, source: File, displayName: String): GallerySaveResult =
        try {
            val directory =
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "Nyanpasu",
                )
            val saved = copyLegacyWallpaper(source, directory, displayName)
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(saved.absolutePath),
                arrayOf("image/png"),
                null,
            )
            GallerySaveResult.Ok
        } catch (_: SecurityException) {
            GallerySaveResult.PermissionDenied
        } catch (_: Exception) {
            GallerySaveResult.Failed
        }

    internal fun copyLegacyWallpaper(source: File, directory: File, displayName: String): File {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create gallery directory")
        }
        val destination = File(directory, displayName)
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            return destination
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }
}
