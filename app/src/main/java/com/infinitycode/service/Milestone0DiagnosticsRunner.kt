package com.infinitycode.service

import android.content.Context
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.ResumableDownloader
import com.infinitycode.engine.SafeTarGzExtractor
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.StageStatus
import java.io.IOException
import kotlinx.coroutines.delay

/**
 * Runs the sequential Milestone 0 feasibility diagnostics (Steps 1 to 8) with a strict
 * stop-on-first-failure policy. Extracted from [LinuxEnvironmentService] for clarity.
 */
internal class Milestone0DiagnosticsRunner(
    private val context: Context,
    private val prefsRepo: InstallPreferencesRepository,
    private val prootRunner: ProotRunner,
    private val downloader: ResumableDownloader,
    private val openCodeClient: OpenCodeClient,
    private val installCoordinator: LinuxInstallCoordinator,
    private val onActiveProcessChanged: (Process?) -> Unit,
    private val startOpenCodeServerProcess: suspend (LinuxDistro) -> Unit,
    private val isServerProcessAlive: () -> Boolean,
) {

    suspend fun runAllSteps() {
        EnvironmentCoordinator.resetDiagnostics()
        // Diagnostics must target the distro that is actually installed/selected, not a
        // hardcoded Ubuntu that may have been uninstalled (its missing rootfs would fail
        // every step on Alpine/Debian-only devices).
        val selected = prefsRepo.getSnapshot().selectedDistro
        val distro = InstallStateMachine.resolveInstalledDistro(selected) {
            prootRunner.rootfsDir(it).exists()
        }
        val archive = prootRunner.archiveFile(distro)
        val rootfs = prootRunner.rootfsDir(distro)

        suspend fun runStep(number: Int, block: suspend () -> String): Boolean {
            EnvironmentCoordinator.updateDiagnosticStep(number, StageStatus.RUNNING)
            val t0 = System.currentTimeMillis()
            return try {
                val out = block()
                EnvironmentCoordinator.updateDiagnosticStep(
                    stepNumber = number,
                    status = StageStatus.DONE,
                    output = out,
                    durationMs = System.currentTimeMillis() - t0,
                )
                true
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("DIAG-$number", "STOP CONDITION: $msg", isError = true)
                EnvironmentCoordinator.updateDiagnosticStep(
                    stepNumber = number,
                    status = StageStatus.FAILED,
                    error = msg,
                    durationMs = System.currentTimeMillis() - t0,
                )
                false
            }
        }

        try {
            // Step 1: PRoot Native Binaries
            if (!runStep(1) {
                    val pf = DevicePreflightChecker.check(context, distro)
                    if (!pf.isArm64 && pf.arch == com.infinitycode.model.DeviceArch.UNKNOWN) {
                        throw IOException("Device ABI ${pf.supportedAbis} is not arm64-v8a or armeabi-v7a")
                    }
                    if (!pf.hasExecutableProot || !pf.hasExecutableLoader) {
                        throw IOException("Missing executable PRoot libs in ${pf.prootBinaryPath}")
                    }
                    "proot=${prootRunner.prootBinary.absolutePath}, loader=${prootRunner.loaderBinary.absolutePath}, abi=${pf.supportedAbis.firstOrNull()}"
                }) return

            // Step 2: Ubuntu 24.04.5 ARM64 Download
            if (!runStep(2) {
                    val res = downloader.downloadResumable(
                        url = distro.downloadUrlFor(DevicePreflightChecker.currentArch()),
                        destination = archive,
                        onProgress = { },
                        onLog = { EnvironmentCoordinator.appendLog("DIAG-2", it) },
                    )
                    "Downloaded ${DevicePreflightChecker.formatBytes(res.bytesDownloaded)} (resumed from ${DevicePreflightChecker.formatBytes(res.resumedFromBytes)})"
                }) return

            // Step 3: Official SHA-256 & Safe Extraction
            if (!runStep(3) {
                    val hash = downloader.verifyOfficialSha256(
                        checksumUrl = distro.checksumUrlFor(DevicePreflightChecker.currentArch()),
                        expectedFileName = distro.archiveFileNameFor(DevicePreflightChecker.currentArch()),
                        archiveFile = archive,
                        onLog = { EnvironmentCoordinator.appendLog("DIAG-3", it) },
                    )
                    if (rootfs.exists()) rootfs.deleteRecursively()
                    val ex = SafeTarGzExtractor.extract(
                        tarGzFile = archive,
                        destRoot = rootfs,
                        onProgress = { },
                        onLog = { EnvironmentCoordinator.appendLog("DIAG-3", it) },
                    )
                    "SHA-256 ${hash.take(16)}… verified; ${ex.entriesExtracted} entries safely extracted"
                }) return

            // Step 4: PRoot Boot + uname -m + /etc/os-release
            if (!runStep(4) {
                    prootRunner.configureGuestEnvironment(distro)
                    val r = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf("/bin/sh", "-c", "uname -m && cat /etc/os-release | grep PRETTY_NAME"),
                        onLine = { EnvironmentCoordinator.appendLog("DIAG-4", it) },
                        onProcessStarted = onActiveProcessChanged,
                    )
                    if (r.exitCode != 0) throw IOException("Exit ${r.exitCode}: ${r.output}")
                    r.output
                }) return

            // Step 5: DNS + apt-get update
            if (!runStep(5) {
                    val r = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf("/bin/sh", "-c", "cat /etc/resolv.conf && apt-get update"),
                        timeoutSeconds = 240L,
                        onLine = { EnvironmentCoordinator.appendLog("DIAG-5", it) },
                        onProcessStarted = onActiveProcessChanged,
                    )
                    if (r.exitCode != 0) throw IOException("apt-get update exited ${r.exitCode}: ${r.output.takeLast(200)}")
                    "DNS configured; apt-get update exited 0"
                }) return

            if (!DevicePreflightChecker.currentArch().isOpenCodeSupported) {
                // Never download the ARM64 OpenCode binary on a 32-bit ARM device.
                EnvironmentCoordinator.updateDiagnosticStep(
                    stepNumber = 6,
                    status = StageStatus.DONE,
                    output = "Skipped: OpenCode publishes no 32-bit ARM build. Linux download, checksum, extraction, PRoot boot and apt-get update all passed.",
                    durationMs = 0L,
                )
                EnvironmentCoordinator.updateDiagnosticStep(
                    stepNumber = 7,
                    status = StageStatus.DONE,
                    output = "Skipped: no OpenCode server can run on 32-bit ARM. Linux terminal/editor/files remain fully available.",
                    durationMs = 0L,
                )
                return
            }

            // Step 6: Install Pinned OpenCode (SHA-256 verified) & run opencode --version
            if (!runStep(6) {
                    val dep = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf("/bin/sh", "-c", "apt-get install -y --no-install-recommends curl ca-certificates tar bash git"),
                        timeoutSeconds = 360L,
                        onLine = { EnvironmentCoordinator.appendLog("DIAG-6", it) },
                        onProcessStarted = onActiveProcessChanged,
                    )
                    if (dep.exitCode != 0) throw IOException("Dependencies install exited ${dep.exitCode}: ${dep.output.takeLast(240)}")
                    val (release, _) = installCoordinator.downloadAndVerifyPinnedOpenCodeArchive(
                        rootfs = rootfs,
                        openCodeArch = "arm64",
                        libc = "glibc",
                        onProgress = { },
                        onLog = { EnvironmentCoordinator.appendLog("DIAG-6", it) },
                    )
                    val extractRes = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf(
                            "/bin/bash",
                            "-c",
                            """
                            set -e
                            mkdir -p /root/.opencode/bin /tmp/opencode-extract
                            tar -xzf /tmp/opencode-dl/${release.assetName} -C /tmp/opencode-extract
                            BIN_PATH=${'$'}(find /tmp/opencode-extract -type f -name opencode | head -n 1)
                            if [ -z "${'$'}BIN_PATH" ]; then echo "opencode binary missing in archive" >&2; exit 1; fi
                            cp "${'$'}BIN_PATH" /root/.opencode/bin/opencode
                            chmod 755 /root/.opencode/bin/opencode
                            ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode
                            rm -rf /tmp/opencode-extract /tmp/opencode-dl/${release.assetName}
                            """.trimIndent(),
                        ),
                        timeoutSeconds = 180L,
                        onLine = { EnvironmentCoordinator.appendLog("DIAG-6", it) },
                        onProcessStarted = onActiveProcessChanged,
                    )
                    if (extractRes.exitCode != 0) throw IOException("OpenCode extract failed: ${extractRes.output.takeLast(240)}")
                    val ver = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf("/bin/sh", "-c", "/root/.opencode/bin/opencode --version"),
                        onLine = { EnvironmentCoordinator.appendLog("DIAG-6", it) },
                        onProcessStarted = onActiveProcessChanged,
                    )
                    if (ver.exitCode != 0 || ver.output.isBlank()) throw IOException("opencode --version failed: ${ver.output}")
                    "v${release.version} SHA-256 verified; opencode --version -> ${ver.output.lineSequence().first().trim()}"
                }) return

            // Step 7: Loopback server + /global/health
            if (!runStep(7) {
                    startOpenCodeServerProcess(distro)
                    val pw = prefsRepo.ensureServerPassword()
                    val waitRes = OpenCodeManagerEngine.awaitServerHealthWithBackoff(
                        timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
                        isProcessAlive = isServerProcessAlive,
                        checkHealth = { openCodeClient.checkHealth(password = pw) },
                    )
                    val health = waitRes.lastHealth ?: openCodeClient.checkHealth(password = pw)
                    if (!waitRes.healthy || !health.healthy) {
                        throw IOException("Loopback health check failed (${health.endpoint}): ${health.error ?: health.rawBody.take(180)}")
                    }
                    "GET 127.0.0.1:4096${health.endpoint} -> HTTP ${health.httpCode} ${health.rawBody}"
                }) return

            // Step 8: Foreground Service Alive Check
            runStep(8) {
                val pw = prefsRepo.ensureServerPassword()
                val h = openCodeClient.checkHealth(password = pw)
                if (!h.healthy || !isServerProcessAlive()) {
                    throw IOException("Foreground service server not alive: ${h.error}")
                }
                "ForegroundService active; leave app backgrounded for 10 min and tap 'Probe Now' to verify survival."
            }
        } finally {
            EnvironmentCoordinator.finishDiagnostics()
        }
    }
}
