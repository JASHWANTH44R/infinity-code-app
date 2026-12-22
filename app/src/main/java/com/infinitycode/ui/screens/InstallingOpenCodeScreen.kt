package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.StageStatus
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.ui.components.AlpineLogoBadge
import com.infinitycode.ui.components.DebianLogoBadge
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.components.LiveLogConsole
import com.infinitycode.ui.components.OpenCodeLogoBadge
import com.infinitycode.ui.components.StageStatusIcon
import com.infinitycode.ui.components.UbuntuLogoBadge
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.ErrorRedSoft
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen

@Composable
fun InstallingOpenCodeScreen(
    selectedDistro: LinuxDistro,
    persistedState: PersistedInstallState,
    sessionState: InstallSessionUiState,
    onStartOpenCodeInstall: () -> Unit,
    onCancel: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenCodeComplete: () -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val accentColor = if (isDark) MaterialTheme.colorScheme.primary else InfinityIndigo
    val pillBg = if (isDark) MaterialTheme.colorScheme.surface.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.85f)
    val barTrackTint = if (isDark) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFE2E8F0)

    var showTroubleshooting by remember { mutableStateOf(false) }
    var startedOnce by remember { mutableStateOf(false) }
    val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (!persistedState.openCodeInstalled && !sessionState.isOpenCodeInstalling && sessionState.openCodeError == null && !startedOnce) {
            startedOnce = true
            onStartOpenCodeInstall()
        }
    }

    val allDone = sessionState.openCodeStages.isNotEmpty() &&
        sessionState.openCodeStages.all { it.status == StageStatus.DONE }
    LaunchedEffect(
        persistedState.openCodeInstalled,
        allDone,
        sessionState.isOpenCodeInstalling,
        sessionState.openCodeError,
    ) {
        if (persistedState.openCodeInstalled && allDone && !sessionState.isOpenCodeInstalling && sessionState.openCodeError == null) {
            onOpenCodeComplete()
        }
    }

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
                onHelp = { showTroubleshooting = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    OpenCodeLogoBadge(size = 64.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.installing_opencode_title),
                            style = MaterialTheme.typography.displayMedium,
                            color = primaryInk,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.installing_opencode_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = mutedInk,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                // Show ONLY the chosen distro badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(pillBg)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    when (selectedDistro) {
                        LinuxDistro.UBUNTU_24_04 -> UbuntuLogoBadge(size = 20.dp)
                        LinuxDistro.DEBIAN_13 -> DebianLogoBadge(size = 20.dp)
                        else -> AlpineLogoBadge(size = 20.dp)
                    }
                    Text(
                        text = "Inside ${persistedState.linuxPrettyName.ifBlank { "${selectedDistro.displayName} ${selectedDistro.versionLabel}" }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = primaryInk,
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 9 real OpenCode setup stages (NO fake 72%, NO desktop integration line)
                InfinityGlassCard(
                    modifier = Modifier.testTag("opencode_stages_card"),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    sessionState.openCodeStages.forEach { stage ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            StageStatusIcon(stage.status)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stage.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = primaryInk,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (stage.measuredFraction != null) {
                                        Text(
                                            text = "${(stage.measuredFraction * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (stage.status == StageStatus.DONE) SuccessGreen else accentColor,
                                        )
                                    }
                                }
                                if (stage.detail.isNotBlank()) {
                                    Text(
                                        text = stage.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (stage.status == StageStatus.FAILED) MaterialTheme.colorScheme.error else mutedInk,
                                        maxLines = 3,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                }
                                if (stage.measuredFraction != null) {
                                    Spacer(modifier = Modifier.height(5.dp))
                                    LinearProgressIndicator(
                                        progress = { stage.measuredFraction },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(50)),
                                        color = accentColor,
                                        trackColor = barTrackTint,
                                    )
                                }
                            }
                        }
                    }
                }

                if (sessionState.openCodeError != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = if (isDark) MaterialTheme.colorScheme.errorContainer else ErrorRedSoft,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("opencode_error_card"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "OpenCode Setup Failed (Linux Preserved)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = sessionState.openCodeError.take(280),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDark) MaterialTheme.colorScheme.onErrorContainer else DeepNavyInk,
                                maxLines = 6,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onStartOpenCodeInstall,
                                    modifier = Modifier.testTag("opencode_retry_only_button"),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Retry OpenCode Only")
                                }
                                OutlinedButton(
                                    onClick = { showTroubleshooting = true },
                                    modifier = Modifier.testTag("opencode_troubleshooting_button"),
                                ) {
                                    Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Troubleshoot")
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                LiveLogConsole(logs = logs, maxHeightDp = 190)

                Spacer(modifier = Modifier.height(16.dp))

                // NO "Continue" button while installing! Only Cancel while running.
                if (sessionState.isOpenCodeInstalling) {
                    InfinityGradientButton(
                        text = stringResource(R.string.cancel_installation),
                        onClick = onCancel,
                        leadingIcon = Icons.Rounded.Stop,
                        testTagName = "cancel_opencode_install_button",
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showTroubleshooting) {
        AlertDialog(
            onDismissRequest = { showTroubleshooting = false },
            title = { Text("OpenCode Troubleshooting") },
            text = {
                Text(
                    "Your Linux rootfs stays intact if OpenCode fails, so retrying only re-runs OpenCode setup.\n\n" +
                        "Common fixes:\n" +
                        "• Verify stable internet access to github.com and opencode.ai.\n" +
                        "• Ensure at least 500 MB free internal storage.\n" +
                        "• If PRoot fails on your kernel/OEM, open Milestone 0 Diagnostics to capture exact process output."
                )
            },
            confirmButton = {
                TextButton(onClick = { showTroubleshooting = false }) { Text("Close") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showTroubleshooting = false
                        onOpenDiagnostics()
                    }
                ) { Text("Run Diagnostics") }
            },
        )
    }
}
