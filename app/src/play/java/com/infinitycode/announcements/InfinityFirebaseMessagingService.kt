package com.infinitycode.announcements

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.floatingchat.FloatingChatBridge
import kotlinx.coroutines.runBlocking

/**
 * Play-flavor only [FirebaseMessagingService] handling public `"announcements"` topic messages
 * in both foreground and background with zero login, zero analytics, and zero backend token uploads.
 */
class InfinityFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val pushManager = AnnouncementPushManager(applicationContext)
        pushManager.ensureNotificationChannel()
        val pushEnabled = runCatching {
            runBlocking {
                InstallPreferencesRepository(applicationContext).getSnapshot().pushAnnouncementsEnabled
            }
        }.getOrDefault(false)
        if (pushEnabled && pushManager.hasNotificationPermission()) {
            pushManager.syncTopicSubscription(pushEnabled = true)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val pushManager = AnnouncementPushManager(applicationContext)
        val pushEnabled = runCatching {
            runBlocking {
                InstallPreferencesRepository(applicationContext).getSnapshot().pushAnnouncementsEnabled
            }
        }.getOrDefault(false)

        val title = (
            remoteMessage.notification?.title
                ?: remoteMessage.data["title"]
                ?: "Infinity Code Announcement"
            ).trim()
        val message = (
            remoteMessage.notification?.body
                ?: remoteMessage.data["message"]
                ?: remoteMessage.data["body"]
                ?: ""
            ).trim()

        val inForeground = FloatingChatBridge.isAppInForeground.value
        val fallbackMessage = if (message.isNotEmpty()) message else "Tap to view latest update details."

        pushManager.handleIncomingPushMessage(
            title = title,
            message = fallbackMessage,
            pushEnabled = pushEnabled,
            isAppInForeground = inForeground,
            onRefreshNotices = { AnnouncementRefreshSignal.notifyRefreshNeeded() },
        )

        if (inForeground && !pushEnabled) {
            AnnouncementRefreshSignal.notifyRefreshNeeded()
        }
    }
}
