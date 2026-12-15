package com.infinitycode.announcements

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.infinitycode.BuildConfig
import com.infinitycode.MainActivity
import com.infinitycode.R
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * In-process signal emitted by the `play` flavor's FCM service when an announcement push arrives
 * while the app is in the foreground so active UI ViewModels immediately re-fetch public notices.
 */
object AnnouncementRefreshSignal {
    val events: MutableSharedFlow<Unit> = MutableSharedFlow(extraBufferCapacity = 1)

    fun notifyRefreshNeeded() {
        events.tryEmit(Unit)
    }
}

/**
 * Abstraction for FCM topic subscription so the F-Droid flavor contains zero Google libraries while
 * the Play flavor (or tests) can subscribe/unsubscribe to topic `"announcements"` without login.
 */
interface PushTopicSubscriber {
    fun subscribe(topic: String, onComplete: (Boolean) -> Unit = {})
    fun unsubscribe(topic: String, onComplete: (Boolean) -> Unit = {})
}

/**
 * Default topic subscriber that invokes `FirebaseMessaging.getInstance()` via reflection only when
 * the Play flavor bundles `com.google.firebase:firebase-messaging`, returning `false` cleanly when
 * Google libraries are absent (F-Droid / default build).
 */
class ReflectiveFcmTopicSubscriber(
    private val fcmSupported: Boolean = BuildConfig.PUSH_FCM_SUPPORTED,
) : PushTopicSubscriber {
    @Volatile
    var isSubscribedToAnnouncements: Boolean = false
        private set

    override fun subscribe(topic: String, onComplete: (Boolean) -> Unit) {
        if (!fcmSupported) {
            isSubscribedToAnnouncements = false
            onComplete(false)
            return
        }
        val invoked = runCatching {
            val clazz = Class.forName("com.google.firebase.messaging.FirebaseMessaging")
            val instance = clazz.getMethod("getInstance").invoke(null)
            clazz.getMethod("subscribeToTopic", String::class.java).invoke(instance, topic)
            true
        }.getOrDefault(false)
        isSubscribedToAnnouncements = invoked
        onComplete(invoked)
    }

    override fun unsubscribe(topic: String, onComplete: (Boolean) -> Unit) {
        val invoked = if (fcmSupported) {
            runCatching {
                val clazz = Class.forName("com.google.firebase.messaging.FirebaseMessaging")
                val instance = clazz.getMethod("getInstance").invoke(null)
                clazz.getMethod("unsubscribeFromTopic", String::class.java).invoke(instance, topic)
                true
            }.getOrDefault(false)
        } else {
            false
        }
        isSubscribedToAnnouncements = false
        onComplete(invoked)
    }
}

/**
 * Manages the `"announcements"` notification channel, `POST_NOTIFICATIONS` permission checks,
 * topic `"announcements"` subscription/unsubscription, and foreground/background push notification
 * display and deep-link refresh intents.
 */
class AnnouncementPushManager(
    private val context: Context,
    private val topicSubscriber: PushTopicSubscriber = ReflectiveFcmTopicSubscriber(),
    private val fcmSupported: Boolean = BuildConfig.PUSH_FCM_SUPPORTED,
    private val permissionOverride: (() -> Boolean)? = null,
) {
    companion object {
        const val CHANNEL_ID = "announcements"
        const val CHANNEL_NAME = "Announcements & Updates"
        const val TOPIC_ANNOUNCEMENTS = "announcements"
        const val ACTION_OPEN_ANNOUNCEMENT = "com.infinitycode.action.OPEN_ANNOUNCEMENT"
        const val EXTRA_REFRESH_ANNOUNCEMENTS = "extra_refresh_announcements"
        const val EXTRA_ANNOUNCEMENT_TITLE = "extra_announcement_title"
        const val EXTRA_ANNOUNCEMENT_MESSAGE = "extra_announcement_message"
        private const val NOTIFICATION_BASE_ID = 42010

        fun shouldRefreshOnIntent(intent: Intent?): Boolean {
            if (intent == null) return false
            return intent.action == ACTION_OPEN_ANNOUNCEMENT ||
                intent.getBooleanExtra(EXTRA_REFRESH_ANNOUNCEMENTS, false)
        }
    }

    @Volatile
    var isTopicSubscribed: Boolean = false
        private set

    fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Public update and maintenance notices for Infinity Code"
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    fun hasNotificationPermission(): Boolean {
        permissionOverride?.let { return it() }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun syncTopicSubscription(pushEnabled: Boolean, onComplete: (Boolean) -> Unit = {}) {
        ensureNotificationChannel()
        if (pushEnabled && fcmSupported && hasNotificationPermission()) {
            topicSubscriber.subscribe(TOPIC_ANNOUNCEMENTS) { ok ->
                isTopicSubscribed = ok
                onComplete(ok)
            }
        } else {
            topicSubscriber.unsubscribe(TOPIC_ANNOUNCEMENTS) {
                isTopicSubscribed = false
                onComplete(false)
            }
        }
    }

    fun buildOpenAndRefreshIntent(title: String? = null, message: String? = null): Intent {
        return Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_ANNOUNCEMENT
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_REFRESH_ANNOUNCEMENTS, true)
            if (!title.isNullOrBlank()) putExtra(EXTRA_ANNOUNCEMENT_TITLE, title)
            if (!message.isNullOrBlank()) putExtra(EXTRA_ANNOUNCEMENT_MESSAGE, message)
        }
    }

    /**
     * Handles an incoming `"announcements"` topic push message in either foreground or background:
     * - Posts a system notification on channel `"announcements"` with the push title and message
     *   whose tap intent opens [MainActivity] and refreshes notices.
     * - If [isAppInForeground] is true, immediately invokes [onRefreshNotices] so in-app banners
     *   and maintenance state update without waiting for a tap.
     * - Returns `true` if a system notification was posted.
     */
    fun handleIncomingPushMessage(
        title: String,
        message: String,
        pushEnabled: Boolean,
        isAppInForeground: Boolean,
        onRefreshNotices: () -> Unit = {},
    ): Boolean {
        val cleanTitle = title.trim()
        val cleanMessage = message.trim()
        if (cleanTitle.isEmpty() || cleanMessage.isEmpty()) return false
        if (!pushEnabled) return false

        if (isAppInForeground) {
            onRefreshNotices()
        }

        if (!hasNotificationPermission()) {
            return false
        }

        ensureNotificationChannel()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false

        val openIntent = buildOpenAndRefreshIntent(cleanTitle, cleanMessage)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(
            context,
            (cleanTitle.hashCode() and 0x7fffffff),
            openIntent,
            pendingFlags,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(cleanTitle)
            .setContentText(cleanMessage)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanMessage))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notificationId = NOTIFICATION_BASE_ID + ((cleanTitle.hashCode() and 0x7fff))
        nm.notify(notificationId, notification)
        return true
    }
}
