package com.infinitycode.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.infinitycode.R
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.components.InfinityGradientButton
import com.infinitycode.ui.components.InfinityInfoBanner
import com.infinitycode.ui.components.InfinityLogoMark
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfinityPurple
import com.infinitycode.ui.theme.InfoBlue
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.PermissionsUiState

@Composable
fun PermissionsScreen(
    permissionsState: PermissionsUiState,
    onRefreshSystemChecks: () -> Unit,
    onNotificationResult: (Boolean) -> Unit,
    onWorkspaceFolderSelected: (Uri) -> Unit,
    onAcknowledgeBackground: () -> Unit,
    onContinue: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    val primaryInk = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val mutedInk = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val linkTint = if (isDark) MaterialTheme.colorScheme.primary else InfinityIndigo

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showHelpDialog by remember { mutableStateOf(false) }

    // Re-check real OS permission & battery optimization state whenever returning from Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshSystemChecks()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = onNotificationResult,
    )

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
        onResult = { uri ->
            if (uri != null) {
                onWorkspaceFolderSelected(uri)
            }
        },
    )

    val openAppSettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    val openBatterySettings: () -> Unit = {
        onAcknowledgeBackground()
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { openAppSettings() }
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
                onHelp = { showHelpDialog = true },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(4.dp))
                // Shield + Infinity hero emblem
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    InfinityLogoMark(width = 76.dp, height = 40.dp)
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                Brush.linearGradient(listOf(InfinityPurple, InfinityIndigo, InfinityCyan))
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.permissions_title),
                    style = MaterialTheme.typography.displaySmall,
                    color = primaryInk,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.permissions_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedInk,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Row 1: Notifications (Android 13+)
                PermissionSetupRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconBg = if (isDark) Color(0xFF431E09) else Color(0xFFFFEDD5),
                    iconTint = if (isDark) Color(0xFFFB923C) else Color(0xFFEA580C),
                    title = "Notifications",
                    description = "Shows live progress during Linux/OpenCode installation and keeps the background loopback server visible.",
                    isGranted = permissionsState.notificationsGranted,
                    statusNote = when {
                        permissionsState.notificationsGranted -> "Granted — foreground progress notifications enabled."
                        permissionsState.notificationsDeniedOnce -> "Denied — downloads and server still run, but live status alerts won't appear in your status bar."
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> "Recommended on Android 13+. Tap to request permission."
                        else -> "Enabled automatically on this Android version."
                    },
                    actionLabel = if (permissionsState.notificationsDeniedOnce && !permissionsState.notificationsGranted) {
                        "Open Settings"
                    } else {
                        "Allow Notifications"
                    },
                    onActionClick = {
                        if (permissionsState.notificationsDeniedOnce) {
                            openAppSettings()
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            onRefreshSystemChecks()
                        }
                    },
                    testTagName = "perm_notifications_row",
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Row 2: Files via Folder Picker (Storage Access Framework — zero broad permissions)
                PermissionSetupRow(
                    icon = Icons.Rounded.FolderOpen,
                    iconBg = if (isDark) Color(0xFF1E3A5F) else Color(0xFFDBEAFE),
                    iconTint = if (isDark) MaterialTheme.colorScheme.primary else InfoBlue,
                    title = "Workspace Folder (SAF)",
                    description = "Pick one project folder using Android's secure folder picker. No broad storage access is requested.",
                    isGranted = permissionsState.folderUri.isNotBlank(),
                    statusNote = if (permissionsState.folderUri.isNotBlank()) {
                        "Linked folder: ${permissionsState.folderLabel}"
                    } else {
                        "Optional — without a folder, code lives in app-private Linux storage (/root/workspace)."
                    },
                    actionLabel = if (permissionsState.folderUri.isNotBlank()) "Change Folder" else "Choose Folder",
                    onActionClick = { folderPickerLauncher.launch(null) },
                    testTagName = "perm_folder_row",
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Row 3: Background Running (Foreground service explanation + optional battery settings)
                val bgReady = permissionsState.ignoringBatteryOptimizations || permissionsState.backgroundAcknowledged
                PermissionSetupRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    iconBg = if (isDark) Color(0xFF2E1E4A) else Color(0xFFEDE9FE),
                    iconTint = if (isDark) MaterialTheme.colorScheme.tertiary else InfinityPurple,
                    title = "Background Running",
                    description = "Infinity Code uses an Android Foreground Service to keep installations and OpenCode's loopback server alive.",
                    isGranted = bgReady,
                    statusNote = when {
                        permissionsState.ignoringBatteryOptimizations -> "Unrestricted battery mode active — ideal for long sessions."
                        permissionsState.backgroundAcknowledged -> "Foreground service acknowledged. You can adjust battery settings anytime."
                        else -> "Optional — some OEMs pause background servers after 10 min unless set to Unrestricted."
                    },
                    actionLabel = if (permissionsState.ignoringBatteryOptimizations) "Battery Settings" else "Review Battery Guidance",
                    onActionClick = openBatterySettings,
                    secondaryActionLabel = if (!bgReady) "Acknowledge" else null,
                    onSecondaryActionClick = onAcknowledgeBackground,
                    testTagName = "perm_background_row",
                )

                Spacer(modifier = Modifier.height(10.dp))
                InfinityInfoBanner(text = stringResource(R.string.permissions_info_banner))
                Spacer(modifier = Modifier.height(20.dp))

                InfinityGradientButton(
                    text = stringResource(R.string.continue_button),
                    onClick = onContinue,
                    trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                    testTagName = "permissions_continue_button",
                )

                Spacer(modifier = Modifier.height(10.dp))
                TextButton(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier.testTag("open_milestone0_diagnostics_link"),
                ) {
                    Text(
                        text = "Open Milestone 0 Feasibility Diagnostics",
                        style = MaterialTheme.typography.labelMedium,
                        color = linkTint,
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("Why these permissions?") },
            text = {
                Text(
                    "Infinity Code strictly follows least-privilege Android guidelines:\n\n" +
                        "• Notifications: Required on Android 13+ to display the foreground service notification during Linux installation and OpenCode server operation.\n" +
                        "• Workspace Folder (SAF): Uses Android's built-in folder picker instead of broad storage access.\n" +
                        "• Background Running: Explains how the foreground service prevents Android from terminating PRoot/OpenCode while switching apps."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("Got it") }
            },
        )
    }
}

@Composable
private fun PermissionSetupRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    description: String,
    isGranted: Boolean,
    statusNote: String,
    actionLabel: String,
    onActionClick: () -> Unit,
    secondaryActionLabel: String? = null,
    onSecondaryActionClick: (() -> Unit)? = null,
    testTagName: String,
) {
    InfinityGlassCard(
        modifier = Modifier.testTag(testTagName),
        selected = isGranted,
        contentPadding = PaddingValues(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
            }

            val rowPrimaryInk = if (LocalInfinityDarkTheme.current) MaterialTheme.colorScheme.onSurface else DeepNavyInk
            val rowMutedInk = if (LocalInfinityDarkTheme.current) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = rowPrimaryInk,
                    )
                    if (isGranted) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Granted",
                            tint = SuccessGreen,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .border(1.5.dp, Color(0xFF94A3B8), CircleShape),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 15.sp),
                    color = rowMutedInk,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = statusNote,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 15.sp),
                    color = if (isGranted) SuccessGreen else WarningAmber,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = onActionClick,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.size(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (secondaryActionLabel != null && onSecondaryActionClick != null) {
                        TextButton(
                            onClick = onSecondaryActionClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Text(text = secondaryActionLabel, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}
