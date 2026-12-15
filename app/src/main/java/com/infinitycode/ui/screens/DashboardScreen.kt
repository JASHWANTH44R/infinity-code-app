package com.infinitycode.ui.screens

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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.components.LiveLogConsole
import com.infinitycode.ui.components.OpenCodeLogoBadge
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfoBlue
import com.infinitycode.ui.theme.InfoBlueSoft
import com.infinitycode.ui.theme.JetBrainsMonoFamily
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.SuccessGreenDarkBg
import com.infinitycode.ui.theme.SuccessGreenDarkText
import com.infinitycode.ui.theme.SuccessGreenSoft
import com.infinitycode.ui.theme.WarningAmber
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(
    persistedState: PersistedInstallState,
    sessionState: InstallSessionUiState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onProbeHealth: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onReinstallOpenCode: () -> Unit,
    onRepairLinux: () -> Unit,
    onUninstallOpenCode: () -> Unit,
    onUninstallLinuxAndReset: () -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val infoBannerBg = if (isDark) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f) else InfoBlueSoft
    val infoIconTint = if (isDark) MaterialTheme.colorScheme.primary else InfoBlue
    val infoTextInk = if (isDark) MaterialTheme.colorScheme.onPrimaryContainer else DeepNavyInk

    var confirmUninstallLinux by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(sessionState.runtimeHealth.serverStartedAtMs) {
        while (sessionState.runtimeHealth.serverStartedAtMs > 0L) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val health = sessionState.runtimeHealth
    val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()
    val uptimeLabel = if (health.serverStartedAtMs > 0L) {
        val totalSec = ((nowMs - health.serverStartedAtMs).coerceAtLeast(0L)) / 1000L
        val mins = totalSec / 60
        val secs = totalSec % 60
        String.format("%02d:%02d", mins, secs)
    } else "00:00"

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter),
        ) {
            InfinityTopHeader(
                onBack = null,
                onHelp = { showHelp = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Dashboard",
                    style = MaterialTheme.typography.displayMedium,
                    color = primaryInk,
                )

                // Milestone 1 Placeholder: Connect a provider prompt
                InfinityGlassCard(
                    modifier = Modifier.testTag("connect_provider_card"),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        OpenCodeLogoBadge(size = 52.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Connect a provider",
                                style = MaterialTheme.typography.titleLarge,
                                color = primaryInk,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Your Linux userspace and OpenCode runtime are verified. Provider API key setup and full IDE workspace arrive in the next milestone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = mutedInk,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = infoBannerBg,
                        border = BorderStroke(1.dp, infoIconTint.copy(alpha = 0.25f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.Hub, contentDescription = null, tint = infoIconTint)
                            Text(
                                text = "Environment: ${persistedState.linuxPrettyName.ifBlank { persistedState.selectedDistro.displayName }} • OpenCode ${persistedState.openCodeVersion.ifBlank { "not verified" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = infoTextInk,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }

                // Real Loopback Server & Foreground Service Control
                InfinityGlassCard(
                    modifier = Modifier.testTag("runtime_control_card"),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "OpenCode Loopback Server",
                            style = MaterialTheme.typography.titleMedium,
                            color = primaryInk,
                        )
                        val alivePillBg = if (isDark) SuccessGreenDarkBg else SuccessGreenSoft
                        val alivePillFg = if (isDark) SuccessGreenDarkText else SuccessGreen
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (health.isServerAlive) alivePillBg else ColorSurfaceNeutral(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = if (health.isServerAlive) alivePillFg else WarningAmber,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (health.isServerAlive) "Alive ($uptimeLabel)" else "Stopped",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (health.isServerAlive) alivePillFg else WarningAmber,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Bound strictly to 127.0.0.1:${health.port} with HTTP Basic Auth inside ForegroundService.",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                    )

                    if (health.lastHealthBody.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "HTTP ${health.lastHttpCode ?: "-"}: ${health.lastHealthBody}",
                            fontFamily = JetBrainsMonoFamily,
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryInk,
                        )
                    } else if (health.lastError != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Last check error: ${health.lastError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!health.isServerAlive) {
                            Button(
                                onClick = onStartServer,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("start_server_button"),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Start Server")
                            }
                        } else {
                            OutlinedButton(
                                onClick = onStopServer,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("stop_server_button"),
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Stop")
                            }
                        }
                        OutlinedButton(
                            onClick = onProbeHealth,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("probe_health_button"),
                        ) {
                            Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Probe Health")
                        }
                    }
                }

                // Milestone 0 Feasibility Diagnostics Launcher
                InfinityGradientButton(
                    text = "Milestone 0 Feasibility Diagnostics",
                    onClick = onOpenDiagnostics,
                    leadingIcon = Icons.Rounded.Science,
                    testTagName = "dashboard_open_diagnostics_button",
                )

                // Component Repair / Reinstall / Uninstall Management
                InfinityGlassCard(
                    modifier = Modifier.testTag("environment_maintenance_card"),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Text(
                        text = "Environment Maintenance",
                        style = MaterialTheme.typography.titleMedium,
                        color = primaryInk,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Repair, reinstall, or uninstall Linux and OpenCode independently.",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedInk,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onReinstallOpenCode,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("reinstall_opencode_button"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Reinstall OpenCode", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onRepairLinux,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("repair_linux_button"),
                        ) {
                            Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Repair Linux", maxLines = 1)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = onUninstallOpenCode,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("uninstall_opencode_button"),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = WarningAmber)
                            Spacer(Modifier.size(4.dp))
                            Text("Uninstall OpenCode", color = WarningAmber)
                        }
                        TextButton(
                            onClick = { confirmUninstallLinux = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("uninstall_linux_button"),
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = ErrorRed)
                            Spacer(Modifier.size(4.dp))
                            Text("Uninstall Linux", color = ErrorRed)
                        }
                    }
                }

                if (logs.isNotEmpty()) {
                    LiveLogConsole(logs = logs, maxHeightDp = 160)
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (confirmUninstallLinux) {
        AlertDialog(
            onDismissRequest = { confirmUninstallLinux = false },
            title = { Text("Uninstall Linux & Reset Setup?") },
            text = {
                Text("This stops the OpenCode server, deletes the extracted Linux rootfs and OpenCode files, and returns to onboarding.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUninstallLinux = false
                        onUninstallLinuxAndReset()
                    }
                ) { Text("Uninstall", color = ErrorRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstallLinux = false }) { Text("Cancel") }
            },
        )
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Infinity Code Dashboard") },
            text = {
                Text(
                    "Use 'Start Server' and 'Probe Health' to test the 10-minute background survival check.\n\n" +
                        "Open 'Milestone 0 Feasibility Diagnostics' to execute the full 8-step verification suite and copy the Markdown report."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelp = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun ColorSurfaceNeutral() = if (LocalInfinityDarkTheme.current) {
    androidx.compose.ui.graphics.Color(0xFF3A280A)
} else {
    androidx.compose.ui.graphics.Color(0xFFFEF3C7)
}
