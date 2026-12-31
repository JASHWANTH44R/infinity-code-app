package com.infinitycode.browser

import android.content.Context
import android.system.Os
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.mcp.OpenCodeMcpRepository
import com.infinitycode.model.LinuxDistro
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class BloodBrowserStatus(
    val installed: Boolean = false,
    val versionOutput: String = "",
    val compatibility: BloodBrowserCompatibility = BloodBrowserCompatibility(supported = true),
    val distro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val linuxInstalled: Boolean = false,
    val mcpRegistered: Boolean = false,
    val acknowledged: Boolean = false,
)

data class BloodBrowserRunResult(
    val exitCode: Int,
    val output: String,
    val elapsedMs: Long,
    val screenshotHostPath: String? = null,
    val screenshotSizeBytes: Long = 0L,
)

/**
 * Downloads, SHA-256 verifies, installs, manages MCP registration for, and runs Blood Browser
 * (`context-dot-dev/blood-browser`) inside the app's PRoot Linux guest.
 */
class BloodBrowserManager(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "blood_browser_prefs"
        private const val KEY_ACKNOWLEDGED = "security_acknowledged"
        private const val MAX_DECOMPRESSED_BYTES = 128L * 1024L * 1024L

        private val HTTP: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followSslRedirects(true)
            .build()
    }

    private val prefsRepo = InstallPreferencesRepository(context)
    private val proot = ProotRunner(context)
    private val localPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAcknowledged(): Boolean = localPrefs.getBoolean(KEY_ACKNOWLEDGED, false)

    fun setAcknowledged(value: Boolean) {
        localPrefs.edit().putBoolean(KEY_ACKNOWLEDGED, value).apply()
    }

    private fun readCpuInfo(): String? = runCatching {
        File("/proc/cpuinfo").takeIf { it.canRead() }?.readText()
    }.getOrNull()

    private fun mcpRepository(rootfs: File): OpenCodeMcpRepository {
        val configFile = File(rootfs, "root/.config/opencode/opencode.json")
        return OpenCodeMcpRepository(configFile)
    }

    suspend fun inspectStatus(): BloodBrowserStatus = withContext(Dispatchers.IO) {
        val snap = prefsRepo.getSnapshot()
        val distro = snap.selectedDistro
        val rootfs = proot.rootfsDir(distro)
        val linuxReady = rootfs.exists() && (
            File(rootfs, "bin/sh").exists() ||
                File(rootfs, "usr/bin/sh").exists() ||
                File(rootfs, "etc/os-release").exists()
            )
        val compat = BloodBrowserSpec.checkCompatibility(
            arch = DevicePreflightChecker.currentArch(),
            distro = distro,
            procCpuInfo = readCpuInfo(),
        )
        val binFile = File(rootfs, "opt/blood-browser/blood-browser")
        val installed = linuxReady && binFile.isFile && binFile.length() > 0L
        val versionOut = if (installed) {
            runCatching {
                val res = proot.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", "${BloodBrowserSpec.GUEST_BINARY_PATH} version"),
                    timeoutSeconds = 15L,
                )
                if (res.exitCode == 0) res.output.trim().lines().firstOrNull().orEmpty() else ""
            }.getOrDefault("")
        } else {
            ""
        }
        val mcpAdded = if (linuxReady) {
            runCatching {
                mcpRepository(rootfs).listServers().getOrNull()
                    ?.any { it.name == BloodBrowserSpec.MCP_SERVER_NAME } == true
            }.getOrDefault(false)
        } else {
            false
        }
        BloodBrowserStatus(
            installed = installed,
            versionOutput = versionOut,
            compatibility = compat,
            distro = distro,
            linuxInstalled = linuxReady,
            mcpRegistered = mcpAdded,
            acknowledged = isAcknowledged(),
        )
    }

    suspend fun install(onLog: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            check(isAcknowledged()) {
                "Acknowledge the Blood Browser security notice before installing."
            }
            val snap = prefsRepo.getSnapshot()
            val distro = snap.selectedDistro
            val rootfs = proot.rootfsDir(distro)
            check(rootfs.exists()) { "Linux environment is not installed yet." }
            val compat = BloodBrowserSpec.checkCompatibility(
                arch = DevicePreflightChecker.currentArch(),
                distro = distro,
                procCpuInfo = readCpuInfo(),
            )
            check(compat.supported) { compat.reason ?: "Unsupported device or Linux distribution." }

            fun log(msg: String) {
                EnvironmentCoordinator.appendLog("BLOOD_BROWSER", msg)
                onLog(msg)
            }

            val asset = BloodBrowserSpec.arm64Asset()
            val installDir = File(rootfs, "opt/blood-browser").apply { mkdirs() }
            val gzFile = File(installDir, "${asset.assetName}.part")
            val binTmp = File(installDir, "blood-browser.tmp")
            val binFinal = File(installDir, "blood-browser")

            try {
                log("Downloading ${asset.assetName} (v${asset.version}, ~13.7 MB)...")
                val digest = MessageDigest.getInstance("SHA-256")
                val request = Request.Builder()
                    .url(asset.downloadUrl)
                    .header("User-Agent", "InfinityCode-BloodBrowser/${asset.version}")
                    .get()
                    .build()
                HTTP.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
                    check(response.request.url.scheme == "https") { "Blocked non-HTTPS download redirect." }
                    val body = response.body ?: error("Empty download response body.")
                    FileOutputStream(gzFile).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                digest.update(buf, 0, n)
                                out.write(buf, 0, n)
                                total += n
                            }
                            log("Downloaded ${total / (1024 * 1024)} MB ($total bytes).")
                        }
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                log("Expected SHA-256: ${asset.expectedSha256}")
                log("Computed SHA-256: $actualSha")
                if (!BloodBrowserSpec.matchesSha256(asset.expectedSha256, actualSha)) {
                    gzFile.delete()
                    error("SHA-256 verification failed for ${asset.assetName}. Corrupt archive deleted.")
                }

                log("Extracting blood-browser binary...")
                GZIPInputStream(FileInputStream(gzFile)).use { gzIn ->
                    FileOutputStream(binTmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val n = gzIn.read(buf)
                            if (n <= 0) break
                            written += n
                            check(written <= MAX_DECOMPRESSED_BYTES) {
                                "Decompressed binary exceeded safety limit."
                            }
                            out.write(buf, 0, n)
                        }
                        log("Extracted ${written / (1024 * 1024)} MB binary.")
                    }
                }
                gzFile.delete()
                runCatching { Os.chmod(binTmp.absolutePath, 0b111_101_101) }
                    .onFailure { binTmp.setExecutable(true, false) }

                log("Running smoke test inside ${distro.displayName}...")
                val smoke = proot.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", "${BloodBrowserSpec.GUEST_INSTALL_DIR}/blood-browser.tmp version"),
                    timeoutSeconds = 30L,
                )
                check(smoke.exitCode == 0) {
                    "blood-browser failed to start (exit ${smoke.exitCode}): ${smoke.output.takeLast(240)}"
                }

                if (binFinal.exists()) binFinal.delete()
                check(binTmp.renameTo(binFinal)) { "Failed to promote blood-browser binary atomically." }
                runCatching { Os.chmod(binFinal.absolutePath, 0b111_101_101) }
                    .onFailure { binFinal.setExecutable(true, false) }

                val symlinkDir = File(rootfs, "usr/local/bin").apply { mkdirs() }
                val symlink = File(symlinkDir, "blood-browser")
                if (symlink.exists() || WorkspacePathGuard.isSymlink(symlink)) {
                    symlink.delete()
                }
                runCatching { Os.symlink(BloodBrowserSpec.GUEST_BINARY_PATH, symlink.absolutePath) }

                val ver = smoke.output.trim().lines().firstOrNull().orEmpty().ifBlank { "v${asset.version}" }
                log("Blood Browser ready: $ver (SHA-256 verified).")
                ver
            } catch (t: Throwable) {
                gzFile.delete()
                binTmp.delete()
                throw t
            }
        }
    }

    suspend fun uninstall(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val snap = prefsRepo.getSnapshot()
            val rootfs = proot.rootfsDir(snap.selectedDistro)
            File(rootfs, "opt/blood-browser").deleteRecursively()
            val symlink = File(rootfs, "usr/local/bin/blood-browser")
            if (symlink.exists() || WorkspacePathGuard.isSymlink(symlink)) {
                symlink.delete()
            }
            val repo = mcpRepository(rootfs)
            val managed = repo.managedNames().getOrDefault(emptySet())
            if (BloodBrowserSpec.MCP_SERVER_NAME in managed) {
                repo.remove(BloodBrowserSpec.MCP_SERVER_NAME)
            }
        }
    }

    suspend fun setMcpRegistered(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val snap = prefsRepo.getSnapshot()
            val rootfs = proot.rootfsDir(snap.selectedDistro)
            check(File(rootfs, "opt/blood-browser/blood-browser").isFile) {
                "Install Blood Browser first before registering its MCP server."
            }
            File(rootfs, "root/.config/opencode").mkdirs()
            val repo = mcpRepository(rootfs)
            if (enabled) {
                repo.upsert(BloodBrowserSpec.buildMcpDraft()).getOrThrow()
                repo.setEnabled(BloodBrowserSpec.MCP_SERVER_NAME, true).getOrThrow()
            } else {
                val managed = repo.managedNames().getOrDefault(emptySet())
                if (BloodBrowserSpec.MCP_SERVER_NAME in managed) {
                    repo.remove(BloodBrowserSpec.MCP_SERVER_NAME).getOrThrow()
                }
            }
        }
    }

    suspend fun runAction(
        action: BloodBrowserAction,
        rawUrl: String,
        noJs: Boolean = false,
        script: String = "",
        screenshotRelPath: String = "screenshots/blood-browser.png",
    ): Result<BloodBrowserRunResult> = withContext(Dispatchers.IO) {
        runCatching {
            check(isAcknowledged()) {
                "Acknowledge the Blood Browser security notice before running it."
            }
            val snap = prefsRepo.getSnapshot()
            val distro = snap.selectedDistro
            val rootfs = proot.rootfsDir(distro)
            check(File(rootfs, "opt/blood-browser/blood-browser").isFile) {
                "Blood Browser is not installed yet."
            }
            var hostScreenshot: File? = null
            val guestScreenshotPath = if (action == BloodBrowserAction.SCREENSHOT) {
                val workspaceHost = File(rootfs, "root/workspace").apply { mkdirs() }
                val cleanRel = screenshotRelPath.trim().ifBlank { "screenshots/blood-browser.png" }
                val target = WorkspacePathGuard.resolveInside(workspaceHost, cleanRel)
                target.parentFile?.mkdirs()
                hostScreenshot = target
                val relFromRoot = WorkspacePathGuard.relativePathFromRoot(workspaceHost, target)
                "${BloodBrowserSpec.WORKSPACE_GUEST_ROOT}/$relFromRoot"
            } else {
                null
            }

            val cmd = BloodBrowserSpec.buildGuestCommand(
                action = action,
                rawUrl = rawUrl,
                noJs = noJs,
                script = script,
                screenshotGuestPath = guestScreenshotPath,
            )
            val start = System.currentTimeMillis()
            val res = proot.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", cmd),
                timeoutSeconds = 60L,
            )
            val elapsed = System.currentTimeMillis() - start
            val trimmedOutput = if (res.output.length > BloodBrowserSpec.MAX_OUTPUT_BYTES) {
                res.output.take(BloodBrowserSpec.MAX_OUTPUT_BYTES) + "\n… [truncated at 256 KB]"
            } else {
                res.output
            }
            val size = hostScreenshot?.takeIf { it.isFile }?.length() ?: 0L
            BloodBrowserRunResult(
                exitCode = res.exitCode,
                output = trimmedOutput,
                elapsedMs = elapsed,
                screenshotHostPath = guestScreenshotPath,
                screenshotSizeBytes = size,
            )
        }
    }
}
