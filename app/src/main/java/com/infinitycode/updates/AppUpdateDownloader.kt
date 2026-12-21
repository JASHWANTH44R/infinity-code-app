package com.infinitycode.updates

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.infinitycode.engine.OpenCodeReleaseVerifier
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads an admin-published APK with progress, verifies its SHA-256 before use (deleting any
 * mismatching file), and hands verified APKs to Android's package installer via FileProvider.
 */
object AppUpdateDownloader {
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val APK_DIR = "apk_updates"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false) // never downgrade https -> http
            .addNetworkInterceptor { chain ->
                val clean = chain.request().newBuilder()
                    .removeHeader("Authorization")
                    .removeHeader("Cookie")
                    .header("User-Agent", "InfinityCode-Updater")
                    .build()
                chain.proceed(clean)
            }
            .build()
    }

    suspend fun downloadAndVerify(
        context: Context,
        release: AppRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!release.isValid()) throw IOException("Invalid release metadata.")
            val dir = File(context.cacheDir, APK_DIR).apply { mkdirs() }
            val partFile = File(dir, "InfinityCode-${release.versionCode}.apk.part")
            val finalFile = File(dir, "InfinityCode-${release.versionCode}.apk")
            if (partFile.exists()) partFile.delete()
            if (finalFile.exists()) finalFile.delete()

            val request = Request.Builder().url(release.downloadUrl).header("Accept", "*/*").build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Update download failed (HTTP ${response.code}).")
                }
                val body = response.body ?: throw IOException("Update download returned an empty body.")
                val total = body.contentLength().takeIf { it > 0L } ?: release.fileSizeBytes
                var downloaded = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read.toLong()
                            onProgress(downloaded, total)
                        }
                    }
                }
                onProgress(downloaded, total)
            }

            verifyApkSha256OrAbort(partFile, release.sha256)
            if (!partFile.renameTo(finalFile)) {
                partFile.delete()
                throw IOException("Could not finalize the verified update file.")
            }
            // Remove older cached APKs so storage does not grow unbounded.
            dir.listFiles()?.forEach { file ->
                if (file != finalFile && file.name.endsWith(".apk")) file.delete()
            }
            finalFile
        }
    }

    /**
     * Same checksum pattern used by Ubuntu/OpenCode downloads: compute SHA-256 streaming, delete
     * the file and throw on mismatch so an unverified APK can never reach the installer.
     */
    internal fun verifyApkSha256OrAbort(apkFile: File, expectedSha256: String): String {
        val expected = expectedSha256.trim().lowercase(Locale.US)
        if (!Regex("^[a-f0-9]{64}$").matches(expected)) {
            apkFile.delete()
            throw IOException("Invalid SHA-256 checksum in the release metadata.")
        }
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() <= 0L) {
            apkFile.delete()
            throw IOException("Downloaded update file is missing or empty.")
        }
        val actual = OpenCodeReleaseVerifier.computeSha256Hex(apkFile)
        if (!actual.equals(expected, ignoreCase = true)) {
            apkFile.delete()
            throw IOException(
                "Update download failed SHA-256 verification (expected ${expected.take(12)}…, " +
                    "got ${actual.take(12)}…). The file was deleted and nothing was installed.",
            )
        }
        return actual
    }

    fun requiresInstallPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildInstallerIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        // Explicit installer action so Android resolves to the system Package Installer directly
        // instead of showing a generic "Open with" chooser (other apps also register APK MIME).
        return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            clipData = ClipData.newRawUri("Infinity Code update", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    sealed class InstallHandoffResult {
        data class Launched(val intent: Intent) : InstallHandoffResult()
        data object NeedsInstallPermission : InstallHandoffResult()
        data class Failed(val message: String) : InstallHandoffResult()
    }

    fun handOffToSystemInstaller(context: Context, apkFile: File): InstallHandoffResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallHandoffResult.Failed("The downloaded update file is missing. Download it again.")
        }
        if (requiresInstallPermission(context)) {
            return InstallHandoffResult.NeedsInstallPermission
        }
        val intent = buildInstallerIntent(context, apkFile)
        return runCatching {
            context.startActivity(intent)
            InstallHandoffResult.Launched(intent)
        }.getOrElse { error ->
            InstallHandoffResult.Failed(
                "Could not open the Android package installer: ${error.message ?: error.javaClass.simpleName}",
            )
        }
    }

    fun openInstallPermissionSettings(context: Context): Boolean =
        runCatching {
            context.startActivity(unknownSourcesSettingsIntent(context))
            true
        }.getOrDefault(false)
}
