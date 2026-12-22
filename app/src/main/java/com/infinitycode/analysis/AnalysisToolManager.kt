package com.infinitycode.analysis

import android.content.Context
import com.infinitycode.mcp.local.McpToolCallResult
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.engine.WorkspaceEscapeException
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Installs and runs the **static** APK analysis tools (JADX, apktool, binutils) inside the app's
 * Linux (PRoot) environment, and executes the `analysis_*` agent tools.
 *
 * Guarantees:
 * - Pinned tool versions with SHA-256 verification before use.
 * - Read-only static analysis: inputs are only ever read; nothing is installed/launched/repackaged.
 * - Inputs are strictly confined to the Linux workspace by [WorkspacePathGuard].
 * - Requires a one-time acknowledgement ([AnalysisToolCatalog.ACK_NOTICE]).
 */
class AnalysisToolManager(private val context: Context) {

    companion object {
        const val JADX_VERSION = "1.5.1"
        const val JADX_URL = "https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip"
        const val JADX_SHA256 = "12fd966431903b8e15c36e5007f19343475be7d8f2a55f082e7a929eeabc937e"
        const val JADX_ZIP = "jadx-1.5.1.zip"

        const val APKTOOL_VERSION = "2.9.3"
        const val APKTOOL_URL = "https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar"
        const val APKTOOL_SHA256 = "7956eb04194300ce0d0a84ad18771eebc94b89fb8d1ddcce8ea4c056818646f4"
        const val APKTOOL_JAR = "apktool_2.9.3.jar"

        private val HTTP: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    private val prefsRepo = InstallPreferencesRepository(context)
    private val proot = ProotRunner(context)

    // ---------------------------------------------------------------- install

    /** Installs/updates the pinned static analysis tools in the guest. Returns a summary on success. */
    suspend fun install(onLog: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = prefsRepo.getSnapshot()
            val distro = prefs.selectedDistro
            val rootfs = proot.rootfsDir(distro)
            if (!rootfs.exists()) throw IllegalStateException("Linux environment is not installed yet.")
            val toolsDir = File(rootfs, "opt/infinity-analysis").apply { mkdirs() }

            fun log(msg: String) {
                EnvironmentCoordinator.appendLog("ANALYSIS", msg)
                onLog(msg)
            }

            log("Detecting package manager and installing Java + binutils (may take several minutes)…")
            val pmProbe = runGuest(distro, "command -v apk >/dev/null 2>&1 && echo apk || (command -v apt-get >/dev/null 2>&1 && echo apt || echo none)")
            val pm = pmProbe.output.trim().substringAfterLast('\n').trim()
            val installPackages = when (pm) {
                "apk" -> "/sbin/apk add --no-cache openjdk17-jre-headless binutils unzip >/dev/null 2>&1 || /bin/apk add --no-cache openjdk17-jre-headless binutils unzip"
                "apt" -> "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y --no-install-recommends default-jre-headless binutils unzip"
                else -> throw IllegalStateException("Unsupported Linux distribution: no apk/apt package manager found.")
            }
            val dep = runGuest(distro, installPackages, timeoutSeconds = 1800)
            if (dep.exitCode != 0) {
                throw IllegalStateException("Dependency install failed (exit ${dep.exitCode}): ${dep.output.takeLast(240)}")
            }

            log("Downloading JADX $JADX_VERSION (${JADX_URL.substringAfterLast('/')})…")
            val jadxZip = File(toolsDir, JADX_ZIP)
            downloadVerified(JADX_URL, jadxZip, JADX_SHA256, onLog)
            log("JADX SHA-256 verified.")

            log("Downloading apktool $APKTOOL_VERSION…")
            val apktoolJar = File(toolsDir, APKTOOL_JAR)
            downloadVerified(APKTOOL_URL, apktoolJar, APKTOOL_SHA256, onLog)
            log("apktool SHA-256 verified.")

            log("Extracting and verifying tools…")
            val extract = runGuest(
                distro,
                "set -e; cd ${AnalysisToolCatalog.TOOLS_GUEST_DIR}; " +
                    "unzip -o -q $JADX_ZIP; rm -f $JADX_ZIP; chmod +x jadx/bin/jadx jadx/bin/jadx-gui 2>/dev/null || chmod +x jadx/bin/jadx; " +
                    "/opt/infinity-analysis/jadx/bin/jadx --version; " +
                    "java -jar ${AnalysisToolCatalog.TOOLS_GUEST_DIR}/$APKTOOL_JAR --version; " +
                    "objdump --version | head -1",
                timeoutSeconds = 300,
            )
            if (extract.exitCode != 0) {
                throw IllegalStateException("Tool verification failed (exit ${extract.exitCode}): ${extract.output.takeLast(240)}")
            }

            val summary = "JADX $JADX_VERSION + apktool $APKTOOL_VERSION + binutils installed (SHA-256 verified)."
            prefsRepo.setAnalysisToolsInstalled(true, summary)
            log("Android Analysis Tools ready: $summary")
            summary
        }
    }

    private suspend fun runGuest(
        distro: com.infinitycode.model.LinuxDistro,
        script: String,
        timeoutSeconds: Long = 300L,
    ): com.infinitycode.engine.CommandResult =
        proot.runCommand(
            distro = distro,
            guestCommand = listOf("/bin/sh", "-c", script),
            timeoutSeconds = timeoutSeconds,
            onLine = { line -> EnvironmentCoordinator.appendLog("ANALYSIS", line) },
        )

    private fun downloadVerified(
        url: String,
        destination: File,
        expectedSha256: String,
        onLog: (String) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(url).header("User-Agent", "InfinityCode-Analysis/1.0").get().build()
        HTTP.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("Download failed HTTP ${response.code} for $url")
            val body = response.body ?: throw IllegalStateException("Empty body for $url")
            destination.outputStream().use { out ->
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
                    onLog("Downloaded ${total / 1024 / 1024} MB.")
                }
            }
        }
        val actual = digest.hex()
        if (!actual.equals(expectedSha256, ignoreCase = true)) {
            destination.delete()
            throw IllegalStateException("SHA-256 mismatch for ${destination.name}: got $actual expected $expectedSha256")
        }
    }

    // ---------------------------------------------------------------- execute

    /** Executes one `analysis_*` tool. Never mutates the analyzed file. */
    suspend fun execute(toolName: String, args: JSONObject): McpToolCallResult = withContext(Dispatchers.IO) {
        val prefs = prefsRepo.getSnapshot()
        if (!prefs.analysisAcknowledged) {
            return@withContext fail(
                "Static analysis is locked until its one-time authorization is recorded: " +
                    "\"${AnalysisToolCatalog.ACK_NOTICE}\"."
            )
        }
        if (!prefs.analysisToolsInstalled) {
            return@withContext fail(
                "Android Analysis Tools are not installed in the Linux environment."
            )
        }
        val distro = prefs.selectedDistro
        val rootfs = proot.rootfsDir(distro)
        if (!rootfs.exists()) return@withContext fail("Linux environment is not installed.")

        val rel = args.optString("path", "").trim()
        if (rel.isEmpty()) return@withContext fail("Missing required 'path' (relative to the Linux workspace).")

        val workspaceHost = File(rootfs, "root/workspace").apply { mkdirs() }
        val hostFile = try {
            WorkspacePathGuard.resolveInside(workspaceHost, rel)
        } catch (e: WorkspaceEscapeException) {
            return@withContext fail("Path rejected: ${e.message}")
        }
        if (!hostFile.isFile) return@withContext fail("File not found in workspace: $rel")
        val guestRel = WorkspacePathGuard.relativePathFromRoot(workspaceHost, hostFile)
        val guestPath = "${AnalysisToolCatalog.WORKSPACE_GUEST_ROOT}/$guestRel"

        return@withContext when (toolName) {
            AnalysisToolCatalog.TOOL_DECOMPILE_JAVA -> decompileJava(distro, guestPath, guestRel, args.optBoolean("deobfuscate", false))
            AnalysisToolCatalog.TOOL_READ_MANIFEST -> readManifest(distro, rootfs, guestPath, guestRel)
            AnalysisToolCatalog.TOOL_INSPECT_NATIVE_LIB -> inspectNative(distro, guestPath)
            else -> fail("Unknown analysis tool '$toolName'.")
        }
    }

    private fun shQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    private fun isSafeHostFile(rootfs: File, target: File): Boolean =
        try {
            if (WorkspacePathGuard.isSymlink(target)) false
            else {
                WorkspacePathGuard.requireInside(rootfs, target)
                true
            }
        } catch (_: Throwable) {
            false
        }

    private suspend fun decompileJava(
        distro: com.infinitycode.model.LinuxDistro,
        guestPath: String,
        guestRel: String,
        deobfuscate: Boolean,
    ): McpToolCallResult {
        val name = safeName(guestRel)
        val outDir = "${AnalysisToolCatalog.OUTPUT_GUEST_DIR}/$name/jadx"
        val deobf = if (deobfuscate) "--deobf " else ""
        val qOutDir = shQuote(outDir)
        val qGuestPath = shQuote(guestPath)
        val qToolsOut = shQuote(AnalysisToolCatalog.OUTPUT_GUEST_DIR)
        val script = "set -e; mkdir -p $qToolsOut; rm -rf $qOutDir; " +
            "OUT_LOG=\$(mktemp); trap 'rm -f \"\$OUT_LOG\"' EXIT; " +
            "/opt/infinity-analysis/jadx/bin/jadx -d $qOutDir $deobf $qGuestPath >\"\$OUT_LOG\" 2>&1; " +
            "tail -20 \"\$OUT_LOG\"; echo '---'; find $qOutDir -type f | wc -l"
        val result = runGuest(distro, script, timeoutSeconds = 900)
        if (result.exitCode != 0) return fail("JADX failed (exit ${result.exitCode}): ${result.output.takeLast(400)}")
        val files = result.output.substringAfterLast("---").trim()
        return ok(
            "Decompiled (static analysis, APK not executed).\n" +
                "Sources: $outDir (guest path inside the Linux workspace)\n" +
                "Files produced: $files\n" +
                "Tail:\n${result.output.take(1200)}"
        )
    }

    private suspend fun readManifest(
        distro: com.infinitycode.model.LinuxDistro,
        rootfs: File,
        guestPath: String,
        guestRel: String,
    ): McpToolCallResult {
        val name = safeName(guestRel)
        val outDir = "${AnalysisToolCatalog.OUTPUT_GUEST_DIR}/$name/apktool"
        val qOutDir = shQuote(outDir)
        val qGuestPath = shQuote(guestPath)
        val qToolsOut = shQuote(AnalysisToolCatalog.OUTPUT_GUEST_DIR)
        val qApktool = shQuote("${AnalysisToolCatalog.TOOLS_GUEST_DIR}/$APKTOOL_JAR")
        val script = "set -e; mkdir -p $qToolsOut; rm -rf $qOutDir; " +
            "OUT_LOG=\$(mktemp); trap 'rm -f \"\$OUT_LOG\"' EXIT; " +
            "java -jar $qApktool d -f -s -o $qOutDir $qGuestPath >\"\$OUT_LOG\" 2>&1; " +
            "tail -8 \"\$OUT_LOG\"; echo OK"
        val result = runGuest(distro, script, timeoutSeconds = 600)
        if (result.exitCode != 0) return fail("apktool failed (exit ${result.exitCode}): ${result.output.takeLast(400)}")

        val manifestHost = File(rootfs, "root/workspace/.infinity-analysis/$name/apktool/AndroidManifest.xml")
        if (!isSafeHostFile(rootfs, manifestHost) || !manifestHost.isFile) {
            return fail("Manifest not found or unsafe after apktool decode.")
        }
        val xml = manifestHost.readText()

        fun matchAll(regex: Regex): List<String> =
            regex.findAll(xml).mapNotNull { it.groupValues.getOrNull(1)?.trim() }.filter { it.isNotEmpty() }.distinct().toList()

        val permissions = matchAll(Regex("""<uses-permission[^>]*android:name=\"([^\"]+)\""""))
        val activities = matchAll(Regex("""<activity[^>]*android:name=\"([^\"]+)\""""))
        val services = matchAll(Regex("""<service[^>]*android:name=\"([^\"]+)\""""))
        val receivers = matchAll(Regex("""<receiver[^>]*android:name=\"([^\"]+)\""""))
        val providers = matchAll(Regex("""<provider[^>]*android:name=\"([^\"]+)\""""))
        val packageName = Regex("""package=\"([^\"]+)\"""").find(xml)?.groupValues?.getOrNull(1).orEmpty()

        val report = JSONObject().apply {
            put("package", packageName)
            put("permissions", org.json.JSONArray(permissions))
            put("activities", org.json.JSONArray(activities))
            put("services", org.json.JSONArray(services))
            put("receivers", org.json.JSONArray(receivers))
            put("providers", org.json.JSONArray(providers))
            put("decoded_dir", outDir)
        }
        val reportHost = File(rootfs, "root/workspace/.infinity-analysis/$name/manifest-report.json")
        if (WorkspacePathGuard.isSymlink(reportHost)) {
            reportHost.delete()
        }
        if (isSafeHostFile(rootfs, reportHost)) {
            reportHost.parentFile?.mkdirs()
            reportHost.writeText(report.toString(2))
        }

        return ok(
            "Manifest decoded (static analysis, APK not executed).\n" +
                "Package: ${packageName.ifBlank { "(unknown)" }}\n" +
                "Permissions (${permissions.size}): ${permissions.joinToString(", ").ifBlank { "none" }}\n" +
                "Activities (${activities.size}), Services (${services.size}), Receivers (${receivers.size}), Providers (${providers.size})\n" +
                "Decoded resources: $outDir\n" +
                "Report: /root/workspace/.infinity-analysis/$name/manifest-report.json"
        )
    }

    private suspend fun inspectNative(
        distro: com.infinitycode.model.LinuxDistro,
        guestPath: String,
    ): McpToolCallResult {
        val qGuestPath = shQuote(guestPath)
        val script = "command -v objdump >/dev/null 2>&1 || { echo 'objdump not available'; exit 2; }; " +
            "echo '== objdump -f =='; objdump -f $qGuestPath; " +
            "echo '== objdump -h (sections) =='; objdump -h $qGuestPath | head -30; " +
            "echo '== dynamic symbols (first 60) =='; (objdump -T $qGuestPath 2>/dev/null || nm -D $qGuestPath 2>/dev/null) | head -60"
        val result = runGuest(distro, script, timeoutSeconds = 180)
        if (result.exitCode != 0) return fail("Native inspection failed (exit ${result.exitCode}): ${result.output.takeLast(300)}")
        return ok("Native library static info:\n${result.output.take(4000)}")
    }

    // ---------------------------------------------------------------- helpers

    private fun safeName(rel: String): String =
        rel.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "file" }

    private fun ok(text: String) = McpToolCallResult(isError = false, contentText = text)

    private fun fail(text: String) = McpToolCallResult(isError = true, contentText = text)

    private fun MessageDigest.hex(): String {
        val bytes = digest()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format(Locale.US, "%02x", b))
        return sb.toString()
    }
}
