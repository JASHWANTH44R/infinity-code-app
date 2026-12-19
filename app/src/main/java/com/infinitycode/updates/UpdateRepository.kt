package com.infinitycode.updates

import com.infinitycode.BuildConfig
import com.infinitycode.data.InstallPreferencesRepository

/**
 * Coordinates update checks, beta-channel filtering, mandatory-update rules, and persisted
 * check metadata. Debug builds NEVER perform update checks.
 */
class UpdateRepository(
    private val prefsRepo: InstallPreferencesRepository,
    private val client: AppReleaseSource = FirestoreAppReleaseClient(),
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun lastCheckedAtMs(): Long = runCatching { prefsRepo.getLastUpdateCheckMs() }.getOrDefault(0L)

    suspend fun isBetaEnabled(): Boolean = runCatching { prefsRepo.getBetaUpdatesEnabled() }.getOrDefault(false)

    suspend fun setBetaEnabled(enabled: Boolean) {
        prefsRepo.setBetaUpdatesEnabled(enabled)
    }

    suspend fun checkForUpdates(betaEnabledOverride: Boolean? = null): UpdateCheckResult {
        if (isDebugBuild) {
            return UpdateCheckResult.DisabledDebug()
        }
        val betaEnabled = betaEnabledOverride ?: isBetaEnabled()
        val result = client.fetchActiveReleases()
        val checkedAt = clock()
        runCatching { prefsRepo.setLastUpdateCheckMs(checkedAt) }
        if (!result.isSuccess) {
            val message = if (!result.errorSummary.isNullOrBlank() && result.errorSummary != "Network error") {
                "Couldn't check for updates (${result.errorSummary}). Check your internet connection and try again."
            } else {
                "Couldn't check for updates. Check your internet connection and try again."
            }
            return UpdateCheckResult.Failure(
                message = message,
                lastCheckedAtMs = checkedAt,
                betaEnabled = betaEnabled,
            )
        }
        val eligible = result.releases
            .filter { release ->
                release.active &&
                    release.versionCode > currentVersionCode &&
                    (betaEnabled || !release.isBeta)
            }
            .maxByOrNull { it.versionCode }
        return if (eligible == null) {
            UpdateCheckResult.UpToDate(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
                lastCheckedAtMs = checkedAt,
                betaEnabled = betaEnabled,
            )
        } else {
            UpdateCheckResult.UpdateAvailable(
                release = eligible,
                currentVersionCode = currentVersionCode,
                mandatory = eligible.isMandatoryFor(currentVersionCode),
                lastCheckedAtMs = checkedAt,
                betaEnabled = betaEnabled,
            )
        }
    }

    suspend fun lastNotifiedVersionCode(): Int = runCatching { prefsRepo.getLastNotifiedUpdateVersionCode() }.getOrDefault(0)

    suspend fun markVersionNotified(versionCode: Int) {
        runCatching { prefsRepo.setLastNotifiedUpdateVersionCode(versionCode) }
    }
}
