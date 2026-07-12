package com.kuroshimira.nyanpasu

import android.os.Build
import android.provider.Settings
import com.kuroshimira.nyanpasu.ui.AppPermissions
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppPermissionsTest {
    @Before
    fun setUp() {
        WallpaperPrefs.prefs(RuntimeEnvironment.getApplication()).edit().clear().commit()
    }

    @Test
    fun huaweiFamily_isRecognizedFromManufacturerOrBrand() {
        assertTrue(AppPermissions.isHuaweiFamily("HUAWEI", "unknown"))
        assertTrue(AppPermissions.isHuaweiFamily("unknown", "HONOR"))
        assertTrue(AppPermissions.isHuaweiFamily("HiNova", "unknown"))
    }

    @Test
    fun otherManufacturers_doNotShowHuaweiGuide() {
        assertFalse(AppPermissions.isHuaweiFamily("Google", "Pixel"))
        assertFalse(AppPermissions.isHuaweiFamily("Samsung", "Galaxy"))
    }

    @Test
    fun legacyStoragePermission_isOnlyNeededBeforeAndroid10() {
        assertTrue(AppPermissions.needsLegacyStoragePermission(Build.VERSION_CODES.P, granted = false))
        assertFalse(AppPermissions.needsLegacyStoragePermission(Build.VERSION_CODES.P, granted = true))
        assertFalse(AppPermissions.needsLegacyStoragePermission(Build.VERSION_CODES.Q, granted = false))
    }

    @Test
    fun exactAlarmSettings_areOnlyRequestedForUserInitiatedDailySetup() {
        assertTrue(AppPermissions.shouldRequestExactAlarm(true, 0, Build.VERSION_CODES.S, false))
        assertFalse(AppPermissions.shouldRequestExactAlarm(false, 0, Build.VERSION_CODES.S, false))
        assertFalse(AppPermissions.shouldRequestExactAlarm(true, 1, Build.VERSION_CODES.S, false))
        assertFalse(AppPermissions.shouldRequestExactAlarm(true, 0, Build.VERSION_CODES.S, true))
    }

    @Test
    fun exactAlarmIntent_targetsThisPackage() {
        val intent = AppPermissions.exactAlarmRequestIntent("com.example.wallpaper")
        assertEquals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, intent.action)
        assertEquals("package:com.example.wallpaper", intent.dataString)
    }

    @Test
    fun exactAlarmPendingFlag_isConsumedOnce() {
        val prefs = WallpaperPrefs.prefs(RuntimeEnvironment.getApplication())
        AppPermissions.markExactAlarmRequestPending(prefs)

        assertTrue(AppPermissions.consumeExactAlarmRequestPending(prefs))
        assertFalse(AppPermissions.consumeExactAlarmRequestPending(prefs))
    }
}
