package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LinuxStage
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
import com.infinitycode.ui.components.StageStatusIcon
import com.infinitycode.ui.components.TuxMascotIllustration
import com.infinitycode.ui.components.UbuntuLogoBadge
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.ErrorRedSoft
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfinityPurple
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen

@Composable
fun InstallingLinuxScreen(
    selectedDistro: LinuxDistro,
    persistedState: PersistedInstallState,
    sessionState: InstallSessionUiState,
    onStartInstall: () -> Unit,
    onCancel: () -> Unit,
    onRepairClean: () -> Unit,
    onBack: () -> Unit,
    onLinuxReadyNavigateNext: () -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val accentColor = if (isDark) MaterialTheme.colorScheme.primary else InfinityIndigo
    val pillBg = if (isDark) MaterialTheme.colorScheme.surface.copy(alpha = 0.88f) else Color.White.copy(alpha = 0.85f)
    val trackTint = if (isDark) MaterialTheme.colorScheme.surfaceVariant else Color.White.copy(alpha = 0.65f)
    val barTrackTint = if (isDark) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFE2E8F0)

    var showHelpDialog by remember { mutableStateOf(false) }
    var startedOnce by remember { mutableStateOf(false) }
    val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (!persistedState.linuxInstalled && !sessionState.isLinuxInstalling && sessionState.linuxError == null && !startedOnce) {
            startedOnce = true
            onStartInstall()
        }
    }

    // Automatically advance to OpenCode installation only when Linux genuinely succeeded.
    val allStagesDone = sessionState.linuxStages.isNotEmpty() &&
        sessionState.linuxStages.all { it.status == StageStatus.DONE }
    LaunchedEffect(
        persistedState.linuxInstalled,
        allStagesDone,
        sessionState.isLinuxInstalling,
        sessionState.linuxError,
    ) {
        if (persistedState.linuxInstalled && allStagesDone && !sessionState.isLinuxInstalling && sessionState.linuxError == null) {
            onLinuxReadyNavigateNext()
        }
    }

    val activeStage = sessionState.linuxStages.firstOrNull { it.status == StageStatus.RUNNING }
    val downloadStage = sessionState.linuxStages.firstOrNull { it.key == LinuxStage.DOWNLOAD.name }
    val measuredDownloadFraction = if (activeStage?.key == LinuxStage.DOWNLOAD.name) {
        downloadStage?.measuredFraction
    } else null

    AtmosphericPastelBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter),
        ) {
            InfinityTopHeader(
                onBack = if (!sessionState.isLinuxInstalling) onBack else null,
                onHelp = { showHelpDialog = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                // Header row with Tux & laptop + title + chosen distro badge ONLY
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TuxMascotIllustration(size = 86.dp, withLaptop = true)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.installing_linux_title),
                            style = MaterialTheme.typography.displayMedium,
                            color = primaryInk,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(pillBg)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            when (selectedDistro) {
                                LinuxDistro.UBUNTU_24_04 -> UbuntuLogoBadge(size = 20.dp)
                                LinuxDistro.DEBIAN_13 -> DebianLogoBadge(size = 20.dp)
                                else -> AlpineLogoBadge(size = 20.dp)
                            }
                            Text(
                                text = "${selectedDistro.displayName} ${selectedDistro.versionLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = primaryInk,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Real status hero: shows exact measured percentage ONLY when truly measured (download bytes),
                // otherwise shows spinner + real stage title & extracted file count.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier.size(92.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (measuredDownloadFraction != null) {
                            CircularProgressIndicator(
                                progress = { measuredDownloadFraction },
                                modifier = Modifier.fillMaxSize(),
                                strokeWidth = 8.dp,
                                color = accentColor,
                                trackColor = trackTint,
                            )
                            Text(
                                text = "${(measuredDownloadFraction * 100).toInt()}%",
                                style = MaterialTheme.typography.titleLarge,
                                color = primaryInk,
                                fontWeight = FontWeight.Bold,
                            )
                        } else if (sessionState.isLinuxInstalling) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(72.dp),
                                strokeWidth = 7.dp,
                                color = InfinityPurple,
                                trackColor = trackTint,
                            )
                        } else {
                            StageStatusIcon(
                                status = if (sessionState.linuxError != null) StageStatus.FAILED else StageStatus.DONE,
                                modifier = Modifier.size(48.dp),
                            )
                        }
                    }

                    InfinityGlassCard(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        Text(
                            text = when {
                                sessionState.linuxError != null -> "Installation Paused"
                                activeStage != null -> activeStage.title
                                allStagesDone -> "Linux Verified"
                                else -> "Preparing…"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = primaryInk,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when {
                                sessionState.installMismatchMessage != null -> sessionState.installMismatchMessage
                                sessionState.linuxError != null -> "Real error recorded below. Partial downloads are saved for resume."
                                activeStage != null && activeStage.detail.isNotBlank() -> activeStage.detail
                                else -> "Running real verification inside PRoot on your device."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedInk,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 6 real stages card
                InfinityGlassCard(
                    modifier = Modifier.testTag("linux_stages_card"),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    sessionState.linuxStages.forEachIndexed { idx, stage ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 7.dp),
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
                                // Show determinate progress bar ONLY when fraction is truly measured.
                                if (stage.measuredFraction != null) {
                                    Spacer(modifier = Modifier.height(6.dp))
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

                if (sessionState.linuxError != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = if (isDark) MaterialTheme.colorScheme.errorContainer else ErrorRedSoft,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linux_error_card"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Installation Error",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = sessionState.linuxError.take(280),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDark) MaterialTheme.colorScheme.onErrorContainer else DeepNavyInk,
                                maxLines = 6,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = onStartInstall,
                                    modifier = Modifier.testTag("linux_retry_button"),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Retry / Resume")
                                }
                                OutlinedButton(
                                    onClick = onRepairClean,
                                    modifier = Modifier.testTag("linux_repair_button"),
                                ) {
                                    Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Clean Repair")
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                LiveLogConsole(logs = logs, maxHeightDp = 170)

                Spacer(modifier = Modifier.height(16.dp))

                if (sessionState.isLinuxInstalling) {
                    InfinityGradientButton(
                        text = stringResource(R.string.cancel_installation),
                        onClick = onCancel,
                        leadingIcon = Icons.Rounded.Stop,
                        testTagName = "cancel_linux_install_button",
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("Linux Installation Help") },
            text = {
                Text(
                    "• Downloads use HTTP Range headers so you can resume after network loss or cancellation.\n" +
                        "• Checksums are verified directly against official upstream SHA256SUMS before extraction.\n" +
                        "• Extraction blocks path traversal and unsafe symlinks."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("Close") }
            },
        )
    }
}
