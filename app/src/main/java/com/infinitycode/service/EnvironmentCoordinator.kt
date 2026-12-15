package com.infinitycode.service

import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxStage
import com.infinitycode.model.LogEntry
import com.infinitycode.model.OpenCodeStage
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.model.StageStatus
import com.infinitycode.model.defaultDiagnosticSteps
import com.infinitycode.model.defaultLinuxStages
import com.infinitycode.model.defaultOpenCodeStages
import com.infinitycode.security.LogRedactor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Process-scoped state holder bridged between [LinuxEnvironmentService] and Compose UI.
 *
 * Key design invariants:
 * - [logsFlow] is decoupled from [sessionState] and updated on a 250ms batch cadence so heavy
 *   stdout output never forces root Compose recompositions.
 * - [runtimeHealthFlow] emits only when [RuntimeHealthState] structurally changes.
 * - All log exports and excerpts scrub secrets via [LogRedactor].
 */
object EnvironmentCoordinator {

    private const val MAX_LOG_LINES = 600
    internal const val LOG_BATCH_INTERVAL_MS = 250L

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val logScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logLock = Any()
    private val retainedLogs = ArrayDeque<LogEntry>(MAX_LOG_LINES)
    private var logsDirty = false
    private var flushJob: Job? = null

    private val _sessionState = MutableStateFlow(InstallSessionUiState())
    val sessionState: StateFlow<InstallSessionUiState> = _sessionState.asStateFlow()

    private val _runtimeHealthFlow = MutableStateFlow(RuntimeHealthState())
    val runtimeHealthFlow: StateFlow<RuntimeHealthState> = _runtimeHealthFlow.asStateFlow()

    private val _logsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logsFlow: StateFlow<List<LogEntry>> = _logsFlow.asStateFlow()

    /** Live session counters for the foreground-service notification. */
    data class RuntimeSessionsState(
        val terminalSessions: Int = 0,
        val chatSessions: Int = 0,
    )

    private val _runtimeSessions = MutableStateFlow(RuntimeSessionsState())
    val runtimeSessions: StateFlow<RuntimeSessionsState> = _runtimeSessions.asStateFlow()

    /** One-shot: close terminal tabs and stop active agent work before the service exits. */
    private val _exitRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val exitRequests: SharedFlow<Unit> = _exitRequests.asSharedFlow()

    fun updateTerminalSessionCount(count: Int) {
        _runtimeSessions.update { it.copy(terminalSessions = count.coerceAtLeast(0)) }
    }

    fun updateChatSessionCount(count: Int) {
        _runtimeSessions.update { it.copy(chatSessions = count.coerceAtLeast(0)) }
    }

    fun requestRuntimeExit() {
        _exitRequests.tryEmit(Unit)
    }

    internal fun resetRuntimeSessionsForTesting() {
        _runtimeSessions.value = RuntimeSessionsState()
    }

    @Volatile
    private var autoStartDispatchedThisProcess: Boolean = false

    fun tryAcquireProcessAutoStart(): Boolean = synchronized(logLock) {
        if (autoStartDispatchedThisProcess) {
            false
        } else {
            autoStartDispatchedThisProcess = true
            true
        }
    }

    fun resetProcessAutoStartForTesting() {
        synchronized(logLock) {
            autoStartDispatchedThisProcess = false
        }
    }

    fun appendLog(tag: String, message: String, isError: Boolean = false) {
        val redacted = LogRedactor.redact(message)
        val ts = synchronized(logLock) { timeFormat.format(Date()) }
        val entry = LogEntry(
            timestamp = ts,
            tag = tag,
            message = redacted,
            isError = isError,
        )
        var scheduleFlush = false
        synchronized(logLock) {
            retainedLogs.addLast(entry)
            while (retainedLogs.size > MAX_LOG_LINES) {
                retainedLogs.removeFirst()
            }
            logsDirty = true
            if (flushJob?.isActive != true) {
                scheduleFlush = true
                flushJob = logScope.launch {
                    delay(LOG_BATCH_INTERVAL_MS)
                    flushLogsNow()
                }
            }
        }
        // Keep parameter used cleanly; background coroutine flushes within 250ms.
        if (scheduleFlush) Unit
    }

    fun flushLogsNow() {
        val snapshot = synchronized(logLock) {
            if (!logsDirty) return
            logsDirty = false
            retainedLogs.toList()
        }
        _logsFlow.value = snapshot
    }

    fun currentLogSnapshot(): List<LogEntry> = synchronized(logLock) {
        retainedLogs.toList()
    }

    fun getRecentServerLogExcerpt(maxLines: Int = 8): String {
        val serverTags = setOf("SERVER", "OPENCODE-SRV", "HEALTH", "WATCHDOG", "RECOVERY", "LIFECYCLE", "OPENCODE")
        val allLogs = currentLogSnapshot()
        val matching = allLogs.filter { it.tag in serverTags }
        val source = if (matching.isNotEmpty()) matching else allLogs
        return source.takeLast(maxLines).joinToString("\n") { "[${it.timestamp}][${it.tag}] ${it.message}" }
    }

    fun exportRedactedLogs(knownSecrets: Collection<String> = emptyList()): String {
        val allLogs = currentLogSnapshot()
        val raw = allLogs.joinToString("\n") { entry ->
            val sev = if (entry.isError) "ERROR" else "INFO"
            "${entry.timestamp} [$sev/${entry.tag}] ${entry.message}"
        }
        return LogRedactor.redact(raw, knownSecrets)
    }

    fun clearLogs() {
        synchronized(logLock) {
            flushJob?.cancel()
            flushJob = null
            retainedLogs.clear()
            logsDirty = false
        }
        _logsFlow.value = emptyList()
    }

    fun resetLinuxInstallState() {
        _sessionState.update {
            it.copy(
                isLinuxInstalling = true,
                linuxStages = defaultLinuxStages(),
                linuxError = null,
                linuxBytesDownloaded = 0L,
                linuxBytesTotal = 0L,
                linuxFilesExtracted = 0,
            )
        }
    }

    fun updateLinuxStage(
        stage: LinuxStage,
        status: StageStatus,
        detail: String = "",
        measuredFraction: Float? = null,
    ) {
        _sessionState.update { state ->
            state.copy(
                linuxStages = state.linuxStages.map { sp ->
                    if (sp.key == stage.name) {
                        sp.copy(status = status, detail = detail, measuredFraction = measuredFraction)
                    } else sp
                }
            )
        }
    }

    fun updateLinuxDownloadBytes(downloaded: Long, total: Long) {
        _sessionState.update {
            it.copy(linuxBytesDownloaded = downloaded, linuxBytesTotal = total)
        }
    }

    fun updateLinuxExtractedCount(count: Int) {
        _sessionState.update { it.copy(linuxFilesExtracted = count) }
    }

    fun finishLinuxInstall(error: String?) {
        _sessionState.update {
            it.copy(
                isLinuxInstalling = false,
                linuxError = error,
            )
        }
    }

    fun resetOpenCodeInstallState() {
        _sessionState.update {
            it.copy(
                isOpenCodeInstalling = true,
                openCodeStages = defaultOpenCodeStages(),
                openCodeError = null,
            )
        }
    }

    fun updateOpenCodeStage(
        stage: OpenCodeStage,
        status: StageStatus,
        detail: String = "",
        measuredFraction: Float? = null,
    ) {
        _sessionState.update { state ->
            state.copy(
                openCodeStages = state.openCodeStages.map { sp ->
                    if (sp.key == stage.name) {
                        sp.copy(status = status, detail = detail, measuredFraction = measuredFraction)
                    } else sp
                }
            )
        }
    }

    fun finishOpenCodeInstall(error: String?) {
        _sessionState.update {
            it.copy(
                isOpenCodeInstalling = false,
                openCodeError = error,
            )
        }
    }

    fun setActiveLinuxJobId(jobId: String?) {
        _sessionState.update { it.copy(activeLinuxJobId = jobId) }
    }

    fun setActiveOpenCodeJobId(jobId: String?) {
        _sessionState.update { it.copy(activeOpenCodeJobId = jobId) }
    }

    fun updateReconciliationState(
        interruptedLinuxStage: String?,
        interruptedOpenCodeStage: String?,
        mismatchMessage: String?,
    ) {
        _sessionState.update {
            it.copy(
                interruptedLinuxStage = interruptedLinuxStage,
                interruptedOpenCodeStage = interruptedOpenCodeStage,
                installMismatchMessage = mismatchMessage,
            )
        }
    }

    fun resetDiagnostics() {
        _sessionState.update {
            it.copy(
                isDiagnosticsRunning = true,
                diagnosticSteps = defaultDiagnosticSteps(),
            )
        }
    }

    fun updateDiagnosticStep(
        stepNumber: Int,
        status: StageStatus,
        output: String = "",
        error: String? = null,
        durationMs: Long? = null,
    ) {
        _sessionState.update { state ->
            state.copy(
                diagnosticSteps = state.diagnosticSteps.map { step ->
                    if (step.number == stepNumber) {
                        step.copy(
                            status = status,
                            output = output.ifEmpty { step.output },
                            error = error,
                            durationMs = durationMs ?: step.durationMs,
                        )
                    } else step
                }
            )
        }
    }

    fun finishDiagnostics() {
        _sessionState.update { it.copy(isDiagnosticsRunning = false) }
    }

    fun updateRuntimeHealth(transform: (RuntimeHealthState) -> RuntimeHealthState) {
        var latestHealth: RuntimeHealthState? = null
        _sessionState.update { state ->
            val updated = transform(state.runtimeHealth)
            latestHealth = updated
            if (updated == state.runtimeHealth) {
                state
            } else {
                state.copy(runtimeHealth = updated)
            }
        }
        latestHealth?.let { updated ->
            if (_runtimeHealthFlow.value != updated) {
                _runtimeHealthFlow.value = updated
            }
        }
    }

    fun updateCatalogCapture(rawCaptureRedacted: String) {
        val redacted = LogRedactor.redact(rawCaptureRedacted)
        _sessionState.update { state ->
            state.copy(
                lastCatalogCapture = redacted,
                lastCatalogCapturedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun buildMarkdownFeasibilityReport(
        deviceModel: String,
        androidVersion: String,
        sdkInt: Int,
        abis: List<String>,
        targetSdk: Int,
    ): String {
        val steps = _sessionState.value.diagnosticSteps
        val allPassed = steps.all { it.status == StageStatus.DONE }
        val anyFailed = steps.any { it.status == StageStatus.FAILED }
        val recommendation = when {
            allPassed -> "GO WITH CHANGES (Distribution: F-Droid / Sideload recommended due to Google Play DCL policy for downloading Linux/OpenCode binaries)"
            anyFailed -> "NO-GO / BLOCKED (Fix failed step before proceeding)"
            else -> "INCOMPLETE (Run all 8 diagnostics steps on a real ARM64 device)"
        }

        return buildString {
            appendLine("# Infinity Code — Milestone 0 Feasibility Report")
            appendLine()
            appendLine("- **Device**: $deviceModel")
            appendLine("- **Android Version**: Android $androidVersion (API $sdkInt)")
            appendLine("- **Supported ABIs**: ${abis.joinToString(", ")}")
            appendLine("- **targetSdk**: $targetSdk")
            appendLine("- **Recommendation**: $recommendation")
            appendLine()
            appendLine("| Step | Check | Status | Duration | Output / Error |")
            appendLine("|------|-------|--------|----------|----------------|")
            for (s in steps) {
                val dur = s.durationMs?.let { "${it}ms" } ?: "-"
                val detail = (s.error ?: s.output).replace("\n", " ").take(180).ifBlank { "-" }
                appendLine("| ${s.number} | ${s.title} | ${s.status.name} | $dur | `$detail` |")
            }
        }
    }
}
