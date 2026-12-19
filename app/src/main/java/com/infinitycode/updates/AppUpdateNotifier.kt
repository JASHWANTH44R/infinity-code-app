package com.infinitycode.updates

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.infinitycode.MainActivity
import com.infinitycode.R

/** Quiet, once-per-new-version notification posted by the background update worker. */
class AppUpdateNotifier(private val context: Context) {

    companion object {
        const val CHANNEL_ID = "app_updates"
        const val CHANNEL_NAME = "App updates"
        const val NOTIFICATION_ID = 42100
        const val EXTRA_OPEN_UPDATES = "extra_open_updates"
    }

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Quiet notification when a new Infinity Code update is available"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun showUpdateAvailable(release: AppRelease, mandatory: Boolean): Boolean {
        if (!canNotify()) {
            Log.d("AppUpdateNotifier", "notifications unavailable/disabled; skipping")
            return false
        }
        ensureChannel()
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_UPDATES, true)
        }
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            release.versionCode,
            intent,
            pendingFlags,
        )
        val title = if (mandatory) "Required Infinity Code update" else "Infinity Code update available"
        val firstLine = release.changelog.firstOrNull()?.takeIf { it.isNotBlank() }
        val text = buildString {
            append("Version ${release.versionName}")
            if (release.isBeta) append(" · Beta")
            if (firstLine != null) append(" · $firstLine")
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        }.onFailure { error ->
            Log.w("AppUpdateNotifier", "notification failed: ${error.message}")
        }.getOrDefault(false)
    }
}
