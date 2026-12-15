package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import com.infinitycode.engine.McpEngine
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.McpServerInput
import com.infinitycode.viewmodel.McpViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun McpManagerScreen(
    viewModel: McpViewModel,
    onBack: () -> Unit,
    onOpenAutomationSettings: () -> Unit = {},
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    var showEditorDialog by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<McpServerEntity?>(null) }
    var pendingConsentServer by remember { mutableStateOf<McpServerEntity?>(null) }
    var pendingDeleteServer by remember { mutableStateOf<McpServerEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("MCP Servers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${ui.servers.count { it.enabled }} enabled · stdio & HTTP transports",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("mcp_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingServer = null
                    showEditorDialog = true
                },
                modifier = Modifier.testTag("mcp_add_button"),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Add MCP server")
            }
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
                .testTag("mcp_manager_screen"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Rounded.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Security: Untrusted stdio commands require your explicit consent before running. Environment variables are encrypted via Android Keystore, and all MCP tool output is treated strictly as untrusted data.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (!ui.bannerMessage.isNullOrBlank()) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(ui.bannerMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = { viewModel.clearMessages() }) { Text("OK") }
                        }
                    }
                }
            }

            if (!ui.errorMessage.isNullOrBlank()) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = ui.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            if (ui.servers.isEmpty()) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("mcp_empty_state"),
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.Extension, contentDescription = null, modifier = Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("No MCP servers configured", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "Add a local stdio MCP command or remote HTTP MCP endpoint to inspect tools, test connectivity, and configure per-tool permissions.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(ui.servers, key = { it.id }) { srv ->
                    val tools = remember(srv.cachedToolsJson) { McpEngine.parseToolsCache(srv.cachedToolsJson) }
                    val perToolPolicies = remember(srv.toolPermissionsJson) { McpEngine.parseToolPermissions(srv.toolPermissionsJson) }
                    val logs = ui.logsByServer[srv.id].orEmpty()
                    val isTesting = ui.testingServerId == srv.id

                    val isBuiltinAutomation = McpEngine.isBuiltinAutomationServer(srv)
                    val needsConsent = McpEngine.requiresExplicitConsent(srv) && !srv.userConsented

                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("mcp_card_${srv.id}"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(srv.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        if (isBuiltinAutomation) {
                                            Surface(
                                                shape = MaterialTheme.shapes.extraSmall,
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                            ) {
                                                Text(
                                                    text = "Built-in",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = when {
                                            isBuiltinAutomation -> "Built-in loopback HTTP · Android Accessibility (code-gated)"
                                            srv.mcpTransport == McpTransport.STDIO -> {
                                                val args = McpEngine.parseArgsJson(srv.argsJson).joinToString(" ")
                                                "stdio · ${srv.command} $args".trim()
                                            }
                                            else -> "HTTP · ${srv.endpointUrl}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = srv.enabled,
                                    onCheckedChange = { wantEnabled ->
                                        if (wantEnabled && needsConsent) {
                                            pendingConsentServer = srv
                                        } else {
                                            viewModel.toggleEnabled(srv.id, wantEnabled)
                                        }
                                    },
                                    modifier = Modifier.testTag("mcp_toggle_${srv.id}"),
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val statusColor = when {
                                    srv.lastStatus.startsWith("Connected") || srv.lastStatus.contains("Consented") -> SuccessGreen
                                    srv.lastStatus.contains("Fail") || srv.lastStatus.contains("Timed Out") -> ErrorRed
                                    else -> WarningAmber
                                }
                                Text(
                                    text = "Status: ${srv.lastStatus}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor,
                                )
                                if (needsConsent) {
                                    Surface(
                                        shape = MaterialTheme.shapes.extraSmall,
                                        color = MaterialTheme.colorScheme.errorContainer,
                                    ) {
                                        Text(
                                            text = "Consent Required",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }

                            if (srv.lastError.isNotBlank()) {
                                Text(
                                    text = srv.lastError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }

                            // Per-server default permission selector
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text("Default tool policy:", style = MaterialTheme.typography.labelSmall)
                                McpPermissionPolicy.entries.forEach { policy ->
                                    FilterChip(
                                        selected = srv.defaultPolicy == policy,
                                        onClick = { viewModel.setServerDefaultPermission(srv.id, policy) },
                                        label = { Text(policy.label) },
                                    )
                                }
                            }

                            // Action row
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        if (needsConsent) {
                                            pendingConsentServer = srv
                                        } else {
                                            viewModel.testServerConnection(srv.id)
                                        }
                                    },
                                    enabled = !isTesting,
                                    modifier = Modifier.testTag("mcp_test_${srv.id}"),
                                ) {
                                    if (isTesting) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(if (needsConsent) "Review & Test" else "Test Connection")
                                }
                                if (isBuiltinAutomation) {
                                    OutlinedButton(
                                        onClick = onOpenAutomationSettings,
                                        modifier = Modifier.testTag("mcp_open_automation_settings_button"),
                                    ) {
                                        Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Automation Settings")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            editingServer = srv
                                            showEditorDialog = true
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Edit")
                                    }
                                    IconButton(onClick = { pendingDeleteServer = srv }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove ${srv.name}", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }

                            // Discovered tools + per-tool permissions
                            if (tools.isNotEmpty()) {
                                HorizontalDivider()
                                Text(
                                    text = "Discovered Tools (${tools.size}) · untrusted output",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                tools.forEach { tool ->
                                    val effective = perToolPolicies[tool.name] ?: srv.defaultPolicy
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(tool.name, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                            if (tool.description.isNotBlank()) {
                                                Text(
                                                    text = tool.description,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                val next = when (effective) {
                                                    McpPermissionPolicy.ASK -> McpPermissionPolicy.ALLOW
                                                    McpPermissionPolicy.ALLOW -> McpPermissionPolicy.DENY
                                                    McpPermissionPolicy.DENY -> McpPermissionPolicy.ASK
                                                }
                                                viewModel.setToolPermission(srv.id, tool.name, next)
                                            },
                                        ) {
                                            Text(effective.label)
                                        }
                                    }
                                }
                            }

                            if (logs.isNotEmpty()) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        logs.forEach { line ->
                                            Text(line, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(72.dp)) }
        }
    }

    if (showEditorDialog) {
        McpEditorDialog(
            initial = editingServer,
            onDismiss = { showEditorDialog = false },
            onSave = { input ->
                viewModel.saveServer(input)
                showEditorDialog = false
            },
        )
    }

    pendingConsentServer?.let { srv ->
        val isAutomation = McpEngine.isBuiltinAutomationServer(srv)
        AlertDialog(
            onDismissRequest = { pendingConsentServer = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = WarningAmber) },
            title = {
                Text(
                    if (isAutomation) "Enable Android Automation MCP?" else "Run untrusted stdio command?"
                )
            },
            text = {
                if (isAutomation) {
                    Text(
                        "Built-in server '${srv.name}' exposes screen reading, screenshots (Android 11+), and UI gestures via Android's Accessibility Service.\n\n" +
                            "Safeguards enforced in code:\n" +
                            "• Works only after you turn on Accessibility in Settings > Automation.\n" +
                            "• Works only inside chats where you explicitly enable phone control.\n" +
                            "• Sensitive fields, permission dialogs, destructive actions, and new/idle sessions always block behind a Deny-by-default confirmation dialog."
                    )
                } else {
                    val args = McpEngine.parseArgsJson(srv.argsJson).joinToString(" ")
                    Text(
                        "MCP server '${srv.name}' will execute inside your PRoot Linux environment:\n\n" +
                            "${srv.command} $args\n\n" +
                            "Only approve commands from sources you trust. Tool outputs are treated as untrusted text."
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.grantServerConsent(srv.id)
                        viewModel.testServerConnection(srv.id)
                        pendingConsentServer = null
                    },
                    modifier = Modifier.testTag("mcp_confirm_consent_button"),
                ) {
                    Text("Approve & Test")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConsentServer = null }) { Text("Cancel") }
            },
        )
    }

    pendingDeleteServer?.let { srv ->
        AlertDialog(
            onDismissRequest = { pendingDeleteServer = null },
            title = { Text("Remove ${srv.name}?") },
            text = { Text("This deletes the MCP server configuration and its encrypted environment variables.") },
            confirmButton = {
                Button(onClick = {
                    viewModel.deleteServer(srv.id)
                    pendingDeleteServer = null
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteServer = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun McpEditorDialog(
    initial: McpServerEntity?,
    onDismiss: () -> Unit,
    onSave: (McpServerInput) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var transport by remember { mutableStateOf(initial?.mcpTransport ?: McpTransport.STDIO) }
    var command by remember { mutableStateOf(initial?.command.orEmpty()) }
    var argsText by remember { mutableStateOf(initial?.let { McpEngine.parseArgsJson(it.argsJson).joinToString("\n") }.orEmpty()) }
    var endpointUrl by remember { mutableStateOf(initial?.endpointUrl.orEmpty()) }
    var envText by remember { mutableStateOf("") }
    var policy by remember { mutableStateOf(initial?.defaultPolicy ?: McpPermissionPolicy.ASK) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add MCP Server" else "Edit MCP Server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("mcp_name_input"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McpTransport.entries.forEach { t ->
                        FilterChip(
                            selected = transport == t,
                            onClick = { transport = t },
                            label = { Text(t.label) },
                            modifier = Modifier.testTag("mcp_transport_${t.id}"),
                        )
                    }
                }
                if (transport == McpTransport.STDIO) {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text("Command (e.g. npx, node, python3)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_command_input"),
                    )
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        label = { Text("Arguments (one per line)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_args_input"),
                    )
                } else {
                    OutlinedTextField(
                        value = endpointUrl,
                        onValueChange = { endpointUrl = it },
                        label = { Text("HTTP Endpoint URL") },
                        placeholder = { Text("https://example.com/mcp") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_endpoint_input"),
                    )
                }
                OutlinedTextField(
                    value = envText,
                    onValueChange = { envText = it },
                    label = { Text(if (initial == null) "Env vars (KEY=VALUE per line, encrypted)" else "Update Env vars (blank keeps existing)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("mcp_env_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val argsList = argsText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    val envMap = envText.lineSequence()
                        .map { it.trim() }
                        .filter { it.contains("=") }
                        .associate { line ->
                            val idx = line.indexOf('=')
                            line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                        }
                    onSave(
                        McpServerInput(
                            id = initial?.id,
                            name = name,
                            transport = transport,
                            command = command,
                            args = argsList,
                            endpointUrl = endpointUrl,
                            envVars = envMap,
                            defaultPolicy = policy,
                            enabled = initial?.enabled ?: true,
                            userConsented = transport == McpTransport.HTTP,
                        )
                    )
                },
                modifier = Modifier.testTag("mcp_save_button"),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
