package com.infinitycode.updates

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.infinitycode.BuildConfig
import com.infinitycode.data.InstallPreferencesRepository
import java.util.concurrent.TimeUnit

/** Daily background check; quiet notification only for a newly available version. */
class AppUpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Debug builds must never check for updates or notify about them.
        if (BuildConfig.DEBUG) return Result.success()
        val prefsRepo = InstallPreferencesRepository(applicationContext)
        val repository = UpdateRepository(
            prefsRepo = prefsRepo,
            isDebugBuild = false,
        )
        val result = runCatching { repository.checkForUpdates() }.getOrNull()
        Log.d("AppUpdateWorker", "background check result=${result?.javaClass?.simpleName}")
        if (result is UpdateCheckResult.UpdateAvailable) {
            val release = result.release
            val lastNotified = repository.lastNotifiedVersionCode()
            Log.d("AppUpdateWorker", "available=${release.versionCode} lastNotified=$lastNotified")
            if (lastNotified != release.versionCode) {
                val shown = AppUpdateNotifier(applicationContext).showUpdateAvailable(release, result.mandatory)
                Log.d("AppUpdateWorker", "notification shown=$shown")
                if (shown) repository.markVersionNotified(release.versionCode)
            }
        }
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "infinity_code_app_update_check"

        fun schedule(context: Context) {
            if (BuildConfig.DEBUG) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
            }
        }
    }
}
