package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.updates.AppUpdateUiState
import com.infinitycode.updates.AppRelease
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatUpdateBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdatesScreen(
    state: AppUpdateUiState,
    onCheckForUpdates: () -> Unit,
    onSetBetaUpdatesEnabled: (Boolean) -> Unit,
    onDownloadAndInstall: () -> Unit,
    onOpenInstallPermissionSettings: () -> Unit,
    onDismissMessages: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        modifier = Modifier.testTag("app_updates_screen"),
        topBar = {
            TopAppBar(
                title = { Text("Updates") },
                navigationIcon = {
                    TextButton(onClick = onBack, modifier = Modifier.testTag("updates_back_button")) {
                        androidx.compose.material3.Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                        Text("Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("updates_current_version_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Current version",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "v${state.currentVersionName} (code ${state.currentVersionCode})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("updates_current_version_text"),
                        )
                        Text(
                            text = "Last checked: ${formatLastChecked(state.lastCheckedAtMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("updates_last_checked_text"),
                        )
                    }
                }

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Check for updates",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (state.isDebugBuild) {
                                        "Debug builds never check for updates. Install a release build to receive updates."
                                    } else {
                                        "Check the admin-published update channel now."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = onCheckForUpdates,
                                enabled = !state.isChecking && !state.isDownloading,
                                modifier = Modifier.testTag("updates_check_button"),
                            ) {
                                Text(if (state.isChecking) "Checking…" else "Check")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Get beta updates",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Includes beta releases that may be less stable. Off by default.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.betaUpdatesEnabled,
                                onCheckedChange = onSetBetaUpdatesEnabled,
                                enabled = !state.isDownloading,
                                modifier = Modifier.testTag("updates_beta_switch"),
                            )
                        }
                    }
                }

                state.statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = SuccessGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().testTag("updates_status_message"),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                state.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = ErrorRed.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth().testTag("updates_error_message"),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = ErrorRed,
                            )
                            TextButton(
                                onClick = onDismissMessages,
                                modifier = Modifier.testTag("updates_dismiss_error_button"),
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }

                state.availableRelease?.let { release ->
                    UpdateReleaseCard(
                        state = state,
                        release = release,
                        onDownloadAndInstall = onDownloadAndInstall,
                        onOpenInstallPermissionSettings = onOpenInstallPermissionSettings,
                    )
                }

                if (state.isDebugBuild) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag("updates_debug_notice"),
                    ) {
                        Text(
                            text = "This is a debug build. Update checks and installs are disabled by design.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun UpdateReleaseCard(
    state: AppUpdateUiState,
    release: AppRelease,
    onDownloadAndInstall: () -> Unit,
    onOpenInstallPermissionSettings: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().testTag("updates_available_card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Update available: v${release.versionName} (${release.versionCode})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).testTag("updates_available_title"),
                )
                if (release.isCritical || state.isMandatory) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = ErrorRed.copy(alpha = 0.15f),
                    ) {
                        Text(
                            text = "Required",
                            style = MaterialTheme.typography.labelSmall,
                            color = ErrorRed,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                if (release.isBeta) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = WarningAmber.copy(alpha = 0.18f),
                    ) {
                        Text(
                            text = "Beta",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Text(
                text = "${formatUpdateBytes(release.fileSizeBytes)} · SHA-256 verified before install",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (release.changelog.isNotEmpty()) {
                Text(
                    text = "What's new",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    release.changelog.forEach { line ->
                        Text(
                            text = "• $line",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            if (state.isDownloading) {
                LinearProgressIndicator(
                    progress = { state.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth().testTag("updates_download_progress"),
                )
                Text(
                    text = "Downloading… ${state.progressPercent}% " +
                        "(${formatUpdateBytes(state.downloadedBytes)} / ${formatUpdateBytes(state.totalBytes)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.needsInstallPermission) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = WarningAmber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Android needs permission to install updates from Infinity Code. Enable \"Install unknown apps\" for Infinity Code, then return and tap Install update.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        OutlinedButton(
                            onClick = onOpenInstallPermissionSettings,
                            modifier = Modifier.testTag("updates_open_install_settings_button"),
                        ) {
                            Text("Open install permission settings")
                        }
                    }
                }
            }
            Button(
                onClick = onDownloadAndInstall,
                enabled = !state.isDownloading,
                modifier = Modifier.fillMaxWidth().testTag("updates_download_install_button"),
            ) {
                Text(
                    when {
                        state.isDownloading -> "Downloading…"
                        state.needsInstallPermission -> "Install update"
                        state.installerOpened -> "Open installer again"
                        else -> "Download & install update"
                    },
                )
            }
        }
    }
}

private fun formatLastChecked(ms: Long): String {
    if (ms <= 0L) return "Never"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
}
