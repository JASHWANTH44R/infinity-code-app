package com.infinitycode.service.notif

import android.content.Context
import com.infinitycode.R

/** Resolves the notification text from Android string resources. */
class AndroidRuntimeNotificationStrings(private val context: Context) : RuntimeNotificationStrings {

    override fun sessions(count: Int): String =
        context.resources.getQuantityString(R.plurals.notification_session_count, count, count)

    override fun wakeLockHeld(base: String): String =
        context.getString(R.string.notification_wake_lock_suffix, base)

    override fun statusRunning(port: Int, uptimeMinutes: Long): String =
        context.getString(R.string.notification_status_running, port, uptimeMinutes)

    override fun statusStarting(port: Int): String =
        context.getString(R.string.notification_status_starting, port)

    override fun statusStopped(): String =
        context.getString(R.string.notification_status_stopped)

    override fun statusError(): String =
        context.getString(R.string.notification_status_error)
}