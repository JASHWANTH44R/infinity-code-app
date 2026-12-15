package com.infinitycode.engine

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * Detects which Android shell-access paths are available on this device.
 *
 * Detection is read-only and does not execute anything: it looks for a `su` binary, for the
 * Shizuku app, and for Android 11+ wireless debugging being switched on.
 */
data class DeviceAccessStatus(
    val rootAvailable: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val wirelessAdbSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
    val wirelessAdbEnabled: Boolean = false,
) {
    val anyAccessAvailable: Boolean get() = rootAvailable || shizukuInstalled
}

object DeviceAccessDetector {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private val SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/vendor/bin/su",
        "/system/sbin/su",
    )

    fun detect(context: Context): DeviceAccessStatus {
        val app = context.applicationContext
        return DeviceAccessStatus(
            rootAvailable = isRootAvailable(),
            shizukuInstalled = isPackageInstalled(app, SHIZUKU_PACKAGE),
            wirelessAdbSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
            wirelessAdbEnabled = isWirelessAdbEnabled(app),
        )
    }

    private fun isRootAvailable(): Boolean {
        if (SU_PATHS.any { File(it).exists() }) return true
        val path = System.getenv("PATH").orEmpty()
        if (path.isBlank()) return false
        return path.split(':').any { entry ->
            entry.isNotBlank() && File(entry, "su").exists()
        }
    }

    private fun isPackageInstalled(context: Context, packageName: String): Boolean =
        runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)

    private fun isWirelessAdbEnabled(context: Context): Boolean =
        runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)
}