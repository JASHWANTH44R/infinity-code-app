package com.infinitycode.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.diagnostics.FloatingDiagnosticsController
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LogEntry
import com.infinitycode.model.StageStatus
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.StartupDiagnosticsSnapshot
import com.infinitycode.service.StartupDiagnosticsStore
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.components.LiveLogConsole
import com.infinitycode.ui.components.StageStatusIcon
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.ErrorRedSoft
import com.infinitycode.ui.theme.JetBrainsMonoFamily
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DiagnosticsScreen(
    preflight: DevicePreflight,
    sessionState: InstallSessionUiState,
    onRunAllSteps: () -> Unit,
    onStop: () -> Unit,
    onProbeHealthNow: () -> Unit,
    onBuildMarkdownReport: () -> String,
    onBack: () -> Unit,
    telemetrySnapshot: StartupDiagnosticsSnapshot? = null,
    logsOverride: List<LogEntry>? = null,
    onRefreshExitInfo: () -> Unit = {},
    onLaunchOverlayPermissionSettings: (() -> Unit)? = null,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val errorBg = if (isDark) MaterialTheme.colorScheme.errorContainer else ErrorRedSoft
    val errorTextColor = MaterialTheme.colorScheme.error

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showHelp by remember { mutableStateOf(false) }
    var showOverlayRationale by remember { mutableStateOf(false) }
    var awaitingOverlayPermissionReturn by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    val liveTelemetry by StartupDiagnosticsStore.state.collectAsStateWithLifecycle()
    val liveLogs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()
    val overlayState by FloatingDiagnosticsController.uiState.collectAsStateWithLifecycle()
    val telemetry = telemetrySnapshot ?: liveTelemetry
    val logs = logsOverride ?: liveLogs
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    LaunchedEffect(Unit) {
        FloatingDiagnosticsController.refreshPermissionState(context)
        if (telemetrySnapshot == null && telemetry.lastExitInfo == null) {
            onRefreshExitInfo()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = FloatingDiagnosticsController.refreshPermissionState(context)
                if (awaitingOverlayPermissionReturn) {
                    awaitingOverlayPermissionReturn = false
                    if (granted) {
                        FloatingDiagnosticsController.enable(context)
                    } else {
                        FloatingDiagnosticsController.recordPermissionDenied()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showOverlayRationale) {
        AlertDialog(
            onDismissRequest = {
                showOverlayRationale = false
                FloatingDiagnosticsController.recordPermissionDenied()
            },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text("Allow Floating Diagnostics Overlay?") },
            text = {
                Text(
                    text = "Android's \"Display over other apps\" permission lets Infinity Code show a small, draggable diagnostics pill above the UI.\n\n" +
                        "• Shows live OpenCode health & startup elapsed time, process memory, active/recent HTTP method + path + duration (no bodies or secrets), and last exit reason.\n" +
                        "• Collapsible to a small status dot, dismissible anytime, and never blocks taps outside the pill.\n" +
                        "• Resets to OFF automatically after app restart or device reboot.",
                    modifier = Modifier.testTag("overlay_permission_rationale_dialog"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOverlayRationale = false
                        awaitingOverlayPermissionReturn = true
                        if (onLaunchOverlayPermissionSettings != null) {
                            onLaunchOverlayPermissionSettings()
                        } else {
                            val opened = runCatching {
                                context.startActivity(
                                    FloatingDiagnosticsController.buildOverlayPermissionIntent(context)
                                )
                            }.isSuccess
                            if (!opened) {
                                awaitingOverlayPermissionReturn = false
                                FloatingDiagnosticsController.recordPermissionDenied()
                            }
                        }
                    },
                    modifier = Modifier.testTag("overlay_permission_grant_button"),
                ) {
                    Text("Open Android Settings")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showOverlayRationale = false
                        FloatingDiagnosticsController.recordPermissionDenied()
                    },
                    modifier = Modifier.testTag("overlay_permission_cancel_button"),
                ) {
                    Text("Not now")
                }
            },
        )
    }

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter),
        ) {
            InfinityTopHeader(
                onBack = onBack,
                onHelp = { showHelp = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Runtime & Feasibility Diagnostics",
                    style = MaterialTheme.typography.displayMedium,
                    color = primaryInk,
                )
                Text(
                    text = "Startup timeline, Android process exit reason (ApplicationExitInfo), memory snapshot, and real PRoot + OpenCode checks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedInk,
                )

                // Device Identity Banner
                InfinityGlassCard(contentPadding = PaddingValues(14.dp)) {
                    Text(
                        text = "${preflight.deviceModel} • Android ${preflight.androidVersion} (API ${preflight.sdkInt})",
                        style = MaterialTheme.typography.titleSmall,
                        color = primaryInk,
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "ABIs: ${preflight.supportedAbis.joinToString()} • targetSdk=${context.applicationInfo.targetSdkVersion}",
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                    )
                    Text(
                        text = "nativeLibraryDir: ${preflight.prootBinaryPath}",
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                    )
                }

                // Floating Diagnostics Overlay Card (session-only, never persists across reboot)
                InfinityGlassCard(
                    modifier = Modifier.testTag("floating_diagnostics_card"),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Show floating diagnostics",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = primaryInk,
                            )
                            Text(
                                text = "Small draggable pill showing live OpenCode health, memory, HTTP method/path/timing (no bodies or secrets), and last exit reason. Resets to off after reboot.",
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedInk,
                            )
                        }
                        Switch(
                            checked = overlayState.isEnabled,
                            onCheckedChange = { enableRequested ->
                                if (!enableRequested) {
                                    FloatingDiagnosticsController.dismiss()
                                } else if (FloatingDiagnosticsController.hasOverlayPermission(context)) {
                                    FloatingDiagnosticsController.enable(context)
                                } else {
                                    showOverlayRationale = true
                                }
                            },
                            modifier = Modifier.testTag("floating_diagnostics_toggle"),
                        )
                    }

                    if (overlayState.isEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { FloatingDiagnosticsController.toggleCollapsed() },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("floating_diagnostics_collapse_button"),
                            ) {
                                Text(if (overlayState.isCollapsed) "Expand card" else "Collapse to dot")
                            }
                            OutlinedButton(
                                onClick = { FloatingDiagnosticsController.dismiss() },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("floating_diagnostics_dismiss_button"),
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }

                    overlayState.permissionDeniedMessage?.let { deniedMsg ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = errorBg,
                            border = BorderStroke(1.dp, errorTextColor.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("overlay_permission_denied_notice"),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = deniedMsg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = errorTextColor,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { FloatingDiagnosticsController.clearPermissionMessage() }) {
                                    Text("OK")
                                }
                            }
                        }
                    }
                }

                // Process Exit Reason, Memory & StrictMode Card
                InfinityGlassCard(
                    modifier = Modifier.testTag("process_exit_diagnostics_card"),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Last Process Exit & Memory",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryInk,
                        )
                        OutlinedButton(
                            onClick = {
                                val text = StartupDiagnosticsStore.formatFullDiagnosticsText(telemetry)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Startup & Exit Diagnostics", text))
                                Toast.makeText(context, "Startup diagnostics copied", Toast.LENGTH_SHORT).show()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("copy_startup_diagnostics_button"),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Copy", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    val exitInfo = telemetry.lastExitInfo
                    if (exitInfo == null) {
                        Text(
                            text = "Exit history not loaded yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    } else {
                        val isAlert = exitInfo.isLowMemoryKill || exitInfo.isAnr || exitInfo.isCrash
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = if (isAlert) errorBg else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                if (isAlert) errorTextColor.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Last Exit: ${exitInfo.reasonLabel}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isAlert) errorTextColor else primaryInk,
                                )
                                Text(
                                    text = exitInfo.summaryMessage,
                                    fontFamily = JetBrainsMonoFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = primaryInk,
                                )
                                if (exitInfo.isLowMemoryKill) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Column(
                                        modifier = Modifier.testTag("low_memory_kill_warning"),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.WarningAmber,
                                                contentDescription = null,
                                                tint = WarningAmber,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "Android terminated the previous session due to low RAM.",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = errorTextColor,
                                            )
                                        }
                                        StartupDiagnosticsStore.LOW_MEMORY_SUGGESTIONS.forEach { tip ->
                                            Text(
                                                text = "• $tip",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = primaryInk,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    telemetry.lastMemorySnapshot?.let { mem ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = mem.formatSummary(),
                            fontFamily = JetBrainsMonoFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryInk,
                        )
                    }

                    if (telemetry.strictModeViolations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "StrictMode main-thread alerts (${telemetry.strictModeViolations.size}):",
                            style = MaterialTheme.typography.labelMedium,
                            color = WarningAmber,
                            fontWeight = FontWeight.SemiBold,
                        )
                        telemetry.strictModeViolations.takeLast(5).forEach { entry ->
                            Text(
                                text = entry,
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedInk,
                            )
                        }
                    }
                }

                // Startup Timeline Card
                InfinityGlassCard(
                    modifier = Modifier.testTag("startup_timeline_card"),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    val totalMs = telemetry.totalStartupDurationMs
                    Text(
                        text = buildString {
                            append("Startup Timeline (Attempt #${telemetry.attemptId})")
                            if (totalMs != null) append(" · ${totalMs}ms")
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryInk,
                    )
                    if (telemetry.attemptTrigger.isNotBlank()) {
                        Text(
                            text = "Trigger: ${telemetry.attemptTrigger}",
                            style = MaterialTheme.typography.labelSmall,
                            color = mutedInk,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    if (telemetry.timeline.isEmpty()) {
                        Text(
                            text = "No OpenCode startup stages recorded in this session yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    } else {
                        telemetry.timeline.forEach { entry ->
                            val ts = timeFormatter.format(Date(entry.wallTimestampMs))
                            val detailSuffix = if (entry.detail.isNotBlank()) " — ${entry.detail}" else ""
                            Text(
                                text = "$ts | +${entry.elapsedFromLaunchMs}ms (Δ+${entry.deltaMs}ms) | ${entry.stage.label}$detailSuffix",
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (entry.stage.key == "failed") errorTextColor else primaryInk,
                            )
                        }
                    }
                }

                // Action Controls
                if (!sessionState.isDiagnosticsRunning) {
                    InfinityGradientButton(
                        text = "Run Feasibility Spike (Steps 1–8)",
                        onClick = onRunAllSteps,
                        leadingIcon = Icons.Rounded.PlayArrow,
                        testTagName = "run_diagnostics_button",
                    )
                } else {
                    InfinityGradientButton(
                        text = "Stop Active Step",
                        onClick = onStop,
                        leadingIcon = Icons.Rounded.Stop,
                        testTagName = "stop_diagnostics_button",
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onProbeHealthNow,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("diag_probe_health_button"),
                    ) {
                        Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Probe 127.0.0.1")
                    }
                    OutlinedButton(
                        onClick = {
                            val md = onBuildMarkdownReport()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Feasibility Report", md))
                            Toast.makeText(context, "Markdown feasibility report copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("copy_feasibility_report_button"),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Copy Report")
                    }
                }

                // Row per step (Steps 1-8)
                sessionState.diagnosticSteps.forEach { step ->
                    InfinityGlassCard(
                        modifier = Modifier.testTag("diag_step_${step.number}"),
                        selected = step.status == StageStatus.RUNNING,
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            StageStatusIcon(step.status)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${step.number}. ${step.title}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = primaryInk,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (step.durationMs != null) {
                                        Text(
                                            text = "${step.durationMs}ms",
                                            fontFamily = JetBrainsMonoFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (step.status == StageStatus.DONE) SuccessGreen else mutedInk,
                                        )
                                    }
                                }
                                Text(
                                    text = step.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = mutedInk,
                                )
                                if (step.output.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = step.output,
                                        fontFamily = JetBrainsMonoFamily,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = primaryInk,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                if (step.error != null) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Surface(
                                        shape = MaterialTheme.shapes.extraSmall,
                                        color = errorBg,
                                        border = BorderStroke(1.dp, errorTextColor.copy(alpha = 0.4f)),
                                    ) {
                                        Text(
                                            text = step.error,
                                            fontFamily = JetBrainsMonoFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = errorTextColor,
                                            modifier = Modifier.padding(8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                LiveLogConsole(logs = logs, maxHeightDp = 220)
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Runtime & Feasibility Diagnostics") },
            text = {
                Text(
                    "Shows Android's last ApplicationExitInfo record, startup stage timestamps, post-startup RAM/PSS usage, StrictMode alerts, and real PRoot/OpenCode step checks.\n\n" +
                        "After Step 8 passes, background the app for 10 minutes, return, and tap 'Probe 127.0.0.1' to confirm the loopback server survived."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) { Text("Close") }
            },
        )
    }
}
