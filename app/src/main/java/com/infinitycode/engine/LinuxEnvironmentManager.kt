package com.infinitycode.engine

import com.infinitycode.model.LinuxDistro
import com.infinitycode.terminal.GuestEnvironmentDetector
import java.io.File
import java.io.IOException

data class DistroEnvironmentSnapshot(
    val distro: LinuxDistro,
    val isInstalled: Boolean,
    val isSelectedActive: Boolean,
    val prettyName: String,
    val storageUsedBytes: Long,
    val archiveCacheBytes: Long,
    val shellName: String,
    val packageManager: String,
    val hasOpenCodeBinary: Boolean,
    val rootfsPath: String,
) {
    val totalUsedBytes: Long
        get() = storageUsedBytes + archiveCacheBytes
}

data class StorageOverviewSnapshot(
    val freeBytes: Long,
    val totalDistrosUsedBytes: Long,
    val isLowStorageForSelected: Boolean,
    val requiredBytesForSelected: Long,
)

enum class RecoveryDecision {
    ADOPT_EXISTING_DAEMON,
    RESTART_DESIRED_DAEMON,
    STAY_STOPPED,
}

data class RepairOutcome(
    val distro: LinuxDistro,
    val preservedWorkspaceFiles: Int,
    val actionsPerformed: List<String>,
)

/**
 * Pure filesystem & lifecycle management engine for Linux distributions:
 * - Inspects installed distros, recursive storage usage (without following symlinks), and free space
 * - Enforces low-storage guards before reinstall/repair/package-update
 * - Performs non-destructive repair (restores DNS, hosts, /tmp, apt sandbox config while keeping `/root/workspace` intact)
 * - Performs clean uninstall/reinstall wipe
 * - Validates user-defined environment variables (blocks reserved PRoot/linker variables)
 * - Decides process-death recovery behavior cleanly
 */
object LinuxEnvironmentManager {

    const val MIN_FREE_FOR_REPAIR_BYTES: Long = 64L * 1024L * 1024L // 64 MB
    const val MIN_FREE_FOR_PKG_UPDATE_BYTES: Long = 150L * 1024L * 1024L // 150 MB

    private val ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]{0,63}$")
    private val RESERVED_ENV_KEYS = setOf(
        "PROOT_LOADER",
        "PROOT_LOADER_32",
        "PROOT_TMP_DIR",
        "LD_LIBRARY_PATH",
        "LD_PRELOAD",
        "OPENCODE_SERVER_PASSWORD",
        "OPENCODE_PASSWORD",
    )

    fun validateEnvVarKey(rawKey: String): String? {
        val key = rawKey.trim()
        if (key.isEmpty()) return "Variable name cannot be empty."
        if (!ENV_KEY_REGEX.matches(key)) {
            return "Use letters, digits, and underscores only (must not start with a digit)."
        }
        if (key.uppercase() in RESERVED_ENV_KEYS) {
            return "'$key' is managed by the runtime and cannot be overridden."
        }
        return null
    }

    fun inspectDistro(
        filesDir: File,
        cacheDir: File,
        distro: LinuxDistro,
        selectedDistro: LinuxDistro,
    ): DistroEnvironmentSnapshot {
        val rootfs = File(filesDir, distro.rootfsDirName)
        val hasShell = File(rootfs, "bin/sh").exists() ||
            File(rootfs, "bin/bash").exists() ||
            File(rootfs, "bin/ash").exists() ||
            File(rootfs, "etc/os-release").exists()
        val isInstalled = rootfs.exists() && rootfs.isDirectory && hasShell

        val prettyName = if (isInstalled) {
            readPrettyName(File(rootfs, "etc/os-release")) ?: "${distro.displayName} ${distro.versionLabel}"
        } else {
            "Not installed"
        }

        val usedBytes = if (rootfs.exists()) computeDirectoryBytesSafe(rootfs) else 0L
        val downloadsDir = File(cacheDir, "downloads")
        val archiveBytes = listOf(
            File(downloadsDir, distro.archiveFileNameFor(DevicePreflightChecker.currentArch())),
            File(downloadsDir, "${distro.archiveFileNameFor(DevicePreflightChecker.currentArch())}.part"),
        ).filter { it.exists() && it.isFile }.sumOf { it.length() }

        val guestEnv = if (isInstalled) {
            GuestEnvironmentDetector.detect(rootfs, distro)
        } else {
            null
        }

        val openCodeBin = File(rootfs, "root/.opencode/bin/opencode")
        val hasOpenCode = isInstalled && openCodeBin.exists() && openCodeBin.length() > 0L

        return DistroEnvironmentSnapshot(
            distro = distro,
            isInstalled = isInstalled,
            isSelectedActive = distro == selectedDistro,
            prettyName = prettyName,
            storageUsedBytes = usedBytes,
            archiveCacheBytes = archiveBytes,
            shellName = guestEnv?.shellName ?: distro.shellName,
            packageManager = guestEnv?.packageManager ?: distro.packageManager,
            hasOpenCodeBinary = hasOpenCode,
            rootfsPath = rootfs.absolutePath,
        )
    }

    fun inspectAll(
        filesDir: File,
        cacheDir: File,
        selectedDistro: LinuxDistro,
        freeBytesOverride: Long? = null,
    ): Pair<List<DistroEnvironmentSnapshot>, StorageOverviewSnapshot> {
        val distros = LinuxDistro.entries.map { d ->
            inspectDistro(filesDir, cacheDir, d, selectedDistro)
        }
        val freeBytes = freeBytesOverride ?: WorkspacePathGuard.availableBytes(filesDir) ?: 0L
        val totalUsed = distros.sumOf { it.totalUsedBytes }
        val storage = StorageOverviewSnapshot(
            freeBytes = freeBytes,
            totalDistrosUsedBytes = totalUsed,
            isLowStorageForSelected = freeBytes < selectedDistro.minFreeBytes,
            requiredBytesForSelected = selectedDistro.minFreeBytes,
        )
        return distros to storage
    }

    /**
     * Checks free storage before any disk-heavy Linux operation (reinstall, repair, package update).
     * Throws [InsufficientStorageException] with clear human-readable MB figures when low.
     */
    fun requireSufficientStorage(
        freeBytes: Long,
        requiredBytes: Long,
        operationName: String,
    ) {
        if (freeBytes < requiredBytes) {
            val freeMb = freeBytes / (1024L * 1024L)
            val needMb = requiredBytes / (1024L * 1024L)
            throw InsufficientStorageException(
                "Low storage for $operationName: ${freeMb} MB free, at least ${needMb} MB required. Free up device storage or uninstall unused distros first."
            )
        }
    }

    /**
     * Non-destructive repair of an existing rootfs:
     * - Verifies rootfs & storage
     * - Restores `/etc/resolv.conf`, `/etc/hosts`, `/tmp`, `/root/.config/opencode`, `/root/workspace`
     * - Restores `apt` PRoot sandbox config for Ubuntu
     * - Cleans stale `.part` download files
     * - Guarantees all user projects under `/root/workspace` remain untouched.
     */
    fun repairRootfsInPlace(
        filesDir: File,
        cacheDir: File,
        distro: LinuxDistro,
        freeBytesOverride: Long? = null,
    ): RepairOutcome {
        val freeBytes = freeBytesOverride ?: WorkspacePathGuard.availableBytes(filesDir) ?: 0L
        requireSufficientStorage(freeBytes, MIN_FREE_FOR_REPAIR_BYTES, "repairing ${distro.displayName}")

        val rootfs = File(filesDir, distro.rootfsDirName)
        if (!rootfs.exists() || !rootfs.isDirectory) {
            throw IOException("${distro.displayName} rootfs is missing. Reinstall Linux to recreate it.")
        }

        val actions = mutableListOf<String>()
        val etcDir = File(rootfs, "etc").apply { mkdirs() }
        val resolv = File(etcDir, "resolv.conf")
        if (WorkspacePathGuard.isSymlink(resolv) || resolv.exists()) resolv.delete()
        WorkspacePathGuard.requireInside(rootfs, resolv)
        resolv.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\nnameserver 9.9.9.9\n")
        actions.add("Restored /etc/resolv.conf DNS resolvers")

        val hosts = File(etcDir, "hosts")
        if (WorkspacePathGuard.isSymlink(hosts)) hosts.delete()
        WorkspacePathGuard.requireInside(rootfs, hosts)
        hosts.writeText("127.0.0.1 localhost\n::1 localhost\n")
        actions.add("Verified /etc/hosts loopback entries")

        val tmpDir = File(rootfs, "tmp").apply {
            mkdirs()
            setReadable(true, false)
            setWritable(true, false)
            setExecutable(true, false)
        }
        actions.add("Verified /tmp permissions (${tmpDir.exists()})")

        val workspaceDir = File(rootfs, "root/workspace").apply { mkdirs() }
        File(rootfs, "root/.opencode/bin").mkdirs()
        File(rootfs, "root/.config/opencode").mkdirs()
        actions.add("Verified /root/workspace and OpenCode config directories")

        if (distro.usesApt) {
            File(rootfs, "var/lib/apt/lists/partial").mkdirs()
            File(rootfs, "var/cache/apt/archives/partial").mkdirs()
            val aptConfDir = File(etcDir, "apt/apt.conf.d").apply { mkdirs() }
            val aptConf = File(aptConfDir, "99infinity-proot.conf")
            if (WorkspacePathGuard.isSymlink(aptConf)) aptConf.delete()
            WorkspacePathGuard.requireInside(rootfs, aptConf)
            aptConf.writeText(
                "APT::Sandbox::User \"root\";\nAcquire::Retries \"3\";\n"
            )
            actions.add("Restored ${distro.displayName} PRoot apt sandbox config")
        }

        // Remove stale partial archive caches
        val downloadsDir = File(cacheDir, "downloads")
        val partFile = File(downloadsDir, "${distro.archiveFileNameFor(DevicePreflightChecker.currentArch())}.part")
        if (partFile.exists() && partFile.delete()) {
            actions.add("Removed stale partial download (${partFile.name})")
        }

        val workspaceFileCount = countRegularFilesSafe(workspaceDir)
        return RepairOutcome(
            distro = distro,
            preservedWorkspaceFiles = workspaceFileCount,
            actionsPerformed = actions,
        )
    }

    /**
     * Removes a distro's rootfs and cached downloads cleanly.
     */
    fun wipeDistroFiles(filesDir: File, cacheDir: File, distro: LinuxDistro) {
        val rootfs = File(filesDir, distro.rootfsDirName)
        if (rootfs.exists()) {
            rootfs.deleteRecursively()
        }
        val downloadsDir = File(cacheDir, "downloads")
        File(downloadsDir, distro.archiveFileNameFor(DevicePreflightChecker.currentArch())).delete()
        File(downloadsDir, "${distro.archiveFileNameFor(DevicePreflightChecker.currentArch())}.part").delete()
        File(downloadsDir, "${distro.archiveFileNameFor(DevicePreflightChecker.currentArch())}.meta").delete()
    }

    /**
     * Pure decision function for process-death recovery:
     * - If the loopback OpenCode daemon is already healthy (survived process death or still running): adopt it!
     * - Else if the user left the runtime running (`desiredRunning == true`) and Linux + OpenCode are installed: restart it!
     * - Else stay stopped.
     */
    fun decideProcessDeathRecovery(
        desiredRunning: Boolean,
        linuxInstalled: Boolean,
        openCodeInstalled: Boolean,
        loopbackDaemonHealthy: Boolean,
    ): RecoveryDecision {
        if (loopbackDaemonHealthy) return RecoveryDecision.ADOPT_EXISTING_DAEMON
        if (desiredRunning && linuxInstalled && openCodeInstalled) return RecoveryDecision.RESTART_DESIRED_DAEMON
        return RecoveryDecision.STAY_STOPPED
    }

    internal fun computeDirectoryBytesSafe(dir: File): Long {
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (WorkspacePathGuard.isSymlink(current)) continue
            if (current.isFile) {
                total += current.length()
            } else if (current.isDirectory) {
                current.listFiles()?.forEach { child ->
                    if (!WorkspacePathGuard.isSymlink(child)) {
                        if (child.isFile) total += child.length() else if (child.isDirectory) stack.addLast(child)
                    }
                }
            }
        }
        return total
    }

    private fun countRegularFilesSafe(dir: File): Int {
        var count = 0
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (WorkspacePathGuard.isSymlink(current)) continue
            current.listFiles()?.forEach { child ->
                if (!WorkspacePathGuard.isSymlink(child)) {
                    if (child.isFile) count++ else if (child.isDirectory) stack.addLast(child)
                }
            }
        }
        return count
    }

    private fun readPrettyName(osRelease: File): String? {
        if (!osRelease.exists() || !osRelease.isFile) return null
        val content = runCatching { osRelease.readText() }.getOrNull() ?: return null
        return Regex("""PRETTY_NAME="?([^"\n]+)"?""").find(content)?.groupValues?.getOrNull(1)
    }
}
