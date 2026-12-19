package com.infinitycode.updates

import java.util.Locale

data class AppRelease(
    val versionCode: Int,
    val versionName: String,
    val changelog: List<String>,
    val downloadUrl: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val isCritical: Boolean,
    val minSupportedVersionCode: Int,
    val isBeta: Boolean,
    val createdAtMs: Long,
    val active: Boolean,
) {
    fun isMandatoryFor(currentVersionCode: Int): Boolean =
        isCritical || currentVersionCode < minSupportedVersionCode

    fun isValid(): Boolean =
        versionCode > 0 &&
            versionName.isNotBlank() &&
            versionName.length <= 64 &&
            changelog.size <= 50 &&
            downloadUrl.startsWith("https://") &&
            downloadUrl.length <= 2048 &&
            fileSizeBytes > 0L &&
            fileSizeBytes <= 500L * 1024L * 1024L &&
            SHA256_REGEX.matches(sha256.lowercase(Locale.US)) &&
            minSupportedVersionCode >= 0

    companion object {
        private val SHA256_REGEX = Regex("^[a-f0-9]{64}$")
    }
}

sealed class UpdateCheckResult {
    val lastCheckedAtMs: Long? get() = when (this) {
        is UpdateCheckResult.UpToDate -> lastCheckedAtMs
        is UpdateCheckResult.UpdateAvailable -> lastCheckedAtMs
        else -> null
    }

    data class DisabledDebug(val message: String = "Update checks are disabled in debug builds.") : UpdateCheckResult()
    data class UpToDate(
        val currentVersionName: String,
        val currentVersionCode: Int,
        val lastCheckedAtMs: Long,
        val betaEnabled: Boolean,
    ) : UpdateCheckResult()
    data class UpdateAvailable(
        val release: AppRelease,
        val currentVersionCode: Int,
        val mandatory: Boolean,
        val lastCheckedAtMs: Long,
        val betaEnabled: Boolean,
    ) : UpdateCheckResult()
    data class Failure(
        val message: String,
        val lastCheckedAtMs: Long,
        val betaEnabled: Boolean,
    ) : UpdateCheckResult()
}
