package com.infinitycode.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.infinitycode.ui.screens.formatUpdateBytes
import com.infinitycode.updates.AppUpdateUiState
import com.infinitycode.ui.theme.ErrorRed

/**
 * Root update dialog. Mandatory updates cannot be dismissed (no Later button, back/outside taps
 * disabled); normal updates can be dismissed for the current session and reappear on the next check.
 */
@Composable
fun AppUpdateDialogHost(
    state: AppUpdateUiState,
    onDownloadAndInstall: () -> Unit,
    onOpenInstallPermissionSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.showUpdateDialog) return
    val release = state.availableRelease ?: return
    val mandatory = state.isMandatory || release.isCritical
    AlertDialog(
        onDismissRequest = {
            if (!mandatory) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = !mandatory,
            dismissOnClickOutside = !mandatory,
        ),
        modifier = Modifier.testTag("app_update_dialog"),
        title = {
            Text(
                text = if (mandatory) "Required update" else "Update available",
                modifier = Modifier.testTag("app_update_dialog_title"),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Version ${release.versionName} (code ${release.versionCode}) · ${formatUpdateBytes(release.fileSizeBytes)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("app_update_version_text"),
                )
                if (mandatory) {
                    Text(
                        text = if (release.isCritical) {
                            "This is a critical update. Install it to continue using Infinity Code."
                        } else {
                            "This update is required for your current version. Install it to continue using Infinity Code."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorRed,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("app_update_mandatory_text"),
                    )
                }
                if (release.changelog.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.testTag("app_update_changelog"),
                    ) {
                        release.changelog.forEach { line ->
                            Text(
                                text = "• $line",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                if (state.isDownloading) {
                    LinearProgressIndicator(
                        progress = { state.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth().testTag("app_update_progress"),
                    )
                    Text(
                        text = "Downloading… ${state.progressPercent}% " +
                            "(${formatUpdateBytes(state.downloadedBytes)} / ${formatUpdateBytes(state.totalBytes)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.statusMessage?.takeIf { it.isNotBlank() && !state.isDownloading }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("app_update_status_text"),
                    )
                }
                state.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorRed,
                        modifier = Modifier.testTag("app_update_error_text"),
                    )
                }
                if (state.needsInstallPermission) {
                    Text(
                        text = "Allow \"Install unknown apps\" for Infinity Code in Android settings, then return and tap Install update.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            if (state.needsInstallPermission) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = onOpenInstallPermissionSettings,
                        modifier = Modifier.testTag("app_update_open_settings_button"),
                    ) {
                        Text("Open settings")
                    }
                    Button(
                        onClick = onDownloadAndInstall,
                        enabled = !state.isDownloading,
                        modifier = Modifier.testTag("app_update_download_button"),
                    ) {
                        Text("Install update")
                    }
                }
            } else {
                Button(
                    onClick = onDownloadAndInstall,
                    enabled = !state.isDownloading,
                    modifier = Modifier.testTag("app_update_download_button"),
                ) {
                    Text(
                        when {
                            state.isDownloading -> "Downloading…"
                            state.installerOpened -> "Open installer again"
                            else -> "Download & install"
                        },
                    )
                }
            }
        },
        dismissButton = if (mandatory) {
            null
        } else {
            {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("app_update_later_button"),
                ) {
                    Text("Later")
                }
            }
        },
    )
}
