package com.infinitycode.engine

import android.content.Context
import android.net.ConnectivityManager
import android.system.Os
import com.infinitycode.model.LinuxDistro
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CommandResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Executes commands inside an unprivileged Linux rootfs via bundled PRoot native libraries
 * extracted to `applicationInfo.nativeLibraryDir`.
 */
class ProotRunner(private val context: Context) {

    val nativeLibDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    val prootBinary: File
        get() = File(nativeLibDir, "libproot.so")

    val loaderBinary: File
        get() = File(nativeLibDir, "libproot-loader.so")

    val loader32Binary: File
        get() = File(nativeLibDir, "libproot-loader32.so")

    val prootTmpDir: File
        get() = File(context.cacheDir, "proot-tmp").apply { mkdirs() }

    private val procStubDir: File
        get() = File(context.filesDir, "proot-proc-stubs").apply { mkdirs() }

    fun rootfsDir(distro: LinuxDistro): File =
        File(context.filesDir, distro.rootfsDirName)

    fun archiveFile(distro: LinuxDistro): File =
        File(
            File(context.cacheDir, "downloads").apply { mkdirs() },
            distro.archiveFileNameFor(DevicePreflightChecker.currentArch()),
        )

    fun configureGuestEnvironment(distro: LinuxDistro) {
        val rootfs = rootfsDir(distro)
        val etcDir = File(rootfs, "etc").apply { mkdirs() }
        val rootHome = File(rootfs, "root").apply { mkdirs() }
        val tmpDir = File(rootfs, "tmp").apply {
            mkdirs()
            setReadable(true, false)
            setWritable(true, false)
            setExecutable(true, false)
        }
        runCatching { Os.chmod(tmpDir.absolutePath, 0b1_111_111_111) }
        File(rootHome, ".opencode/bin").mkdirs()
        File(rootHome, ".config/opencode").mkdirs()
        File(rootHome, "workspace").mkdirs()

        // Configure reliable DNS resolvers for PRoot guest networking.
        syncGuestDns(distro)

        val hostsFile = File(etcDir, "hosts")
        if (WorkspacePathGuard.isSymlink(hostsFile)) {
            hostsFile.delete()
        }
        if (!hostsFile.exists()) {
            hostsFile.writeText("127.0.0.1 localhost\n::1 localhost\n")
        }

        // Prevent apt sandbox user dropping issues under PRoot fake-root (-0).
        if (distro.usesApt) {
            File(rootfs, "var/lib/apt/lists/partial").mkdirs()
            File(rootfs, "var/cache/apt/archives/partial").mkdirs()
            val aptConfDir = File(etcDir, "apt/apt.conf.d").apply { mkdirs() }
            val aptConfFile = File(aptConfDir, "99infinity-proot.conf")
            if (WorkspacePathGuard.isSymlink(aptConfFile)) {
                aptConfFile.delete()
            }
            WorkspacePathGuard.requireInside(rootfs, aptConfFile)
            aptConfFile.writeText(
                """
                APT::Sandbox::User "root";
                Acquire::Retries "3";
                """.trimIndent() + "\n"
            )
        }

        // Map Android host supplementary group IDs into /etc/group so interactive shells
        // running `groups` at startup do not emit "groups: cannot find name for group ID ...".
        val etcGroup = File(etcDir, "group")
        syncAndroidGroupsToEtcGroup(etcGroup, readCurrentProcessGroupIds())
        syncedGroupRootfsPaths.add(rootfs.absolutePath)

        // Prepare read-safe /proc stubs for Android 8+ SELinux restrictions (same approach as proot-distro).
        prepareProcStubs()
        procStubsVerified.set(true)
    }

    /**
     * Returns DNS resolvers configured on Android's currently active network. Some mobile/Wi-Fi
     * networks intercept or return wrong answers for public DNS servers while the Android
     * resolver works; using the active network's DNS inside the PRoot guest avoids TLS/ECONNRESET
     * failures for provider APIs (e.g. Supabase Edge Functions).
     */
    internal fun readActiveNetworkDnsServers(): List<String> {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return emptyList()
            val network = cm.activeNetwork ?: return emptyList()
            val linkProperties = cm.getLinkProperties(network) ?: return emptyList()
            val addresses = linkProperties.dnsServers.mapNotNull { it.hostAddress }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val ipv4 = addresses.filter { !it.contains(':') }
            val ipv6 = addresses.filter { it.contains(':') && !it.lowercase().startsWith("fe80") }
            (ipv4 + ipv6).take(3)
        }.getOrDefault(emptyList())
    }

    /**
     * Writes the rootfs `/etc/resolv.conf` using the phone's current active-network DNS, with
     * public DNS fallback only when Android reports none. Returns true when the file changed.
     */
    fun syncGuestDns(distro: LinuxDistro): Boolean {
        val rootfs = rootfsDir(distro)
        if (!rootfs.exists()) return false
        val etcDir = File(rootfs, "etc").apply { mkdirs() }
        val servers = readActiveNetworkDnsServers().ifEmpty {
            listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
        }
        val content = servers.joinToString("\n") { "nameserver $it" } + "\n"
        val resolvConf = File(etcDir, "resolv.conf")
        if (WorkspacePathGuard.isSymlink(resolvConf)) {
            resolvConf.delete()
        }
        WorkspacePathGuard.requireInside(rootfs, resolvConf)
        val existing = if (resolvConf.exists()) runCatching { resolvConf.readText() }.getOrNull() else null
        if (existing == content) return false
        resolvConf.writeText(content)
        return true
    }

    private fun prepareProcStubs() {
        val loadavg = File(procStubDir, "loadavg")
        if (!loadavg.exists()) loadavg.writeText("0.12 0.08 0.05 1/128 1000\n")

        val uptime = File(procStubDir, "uptime")
        if (!uptime.exists()) uptime.writeText("12345.67 12000.00\n")

        val stat = File(procStubDir, "stat")
        if (!stat.exists()) {
            stat.writeText(
                """
                cpu  100 0 100 1000 0 0 0 0 0 0
                cpu0 100 0 100 1000 0 0 0 0 0 0
                intr 0
                ctxt 1000
                btime 1700000000
                processes 100
                procs_running 1
                procs_blocked 0
                """.trimIndent() + "\n"
            )
        }

        val vmstat = File(procStubDir, "vmstat")
        if (!vmstat.exists()) vmstat.writeText("nr_free_pages 65536\n")
    }

    fun buildProcessBuilder(
        distro: LinuxDistro,
        guestCommand: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
        workingDirectory: String = "/root",
        mergeStderr: Boolean = true,
    ): ProcessBuilder {
        if (!prootBinary.exists() || !prootBinary.canExecute()) {
            throw IOException("PRoot binary is missing or not executable at ${prootBinary.absolutePath}")
        }
        if (!loaderBinary.exists() || !loaderBinary.canExecute()) {
            throw IOException("PRoot loader is missing or not executable at ${loaderBinary.absolutePath}")
        }
        val rootfs = rootfsDir(distro)
        if (!rootfs.exists()) {
            throw IOException("Linux rootfs directory does not exist: ${rootfs.absolutePath}")
        }
        val guestTmp = File(rootfs, "tmp")
        if (!guestTmp.exists()) guestTmp.mkdirs()
        val etcGroupFile = File(rootfs, "etc/group")
        if (!syncedGroupRootfsPaths.contains(rootfs.absolutePath) || !etcGroupFile.exists()) {
            syncAndroidGroupsToEtcGroup(etcGroupFile, readCurrentProcessGroupIds())
            syncedGroupRootfsPaths.add(rootfs.absolutePath)
        }
        if (procStubsVerified.compareAndSet(false, true) || !File(procStubDir, "vmstat").exists()) {
            prepareProcStubs()
        }

        val requestedWd = workingDirectory.trim().ifBlank { "/root" }
        val safeGuestWd = if (requestedWd.startsWith("/") && !requestedWd.contains('\u0000')) {
            val hostWd = File(rootfs, requestedWd.trimStart('/'))
            val canonicalRoot = rootfs.canonicalFile
            val isContained = runCatching {
                val canonicalWd = hostWd.canonicalFile
                canonicalWd.path == canonicalRoot.path ||
                    canonicalWd.path.startsWith(canonicalRoot.path + File.separator)
            }.getOrDefault(false)
            if (isContained) {
                val relNormalized = hostWd.canonicalFile.path
                    .removePrefix(canonicalRoot.path)
                    .trimStart(File.separatorChar)
                val normalizedGuest = if (relNormalized.isEmpty()) "/" else "/$relNormalized"
                if (!hostWd.exists() && (normalizedGuest == "/root" || normalizedGuest.startsWith("/root/"))) {
                    hostWd.mkdirs()
                }
                if (hostWd.exists() && hostWd.isDirectory) {
                    normalizedGuest
                } else {
                    File(rootfs, "root").mkdirs()
                    "/root"
                }
            } else {
                File(rootfs, "root").mkdirs()
                "/root"
            }
        } else {
            File(rootfs, "root").mkdirs()
            "/root"
        }
        val cmd = mutableListOf(
            prootBinary.absolutePath,
            "--link2symlink",
            "-0",
            "-r", rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${File(rootfs, "tmp").absolutePath}:/dev/shm",
            "-b", "${File(procStubDir, "loadavg").absolutePath}:/proc/loadavg",
            "-b", "${File(procStubDir, "stat").absolutePath}:/proc/stat",
            "-b", "${File(procStubDir, "uptime").absolutePath}:/proc/uptime",
            "-b", "${File(procStubDir, "vmstat").absolutePath}:/proc/vmstat",
            "-w", safeGuestWd,
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "TERM=xterm-256color",
            "LANG=C.UTF-8",
            "DEBIAN_FRONTEND=noninteractive",
            "PATH=/root/.opencode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        )
        for ((k, v) in extraEnv) {
            cmd.add("$k=$v")
        }
        cmd.addAll(guestCommand)

        return ProcessBuilder(cmd).apply {
            redirectErrorStream(mergeStderr)
            environment().apply {
                put("PROOT_LOADER", loaderBinary.absolutePath)
                if (loader32Binary.exists() && loader32Binary.canExecute()) {
                    put("PROOT_LOADER_32", loader32Binary.absolutePath)
                }
                put("PROOT_TMP_DIR", prootTmpDir.absolutePath)
                put("LD_LIBRARY_PATH", nativeLibDir.absolutePath)
                put("TMPDIR", prootTmpDir.absolutePath)
            }
        }
    }

    suspend fun runCommand(
        distro: LinuxDistro,
        guestCommand: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutSeconds: Long = 300L,
        onLine: (String) -> Unit = {},
        onProcessStarted: (Process) -> Unit = {},
    ): CommandResult = withContext(Dispatchers.IO) {
        val pb = buildProcessBuilder(distro, guestCommand, extraEnv)
        val process = pb.start()
        onProcessStarted(process)

        val outputBuilder = StringBuilder()
        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val safeLine = line ?: continue
                    outputBuilder.appendLine(safeLine)
                    onLine(safeLine)
                }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                throw IOException("Command timed out after ${timeoutSeconds}s: ${guestCommand.joinToString(" ")}")
            }
            CommandResult(
                exitCode = process.exitValue(),
                output = outputBuilder.toString().trim(),
            )
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
            }
        }
    }

    companion object {
        private val syncedGroupRootfsPaths = ConcurrentHashMap.newKeySet<String>()
        private val procStubsVerified = AtomicBoolean(false)

        /**
         * Reads the current Android process's primary and supplementary GIDs from `/proc/self/status`
         * plus `Os.getgid()` so PRoot guest `/etc/group` contains valid group names (`aid_<gid>`).
         */
        fun readCurrentProcessGroupIds(): Set<Int> {
            val gids = linkedSetOf<Int>()
            runCatching { gids.add(Os.getgid()) }
            runCatching { gids.add(Os.getegid()) }
            runCatching {
                val statusFile = File("/proc/self/status")
                if (statusFile.canRead()) {
                    statusFile.forEachLine { line ->
                        if (line.startsWith("Gid:") || line.startsWith("Groups:")) {
                            line.substringAfter(':')
                                .trim()
                                .split(Regex("\\s+"))
                                .mapNotNull { it.toIntOrNull() }
                                .filter { it >= 0 }
                                .forEach { gids.add(it) }
                        }
                    }
                }
            }
            return gids
        }

        /**
         * Idempotently ensures every GID in [hostGroupIds] has a named entry in [etcGroupFile].
         * Prevents `groups: cannot find name for group ID <N>` noise from `/etc/bash.bashrc` or
         * `/etc/profile` during interactive terminal startup without hiding real stderr errors.
         */
        fun syncAndroidGroupsToEtcGroup(etcGroupFile: File, hostGroupIds: Collection<Int>) {
            if (hostGroupIds.isEmpty()) return
            runCatching {
                etcGroupFile.parentFile?.mkdirs()
                val existingLines = if (etcGroupFile.exists()) {
                    etcGroupFile.readLines()
                } else {
                    listOf("root:x:0:")
                }
                val existingGids = existingLines.mapNotNull { line ->
                    val parts = line.split(':')
                    if (parts.size >= 3) parts[2].trim().toIntOrNull() else null
                }.toMutableSet()

                val toAppend = hostGroupIds
                    .distinct()
                    .filter { it >= 0 && it !in existingGids }
                    .sorted()
                    .map { gid -> "aid_$gid:x:$gid:" }

                if (toAppend.isEmpty() && etcGroupFile.exists()) return
                val merged = buildString {
                    existingLines.forEach { appendLine(it) }
                    toAppend.forEach { appendLine(it) }
                }
                if (WorkspacePathGuard.isSymlink(etcGroupFile)) {
                    etcGroupFile.delete()
                }
                etcGroupFile.writeText(merged)
            }
        }
    }
}
