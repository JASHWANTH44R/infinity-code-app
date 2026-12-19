package com.infinitycode.updates

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateNotifierTest {

    @Test
    fun showUpdateAvailable_postsQuietNotificationOnDedicatedChannel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifier = AppUpdateNotifier(app)
        val release = AppRelease(
            versionCode = 36,
            versionName = "1.0.36",
            changelog = listOf("New updater"),
            downloadUrl = "https://example.com/app.apk",
            fileSizeBytes = 26_000_000L,
            sha256 = "a".repeat(64),
            isCritical = false,
            minSupportedVersionCode = 0,
            isBeta = false,
            createdAtMs = 1_700_000_000_000L,
            active = true,
        )
        val shown = notifier.showUpdateAvailable(release, mandatory = false)
        assertTrue(shown)
        val shadow = Shadows.shadowOf(nm)
        assertNotNull(shadow.getNotificationChannel(AppUpdateNotifier.CHANNEL_ID))
        assertEquals(NotificationManager.IMPORTANCE_LOW, shadow.getNotificationChannel(AppUpdateNotifier.CHANNEL_ID).importance)
        assertEquals(1, shadow.allNotifications.size)
        assertEquals(AppUpdateNotifier.CHANNEL_ID, shadow.allNotifications.first().channelId)
    }
}
