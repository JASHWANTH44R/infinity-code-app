package com.infinitycode

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.StrictMode
import com.infinitycode.announcements.AnnouncementPushManager
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.floatingchat.FloatingChatBridge
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.included.IncludedModelsManager
import com.infinitycode.included.OpenCodeFreeModelsManager
import com.infinitycode.service.StartupDiagnosticsStore
import com.infinitycode.updates.AppUpdateCheckWorker
import com.infinitycode.updates.AppUpdateNotifier
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Records process launch timestamp, attaches debug StrictMode listeners, loads historical
 * ApplicationExitInfo off the main thread, and drives event-based foreground/background
 * tracking for the Floating Chat Bubble without any polling.
 */
class InfinityApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startedActivities = 0
    private var isActivityChangingConfig = false

    override fun onCreate() {
        StartupDiagnosticsStore.markAppLaunch()
        if (BuildConfig.DEBUG) {
            val listenerExecutor = Executors.newSingleThreadExecutor()
            val threadPolicyBuilder = StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                threadPolicyBuilder.penaltyListener(listenerExecutor) { violation ->
                    StartupDiagnosticsStore.recordStrictModeViolation(
                        kind = "ThreadPolicy",
                        rawSummary = "${violation.javaClass.simpleName}: ${violation.message ?: violation.stackTrace.firstOrNull()}",
                    )
                }
            }
            StrictMode.setThreadPolicy(threadPolicyBuilder.build())

            val vmPolicyBuilder = StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyLog()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                vmPolicyBuilder.penaltyListener(listenerExecutor) { violation ->
                    StartupDiagnosticsStore.recordStrictModeViolation(
                        kind = "VmPolicy",
                        rawSummary = "${violation.javaClass.simpleName}: ${violation.message ?: ""}",
                    )
                }
            }
            StrictMode.setVmPolicy(vmPolicyBuilder.build())
        }
        super.onCreate()
        IncludedModelsManager.init(this)
        OpenCodeFreeModelsManager.init(this)
        if (BuildConfig.PUSH_FCM_SUPPORTED) {
            AnnouncementPushManager(this).ensureNotificationChannel()
        }
        if (!BuildConfig.DEBUG) {
            AppUpdateNotifier(this).ensureChannel()
            AppUpdateCheckWorker.schedule(this)
        }
        FloatingChatBubbleController.bind(this)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) {
                    startedActivities += 1
                    if (!isActivityChangingConfig) {
                        FloatingChatBridge.setAppInForeground(true)
                    }
                    isActivityChangingConfig = false
                }

                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) {
                    isActivityChangingConfig = activity.isChangingConfigurations
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    if (startedActivities == 0 && !isActivityChangingConfig) {
                        FloatingChatBridge.setAppInForeground(false)
                    }
                }

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
        appScope.launch {
            StartupDiagnosticsStore.recordLastProcessExitInfo(this@InfinityApplication)
            if (BuildConfig.PUSH_FCM_SUPPORTED) {
                val prefsRepo = InstallPreferencesRepository(this@InfinityApplication)
                val snapshot = runCatching { prefsRepo.getSnapshot() }.getOrNull()
                if (snapshot != null) {
                    val pushManager = AnnouncementPushManager(this@InfinityApplication)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !snapshot.pushPermissionAsked) {
                        prefsRepo.setPushPermissionAsked(true)
                        prefsRepo.setPushAnnouncementsEnabled(true)
                        pushManager.syncTopicSubscription(true)
                    } else {
                        pushManager.syncTopicSubscription(snapshot.pushAnnouncementsEnabled)
                    }
                }
            }
        }
    }
}
