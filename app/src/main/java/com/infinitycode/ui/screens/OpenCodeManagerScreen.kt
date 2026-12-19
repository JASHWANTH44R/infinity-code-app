package com.infinitycode.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.rea.ReverseEngineerAgent
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.ui.components.CustomAgentEditorDialog
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.OpenCodeManagerViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OpenCodeManagerScreen(
    viewModel: OpenCodeManagerViewModel,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit = {},
    onOpenModels: () -> Unit = {},
    onOpenRea: () -> Unit = {},
    isChatStreaming: Boolean = false,
) {
    val persisted by viewModel.persistedState.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val health = session.runtimeHealth
    val maintenanceBusy = session.isLinuxInstalling ||
        session.isOpenCodeInstalling ||
        !health.activeMaintenanceTask.isNullOrBlank()
    val clipboard = LocalClipboardManager.current

    val reverseAgent = persisted.customAgents.firstOrNull {
        it.id == BundledOpenCodeAgents.REVERSE_ENGINEER_ID
    }
    val reverseStatus = BundledOpenCodeAgents.reverseEngineerStatus(reverseAgent)
    val reverseAvailability = ReverseEngineerAgent.availability(
        reaInstalled = "rea" in persisted.reaInstalledComponents,
        craftInstalled = "craft" in persisted.reaInstalledComponents,
    )
    val reverseActive = reverseAgent != null && reverseAgent.id == persisted.selectedCustomAgentId

    var showReinstallConfirm by remember { mutableStateOf(false) }
    var pendingStreamingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun runUnlessStreaming(action: () -> Unit) {
        if (isChatStreaming) pendingStreamingAction = action else action()
    }
    var showUnverifiedScriptConfirm by remember { mutableStateOf(false) }
    var showCustomAgentDialog by remember { mutableStateOf(false) }
    var editingCustomAgent by remember { mutableStateOf<CustomAgentConfig?>(null) }

    val importAgentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importCustomAgentFromUri(uri)
        }
    }

    val serverLogs = remember(logs) {
        logs.filter {
            it.tag in setOf("SERVER", "OPENCODE-SRV", "HEALTH", "WATCHDOG", "RECOVERY", "LIFECYCLE", "OPENCODE", "OPENCODE-UPD", "REPAIR-OC")
        }.takeLast(80)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "OpenCode Manager",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${persisted.selectedDistro.displayName} · 127.0.0.1:${health.port}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("opencode_manager_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.refreshInspection()
                            viewModel.checkHealthNow()
                        },
                        modifier = Modifier.testTag("opencode_manager_refresh"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .widthIn(max = 720.dp)
                .testTag("opencode_manager_screen"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!ui.bannerMessage.isNullOrBlank()) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = ui.bannerMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { viewModel.clearBanner() }) { Text("Dismiss") }
                        }
                    }
                }
            }

            // 1. Live Service Health & Auto-Start Watchdog Card
            item {
                val (statusLabel, statusColor) = when {
                    health.isServerAlive -> "Ready (127.0.0.1:${health.port})" to SuccessGreen
                    health.lifecyclePhase == OpenCodeLifecyclePhase.STARTING -> "Starting OpenCode…" to WarningAmber
                    health.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING ->
                        "Watchdog recovering (${health.watchdogAttempts}/${health.maxWatchdogAttempts})…" to WarningAmber
                    health.lifecyclePhase == OpenCodeLifecyclePhase.FAILED -> "Failed" to MaterialTheme.colorScheme.error
                    else -> "Stopped" to MaterialTheme.colorScheme.onSurfaceVariant
                }

                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_health_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(statusColor),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = buildString {
                                        append("Bind: 127.0.0.1:${health.port} (Loopback only) · Basic Auth enabled")
                                        if (persisted.openCodeVersion.isNotBlank()) append(" · v${persisted.openCodeVersion}")
                                        if (health.lastHttpCode != null) append(" · HTTP ${health.lastHttpCode}")
                                        if (health.isServerAlive && health.serverStartedAtMs > 0) {
                                            val minutes = ((System.currentTimeMillis() - health.serverStartedAtMs) / 60_000)
                                                .coerceAtLeast(0)
                                            append(
                                                if (minutes >= 60) {
                                                    " · up ${minutes / 60}h ${minutes % 60}m"
                                                } else {
                                                    " · up ${minutes}m"
                                                },
                                            )
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!health.activeMaintenanceTask.isNullOrBlank() ||
                                health.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
                                health.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            }
                        }

                        if (!health.activeMaintenanceTask.isNullOrBlank()) {
                            Text(
                                text = health.activeMaintenanceTask,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (!health.lastError.isNullOrBlank() && !health.isServerAlive) {
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = health.lastError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    if (health.lastStartupLogExcerpt.isNotBlank()) {
                                        Text(
                                            text = health.lastStartupLogExcerpt,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                                        )
                                    }
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { viewModel.restartServer() },
                                enabled = !maintenanceBusy,
                                modifier = Modifier.testTag("opencode_restart_button"),
                            ) {
                                Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Restart OpenCode")
                            }
                            if (!health.isServerAlive) {
                                FilledTonalButton(
                                    onClick = { viewModel.startServer() },
                                    enabled = !maintenanceBusy,
                                    modifier = Modifier.testTag("opencode_start_button"),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Start")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.stopServer() },
                                    enabled = !maintenanceBusy,
                                    modifier = Modifier.testTag("opencode_stop_button"),
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Stop")
                                }
                            }
                            OutlinedButton(
                                onClick = { viewModel.checkHealthNow() },
                                modifier = Modifier.testTag("opencode_health_check_button"),
                            ) {
                                Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Health Check")
                            }
                        }
                    }
                }
            }

            // 2. Binary, Architecture & PATH Checks Card
            item {
                val insp = ui.inspection
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_checks_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Installation & PATH Checks",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (ui.isInspecting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        }
                        CheckItemRow("Version", insp?.version?.ifBlank { persisted.openCodeVersion.ifBlank { "Unknown" } } ?: "Checking…", !insp?.version.isNullOrBlank() || persisted.openCodeVersion.isNotBlank())
                        CheckItemRow("Architecture", insp?.architecture?.ifBlank { persisted.linuxArch.ifBlank { "Unknown" } } ?: "Checking…", !insp?.architecture.isNullOrBlank() || persisted.linuxArch.isNotBlank())
                        CheckItemRow(
                            "Executable",
                            if (insp == null) "Checking…"
                            else if (insp.binaryExists && insp.binaryExecutable) "${insp.binaryPath} (${DevicePreflightChecker.formatBytes(insp.binarySizeBytes)})"
                            else if (insp.binaryExists) "Exists but not executable (run Repair)"
                            else "Binary missing (run Reinstall)",
                            insp?.binaryExists == true && insp.binaryExecutable,
                        )
                        CheckItemRow(
                            "PATH & Symlink",
                            insp?.resolvedWhichPath ?: "Checking…",
                            insp?.inPath == true,
                        )
                        CheckItemRow(
                            "Config File (0600)",
                            if (insp?.configExists == true) insp.configFilePath else "Will be generated on provider/model sync",
                            insp?.configExists == true,
                        )
                        CheckItemRow(
                            stringResource(R.string.opencode_install_location),
                            insp?.binaryPath?.ifBlank { null } ?: "/root/.opencode/bin/opencode",
                            insp?.binaryExists == true,
                        )
                        CheckItemRow(
                            "Loopback Security",
                            "127.0.0.1:${health.port} · Basic Auth ${if (insp?.basicAuthEnabled != false) "Active" else "Pending"}",
                            true,
                        )

                        HorizontalDivider()

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { runUnlessStreaming { viewModel.updateOpenCode() } },
                                enabled = !maintenanceBusy,
                                modifier = Modifier.testTag("opencode_update_button"),
                            ) {
                                Icon(Icons.Rounded.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Update to latest stable")
                            }
                            OutlinedButton(
                                onClick = { viewModel.checkForUpdates() },
                                enabled = !ui.checkingUpdate,
                                modifier = Modifier.testTag("opencode_check_updates_button"),
                            ) {
                                if (ui.checkingUpdate) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.opencode_check_updates))
                            }
                            OutlinedButton(
                                onClick = { viewModel.checkProviderApi() },
                                enabled = !ui.providerApiChecking,
                                modifier = Modifier.testTag("opencode_provider_api_check_button"),
                            ) {
                                if (ui.providerApiChecking) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.opencode_provider_api_check))
                            }
                            FilledTonalButton(
                                onClick = { runUnlessStreaming { viewModel.repairOpenCode() } },
                                enabled = !maintenanceBusy,
                                modifier = Modifier.testTag("opencode_repair_button"),
                            ) {
                                Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Repair")
                            }
                            OutlinedButton(
                                onClick = { runUnlessStreaming { showReinstallConfirm = true } },
                                enabled = !maintenanceBusy,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.testTag("opencode_reinstall_button"),
                            ) {
                                Text("Reinstall OpenCode")
                            }
                        }
                        ui.updateMessage?.takeIf { it.isNotBlank() }?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("opencode_update_message"),
                            )
                        }
                        if (ui.providerApiResults.isNotEmpty()) {
                            val report = ui.providerApiResults.joinToString("\n") { "${it.path}: ${it.outcome}" }
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth().testTag("opencode_provider_api_results"),
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = stringResource(R.string.opencode_provider_api_check),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = { clipboard.setText(AnnotatedString(report)) }) {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.opencode_provider_api_copy))
                                        }
                                    }
                                    ui.providerApiResults.forEach { result ->
                                        Text(
                                            text = "${result.path} — ${result.outcome}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(onClick = onOpenProviders) { Text("Custom providers") }
                            TextButton(onClick = onOpenModels) { Text("Model Settings") }
                            TextButton(
                                onClick = { showUnverifiedScriptConfirm = true },
                                modifier = Modifier.testTag("opencode_unverified_script_button"),
                            ) {
                                Text("Unverified Script…")
                            }
                        }
                    }
                }
            }

            // 1f. Bundled Reverse Engineer Agent
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_reverse_agent_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Security,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.tertiary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.opencode_reverse_agent_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = stringResource(R.string.opencode_reverse_agent_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                when (reverseAvailability) {
                                    com.infinitycode.rea.ReverseEngineerAvailability.NONE -> R.string.rea_agent_available_none
                                    com.infinitycode.rea.ReverseEngineerAvailability.REA_ONLY -> R.string.rea_agent_available_rea
                                    com.infinitycode.rea.ReverseEngineerAvailability.CRAFT_ONLY -> R.string.rea_agent_available_craft
                                    com.infinitycode.rea.ReverseEngineerAvailability.BOTH -> R.string.rea_agent_available_both
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                when (reverseStatus) {
                                    BundledOpenCodeAgents.BundledAgentStatus.MISSING -> R.string.rea_agent_status_missing
                                    BundledOpenCodeAgents.BundledAgentStatus.DEFAULT -> R.string.rea_agent_status_default
                                    BundledOpenCodeAgents.BundledAgentStatus.USER_EDITED -> R.string.rea_agent_status_edited
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (!reverseAvailability.ready) {
                            OutlinedButton(
                                onClick = onOpenRea,
                                modifier = Modifier.testTag("opencode_reverse_agent_setup_button"),
                            ) { Text(stringResource(R.string.opencode_reverse_agent_setup)) }
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                when (reverseStatus) {
                                    BundledOpenCodeAgents.BundledAgentStatus.MISSING -> FilledTonalButton(
                                        onClick = { viewModel.createReverseEngineerAgent() },
                                        modifier = Modifier.testTag("opencode_reverse_agent_create_button"),
                                    ) { Text(stringResource(R.string.rea_agent_create)) }
                                    BundledOpenCodeAgents.BundledAgentStatus.USER_EDITED -> OutlinedButton(
                                        onClick = { viewModel.createReverseEngineerAgent(reset = true) },
                                        modifier = Modifier.testTag("opencode_reverse_agent_reset_button"),
                                    ) { Text(stringResource(R.string.rea_agent_reset)) }
                                    BundledOpenCodeAgents.BundledAgentStatus.DEFAULT -> Unit
                                }
                                if (reverseAgent != null) {
                                    TextButton(
                                        onClick = { viewModel.selectCustomAgent(if (reverseActive) null else reverseAgent.id) },
                                        modifier = Modifier.testTag("opencode_reverse_agent_use_button"),
                                    ) {
                                        Text(
                                            stringResource(
                                                if (reverseActive) R.string.opencode_reverse_agent_unselect
                                                else R.string.opencode_reverse_agent_use,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2a. Custom OpenCode Agents Card
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_custom_agents_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Custom Agents (${persisted.customAgents.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Synced to /root/.config/opencode/agents/*.md & selectable in Chat.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    editingCustomAgent = null
                                    showCustomAgentDialog = true
                                },
                                modifier = Modifier.testTag("opencode_add_custom_agent_button"),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add Agent")
                            }
                            OutlinedButton(
                                onClick = {
                                    importAgentLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                                },
                                modifier = Modifier.testTag("opencode_import_custom_agent_button"),
                            ) {
                                Text("Import .md")
                            }
                            if (persisted.customAgents.none { it.slug == BundledOpenCodeAgents.CODE_PRO_SLUG }) {
                                OutlinedButton(
                                    onClick = { viewModel.restoreCodeProPreset() },
                                    modifier = Modifier.testTag("opencode_add_code_pro_button"),
                                ) {
                                    Text("Add Code Pro")
                                }
                            }
                        }

                        if (persisted.customAgents.isEmpty()) {
                            Text(
                                text = "No custom agents configured yet. Add an agent to define a reusable role, prompt, scope (Primary/Subagent), and optional model override.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            persisted.customAgents.forEach { agent ->
                                val isActive = agent.id == persisted.selectedCustomAgentId
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("opencode_custom_agent_row_${agent.slug}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = if (isActive) "${agent.name} · Active" else agent.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = buildString {
                                                    append("@${agent.slug} · ${agent.scopeMode.displayName}")
                                                    if (agent.modelOverride.isNotBlank()) append(" · ${agent.modelOverride}")
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                viewModel.selectCustomAgent(if (isActive) null else agent.id)
                                            },
                                            modifier = Modifier.testTag("opencode_toggle_custom_agent_${agent.slug}"),
                                        ) {
                                            Text(if (isActive) "Unselect" else "Use")
                                        }
                                        IconButton(
                                            onClick = {
                                                editingCustomAgent = agent
                                                showCustomAgentDialog = true
                                            },
                                            modifier = Modifier.testTag("opencode_edit_custom_agent_${agent.slug}"),
                                        ) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "Edit ${agent.name}")
                                        }
                                        IconButton(
                                            onClick = { viewModel.deleteCustomAgent(agent.id) },
                                            modifier = Modifier.testTag("opencode_delete_custom_agent_${agent.slug}"),
                                        ) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = "Delete ${agent.name}",
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2b. Redacted, Copyable Raw Catalog Response View (Fix Pack 1 #2)
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_raw_catalog_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Raw Catalog Response (Redacted)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Probes /api/model, /api/provider, /provider, /config/providers (first 2 KB, secrets scrubbed).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (ui.isProbingCatalog) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                IconButton(
                                    onClick = { viewModel.probeRawCatalogNow() },
                                    modifier = Modifier.testTag("opencode_probe_catalog_button"),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Probe model catalog now")
                                }
                            }
                            IconButton(
                                onClick = {
                                    val content = session.lastCatalogCapture.ifBlank {
                                        "No catalog response captured yet. Tap Refresh to probe 127.0.0.1:${health.port}."
                                    }
                                    clipboard.setText(AnnotatedString(content))
                                },
                                modifier = Modifier.testTag("opencode_copy_raw_catalog_button"),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy raw catalog response")
                            }
                        }
                        if (session.lastCatalogCapture.isBlank()) {
                            Text(
                                text = "No catalog response captured in this session yet. Tap Refresh above while OpenCode is running.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = session.lastCatalogCapture,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .padding(10.dp)
                                        .testTag("opencode_raw_catalog_text"),
                                )
                            }
                        }
                    }
                }
            }

            // 3. Android 12/13/14+ Foreground Service Rules Card
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Android 12/13/14+ Auto-Start & Foreground Rules",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OpenCodeManagerEngine.ANDROID_FGS_POLICY_NOTES.forEach { note ->
                            Text(
                                text = "• $note",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 4. Live Server & Watchdog Logs Card
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_logs_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Live OpenCode Logs (${serverLogs.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(EnvironmentCoordinator.exportRedactedLogs()))
                                },
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy redacted logs")
                            }
                            IconButton(onClick = { EnvironmentCoordinator.clearLogs() }) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear logs")
                            }
                        }
                        if (serverLogs.isEmpty()) {
                            Text(
                                text = "No OpenCode server logs recorded in this session yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    serverLogs.takeLast(35).forEach { entry ->
                                        Text(
                                            text = "[${entry.timestamp}][${entry.tag}] ${entry.message}",
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    pendingStreamingAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingStreamingAction = null },
            title = { Text(stringResource(R.string.opencode_streaming_title)) },
            text = { Text(stringResource(R.string.opencode_streaming_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        val run = action
                        pendingStreamingAction = null
                        run()
                    },
                    modifier = Modifier.testTag("opencode_streaming_continue"),
                ) { Text(stringResource(R.string.opencode_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingStreamingAction = null }) { Text("Cancel") }
            },
        )
    }

    if (showReinstallConfirm) {
        AlertDialog(
            onDismissRequest = { showReinstallConfirm = false },
            title = { Text("Reinstall Latest OpenCode?") },
            text = {
                Text(
                    "This replaces only the OpenCode binary (/root/.opencode/bin/opencode) with the latest stable release when GitHub provides its SHA-256 digest. The archive is downloaded and verified before replacement. Your Linux distribution, installed packages, and all projects in /root/workspace will NOT be deleted."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReinstallConfirm = false
                        viewModel.reinstallOpenCodePreservingLinux()
                    },
                    modifier = Modifier.testTag("confirm_reinstall_opencode_button"),
                ) {
                    Text("Reinstall OpenCode")
                }
            },
            dismissButton = {
                TextButton(onClick = { showReinstallConfirm = false }) { Text("Cancel") }
            },
        )
    }

    if (showUnverifiedScriptConfirm) {
        AlertDialog(
            onDismissRequest = { showUnverifiedScriptConfirm = false },
            title = { Text("Run Unverified Install Script?") },
            text = {
                Text(
                    "Warning: This runs `curl -fsSL https://opencode.ai/v2/install | bash` WITHOUT pinned SHA-256 archive verification. " +
                        "Infinity Code disables this by default to protect against supply-chain tampering. " +
                        "Only proceed if you explicitly trust the remote script and need an unpinned target (e.g. musl/Alpine)."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnverifiedScriptConfirm = false
                        viewModel.installUnverifiedOpenCodeScriptConfirmed()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_unverified_opencode_button"),
                ) {
                    Text("I Understand — Run Unverified")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnverifiedScriptConfirm = false }) { Text("Cancel") }
            },
        )
    }

    if (showCustomAgentDialog) {
        CustomAgentEditorDialog(
            initialAgent = editingCustomAgent,
            onDismiss = {
                showCustomAgentDialog = false
                editingCustomAgent = null
            },
            onSave = { saved ->
                viewModel.saveCustomAgent(saved)
                showCustomAgentDialog = false
                editingCustomAgent = null
            },
            onDelete = editingCustomAgent?.let { target ->
                {
                    viewModel.deleteCustomAgent(target.id)
                    showCustomAgentDialog = false
                    editingCustomAgent = null
                }
            },
        )
    }
}

@Composable
private fun CheckItemRow(label: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (ok) SuccessGreen else WarningAmber,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(116.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}
