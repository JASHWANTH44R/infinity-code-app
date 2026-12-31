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
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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

data class BloodBrowserInstallState(
    val installing: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val statusLine: String = "",
    val statusIsError: Boolean = false,
    val logLines: List<String> = emptyList(),
    val completionSeq: Long = 0L,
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
        private const val STAGING_PREFIX = ".staging-"
        private const val LEGACY_TMP_BINARY = "blood-browser.tmp"
        private const val MAX_LOG_LINES = 200
        private const val PROGRESS_UPDATE_BYTES = 128L * 1024L
        private const val PROGRESS_UPDATE_INTERVAL_MS = 250L

        private val HTTP: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followSslRedirects(true)
            .build()

        // Single-flight lock and process-scoped state prevent overlapping downloads/extractions
        // across double-taps, navigation away/back, or screen rotation.
        private val installMutex = Mutex()
        private val installScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val _installState = MutableStateFlow(BloodBrowserInstallState())
        val installState: StateFlow<BloodBrowserInstallState> = _installState.asStateFlow()

        /**
         * Removes leftover temp archives and staging directories from earlier failed/interrupted
         * installs while leaving the installed `blood-browser` binary untouched.
         * Must only be called while [installMutex] is held.
         */
        internal fun cleanupStaleStaging(installDir: File, legacyPartName: String) {
            if (!installDir.isDirectory) return
            installDir.listFiles()?.forEach { entry ->
                when {
                    entry.name.startsWith(STAGING_PREFIX) -> entry.deleteRecursively()
                    entry.name == legacyPartName || entry.name == LEGACY_TMP_BINARY -> entry.delete()
                }
            }
        }

        /** Non-closing InputStream view over an open [RandomAccessFile] positioned at offset 0. */
        internal fun randomAccessInputStream(raf: RandomAccessFile): InputStream = object : InputStream() {
            override fun read(): Int = raf.read()

            override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)
        }

        /**
         * Decompresses a SHA-256-verified gzip archive directly from its already-open file
         * descriptor so a path unlink cannot trigger `open failed: ENOENT` during extraction.
         */
        internal fun extractVerifiedGzip(raf: RandomAccessFile, dest: File, maxBytes: Long): Long {
            raf.seek(0L)
            return GZIPInputStream(randomAccessInputStream(raf)).use { gzIn ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val n = gzIn.read(buf)
                        if (n <= 0) break
                        written += n
                        check(written <= maxBytes) {
                            "Decompressed binary exceeded safety limit."
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                    runCatching { out.fd.sync() }
                    written
                }
            }
        }
    }

    private val appContext = context.applicationContext
    private val prefsRepo = InstallPreferencesRepository(appContext)
    private val proot = ProotRunner(appContext)
    private val localPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

    /**
     * Launches a single-flight Blood Browser install on a process-scoped IO coroutine so leaving
     * the screen or rotating the device neither cancels the download nor lets a second install
     * collide with it. Returns `false` if an install or uninstall is already in flight.
     */
    fun startInstall(): Boolean {
        if (!installMutex.tryLock()) return false
        _installState.value = BloodBrowserInstallState(
            installing = true,
            totalBytes = BloodBrowserSpec.ARM64_COMPRESSED_BYTES,
        )
        installScope.launch {
            try {
                val result = installInternal()
                _installState.update { prev ->
                    prev.copy(
                        installing = false,
                        statusIsError = result.isFailure,
                        statusLine = result.fold(
                            onSuccess = { "Installed $it" },
                            onFailure = { "Failed: ${it.message}" },
                        ),
                        completionSeq = prev.completionSeq + 1L,
                    )
                }
            } finally {
                installMutex.unlock()
            }
        }
        return true
    }

    suspend fun install(onLog: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        if (!installMutex.tryLock()) {
            return@withContext Result.failure(
                IllegalStateException("Blood Browser install or uninstall is already in progress."),
            )
        }
        _installState.value = BloodBrowserInstallState(
            installing = true,
            totalBytes = BloodBrowserSpec.ARM64_COMPRESSED_BYTES,
        )
        try {
            val result = installInternal(onLog)
            _installState.update { prev ->
                prev.copy(
                    installing = false,
                    statusIsError = result.isFailure,
                    statusLine = result.fold(
                        onSuccess = { "Installed $it" },
                        onFailure = { "Failed: ${it.message}" },
                    ),
                    completionSeq = prev.completionSeq + 1L,
                )
            }
            result
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installInternal(onLog: (String) -> Unit = {}): Result<String> = runCatching {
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
            _installState.update { prev -> prev.copy(logLines = (prev.logLines + msg).takeLast(MAX_LOG_LINES)) }
            onLog(msg)
        }

        val asset = BloodBrowserSpec.arm64Asset()
        val installDir = File(rootfs, "opt/blood-browser")
        check(installDir.isDirectory || installDir.mkdirs()) {
            "Failed to create directory ${installDir.absolutePath}."
        }
        cleanupStaleStaging(installDir, "${asset.assetName}.part")

        val stagingDir = File(installDir, "$STAGING_PREFIX${UUID.randomUUID()}")
        check(stagingDir.isDirectory || stagingDir.mkdirs()) {
            "Failed to create staging directory ${stagingDir.absolutePath}."
        }
        runCatching { Os.chmod(stagingDir.absolutePath, 0b111_101_101) }

        val gzFile = File(stagingDir, "${asset.assetName}.part")
        val binTmp = File(stagingDir, "blood-browser")
        val binFinal = File(installDir, "blood-browser")
        val guestStageBinary = "${BloodBrowserSpec.GUEST_INSTALL_DIR}/${stagingDir.name}/blood-browser"

        try {
            log("Downloading ${asset.assetName} (v${asset.version}, ~13.7 MB)...")
            val digest = MessageDigest.getInstance("SHA-256")
            val request = Request.Builder()
                .url(asset.downloadUrl)
                .header("User-Agent", "InfinityCode-BloodBrowser/${asset.version}")
                .get()
                .build()

            val total = HTTP.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Download failed: HTTP ${response.code}" }
                check(response.request.url.scheme == "https") { "Blocked non-HTTPS download redirect." }
                val body = response.body ?: error("Empty download response body.")
                val expectedLength = body.contentLength().takeIf { it > 0L } ?: asset.compressedSizeBytes
                _installState.update { it.copy(downloadedBytes = 0L, totalBytes = expectedLength) }

                RandomAccessFile(gzFile, "rw").use { raf ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastReportedBytes = 0L
                        var lastReportedMs = System.currentTimeMillis()
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            digest.update(buf, 0, n)
                            raf.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (downloaded - lastReportedBytes >= PROGRESS_UPDATE_BYTES ||
                                now - lastReportedMs >= PROGRESS_UPDATE_INTERVAL_MS
                            ) {
                                lastReportedBytes = downloaded
                                lastReportedMs = now
                                _installState.update {
                                    it.copy(downloadedBytes = downloaded, totalBytes = expectedLength)
                                }
                            }
                        }
                        runCatching { raf.fd.sync() }
                        _installState.update {
                            it.copy(downloadedBytes = downloaded, totalBytes = maxOf(expectedLength, downloaded))
                        }
                        log("Downloaded ${downloaded / (1024 * 1024)} MB ($downloaded bytes).")

                        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                        log("Expected SHA-256: ${asset.expectedSha256}")
                        log("Computed SHA-256: $actualSha")
                        check(BloodBrowserSpec.matchesSha256(asset.expectedSha256, actualSha)) {
                            "SHA-256 verification failed for ${asset.assetName}. Corrupt archive deleted."
                        }
                        check(downloaded > 0L) { "Downloaded archive is empty." }

                        log("Extracting blood-browser binary...")
                        val written = extractVerifiedGzip(raf, binTmp, MAX_DECOMPRESSED_BYTES)
                        log("Extracted ${written / (1024 * 1024)} MB binary.")
                        downloaded
                    }
                }
            }
            check(total > 0L) { "Downloaded archive is empty." }
            gzFile.delete()
            runCatching { Os.chmod(binTmp.absolutePath, 0b111_101_101) }
                .onFailure { binTmp.setExecutable(true, false) }

            log("Running smoke test inside ${distro.displayName}...")
            val smoke = proot.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "${BloodBrowserSpec.shQuote(guestStageBinary)} version"),
                timeoutSeconds = 30L,
            )
            check(smoke.exitCode == 0) {
                "blood-browser failed to start (exit ${smoke.exitCode}): ${smoke.output.takeLast(240)}"
            }

            // Try atomic POSIX replace first so an existing working binary stays intact on failure.
            val promoted = binTmp.renameTo(binFinal) || run {
                if (binFinal.exists()) binFinal.delete()
                binTmp.renameTo(binFinal)
            }
            check(promoted) { "Failed to promote blood-browser binary atomically." }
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
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    suspend fun uninstall(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!installMutex.tryLock()) {
            return@withContext Result.failure(
                IllegalStateException("Wait for the current Blood Browser operation to finish."),
            )
        }
        try {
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
                _installState.value = BloodBrowserInstallState()
            }
        } finally {
            installMutex.unlock()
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
