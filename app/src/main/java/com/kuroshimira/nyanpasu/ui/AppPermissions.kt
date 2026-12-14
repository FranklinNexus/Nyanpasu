package com.kuroshimira.nyanpasu.ui

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.schedule.AutoUpdateNotifier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs

/** 存储 / 通知 / 精确闹钟权限请求与结果处理。 */
object AppPermissions {

    const val REQUEST_STORAGE = 101
    const val REQUEST_NOTIFICATION = 102
    private const val KEY_OEM_BACKGROUND_GUIDE_SHOWN = "OEM_BACKGROUND_GUIDE_SHOWN"
    private const val KEY_EXACT_ALARM_REQUEST_PENDING = "EXACT_ALARM_REQUEST_PENDING"

    /** @return true when Save can continue immediately; false while the legacy permission is pending. */
    fun requestStorageForSaveIfNeeded(activity: AppCompatActivity): Boolean {
        val granted =
            ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        if (!needsLegacyStoragePermission(Build.VERSION.SDK_INT, granted)) return true
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
            REQUEST_STORAGE,
        )
        return false
    }

    internal fun needsLegacyStoragePermission(sdkInt: Int, granted: Boolean): Boolean =
        sdkInt <= Build.VERSION_CODES.P && !granted

    fun requestAutoUpdateIfNeeded(
        activity: AppCompatActivity,
        userInitiated: Boolean = true,
    ) {
        AutoUpdateNotifier.ensureChannel(activity)
        if (userInitiated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATION,
                )
                return
            }
        }
        continueAutoUpdateSetup(activity, userInitiated)
    }

    /** 设置页返回只完成挂起的 OEM 引导，不再次打开 exact-alarm 设置。 */
    fun completePendingAutoUpdateSetupOnResume(activity: AppCompatActivity) {
        val prefs = WallpaperPrefs.prefs(activity)
        if (!consumeExactAlarmRequestPending(prefs)) return
        showOemBackgroundGuideIfNeeded(activity)
    }

    private fun continueAutoUpdateSetup(activity: AppCompatActivity, userInitiated: Boolean) {
        val prefs = WallpaperPrefs.prefs(activity)
        if (!userInitiated && prefs.getBoolean(KEY_EXACT_ALARM_REQUEST_PENDING, false)) return

        val scheduleIndex = WallpaperPrefs.readScheduleIndex(prefs)
        val canScheduleExact =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                activity.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
            } else {
                true
            }
        if (
            shouldRequestExactAlarm(
                userInitiated = userInitiated,
                scheduleIndex = scheduleIndex,
                sdkInt = Build.VERSION.SDK_INT,
                canScheduleExact = canScheduleExact,
            )
        ) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_exact_alarm_request),
                Toast.LENGTH_LONG,
            ).show()
            markExactAlarmRequestPending(prefs)
            val launched = runCatching {
                activity.startActivity(exactAlarmRequestIntent(activity.packageName))
            }.isSuccess
            if (launched) return
            consumeExactAlarmRequestPending(prefs)
        }
        showOemBackgroundGuideIfNeeded(activity)
    }

    internal fun shouldRequestExactAlarm(
        userInitiated: Boolean,
        scheduleIndex: Int,
        sdkInt: Int,
        canScheduleExact: Boolean,
    ): Boolean =
        userInitiated &&
            scheduleIndex == 0 &&
            sdkInt >= Build.VERSION_CODES.S &&
            !canScheduleExact

    internal fun exactAlarmRequestIntent(packageName: String): Intent =
        Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:$packageName"),
        )

    internal fun markExactAlarmRequestPending(prefs: android.content.SharedPreferences) {
        prefs.edit().putBoolean(KEY_EXACT_ALARM_REQUEST_PENDING, true).apply()
    }

    internal fun consumeExactAlarmRequestPending(prefs: android.content.SharedPreferences): Boolean {
        if (!prefs.getBoolean(KEY_EXACT_ALARM_REQUEST_PENDING, false)) return false
        prefs.edit().remove(KEY_EXACT_ALARM_REQUEST_PENDING).apply()
        return true
    }

    private fun showOemBackgroundGuideIfNeeded(activity: AppCompatActivity) {
        if (!isHuaweiFamily()) return
        val prefs = WallpaperPrefs.prefs(activity)
        if (prefs.getBoolean(KEY_OEM_BACKGROUND_GUIDE_SHOWN, false)) return

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.oem_background_guide_title)
            .setMessage(R.string.oem_background_guide_message)
            .setPositiveButton(R.string.oem_background_guide_open_settings) { _, _ ->
                prefs.edit().putBoolean(KEY_OEM_BACKGROUND_GUIDE_SHOWN, true).apply()
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${activity.packageName}"),
                )
                runCatching { activity.startActivity(intent) }
            }
            .setNegativeButton(R.string.oem_background_guide_later) { _, _ ->
                prefs.edit().putBoolean(KEY_OEM_BACKGROUND_GUIDE_SHOWN, true).apply()
            }
            .show()
    }

    internal fun isHuaweiFamily(
        manufacturer: String = Build.MANUFACTURER,
        brand: String = Build.BRAND,
    ): Boolean {
        val names = setOf(manufacturer.lowercase(), brand.lowercase())
        return names.any { it in setOf("huawei", "honor", "hinova", "tianyi") }
    }

    fun handleResult(
        activity: AppCompatActivity,
        requestCode: Int,
        grantResults: IntArray,
    ): PermissionResult =
        when (requestCode) {
            REQUEST_STORAGE -> {
                val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_storage_granted),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_storage_denied),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                if (granted) PermissionResult.STORAGE_GRANTED else PermissionResult.STORAGE_DENIED
            }
            REQUEST_NOTIFICATION -> {
                if (grantResults.isNotEmpty() && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_notification_denied),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                continueAutoUpdateSetup(activity, userInitiated = true)
                PermissionResult.OTHER
            }
            else -> PermissionResult.OTHER
        }
}

enum class PermissionResult {
    STORAGE_GRANTED,
    STORAGE_DENIED,
    OTHER,
}
