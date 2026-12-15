package com.infinitycode.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import com.infinitycode.security.LogRedactor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class StartupStage(val key: String, val label: String) {
    APP_LAUNCH("app_launch", "App Launch"),
    SERVICE_START("service_start", "Service Start"),
    PROOT_READY("proot_ready", "PRoot & Config Ready"),
    PROCESS_SPAWNED("process_spawned", "Process Spawned"),
    FIRST_STDOUT_LINE("first_stdout_line", "First stdout Line"),
    FIRST_HTTP_RESPONSE("first_http_response", "First HTTP Response"),
    HEALTHY("healthy", "Healthy"),
    FAILED("failed", "Failed"),
}

data class StartupTimelineEntry(
    val stage: StartupStage,
    val wallTimestampMs: Long,
    val elapsedFromLaunchMs: Long,
    val elapsedInAttemptMs: Long,
    val deltaMs: Long,
    val detail: String = "",
)

data class ProcessExitSummary(
    val supportedOnDevice: Boolean = true,
    val reasonCode: Int = -1,
    val reasonLabel: String = "No previous exit recorded",
    val status: Int = 0,
    val importanceLabel: String = "",
    val timestampMs: Long = 0L,
    val pssKb: Long = 0L,
    val rssKb: Long = 0L,
    val description: String = "",
    val isLowMemoryKill: Boolean = false,
    val isAnr: Boolean = false,
    val isCrash: Boolean = false,
    val summaryMessage: String = "",
)

data class MemoryUsageSnapshot(
    val capturedAtMs: Long,
    val availSystemMb: Long,
    val totalSystemMb: Long,
    val systemLowMemory: Boolean,
    val appTotalPssMb: Long,
    val appNativePssMb: Long,
    val appDalvikPssMb: Long,
    val javaHeapUsedMb: Long,
    val javaHeapMaxMb: Long,
) {
    fun formatSummary(): String =
        "Device RAM: ${availSystemMb}MB free / ${totalSystemMb}MB total" +
            (if (systemLowMemory) " [LOW MEMORY]" else "") +
            " · App PSS: ${appTotalPssMb}MB (native ${appNativePssMb}MB, ART ${appDalvikPssMb}MB)" +
            " · JVM Heap: ${javaHeapUsedMb}/${javaHeapMaxMb}MB"
}

data class StartupDiagnosticsSnapshot(
    val attemptId: Int = 0,
    val attemptTrigger: String = "",
    val appLaunchWallMs: Long = System.currentTimeMillis(),
    val timeline: List<StartupTimelineEntry> = emptyList(),
    val lastExitInfo: ProcessExitSummary? = null,
    val lastMemorySnapshot: MemoryUsageSnapshot? = null,
    val strictModeViolations: List<String> = emptyList(),
    val lastHealthCheckWallMs: Long = 0L,
) {
    val totalStartupDurationMs: Long?
        get() {
            val start = timeline.firstOrNull { it.stage == StartupStage.SERVICE_START }?.elapsedFromLaunchMs
                ?: timeline.firstOrNull()?.elapsedFromLaunchMs
                ?: return null
            val end = timeline.lastOrNull { it.stage == StartupStage.HEALTHY }?.elapsedFromLaunchMs
                ?: return null
            return (end - start).coerceAtLeast(0L)
        }
}

/**
 * Collects redacted process-level startup telemetry, Android 11+ ApplicationExitInfo,
 * post-startup memory snapshots, and StrictMode debug violations off the Compose root state.
 */
object StartupDiagnosticsStore {

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var appLaunchWallMs: Long = System.currentTimeMillis()

    @Volatile
    private var appLaunchElapsedMs: Long = safeElapsedRealtime()

    @Volatile
    private var attemptStartElapsedMs: Long = appLaunchElapsedMs

    @Volatile
    private var lastStageElapsedMs: Long = appLaunchElapsedMs

    private var currentAttemptId: Int = 0
    private val recordedStagesInAttempt = mutableSetOf<StartupStage>()
    private val timelineEntries = mutableListOf<StartupTimelineEntry>()
    private val strictViolations = mutableListOf<String>()

    private val _state = MutableStateFlow(StartupDiagnosticsSnapshot(appLaunchWallMs = appLaunchWallMs))
    val state: StateFlow<StartupDiagnosticsSnapshot> = _state.asStateFlow()

    private fun safeElapsedRealtime(): Long =
        runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }

    fun markAppLaunch(
        wallMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = safeElapsedRealtime(),
    ) {
        synchronized(lock) {
            appLaunchWallMs = wallMs
            appLaunchElapsedMs = elapsedMs
            attemptStartElapsedMs = elapsedMs
            lastStageElapsedMs = elapsedMs
            if (timelineEntries.none { it.stage == StartupStage.APP_LAUNCH }) {
                timelineEntries.clear()
                timelineEntries.add(
                    StartupTimelineEntry(
                        stage = StartupStage.APP_LAUNCH,
                        wallTimestampMs = wallMs,
                        elapsedFromLaunchMs = 0L,
                        elapsedInAttemptMs = 0L,
                        deltaMs = 0L,
                        detail = "Application created",
                    )
                )
            }
            _state.update {
                it.copy(
                    appLaunchWallMs = appLaunchWallMs,
                    timeline = timelineEntries.toList(),
                )
            }
        }
    }

    fun beginStartupAttempt(trigger: String, detail: String = "") {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = safeElapsedRealtime()
        val safeTrigger = LogRedactor.redact(trigger)
        val safeDetail = LogRedactor.redact(detail)
        synchronized(lock) {
            currentAttemptId += 1
            attemptStartElapsedMs = nowElapsed
            recordedStagesInAttempt.clear()
            val launchEntry = StartupTimelineEntry(
                stage = StartupStage.APP_LAUNCH,
                wallTimestampMs = appLaunchWallMs,
                elapsedFromLaunchMs = 0L,
                elapsedInAttemptMs = 0L,
                deltaMs = 0L,
                detail = "Process launch",
            )
            val serviceEntry = StartupTimelineEntry(
                stage = StartupStage.SERVICE_START,
                wallTimestampMs = nowWall,
                elapsedFromLaunchMs = (nowElapsed - appLaunchElapsedMs).coerceAtLeast(0L),
                elapsedInAttemptMs = 0L,
                deltaMs = (nowElapsed - appLaunchElapsedMs).coerceAtLeast(0L),
                detail = safeDetail.ifBlank { safeTrigger },
            )
            recordedStagesInAttempt.add(StartupStage.APP_LAUNCH)
            recordedStagesInAttempt.add(StartupStage.SERVICE_START)
            lastStageElapsedMs = nowElapsed
            timelineEntries.clear()
            timelineEntries.add(launchEntry)
            timelineEntries.add(serviceEntry)
            _state.update {
                it.copy(
                    attemptId = currentAttemptId,
                    attemptTrigger = safeTrigger,
                    appLaunchWallMs = appLaunchWallMs,
                    timeline = timelineEntries.toList(),
                )
            }
        }
    }

    fun hasRecordedStage(stage: StartupStage): Boolean = synchronized(lock) {
        stage in recordedStagesInAttempt
    }

    fun markStageOnce(stage: StartupStage, detail: String = "") {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = safeElapsedRealtime()
        val redacted = LogRedactor.redact(detail)
        synchronized(lock) {
            if (currentAttemptId == 0) {
                currentAttemptId = 1
                attemptStartElapsedMs = appLaunchElapsedMs
                if (timelineEntries.none { it.stage == StartupStage.APP_LAUNCH }) {
                    timelineEntries.add(
                        StartupTimelineEntry(
                            stage = StartupStage.APP_LAUNCH,
                            wallTimestampMs = appLaunchWallMs,
                            elapsedFromLaunchMs = 0L,
                            elapsedInAttemptMs = 0L,
                            deltaMs = 0L,
                            detail = "Process launch",
                        )
                    )
                }
            }
            if (!recordedStagesInAttempt.add(stage)) return
            val delta = (nowElapsed - lastStageElapsedMs).coerceAtLeast(0L)
            lastStageElapsedMs = nowElapsed
            timelineEntries.add(
                StartupTimelineEntry(
                    stage = stage,
                    wallTimestampMs = nowWall,
                    elapsedFromLaunchMs = (nowElapsed - appLaunchElapsedMs).coerceAtLeast(0L),
                    elapsedInAttemptMs = (nowElapsed - attemptStartElapsedMs).coerceAtLeast(0L),
                    deltaMs = delta,
                    detail = redacted,
                )
            )
            _state.update {
                it.copy(
                    attemptId = currentAttemptId,
                    timeline = timelineEntries.toList(),
                )
            }
        }
    }

    fun markHealthCheckTimestamp(wallMs: Long = System.currentTimeMillis()) {
        _state.update { it.copy(lastHealthCheckWallMs = wallMs) }
    }

    fun recordStrictModeViolation(kind: String, rawSummary: String) {
        val clean = LogRedactor.redact(rawSummary).replace('\n', ' ').take(220)
        val line = "${timeFormat.format(Date())} [$kind] $clean"
        synchronized(lock) {
            strictViolations.add(line)
            while (strictViolations.size > 20) {
                strictViolations.removeAt(0)
            }
            _state.update { it.copy(strictModeViolations = strictViolations.toList()) }
        }
    }

    /**
     * Queries Android 11+ (API 30+) historical process exit records off the main thread.
     * Should always be called from a background dispatcher.
     */
    fun recordLastProcessExitInfo(context: Context): ProcessExitSummary {
        val summary = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            ProcessExitSummary(
                supportedOnDevice = false,
                reasonLabel = "Unavailable (Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT})",
                summaryMessage = "Process exit history (ApplicationExitInfo) requires Android 11+ (API 30+).",
            )
        } else {
            runCatching {
                val am = context.getSystemService(ActivityManager::class.java)
                val history = am?.getHistoricalProcessExitReasons(context.packageName, 0, 5).orEmpty()
                val latest = history.firstOrNull()
                if (latest == null) {
                    ProcessExitSummary(
                        supportedOnDevice = true,
                        reasonLabel = "No prior abnormal exit recorded",
                        summaryMessage = "Fresh install or Android has no prior process exit entries yet.",
                    )
                } else {
                    mapExitInfo(
                        reasonCode = latest.reason,
                        status = latest.status,
                        importance = latest.importance,
                        timestampMs = latest.timestamp,
                        pssKb = latest.pss,
                        rssKb = latest.rss,
                        rawDescription = latest.description,
                    )
                }
            }.getOrElse { err ->
                ProcessExitSummary(
                    supportedOnDevice = true,
                    reasonLabel = "Query error",
                    summaryMessage = LogRedactor.redact(err.message ?: err.javaClass.simpleName),
                )
            }
        }
        _state.update { it.copy(lastExitInfo = summary) }
        return summary
    }

    internal fun setExitInfoForTesting(summary: ProcessExitSummary) {
        _state.update { it.copy(lastExitInfo = summary) }
    }

    fun mapExitInfo(
        reasonCode: Int,
        status: Int,
        importance: Int,
        timestampMs: Long,
        pssKb: Long,
        rssKb: Long,
        rawDescription: String?,
    ): ProcessExitSummary {
        val redactedDesc = LogRedactor.redact(rawDescription.orEmpty()).trim()
        val isLmk = reasonCode == ApplicationExitInfo.REASON_LOW_MEMORY ||
            reasonCode == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ||
            (reasonCode == ApplicationExitInfo.REASON_SIGNALED &&
                redactedDesc.contains("lmk", ignoreCase = true))
        val isAnr = reasonCode == ApplicationExitInfo.REASON_ANR
        val isCrash = reasonCode == ApplicationExitInfo.REASON_CRASH ||
            reasonCode == ApplicationExitInfo.REASON_CRASH_NATIVE ||
            reasonCode == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE

        val reasonLabel = when (reasonCode) {
            ApplicationExitInfo.REASON_ANR -> "ANR (App Not Responding)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (Killed due to low RAM)"
            ApplicationExitInfo.REASON_CRASH -> "CRASH (Unhandled Java/Kotlin exception)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (Native signal/abort)"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (Killed by OS signal $status)"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE (CPU/RAM kill)"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED (Closed/force-stopped by user)"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF (Normal exit)"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_FREEZER -> "FREEZER (App cached/frozen kill)"
            else -> "OTHER (code=$reasonCode, status=$status)"
        }

        val importanceLabel = when (importance) {
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "FOREGROUND"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "FOREGROUND_SERVICE"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "VISIBLE"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "PERCEPTIBLE"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "SERVICE"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "CACHED"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE -> "GONE"
            else -> "importance=$importance"
        }

        val msg = buildString {
            append(reasonLabel)
            if (timestampMs > 0L) append(" at ${timeFormat.format(Date(timestampMs))}")
            append(" · $importanceLabel")
            if (rssKb > 0L || pssKb > 0L) {
                append(" · PSS ${pssKb / 1024}MB / RSS ${rssKb / 1024}MB")
            }
            if (redactedDesc.isNotBlank()) {
                append(" · $redactedDesc")
            }
        }

        return ProcessExitSummary(
            supportedOnDevice = true,
            reasonCode = reasonCode,
            reasonLabel = reasonLabel,
            status = status,
            importanceLabel = importanceLabel,
            timestampMs = timestampMs,
            pssKb = pssKb,
            rssKb = rssKb,
            description = redactedDesc,
            isLowMemoryKill = isLmk,
            isAnr = isAnr,
            isCrash = isCrash,
            summaryMessage = msg,
        )
    }

    fun capturePostStartupMemory(context: Context): MemoryUsageSnapshot {
        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val dbg = Debug.MemoryInfo()
        Debug.getMemoryInfo(dbg)

        val rt = Runtime.getRuntime()
        val heapUsedMb = ((rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)) / (1024L * 1024L)
        val heapMaxMb = rt.maxMemory() / (1024L * 1024L)

        val snapshot = MemoryUsageSnapshot(
            capturedAtMs = System.currentTimeMillis(),
            availSystemMb = memInfo.availMem / (1024L * 1024L),
            totalSystemMb = memInfo.totalMem / (1024L * 1024L),
            systemLowMemory = memInfo.lowMemory,
            appTotalPssMb = (dbg.totalPss / 1024).toLong(),
            appNativePssMb = (dbg.nativePss / 1024).toLong(),
            appDalvikPssMb = (dbg.dalvikPss / 1024).toLong(),
            javaHeapUsedMb = heapUsedMb,
            javaHeapMaxMb = heapMaxMb,
        )
        _state.update { it.copy(lastMemorySnapshot = snapshot) }
        return snapshot
    }

    val LOW_MEMORY_SUGGESTIONS: List<String> = listOf(
        "Close unused background apps before starting OpenCode.",
        "Switch Linux distribution from Ubuntu to Alpine Linux (uses less RAM and disk).",
        "Disable battery/RAM background restrictions for Infinity Code in Android Settings.",
        "Avoid running parallel package installs or builds inside Terminal while OpenCode is starting.",
    )

    fun formatFullDiagnosticsText(snapshot: StartupDiagnosticsSnapshot = _state.value): String = buildString {
        appendLine("=== Infinity Code Startup & Exit Diagnostics (Redacted) ===")
        appendLine("Attempt #${snapshot.attemptId} (${snapshot.attemptTrigger.ifBlank { "none yet" }})")
        snapshot.totalStartupDurationMs?.let { appendLine("Total OpenCode startup duration: ${it}ms (${it / 1000.0}s)") }
        appendLine()

        appendLine("[Last Process Exit Info]")
        val exit = snapshot.lastExitInfo
        if (exit == null) {
            appendLine("Not queried yet.")
        } else {
            appendLine(exit.summaryMessage)
            if (exit.isLowMemoryKill) {
                appendLine("Low-Memory Guidance:")
                LOW_MEMORY_SUGGESTIONS.forEach { appendLine("- $it") }
            }
        }
        appendLine()

        appendLine("[Memory Snapshot]")
        appendLine(snapshot.lastMemorySnapshot?.formatSummary() ?: "No post-startup memory snapshot yet.")
        appendLine()

        appendLine("[Startup Timeline]")
        if (snapshot.timeline.isEmpty()) {
            appendLine("No startup timeline events recorded yet.")
        } else {
            snapshot.timeline.forEach { e ->
                val ts = timeFormat.format(Date(e.wallTimestampMs))
                val detailPart = if (e.detail.isNotBlank()) " — ${e.detail}" else ""
                appendLine("$ts | +${e.elapsedFromLaunchMs}ms (Δ+${e.deltaMs}ms) | ${e.stage.key}$detailPart")
            }
        }
        appendLine()

        appendLine("[StrictMode Main-Thread Violations (Debug)]")
        if (snapshot.strictModeViolations.isEmpty()) {
            appendLine("None recorded.")
        } else {
            snapshot.strictModeViolations.forEach { appendLine(it) }
        }
    }.let { LogRedactor.redact(it) }
}
