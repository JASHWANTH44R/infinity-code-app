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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.DistroEnvironmentSnapshot
import com.infinitycode.model.LinuxDistro
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.LinuxEnvironmentUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinuxEnvironmentScreen(
    state: LinuxEnvironmentUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectActiveDistro: (LinuxDistro) -> Unit,
    onStart: (LinuxDistro) -> Unit,
    onStop: () -> Unit,
    onRestart: (LinuxDistro) -> Unit,
    onHealthCheck: () -> Unit,
    onRepair: (LinuxDistro) -> Unit,
    onPackageUpdate: (LinuxDistro) -> Unit,
    onReinstall: (LinuxDistro) -> Unit,
    onUninstall: (LinuxDistro) -> Unit,
    onSaveEnvVar: (String, String) -> Unit,
    onDeleteEnvVar: (String) -> Unit,
    onClearLogs: () -> Unit,
    onDismissBanner: () -> Unit,
    logsOverride: List<com.infinitycode.model.LogEntry>? = null,
) {
    val activeLogs = logsOverride ?: state.logs
    val clipboard = LocalClipboardManager.current
    var confirmUninstallDistro by remember { mutableStateOf<LinuxDistro?>(null) }
    var confirmReinstallDistro by remember { mutableStateOf<LinuxDistro?>(null) }
    var showAddEnvDialog by remember { mutableStateOf(false) }
    val maintenanceBusy = !state.runtimeHealth.activeMaintenanceTask.isNullOrBlank()

    LaunchedEffect(Unit) {
        onRefresh()
    }

    confirmUninstallDistro?.let { distro ->
        val snap = state.distros.firstOrNull { it.distro == distro }
        val summary = state.distroDataSummaries[distro]
        val rootfsBytes = summary?.rootfsBytes ?: snap?.storageUsedBytes ?: 0L
        val projectCount = summary?.projectCount ?: 0
        val projectsBytes = summary?.projectsBytes ?: 0L
        val workspacePath = summary?.workspacePath ?: snap?.rootfsPath.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmUninstallDistro = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = ErrorRed) },
            title = { Text("Uninstall ${distro.displayName}?") },
            text = {
                Text(
                    text = "DATA LOSS WARNING: This permanently deletes:\n" +
                        "• Rootfs & installed packages: ${DevicePreflightChecker.formatBytes(rootfsBytes)}\n" +
                        "• Projects in /root/workspace: $projectCount project(s) (${DevicePreflightChecker.formatBytes(projectsBytes)})\n" +
                        "• OpenCode binaries and local Linux configuration\n" +
                        (if (workspacePath.isNotBlank()) "Path: $workspacePath\n\n" else "\n") +
                        "Export your projects in Settings > Data Loss Protection before continuing.",
                    modifier = Modifier.testTag("confirm_uninstall_distro_summary"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmUninstallDistro = null
                        onUninstall(distro)
                    },
                    enabled = !maintenanceBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    modifier = Modifier.testTag("confirm_uninstall_distro_button"),
                ) { Text("Delete & Uninstall") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstallDistro = null }) { Text("Cancel") }
            },
        )
    }

    confirmReinstallDistro?.let { distro ->
        val snap = state.distros.firstOrNull { it.distro == distro }
        val summary = state.distroDataSummaries[distro]
        val rootfsBytes = summary?.rootfsBytes ?: snap?.storageUsedBytes ?: 0L
        val projectCount = summary?.projectCount ?: 0
        val projectsBytes = summary?.projectsBytes ?: 0L
        val workspacePath = summary?.workspacePath ?: snap?.rootfsPath.orEmpty()
        val isInstalled = snap?.isInstalled == true
        AlertDialog(
            onDismissRequest = { confirmReinstallDistro = null },
            icon = {
                Icon(
                    Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = if (isInstalled) WarningAmber else MaterialTheme.colorScheme.primary,
                )
            },
            title = { Text(if (isInstalled) "Reinstall ${distro.displayName}?" else "Install ${distro.displayName}?") },
            text = {
                Text(
                    text = if (isInstalled) {
                        "DATA LOSS WARNING: Reinstalling wipes the current ${distro.displayName} environment and downloads a fresh image. You will lose:\n" +
                            "• Rootfs & installed packages: ${DevicePreflightChecker.formatBytes(rootfsBytes)}\n" +
                            "• Projects in /root/workspace: $projectCount project(s) (${DevicePreflightChecker.formatBytes(projectsBytes)})\n" +
                            (if (workspacePath.isNotBlank()) "Path: $workspacePath\n\n" else "\n") +
                            "Export your projects in Settings > Data Loss Protection first."
                    } else {
                        "This downloads and installs a fresh ${distro.displayName} environment" +
                            (if (workspacePath.isNotBlank()) " at $workspacePath." else ".")
                    },
                    modifier = Modifier.testTag("confirm_reinstall_distro_summary"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReinstallDistro = null
                        onReinstall(distro)
                    },
                    enabled = !maintenanceBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = if (isInstalled) ErrorRed else MaterialTheme.colorScheme.primary),
                    modifier = Modifier.testTag("confirm_reinstall_distro_button"),
                ) { Text(if (isInstalled) "Wipe & Reinstall" else "Install") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReinstallDistro = null }) { Text("Cancel") }
            },
        )
    }

    if (showAddEnvDialog) {
        var key by remember { mutableStateOf("") }
        var value by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddEnvDialog = false },
            title = { Text("Add Environment Variable") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("Variable name (e.g. NODE_ENV)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("env_var_key_input"),
                    )
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        label = { Text("Value") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("env_var_value_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveEnvVar(key, value)
                        showAddEnvDialog = false
                    },
                    enabled = key.isNotBlank(),
                    modifier = Modifier.testTag("env_var_save_button"),
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddEnvDialog = false }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("linux_env_back_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Linux Environment") },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("linux_env_refresh_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        modifier = Modifier.testTag("linux_environment_screen"),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (state.isRefreshing || state.runtimeHealth.activeMaintenanceTask != null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    state.runtimeHealth.activeMaintenanceTask?.let { task ->
                        Text(
                            text = task,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                state.errorMessage?.let { err ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = ErrorRed.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linux_env_error_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(err, color = ErrorRed, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }

                state.statusBanner?.let { info ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = SuccessGreen.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(info, color = SuccessGreen, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissBanner) { Text("OK") }
                        }
                    }
                }

                // 1. Runtime Lifecycle & Process-Death Recovery Card
                val health = state.runtimeHealth
                EnvSectionCard(title = "Runtime Status & Lifecycle") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (health.isServerAlive) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = if (health.isServerAlive) SuccessGreen else WarningAmber,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (health.isServerAlive) "Running (127.0.0.1:${health.port})" else "Stopped",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (health.isServerAlive) SuccessGreen else WarningAmber,
                            )
                        }
                        if (health.lastHttpCode != null) {
                            Text(
                                text = "HTTP ${health.lastHttpCode}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Text(
                        text = "Decoupled Foreground Service (START_STICKY, stopWithTask=false) · Desired: ${if (state.runtimeDesiredRunning) "Running" else "Stopped"}" +
                            if (health.recoveredAfterProcessDeath) " · Recovered after process death" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (health.lastHealthBody.isNotBlank()) {
                        Text(
                            text = health.lastHealthBody.take(180),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onStart(state.selectedDistro) },
                            enabled = !health.isServerAlive && !maintenanceBusy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("linux_env_start_button"),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Start")
                        }
                        OutlinedButton(
                            onClick = onStop,
                            enabled = (health.isServerAlive || health.isServiceRunning) && !maintenanceBusy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("linux_env_stop_button"),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Stop")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onRestart(state.selectedDistro) },
                            enabled = !maintenanceBusy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("linux_env_restart_button"),
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Restart")
                        }
                        OutlinedButton(
                            onClick = onHealthCheck,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("linux_env_health_button"),
                        ) {
                            Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Health Check")
                        }
                    }
                }

                // 2. Storage Used & Free Card
                EnvSectionCard(title = "Storage Usage") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                text = "Linux Used",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = DevicePreflightChecker.formatBytes(state.storage.totalDistrosUsedBytes),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.testTag("linux_env_storage_used"),
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "Device Free",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = DevicePreflightChecker.formatBytes(state.storage.freeBytes),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (state.storage.isLowStorageForSelected) ErrorRed else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("linux_env_storage_free"),
                            )
                        }
                    }
                    if (state.storage.isLowStorageForSelected) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = WarningAmber.copy(alpha = 0.16f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("linux_env_low_storage_warning"),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Rounded.Storage, contentDescription = null, tint = WarningAmber, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Low storage: less than ${DevicePreflightChecker.formatBytes(state.storage.requiredBytesForSelected)} free for ${state.selectedDistro.displayName}. Reinstall and package upgrades may be blocked.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = WarningAmber,
                                )
                            }
                        }
                    }
                }

                // 3. Installed Distributions Cards
                Text(
                    text = "Distributions",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                state.distros.forEach { snap ->
                    DistroEnvironmentCard(
                        snap = snap,
                        actionsEnabled = !maintenanceBusy,
                        onSelectActive = { onSelectActiveDistro(snap.distro) },
                        onPackageUpdate = { onPackageUpdate(snap.distro) },
                        onRepair = { onRepair(snap.distro) },
                        onReinstall = { confirmReinstallDistro = snap.distro },
                        onUninstall = { confirmUninstallDistro = snap.distro },
                    )
                }

                // 4. Environment Variables Card
                EnvSectionCard(title = "Environment Variables") {
                    Text(
                        text = "Injected into OpenCode server, package updates, and Terminal sessions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.customEnvVars.isEmpty()) {
                        Text(
                            text = "No custom variables configured.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        state.customEnvVars.forEach { (k, v) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "$k=$v",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onDeleteEnvVar(k) },
                                    modifier = Modifier.testTag("delete_env_$k"),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete $k", tint = ErrorRed)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                        }
                    }
                    OutlinedButton(
                        onClick = { showAddEnvDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linux_env_add_var_button"),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Environment Variable")
                    }
                }

                // 5. Live Logs Card
                EnvSectionCard(title = "Runtime Logs (${activeLogs.size})") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = {
                                val text = activeLogs.joinToString("\n") { "[${it.timestamp}] [${it.tag}] ${it.message}" }
                                clipboard.setText(AnnotatedString(text))
                            },
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy")
                        }
                        TextButton(onClick = onClearLogs) {
                            Icon(Icons.Rounded.ClearAll, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear")
                        }
                    }
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .testTag("linux_env_logs_panel"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (activeLogs.isEmpty()) {
                                Text(
                                    text = "No runtime logs yet.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                activeLogs.takeLast(80).forEach { entry ->
                                    Text(
                                        text = "[${entry.timestamp}] [${entry.tag}] ${entry.message}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                        ),
                                        color = if (entry.isError) ErrorRed else MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun DistroEnvironmentCard(
    snap: DistroEnvironmentSnapshot,
    actionsEnabled: Boolean,
    onSelectActive: () -> Unit,
    onPackageUpdate: () -> Unit,
    onRepair: () -> Unit,
    onReinstall: () -> Unit,
    onUninstall: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(
            width = if (snap.isSelectedActive) 1.5.dp else 1.dp,
            color = if (snap.isSelectedActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("distro_card_${snap.distro.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${snap.distro.displayName} ${snap.distro.versionLabel}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = snap.prettyName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = if (snap.isInstalled) SuccessGreen.copy(alpha = 0.14f)
                    else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = when {
                            snap.isInstalled && snap.isSelectedActive -> "Active"
                            snap.isInstalled -> "Installed"
                            else -> "Not Installed"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (snap.isInstalled) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = "Used: ${DevicePreflightChecker.formatBytes(snap.totalUsedBytes)} · Shell: ${snap.shellName} · Pkg: ${snap.packageManager} · OpenCode: ${if (snap.hasOpenCodeBinary) "Yes" else "No"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (snap.isInstalled && !snap.isSelectedActive) {
                    OutlinedButton(
                        onClick = onSelectActive,
                        enabled = actionsEnabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Use Active", maxLines = 1)
                    }
                }
                if (snap.isInstalled) {
                    OutlinedButton(
                        onClick = onPackageUpdate,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("distro_pkg_update_${snap.distro.id}"),
                    ) {
                        Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("${snap.packageManager} update", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onRepair,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("distro_repair_${snap.distro.id}"),
                    ) {
                        Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Repair", maxLines = 1)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReinstall,
                    enabled = actionsEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("distro_reinstall_${snap.distro.id}"),
                ) {
                    Text(if (snap.isInstalled) "Reinstall" else "Install", maxLines = 1)
                }
                if (snap.isInstalled) {
                    TextButton(
                        onClick = onUninstall,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("distro_uninstall_${snap.distro.id}"),
                    ) {
                        Text("Uninstall", color = ErrorRed)
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            content()
        }
    }
}
