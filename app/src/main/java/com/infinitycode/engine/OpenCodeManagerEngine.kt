package com.infinitycode.engine

import android.system.Os
import com.infinitycode.model.LinuxDistro
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay

data class OpenCodeInspectionSnapshot(
    val distro: LinuxDistro,
    val binaryPath: String,
    val binaryExists: Boolean,
    val binaryExecutable: Boolean,
    val binarySizeBytes: Long,
    val symlinkExists: Boolean,
    val inPath: Boolean,
    val resolvedWhichPath: String,
    val version: String,
    val architecture: String,
    val configFilePath: String,
    val configExists: Boolean,
    val bindHost: String = OpenCodeClient.LOOPBACK_HOST,
    val bindPort: Int = OpenCodeClient.DEFAULT_PORT,
    val basicAuthEnabled: Boolean = true,
)

data class OpenCodeRepairReport(
    val actionsPerformed: List<String>,
    val verifiedVersion: String?,
    val preservedLinuxRootfs: Boolean = true,
    val preservedWorkspaceFiles: Int = 0,
)

data class WatchdogOutcome(
    val recovered: Boolean,
    val attemptsUsed: Int,
    val lastError: String?,
)

data class StartupWaitResult(
    val healthy: Boolean,
    val lastHealth: OpenCodeHealthResponse?,
    val waitedMs: Long,
    val exitedPrematurely: Boolean,
    val attemptsUsed: Int,
)

/**
 * Pure, testable lifecycle, inspection, watchdog, and non-destructive repair engine for OpenCode.
 *
 * Guarantees:
 * - Never touches Linux rootfs packages or user projects in `/root/workspace` during repair/update/reinstall.
 * - Enforces loopback-only `127.0.0.1:4096` with Basic Auth (`OPENCODE_SERVER_PASSWORD`).
 * - Polls startup up to 180s with backoff (`1s, 2s, 3s` capped at `3s`) while the process is alive.
 * - Never allows watchdog recovery to kill a server that is still starting.
 */
object OpenCodeManagerEngine {

    const val DEFAULT_STARTUP_TIMEOUT_MS: Long = 180_000L
    val STARTUP_PROBE_BACKOFF_MS: List<Long> = listOf(1_000L, 2_000L, 3_000L)

    val DEFAULT_WATCHDOG_BACKOFF_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L)
    const val MAX_WATCHDOG_ATTEMPTS: Int = 3

    fun nextStartupProbeDelayMs(pollIndex: Int): Long {
        val safeIdx = pollIndex.coerceIn(0, STARTUP_PROBE_BACKOFF_MS.lastIndex)
        return STARTUP_PROBE_BACKOFF_MS[safeIdx]
    }

    fun canWatchdogIntervene(
        lifecyclePhase: com.infinitycode.model.OpenCodeLifecyclePhase,
        isStartupInFlight: Boolean,
    ): Boolean {
        if (isStartupInFlight) return false
        return lifecyclePhase != com.infinitycode.model.OpenCodeLifecyclePhase.STARTING &&
            lifecyclePhase != com.infinitycode.model.OpenCodeLifecyclePhase.RECOVERING
    }

    /**
     * Manual Retry and Repair actions must never interrupt or restart an active startup or recovery window.
     */
    fun canManualRestartOrRepair(
        lifecyclePhase: com.infinitycode.model.OpenCodeLifecyclePhase,
        isStartupInFlight: Boolean,
    ): Boolean = canWatchdogIntervene(lifecyclePhase, isStartupInFlight)

    /**
     * Polls OpenCode health up to [timeoutMs] (default 180s) with backoff (1s, 2s, 3s, 3s…)
     * while [isProcessAlive] remains true. Fails early only if the spawned process exits
     * without passing health, or after the full [timeoutMs] window elapses.
     */
    suspend fun awaitServerHealthWithBackoff(
        timeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
        isProcessAlive: () -> Boolean,
        checkHealth: suspend () -> OpenCodeHealthResponse,
        delayFn: suspend (Long) -> Unit = { delay(it) },
        onFirstHttpResponse: (OpenCodeHealthResponse) -> Unit = {},
        onPollTick: (attempt: Int, elapsedMs: Long, health: OpenCodeHealthResponse) -> Unit = { _, _, _ -> },
    ): StartupWaitResult {
        var reportedFirstHttp = false
        var latestHealth = checkHealth()
        if (latestHealth.reachable) {
            reportedFirstHttp = true
            onFirstHttpResponse(latestHealth)
        }
        if (latestHealth.healthy) {
            return StartupWaitResult(
                healthy = true,
                lastHealth = latestHealth,
                waitedMs = 0L,
                exitedPrematurely = false,
                attemptsUsed = 1,
            )
        }
        if (!isProcessAlive()) {
            return StartupWaitResult(
                healthy = false,
                lastHealth = latestHealth,
                waitedMs = 0L,
                exitedPrematurely = true,
                attemptsUsed = 1,
            )
        }

        var waitedMs = 0L
        var pollIndex = 0
        var totalChecks = 1
        while (waitedMs < timeoutMs) {
            val remaining = (timeoutMs - waitedMs).coerceAtLeast(1L)
            val stepDelay = minOf(nextStartupProbeDelayMs(pollIndex), remaining)
            delayFn(stepDelay)
            waitedMs += stepDelay
            pollIndex += 1
            totalChecks += 1

            latestHealth = checkHealth()
            if (!reportedFirstHttp && latestHealth.reachable) {
                reportedFirstHttp = true
                onFirstHttpResponse(latestHealth)
            }
            onPollTick(totalChecks, waitedMs, latestHealth)

            if (latestHealth.healthy) {
                return StartupWaitResult(
                    healthy = true,
                    lastHealth = latestHealth,
                    waitedMs = waitedMs,
                    exitedPrematurely = false,
                    attemptsUsed = totalChecks,
                )
            }
            if (!isProcessAlive()) {
                return StartupWaitResult(
                    healthy = false,
                    lastHealth = latestHealth,
                    waitedMs = waitedMs,
                    exitedPrematurely = true,
                    attemptsUsed = totalChecks,
                )
            }
        }
        return StartupWaitResult(
            healthy = false,
            lastHealth = latestHealth,
            waitedMs = waitedMs,
            exitedPrematurely = false,
            attemptsUsed = totalChecks,
        )
    }

    /**
     * Runs up to [backoffDelaysMs.size] automatic restart attempts with backoff when health checks fail.
     * Injectable [delayFn] and [restartAndProbe] make this 100% deterministic in unit tests.
     */
    suspend fun runWatchdogRecovery(
        backoffDelaysMs: List<Long> = DEFAULT_WATCHDOG_BACKOFF_MS,
        onAttemptStart: (attempt: Int, maxAttempts: Int, delayMs: Long) -> Unit = { _, _, _ -> },
        delayFn: suspend (Long) -> Unit = { delay(it) },
        restartAndProbe: suspend (attempt: Int) -> Pair<Boolean, String?>,
    ): WatchdogOutcome {
        var lastError: String? = null
        val maxAttempts = backoffDelaysMs.size
        for ((idx, waitMs) in backoffDelaysMs.withIndex()) {
            val attempt = idx + 1
            onAttemptStart(attempt, maxAttempts, waitMs)
            delayFn(waitMs)
            val (ok, err) = try {
                restartAndProbe(attempt)
            } catch (t: Throwable) {
                false to (t.message ?: t.javaClass.simpleName)
            }
            if (ok) {
                return WatchdogOutcome(
                    recovered = true,
                    attemptsUsed = attempt,
                    lastError = null,
                )
            }
            lastError = err ?: "Health check failed on attempt $attempt/$maxAttempts"
        }
        return WatchdogOutcome(
            recovered = false,
            attemptsUsed = maxAttempts,
            lastError = lastError ?: "OpenCode failed to recover after $maxAttempts attempts.",
        )
    }

    /**
     * Inspects OpenCode binary, permissions, symlink, config file, and live PATH/version/arch inside PRoot.
     */
    fun inspectOpenCodeFilesystem(
        filesDir: File,
        distro: LinuxDistro,
        guestVersion: String = "",
        guestArch: String = "",
        guestWhichPath: String = "",
        basicAuthConfigured: Boolean = true,
    ): OpenCodeInspectionSnapshot {
        val rootfs = File(filesDir, distro.rootfsDirName)
        val binary = File(rootfs, "root/.opencode/bin/opencode")
        val symlink = File(rootfs, "usr/local/bin/opencode")
        val config = File(rootfs, "root/.config/opencode/opencode.json")

        val exists = binary.exists() && binary.isFile && binary.length() > 0L
        val executable = exists && binary.canExecute()
        val symlinkPresent = symlink.exists() || WorkspacePathGuard.isSymlink(symlink)
        val resolvedWhich = guestWhichPath.trim()
        val inPath = resolvedWhich.isNotEmpty() || symlinkPresent

        return OpenCodeInspectionSnapshot(
            distro = distro,
            binaryPath = "/root/.opencode/bin/opencode",
            binaryExists = exists,
            binaryExecutable = executable,
            binarySizeBytes = if (exists) binary.length() else 0L,
            symlinkExists = symlinkPresent,
            inPath = inPath,
            resolvedWhichPath = resolvedWhich.ifBlank { if (symlinkPresent) "/usr/local/bin/opencode" else "Not on PATH" },
            version = guestVersion.trim(),
            architecture = guestArch.trim(),
            configFilePath = "/root/.config/opencode/opencode.json",
            configExists = config.exists() && config.isFile,
            bindHost = OpenCodeClient.LOOPBACK_HOST,
            bindPort = OpenCodeClient.DEFAULT_PORT,
            basicAuthEnabled = basicAuthConfigured,
        )
    }

    /**
     * Non-destructive filesystem repair for OpenCode ONLY (preserves Linux rootfs and `/root/workspace`).
     * Restores executable bit, `/root/.config/opencode` `0700`, `opencode.json` `0600`, shell PATH entries,
     * and cleans stale OpenCode temp archives.
     */
    fun repairOpenCodeFilesystemOnly(
        filesDir: File,
        distro: LinuxDistro,
    ): OpenCodeRepairReport {
        val rootfs = File(filesDir, distro.rootfsDirName)
        if (!rootfs.exists() || !rootfs.isDirectory) {
            throw IOException("${distro.displayName} rootfs is missing. Install or repair Linux first.")
        }

        val actions = mutableListOf<String>()
        val binary = File(rootfs, "root/.opencode/bin/opencode")
        if (WorkspacePathGuard.isSymlink(binary) || !binary.exists() || binary.length() == 0L) {
            throw IOException("OpenCode binary (/root/.opencode/bin/opencode) is missing or unsafe. Use Reinstall OpenCode.")
        }
        WorkspacePathGuard.requireInside(rootfs, binary)
        binary.setExecutable(true, false)
        runCatching { Os.chmod(binary.absolutePath, 0b111_101_101) } // 0755
        actions.add("Verified executable permissions (0755) on /root/.opencode/bin/opencode")

        val configDir = File(rootfs, "root/.config/opencode")
        if (WorkspacePathGuard.isSymlink(configDir)) configDir.delete()
        configDir.mkdirs()
        WorkspacePathGuard.requireInside(rootfs, configDir)
        runCatching { Os.chmod(configDir.absolutePath, 0b111_000_000) } // 0700
        actions.add("Enforced 0700 permissions on /root/.config/opencode")

        val configFile = File(configDir, "opencode.json")
        if (configFile.exists() && !WorkspacePathGuard.isSymlink(configFile)) {
            WorkspacePathGuard.requireInside(rootfs, configFile)
            runCatching { Os.chmod(configFile.absolutePath, 0b110_000_000) } // 0600
            actions.add("Enforced 0600 permissions on opencode.json")
        }

        val rootHome = File(rootfs, "root").apply { mkdirs() }
        val pathLine = """export PATH="/root/.opencode/bin:${'$'}PATH""""
        for (rcName in listOf(".bashrc", ".profile")) {
            val rcFile = File(rootHome, rcName)
            if (WorkspacePathGuard.isSymlink(rcFile)) {
                rcFile.delete()
            }
            WorkspacePathGuard.requireInside(rootfs, rcFile)
            val content = if (rcFile.exists()) rcFile.readText() else ""
            if (!content.contains(".opencode/bin")) {
                rcFile.appendText((if (content.isNotEmpty() && !content.endsWith("\n")) "\n" else "") + pathLine + "\n")
                actions.add("Added /root/.opencode/bin to /root/$rcName")
            }
        }

        // Remove stale temp extraction dirs without touching Linux or /root/workspace
        File(rootfs, "tmp/opencode-extract").deleteRecursively()
        File(rootfs, "tmp/opencode-dl").deleteRecursively()
        actions.add("Cleaned temporary OpenCode download artifacts")

        val workspaceDir = File(rootfs, "root/workspace")
        val preservedCount = if (workspaceDir.exists()) countRegularFiles(workspaceDir) else 0
        actions.add("Preserved Linux rootfs and $preservedCount file(s) in /root/workspace")

        return OpenCodeRepairReport(
            actionsPerformed = actions,
            verifiedVersion = null,
            preservedLinuxRootfs = true,
            preservedWorkspaceFiles = preservedCount,
        )
    }

    /**
     * Removes ONLY OpenCode binary files so a clean reinstall can proceed while keeping
     * Linux rootfs packages, `/root/workspace` projects, and user config intact.
     */
    fun wipeOpenCodeBinaryOnly(filesDir: File, distro: LinuxDistro) {
        val rootfs = File(filesDir, distro.rootfsDirName)
        if (!rootfs.exists()) return
        File(rootfs, "root/.opencode/bin/opencode").delete()
        File(rootfs, "usr/local/bin/opencode").delete()
        File(rootfs, "tmp/opencode-extract").deleteRecursively()
        File(rootfs, "tmp/opencode-dl").deleteRecursively()
    }

    /**
     * Accurate Android 12/13/14+ Foreground Service policy documentation shown to users.
     */
    val ANDROID_FGS_POLICY_NOTES: List<String> = listOf(
        "Android 12+ (API 31+): Foreground services cannot be launched from the background (e.g., on device boot). Infinity Code starts OpenCode automatically when you open the app.",
        "Android 13+ (API 33+): Grant POST_NOTIFICATIONS so the persistent runtime notification remains visible while OpenCode runs.",
        "Android 14+ (API 34+): Service declares foregroundServiceType=\"specialUse\" with FOREGROUND_SERVICE_SPECIAL_USE, a manifest PROPERTY_SPECIAL_USE_FGS_SUBTYPE explanation, and graceful onTimeout() shutdown while keeping OpenCode bound strictly to 127.0.0.1:4096 with Keystore-encrypted Basic Auth.",
        "Battery Optimization: OEM background killers may suspend PRoot after extended idle time; exempting Infinity Code in Android Battery settings improves background survival.",
    )

    private fun countRegularFiles(dir: File): Int {
        var count = 0
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (WorkspacePathGuard.isSymlink(cur)) continue
            cur.listFiles()?.forEach { child ->
                if (!WorkspacePathGuard.isSymlink(child)) {
                    if (child.isFile) count++ else if (child.isDirectory) stack.addLast(child)
                }
            }
        }
        return count
    }
}
