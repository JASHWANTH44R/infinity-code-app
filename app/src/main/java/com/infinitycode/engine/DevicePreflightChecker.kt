package com.infinitycode.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import com.infinitycode.model.DeviceArch
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.LinuxDistro
import java.io.File

object DevicePreflightChecker {

    fun currentArch(): DeviceArch =
        DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList())

    fun check(context: Context, distro: LinuxDistro): DevicePreflight {
        val abis = Build.SUPPORTED_ABIS.toList()
        val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }

        val statFs = StatFs(context.filesDir.absolutePath)
        val freeBytes = statFs.availableBytes

        val hasNetwork = checkNetworkAvailable(context)

        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val prootFile = File(nativeLibDir, "libproot.so")
        val loaderFile = File(nativeLibDir, "libproot-loader.so")

        return DevicePreflight(
            supportedAbis = abis,
            isArm64 = isArm64,
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            freeStorageBytes = freeBytes,
            requiredStorageBytes = distro.minFreeBytes,
            hasNetwork = hasNetwork,
            prootBinaryPath = nativeLibDir,
            hasExecutableProot = prootFile.exists() && prootFile.canExecute(),
            hasExecutableLoader = loaderFile.exists() && loaderFile.canExecute(),
            arch = DeviceArch.fromSupportedAbis(abis),
        )
    }

    private fun checkNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format("%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format("%.2f GB", gb)
    }
}
