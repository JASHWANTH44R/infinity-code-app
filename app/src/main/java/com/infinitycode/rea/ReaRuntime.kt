package com.infinitycode.rea

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.analysis.AnalysisToolManager
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.OpenCodeSkillPolicies
import com.infinitycode.engine.ReverseEngineerAgentManager
import com.infinitycode.engine.ReverseEngineerAgentState
import com.infinitycode.mcp.OpenCodeConfigPaths
import com.infinitycode.mcp.OpenCodeMcpRepository
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Android wake lock for one install task; the orchestrator always releases it. */
class AndroidReaWakeLock(private val context: Context) : ReaWakeLock {
    private var lock: PowerManager.WakeLock? = null

    override fun acquire() {
        if (lock?.isHeld == true) return
        // Never crash an install over a wake lock: if permission acquisition is denied
        // (SecurityException), proceed without the lock instead of killing the process.
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "infinitycode:rea-task").apply {
                setReferenceCounted(false)
                acquire(60L * 60L * 1000L)
            }
        }.onFailure {
            lock = null
        }
    }

    override fun release() {
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        lock = null
    }
}

data class ReaUiState(
    val installed: Set<String> = emptySet(),
    val running: Boolean = false,
    val progress: Float = 0f,
    val currentLabel: String? = null,
    val lastError: String? = null,
    val log: List<String> = emptyList(),
    val freeBytes: Long = 0L,
    val selection: ReaFamilySelection = ReaFamilySelection(),
    val craftToolsets: List<String> = emptyList(),
    val doctor: DoctorReport? = null,
    val installedSkills: Set<String> = emptySet(),
    val skillsBusy: Boolean = false,
    val agent: ReverseEngineerAgentState? = null,
    val agentBusy: Boolean = false,
)

class ReaViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = InstallPreferencesRepository(application)
    private val proot = ProotRunner(application)
    private val analysis = AnalysisToolManager(application)
    private val agentManager = ReverseEngineerAgentManager(application)
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .build()

    private val _uiState = MutableStateFlow(ReaUiState())
    val uiState: StateFlow<ReaUiState> = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @Volatile private var cancelRequested = false
    @Volatile private var analysisInstalledThisRun = false

    init {
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { prefs ->
                val skills = withContext(Dispatchers.IO) { detectInstalledSkills(prefs) }
                _uiState.update {
                    it.copy(
                        installed = prefs.reaInstalledComponents,
                        selection = ReaSelectionFile.parse(prefs.reaSelection),
                        craftToolsets = prefs.reaCraftToolsets,
                        installedSkills = skills,
                        agent = agentManager.state(prefs),
                        freeBytes = runCatching { proot.rootfsDir(prefs.selectedDistro).usableSpace }.getOrDefault(0L),
                    )
                }
            }
        }
    }

    fun install(selected: Set<String>) {
        if (_uiState.value.running) {
            emit("Another REA task is already running.")
            return
        }
        viewModelScope.launch {
            if (!DevicePreflightChecker.currentArch().isOpenCodeSupported) {
                emit("REA requires OpenCode, which has no 32-bit ARM build. Use an ARM64 device for REA and AI chats; Linux terminal, editor and files still work here.")
                return@launch
            }
            val prefs = prefsRepo.getSnapshot()
            if (!prefs.analysisAcknowledged) {
                emit("Acknowledge the authorized-use notice before installing REA or Craft Anything.")
                return@launch
            }
            val distro = prefs.selectedDistro
            val seededInstalled = prefs.reaInstalledComponents +
                if (prefs.analysisToolsInstalled) setOf("base-tools", "java", "jadx", "apktool") else emptySet()
            val plan = ReaInstallPlanner.plan(selected, seededInstalled, distro.toReaDistro())
            if (plan.unsupportedForDistro.isNotEmpty()) {
                emit("Not available on this Linux distribution.")
                return@launch
            }
            cancelRequested = false
            analysisInstalledThisRun = false
            _uiState.update { it.copy(running = true, progress = 0f, log = emptyList()) }
            emit("Download size: ${plan.totalDownloadBytes / 1024 / 1024} MB")

            withContext(Dispatchers.IO) {
                var done = 0
                val total = plan.steps.size.coerceAtLeast(1)
                val port = AndroidReaInstallPort(
                    context = getApplication(),
                    proot = proot,
                    analysis = analysis,
                    http = http,
                    distro = distro,
                    log = ::appendLog,
                    onProgress = { fraction ->
                        done++
                        _uiState.update { it.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                        if (fraction > 0f) Unit
                    },
                    onDoctor = { report -> _uiState.update { s -> s.copy(doctor = report) } },
                    onInstalledGroup = { ids -> persistInstalled(ids) },
                    onCurrentLabel = { label -> _uiState.update { s -> s.copy(currentLabel = label) } },
                    initialInstalled = seededInstalled,
                )
                val lock = AndroidReaWakeLock(getApplication())
                val result = ReaOrchestrator.run(
                    selectedIds = selected,
                    distro = distro.toReaDistro(),
                    port = port,
                    wakeLock = lock,
                    isCanceled = { cancelRequested },
                    log = ::appendLog,
                )
                _uiState.update { it.copy(running = false, currentLabel = null, lastError = if (result.ok) null else result.message) }
                emit(result.message)
                if (result.ok) {
                    reconcileMcp()
                    readCraftToolsets()
                }
            }
        }
    }

    fun stop() {
        cancelRequested = true
        emit("Stopping after the current step…")
    }

    fun runDoctor() {
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = prefsRepo.getSnapshot()
            val distro = prefs.selectedDistro
            if ("rea" in prefs.reaInstalledComponents) {
                val res = runGuest(distro, ReaCommands.reaDoctor(), 120)
                appendLog("REA doctor: ${res.output.take(400)}")
                val report = DoctorParser.parseRea(res.output)
                _uiState.update { it.copy(doctor = report) }
                if (!report.ok) emit("REA doctor found missing: ${report.missing.joinToString(", ")}")
            }
            if ("craft" in prefs.reaInstalledComponents) {
                val res = runGuest(distro, ReaCommands.craftDoctor(), 120)
                appendLog("Craft doctor: ${res.output.take(400)}")
                val report = DoctorParser.parseCraft(res.output)
                _uiState.update { it.copy(doctor = report) }
                if (!report.ok) emit("Craft Anything doctor reported problems.")
            }
        }
    }

    fun uninstall(componentIds: Set<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = prefsRepo.getSnapshot()
            val distro = prefs.selectedDistro
            val plan = ReaOrchestrator.uninstallPlan(componentIds, prefs.reaInstalledComponents)
            if (plan.componentIds.isEmpty()) {
                emit("Nothing to uninstall.")
                return@launch
            }
            val script = buildString {
                append("set -e; ")
                if ("rea" in plan.componentIds || "node" in plan.componentIds) append(ReaCommands.uninstallRea()).append("; ")
                if ("craft" in plan.componentIds) append(ReaCommands.uninstallCraft()).append("; ")
            }
            val res = runGuest(distro, script, 120)
            if (res.exitCode != 0) {
                emit("Uninstall failed: ${res.output.takeLast(240)}")
                return@launch
            }
            val remaining = prefs.reaInstalledComponents - plan.componentIds.toSet()
            prefsRepo.setReaInstalledComponents(remaining)
            val rootfs = proot.rootfsDir(distro)
            val config = OpenCodeConfigPaths.defaultConfig(rootfs)
            val skillsRoot = File(rootfs, "root/.config/opencode/skills")
            if ("rea" in plan.componentIds) removeManagedSkill(skillsRoot, config, ReaBundledSkills.REA_ID)
            if ("craft" in plan.componentIds) removeManagedSkill(skillsRoot, config, ReaBundledSkills.CRAFT_ID)
            _uiState.update { it.copy(installed = remaining, installedSkills = detectInstalledSkills(prefs.copy(reaInstalledComponents = remaining))) }
            reconcileMcp()
            emit(plan.summary)
        }
    }

    /** Installs or updates the pinned REA skill and the bundled Craft Anything skill. */
    fun installSkills() {
        if (_uiState.value.running || _uiState.value.skillsBusy) {
            emit("Another REA task is already running.")
            return
        }
        viewModelScope.launch {
            val prefs = prefsRepo.getSnapshot()
            val installed = prefs.reaInstalledComponents
            if ("rea" !in installed && "craft" !in installed) {
                emit("Install REA or Craft Anything first.")
                return@launch
            }
            _uiState.update { it.copy(skillsBusy = true) }
            val installedNow = withContext(Dispatchers.IO) {
                installSkillFiles(prefs)
            }
            _uiState.update {
                it.copy(
                    skillsBusy = false,
                    installedSkills = detectInstalledSkills(prefs),
                )
            }
            if (installedNow.isEmpty()) {
                emit("Skills could not be installed. See the log for details.")
            } else {
                emit("Skills installed: ${installedNow.joinToString(", ")}. Start a new chat to use them.")
            }
        }
    }

    fun updateCraftToolsets(toolsets: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.setReaCraftToolsets(toolsets)
            _uiState.update { it.copy(craftToolsets = toolsets) }
            val prefs = prefsRepo.getSnapshot()
            if (ReaBundledSkills.CRAFT_ID in detectInstalledSkills(prefs)) {
                installCraftSkill(prefs, toolsets, log = true)
            }
            emit("Craft Anything toolsets saved. Start a new chat to use them.")
        }
    }

    /** Creates the bundled Reverse Engineer agent, or resets an edited one when asked. */
    fun createReverseEngineerAgent(reset: Boolean = false) {
        if (_uiState.value.agentBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(agentBusy = true) }
            val result = agentManager.create(reset)
            result.onSuccess { emit(it.message) }
                .onFailure { emit("Could not create the Reverse Engineer agent: ${it.message ?: "unknown error"}") }
            val prefs = runCatching { prefsRepo.getSnapshot() }.getOrNull()
            _uiState.update {
                it.copy(
                    agentBusy = false,
                    agent = prefs?.let { snapshot -> agentManager.state(snapshot) } ?: it.agent,
                )
            }
        }
    }

    /** Returns the ids whose files were written; failures are logged and skipped. */
    private suspend fun installSkillFiles(prefs: com.infinitycode.model.PersistedInstallState): Set<String> {
        val done = linkedSetOf<String>()
        val rootfs = proot.rootfsDir(prefs.selectedDistro)
        val skillsRoot = File(rootfs, "root/.config/opencode/skills")
        val config = OpenCodeConfigPaths.defaultConfig(rootfs)
        val installer = ReaSkillInstaller(skillsRoot, ::downloadSkillFile)

        if ("rea" in prefs.reaInstalledComponents) {
            installer.install(
                packageSpec = SkillSafety.pinnedReaSkill(),
                source = ReaSkillSource.rea(),
                isDisabled = { OpenCodeSkillPolicies.isDisabled(config, it) },
                disable = { OpenCodeSkillPolicies.setEnabled(config, it, false).getOrThrow() },
            ).onSuccess { result ->
                done += result.id
                appendLog("Skill ${result.id}: ${result.filesWritten} files installed${if (result.wasDisabled) " (kept off)" else ""}.")
            }.onFailure { error ->
                appendLog("Skill reverse-engineer-anything failed: ${error.message ?: "unknown error"}")
            }
        }

        if ("craft" in prefs.reaInstalledComponents) {
            installCraftSkill(prefs, prefs.reaCraftToolsets, log = true)?.let { done += it }
        }
        return done
    }

    private fun installCraftSkill(
        prefs: com.infinitycode.model.PersistedInstallState,
        toolsets: List<String>,
        log: Boolean,
    ): String? {
        val rootfs = proot.rootfsDir(prefs.selectedDistro)
        val skillsRoot = File(rootfs, "root/.config/opencode/skills")
        val config = OpenCodeConfigPaths.defaultConfig(rootfs)
        val installer = ReaSkillInstaller(skillsRoot, ::downloadSkillFile)
        val source = ReaSkillSource(
            sourceUrl = "https://github.com/storytold/craft-anything",
            rawBaseUrl = "https://raw.githubusercontent.com/storytold/craft-anything",
            commit = ReaBundledSkills.CRAFT_COMMIT,
        )
        return installer.install(
            packageSpec = ReaBundledSkills.craftSkill(toolsets),
            source = source,
            inlineFiles = ReaBundledSkills.craftInlineFiles(toolsets),
            isDisabled = { OpenCodeSkillPolicies.isDisabled(config, it) },
            disable = { OpenCodeSkillPolicies.setEnabled(config, it, false).getOrThrow() },
        ).onSuccess { result ->
            if (log) appendLog("Skill ${result.id}: installed${if (result.wasDisabled) " (kept off)" else ""}.")
        }.onFailure { error ->
            if (log) appendLog("Skill craft-anything failed: ${error.message ?: "unknown error"}")
        }.getOrNull()?.id
    }

    private fun detectInstalledSkills(prefs: com.infinitycode.model.PersistedInstallState): Set<String> {
        val skillsRoot = File(proot.rootfsDir(prefs.selectedDistro), "root/.config/opencode/skills")
        return listOf(ReaBundledSkills.REA_ID, ReaBundledSkills.CRAFT_ID)
            .filter { File(File(skillsRoot, it), "SKILL.md").isFile }
            .toSet()
    }

    private fun removeManagedSkill(skillsRoot: File, config: File, id: String) {
        runCatching {
            File(skillsRoot, id).deleteRecursively()
            OpenCodeSkillPolicies.setEnabled(config, id, true).getOrThrow()
        }
    }

    /** Downloads a public raw file, refusing anything above the skill per-file cap. */
    private fun downloadSkillFile(url: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "InfinityCode-REA/1.0")
            .get()
            .build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ReaSkillException("Could not download a skill file (HTTP ${response.code}).")
            }
            val body = response.body ?: throw ReaSkillException("Empty skill download.")
            val out = java.io.ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > SkillSafety.MAX_FILE_BYTES) {
                        throw ReaSkillException("A skill file is larger than the 1 MiB limit.")
                    }
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        }
    }

    fun updateSelection(selection: ReaFamilySelection) {
        val errors = ReaFamilyRules.validate(selection)
        if (errors.isNotEmpty()) {
            emit(errors.first())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val merged = ReaSelectionFile.merge(prefsRepo.getSnapshot().reaSelection, selection)
            prefsRepo.setReaSelection(merged)
            _uiState.update { it.copy(selection = ReaSelectionFile.parse(merged)) }
            reconcileMcp()
            emit("REA tools updated. Start a new chat to apply them.")
        }
    }

    private suspend fun readCraftToolsets() {
        val prefs = runCatching { prefsRepo.getSnapshot() }.getOrNull() ?: return
        if ("craft" !in prefs.reaInstalledComponents) return
        val res = runGuest(prefs.selectedDistro, ReaCommands.craftCommands(), 120)
        if (res.exitCode == 0) {
            val toolsets = CraftToolsetsParser.parse(res.output)
            appendLog("Craft Anything toolsets: ${toolsets.joinToString(", ")}")
        }
    }

    private suspend fun reconcileMcp() {
        val prefs = runCatching { prefsRepo.getSnapshot() }.getOrNull() ?: return
        val configFile = File(prefs.selectedDistro.let { proot.rootfsDir(it) }, "root/.config/opencode/opencode.json")
        configFile.parentFile?.mkdirs()
        val repo = OpenCodeMcpRepository(configFile)
        val installed = prefs.reaInstalledComponents
        val env = ReaFamilyRules.buildEnvironment(ReaSelectionFile.parse(prefs.reaSelection))
        val craftArguments = if ("craft" in installed) {
            craftToolsetArguments(prefs.selectedDistro, prefs.reaCraftToolsets)
        } else {
            emptyList()
        }
        val desired = ReaMcpReconciler.desired(
            reaInstalled = "rea" in installed,
            craftInstalled = "craft" in installed,
            reaEnvironment = env,
            craftArguments = craftArguments,
        )
        val outcome = ReaMcpSync.reconcile(repo, desired, prefs.reaMcpFingerprints).getOrElse { error ->
            emit("Could not update the analysis tools MCP entries: ${error.message ?: "unknown error"}")
            return
        }
        if (outcome.fingerprints != prefs.reaMcpFingerprints) {
            prefsRepo.setReaMcpFingerprints(outcome.fingerprints)
        }
        outcome.changes.forEach { change ->
            appendLog(
                "MCP ${change.name}: ${change.action.name.lowercase()} (${if (change.enabled) "enabled" else "disabled"})",
            )
        }
        if (outcome.userEdited.isNotEmpty()) {
            emit("Left your edited MCP entries unchanged: ${outcome.userEdited.joinToString(", ")}.")
        }
        if (outcome.changes.isNotEmpty()) {
            emit("Analysis tools MCP updated. Start a new chat to use it.")
        }
    }

    /**
     * Reads the installed binary's own help. Craft Anything 0.7.0 has no toolset flag, so the
     * saved choice is advisory in the skill; a future flag is used automatically. When the
     * binary cannot be run the result stays unverified and no argument is guessed.
     */
    private suspend fun craftToolsetArguments(
        distro: com.infinitycode.model.LinuxDistro,
        toolsets: List<String>,
    ): List<String> {
        val mcpHelp = runGuest(distro, ReaCommands.craftMcpHelp(), 30)
        if (mcpHelp.exitCode != 0) {
            appendLog("UNVERIFIED: could not read `craft-anything-cli mcp --help`; no toolset argument is added.")
            return emptyList()
        }
        val commandsHelp = runGuest(distro, ReaCommands.craftCommandsHelp(), 30)
        val flag = CraftToolsetArgs.toolsetFlag(mcpHelp.output)
            ?: CraftToolsetArgs.toolsetFlag(commandsHelp.output)
        if (flag == null) {
            appendLog("Craft Anything has no toolset-selection flag; the saved toolsets stay advisory in the skill.")
            return emptyList()
        }
        appendLog("Detected Craft Anything toolset flag: $flag")
        return CraftToolsetArgs.arguments(flag, toolsets)
    }

    private fun persistInstalled(ids: Set<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = prefsRepo.getSnapshot().reaInstalledComponents
            prefsRepo.setReaInstalledComponents(current + ids)
            _uiState.update { it.copy(installed = current + ids) }
        }
    }

    private fun appendLog(line: String) {
        _uiState.update { s ->
            val next = (s.log + line).takeLast(600)
            s.copy(log = next)
        }
    }

    private fun emit(message: String) {
        _messages.tryEmit(message)
    }

    private fun runGuest(distro: com.infinitycode.model.LinuxDistro, script: String, timeoutSeconds: Long): com.infinitycode.engine.CommandResult =
        kotlinx.coroutines.runBlocking {
            proot.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", script),
                extraEnv = mapOf("PATH" to "${ReaPaths.NODE_BIN}:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"),
                timeoutSeconds = timeoutSeconds,
                onLine = ::appendLog,
            )
        }

    private fun com.infinitycode.model.LinuxDistro.toReaDistro(): ReaDistro =
        if (id.contains("alpine", ignoreCase = true)) ReaDistro.ALPINE else ReaDistro.UBUNTU

    private inner class AndroidReaInstallPort(
        private val context: Context,
        private val proot: ProotRunner,
        private val analysis: AnalysisToolManager,
        private val http: OkHttpClient,
        private val distro: com.infinitycode.model.LinuxDistro,
        private val log: (String) -> Unit,
        private val onProgress: (Float) -> Unit,
        private val onDoctor: (DoctorReport) -> Unit,
        private val onInstalledGroup: (Set<String>) -> Unit,
        private val onCurrentLabel: (String) -> Unit,
        private val initialInstalled: Set<String>,
    ) : ReaInstallPort {

        override fun installedComponents(): Set<String> = initialInstalled

        override fun freeSpaceBytes(distro: ReaDistro): Long =
            runCatching { proot.rootfsDir(this.distro).usableSpace }.getOrDefault(0L)

        override fun install(component: ReaComponent, distro: ReaDistro, log: (String) -> Unit): ReaStepResult {
            onCurrentLabel(component.label)
            onProgress(1f)
            return when (component.id) {
                "base" -> {
                    val rootfs = proot.rootfsDir(this.distro)
                    if (rootfs.exists()) {
                        log("Base environment present.")
                        ReaStepResult.Success
                    } else {
                        ReaStepResult.Failure("Linux environment is not installed yet.")
                    }
                }
                "base-tools", "java", "jadx", "apktool" -> installAnalysisOnce(log)
                "node" -> installNode(log)
                "rea" -> installRea(log)
                "mcp-launcher" -> ReaStepResult.Success
                "craft" -> installCraft(log)
                "native" -> runTool(log, aptOrApk(listOf("rizin", "binutils")))
                "adb" -> runTool(log, aptOrApk(listOf("adb")))
                "hermes" -> runTool(log, ReaCommands.installPipPackage("hermes-dec"))
                "gdb" -> runTool(log, aptOrApk(listOf("gdb")))
                "binwalk" -> runTool(log, aptOrApk(listOf("binwalk")))
                else -> ReaStepResult.Failure("Unknown component ${component.id}")
            }
        }

        private fun aptOrApk(packages: List<String>): String =
            if (distro.id.contains("alpine", ignoreCase = true)) {
                ReaCommands.installApkPackages(packages)
            } else {
                ReaCommands.installAptPackages(packages)
            }

        private fun installAnalysisOnce(log: (String) -> Unit): ReaStepResult {
            if (analysisInstalledThisRun) return ReaStepResult.Success
            log("Installing Java, binutils, JADX and apktool (shared with Analysis tools)…")
            val result = kotlinx.coroutines.runBlocking { analysis.install(log) }
            return result.fold(
                onSuccess = {
                    analysisInstalledThisRun = true
                    onInstalledGroup(setOf("base-tools", "java", "jadx", "apktool"))
                    ReaStepResult.Success
                },
                onFailure = { ReaStepResult.Failure(it.message ?: "Analysis tools install failed") },
            )
        }

        private fun installNode(log: (String) -> Unit): ReaStepResult {
            val node = ReaNodeRelease.select(DeviceCpu.AARCH64, if (distro.id.contains("alpine", true)) DeviceLibc.MUSL else DeviceLibc.GNU)
                ?: return ReaStepResult.Failure("Node.js is not available for this device (no official musl build).")
            val rootfs = proot.rootfsDir(distro)
            val dir = File(rootfs, "opt/infinity-node").apply { mkdirs() }
            val archive = File(dir, node.assetName)
            download(node.url, archive, node.sha256, minBytes = 1L)?.let { return it }
            return runTool(log, ReaCommands.extractNode(node.assetName), 600)
        }

        private fun installRea(log: (String) -> Unit): ReaStepResult {
            runTool(log, ReaCommands.npmInstallRea(ReaPinned.reaAgents.version), 1200).let { if (it !is ReaStepResult.Success) return it }
            val doctor = runGuest(ReaCommands.reaDoctor(), 120)
            val report = DoctorParser.parseRea(doctor.output)
            onDoctor(report)
            if (!report.ok) log("REA doctor: missing ${report.missing.joinToString(", ")}")
            val smoke = runGuest(ReaCommands.reaMcpSmoke(), 60)
            if (!smoke.output.contains("serverInfo") || !smoke.output.contains("rea")) {
                log("UNVERIFIED: `rea mcp` initialize probe did not return the expected response.")
            } else {
                log("Verified: `rea mcp` answered an MCP initialize request.")
            }
            return ReaStepResult.Success
        }

        private fun installCraft(log: (String) -> Unit): ReaStepResult {
            if (distro.id.contains("alpine", ignoreCase = true)) {
                return ReaStepResult.Failure("Craft Anything is not available on Alpine (no musl build).")
            }
            val rootfs = proot.rootfsDir(distro)
            val dir = File(rootfs, "opt/infinity-craft").apply { mkdirs() }
            val archive = File(dir, ReaPinned.craftAnything.assetName)
            download(ReaPinned.craftAnything.url, archive, ReaPinned.craftAnything.sha256, ReaPinned.craftAnything.sizeBytes)
                ?.let { return it }
            runTool(log, ReaCommands.extractCraft(ReaPinned.craftAnything.assetName), 300)
                .let { if (it !is ReaStepResult.Success) return it }
            val doctor = runGuest(ReaCommands.craftDoctor(), 120)
            onDoctor(DoctorParser.parseCraft(doctor.output))
            return ReaStepResult.Success
        }

        private fun runTool(log: (String) -> Unit, script: String, timeoutSeconds: Long = 900): ReaStepResult {
            log("Running: ${script.take(80)}…")
            val result = runGuest(script, timeoutSeconds)
            return if (result.exitCode == 0) {
                ReaStepResult.Success
            } else {
                ReaStepResult.Failure(result.output.takeLast(300).ifBlank { "exit ${result.exitCode}" })
            }
        }

        private fun runGuest(script: String, timeoutSeconds: Long): com.infinitycode.engine.CommandResult =
            kotlinx.coroutines.runBlocking {
                proot.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", script),
                    extraEnv = mapOf("PATH" to "${ReaPaths.NODE_BIN}:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"),
                    timeoutSeconds = timeoutSeconds,
                    onLine = log,
                )
            }

        /** Downloads to a temp file, verifies SHA-256/size and deletes on mismatch. */
        private fun download(url: String, dest: File, sha256: String, minBytes: Long): ReaStepResult? {
            return runCatching {
                val temp = File(dest.parentFile, dest.name + ".part")
                val digest = MessageDigest.getInstance("SHA-256")
                val request = Request.Builder().url(url).header("User-Agent", "InfinityCode-REA/1.0").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code} for $url")
                    val body = response.body ?: error("Empty body for $url")
                    temp.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                            }
                        }
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                val verdict = ReaFileSafety.verifyAndDelete(sha256, actual) { temp.delete() }
                if (verdict == ReaFileSafety.HashVerdict.MISMATCH) return ReaStepResult.HashMismatch
                if (temp.length() < minBytes) {
                    temp.delete()
                    return ReaStepResult.Failure("Downloaded file is smaller than expected.")
                }
                if (!temp.renameTo(dest)) {
                    temp.delete()
                    return ReaStepResult.Failure("Could not move the download into place.")
                }
                null
            }.getOrElse { error ->
                ReaStepResult.Failure("Download failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }
}