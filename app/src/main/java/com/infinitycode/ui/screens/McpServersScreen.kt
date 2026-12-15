package com.infinitycode.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.mcp.McpDialogState
import com.infinitycode.mcp.McpDraft
import com.infinitycode.mcp.McpPresetSpec
import com.infinitycode.mcp.McpPresetTile
import com.infinitycode.mcp.McpScreenLogic
import com.infinitycode.mcp.McpScreenMessage
import com.infinitycode.mcp.McpScreenState
import com.infinitycode.mcp.McpServer
import com.infinitycode.mcp.McpServerRow
import com.infinitycode.mcp.McpStatus
import com.infinitycode.mcp.McpStatusTone
import com.infinitycode.ui.components.InfinityGlassCard
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.McpServersViewModel

/**
 * OpenCode's MCP servers page: quick presets and the repository-backed server list with per-row
 * switch, edit and delete. This file only renders state and forwards events to the ViewModel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpServersScreen(
    viewModel: McpServersViewModel,
    onBack: () -> Unit,
    onOpenMcpManager: () -> Unit = {},
    onOpenRea: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { viewModel.onScreenOpened() }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message.text(context))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.mcp_servers_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.mcp_servers_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("mcp_servers_back"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back_content_desc),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenMcpManager,
                        modifier = Modifier.testTag("mcp_servers_open_manager"),
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = stringResource(R.string.mcp_open_manager),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("mcp_servers_screen"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ToolsCard(
                    loading = state.loading,
                    presets = state.presets,
                    onRefresh = viewModel::refresh,
                    onPreset = viewModel::openPreset,
                    onOpenRea = onOpenRea,
                )
                ServersCard(
                    state = state,
                    onToggle = viewModel::setEnabled,
                    onEdit = viewModel::openEdit,
                    onRemove = viewModel::requestRemove,
                    onOpenRea = onOpenRea,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    state.dialog?.let { dialog ->
        McpServerDialog(
            dialog = dialog,
            onDraftChange = viewModel::updateDraft,
            onTransportChange = viewModel::switchTransport,
            onDismiss = viewModel::dismissDialog,
            onSave = viewModel::save,
        )
    }

    state.pendingRemoveName?.let { name ->
        AlertDialog(
            onDismissRequest = viewModel::cancelRemove,
            title = { Text(stringResource(R.string.mcp_remove_title, name)) },
            text = { Text(stringResource(R.string.mcp_remove_message)) },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmRemove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.testTag("mcp_remove_confirm"),
                ) {
                    Text(stringResource(R.string.mcp_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelRemove) {
                    Text(stringResource(R.string.mcp_cancel))
                }
            },
        )
    }
}

@Composable
private fun ToolsCard(
    loading: Boolean,
    presets: List<McpPresetTile>,
    onRefresh: () -> Unit,
    onPreset: (McpPresetSpec) -> Unit,
    onOpenRea: () -> Unit,
) {
    InfinityGlassCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.mcp_tools_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("mcp_refresh_button"),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.mcp_refresh),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.mcp_tools_helper),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.mcp_quick_presets),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        presets.chunked(2).forEach { rowTiles ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowTiles.forEach { tile ->
                    PresetTile(
                        tile = tile,
                        modifier = Modifier.weight(1f),
                        onPreset = onPreset,
                        onOpenRea = onOpenRea,
                    )
                }
                if (rowTiles.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PresetTile(
    tile: McpPresetTile,
    modifier: Modifier,
    onPreset: (McpPresetSpec) -> Unit,
    onOpenRea: () -> Unit,
) {
    val accent = when (tile.spec.id) {
        "plugin_developer" -> MaterialTheme.colorScheme.secondary
        "browser" -> MaterialTheme.colorScheme.primary
        "terminal" -> MaterialTheme.colorScheme.tertiary
        "notes" -> MaterialTheme.colorScheme.secondary
        "theme" -> MaterialTheme.colorScheme.tertiary
        "language" -> MaterialTheme.colorScheme.primary
        "stitch" -> MaterialTheme.colorScheme.tertiary
        "rea" -> MaterialTheme.colorScheme.secondary
        "rea_engine" -> MaterialTheme.colorScheme.tertiary
        "craft_anything" -> MaterialTheme.colorScheme.secondary
        "custom" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.primary
    }
    val icon = when (tile.spec.id) {
        "plugin_developer" -> Icons.Rounded.Extension
        "browser" -> Icons.Rounded.Language
        "terminal" -> Icons.Rounded.Terminal
        "notes" -> Icons.Rounded.EditNote
        "theme" -> Icons.Rounded.Palette
        "language" -> Icons.Rounded.Translate
        "stitch" -> Icons.Rounded.AutoAwesome
        "rea" -> Icons.Rounded.BugReport
        "rea_engine" -> Icons.Rounded.BugReport
        "craft_anything" -> Icons.Rounded.Extension
        "custom" -> Icons.Rounded.Add
        else -> Icons.Rounded.Hub
    }
    val navigationTile = tile.spec.kind == com.infinitycode.mcp.McpPresetKind.REA_PAGE
    val enabled = navigationTile || !tile.added
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .alpha(if (enabled) 1f else 0.62f)
            .clickable(enabled = enabled) {
                if (navigationTile) onOpenRea() else onPreset(tile.spec)
            }
            .testTag("mcp_preset_${tile.spec.id}"),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(presetNameRes(tile.spec.id)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tile.added) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = stringResource(R.string.mcp_added),
                        tint = SuccessGreen,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = when {
                    tile.reaState != null -> reaTileStateLabel(tile.reaState)
                    tile.added -> stringResource(R.string.mcp_added)
                    else -> stringResource(presetSubtitleRes(tile.spec.id))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun reaTileStateLabel(state: com.infinitycode.mcp.ReaPresetTileState): String = when (state) {
    com.infinitycode.mcp.ReaPresetTileState.SETUP -> stringResource(R.string.mcp_preset_setup_on_rea_page)
    com.infinitycode.mcp.ReaPresetTileState.ENABLED -> stringResource(R.string.mcp_rea_state_enabled)
    com.infinitycode.mcp.ReaPresetTileState.DISABLED -> stringResource(R.string.mcp_rea_state_disabled)
    com.infinitycode.mcp.ReaPresetTileState.USER_EDITED -> stringResource(R.string.mcp_rea_state_user_edited)
}

@Composable
private fun ServersCard(
    state: McpScreenState,
    onToggle: (String, Boolean) -> Unit,
    onEdit: (McpServer) -> Unit,
    onRemove: (String) -> Unit,
    onOpenRea: () -> Unit,
) {
    InfinityGlassCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
    ) {
        Text(
            text = stringResource(R.string.mcp_servers_card_title, state.serverCount),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        state.loadError?.let { detail ->
            Text(
                text = stringResource(R.string.mcp_load_error, detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp).testTag("mcp_load_error"),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.servers.isEmpty() && !state.loading) {
            Text(
                text = stringResource(R.string.mcp_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.rows.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
            }
            ServerRow(
                row = row,
                busyToggleName = state.busyToggleName,
                onToggle = onToggle,
                onEdit = onEdit,
                onRemove = onRemove,
                onOpenRea = onOpenRea,
            )
        }
    }
}

@Composable
private fun ServerRow(
    row: McpServerRow,
    busyToggleName: String?,
    onToggle: (String, Boolean) -> Unit,
    onEdit: (McpServer) -> Unit,
    onRemove: (String) -> Unit,
    onOpenRea: () -> Unit,
) {
    val server = row.server
    Column(modifier = Modifier.fillMaxWidth().testTag("mcp_server_${server.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Hub,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = server.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val target = McpScreenLogic.targetOf(server.config)
                if (target.isNotBlank()) {
                    Text(
                        text = target,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = statusLabel(row.status, server.statusRaw, row.showConfigSuffix),
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor(row.status),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.status == McpStatus.FAILED && !server.error.isNullOrBlank()) {
                    Text(
                        text = server.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (busyToggleName == server.name) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Switch(
                    checked = row.status != McpStatus.DISABLED,
                    onCheckedChange = { onToggle(server.name, it) },
                    enabled = busyToggleName == null,
                    modifier = Modifier
                        .semantics { contentDescription = server.name }
                        .testTag("mcp_server_switch_${server.name}"),
                )
            }
        }
        when {
            row.dbManaged -> Text(
                text = stringResource(R.string.mcp_managed_in_manager),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 46.dp, top = 6.dp),
            )
            row.reaManaged -> Row(
                modifier = Modifier.fillMaxWidth().padding(start = 46.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.mcp_managed_on_rea_page),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenRea,
                    modifier = Modifier.testTag("mcp_server_manage_rea_${server.name}"),
                ) {
                    Text(stringResource(R.string.rea_manage))
                }
            }
            row.canEdit || row.canDelete -> Row(
                modifier = Modifier.fillMaxWidth().padding(start = 46.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (row.canEdit) {
                    TextButton(
                        onClick = { onEdit(server) },
                        modifier = Modifier.testTag("mcp_server_edit_${server.name}"),
                    ) {
                        Text(stringResource(R.string.mcp_edit))
                    }
                }
                if (row.canDelete) {
                    IconButton(
                        onClick = { onRemove(server.name) },
                        modifier = Modifier.testTag("mcp_server_delete_${server.name}"),
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.mcp_remove_desc, server.name),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun McpServerDialog(
    dialog: McpDialogState,
    onDraftChange: (McpDraft) -> Unit,
    onTransportChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val draft = dialog.draft
    AlertDialog(
        onDismissRequest = { if (!dialog.saving) onDismiss() },
        title = {
            Text(
                if (dialog.editing) {
                    stringResource(R.string.mcp_dialog_edit_title, draft.name)
                } else {
                    stringResource(R.string.mcp_dialog_add_title)
                },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { onDraftChange(draft.copy(name = it)) },
                    label = { Text(stringResource(R.string.mcp_dialog_name)) },
                    singleLine = true,
                    readOnly = dialog.nameLocked,
                    isError = dialog.nameInvalid,
                    supportingText = if (dialog.nameInvalid) {
                        { Text(stringResource(R.string.mcp_dialog_name_error)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth().testTag("mcp_dialog_name"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = draft.remote,
                        onClick = { onTransportChange(true) },
                        label = { Text(stringResource(R.string.mcp_dialog_remote)) },
                        modifier = Modifier.testTag("mcp_dialog_remote"),
                    )
                    FilterChip(
                        selected = !draft.remote,
                        onClick = { onTransportChange(false) },
                        label = { Text(stringResource(R.string.mcp_dialog_local)) },
                        modifier = Modifier.testTag("mcp_dialog_local"),
                    )
                }
                if (draft.remote) {
                    OutlinedTextField(
                        value = draft.url,
                        onValueChange = { onDraftChange(draft.copy(url = it)) },
                        label = { Text(stringResource(R.string.mcp_dialog_url)) },
                        placeholder = { Text(stringResource(R.string.mcp_dialog_url_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_dialog_url"),
                    )
                    OutlinedTextField(
                        value = draft.headers,
                        onValueChange = { onDraftChange(draft.copy(headers = it)) },
                        label = { Text(stringResource(R.string.mcp_dialog_headers)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_dialog_headers"),
                    )
                } else {
                    OutlinedTextField(
                        value = draft.command,
                        onValueChange = { onDraftChange(draft.copy(command = it)) },
                        label = { Text(stringResource(R.string.mcp_dialog_command)) },
                        placeholder = { Text(stringResource(R.string.mcp_dialog_command_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_dialog_command"),
                    )
                    OutlinedTextField(
                        value = draft.env,
                        onValueChange = { onDraftChange(draft.copy(env = it)) },
                        label = { Text(stringResource(R.string.mcp_dialog_env)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("mcp_dialog_env"),
                    )
                    Text(
                        text = stringResource(R.string.mcp_dialog_local_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                dialog.errorDetail?.let { detail ->
                    Text(
                        text = stringResource(R.string.mcp_dialog_save_failed, detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("mcp_dialog_error"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = dialog.canSave,
                modifier = Modifier.testTag("mcp_dialog_save"),
            ) {
                if (dialog.saving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.mcp_dialog_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !dialog.saving) {
                Text(stringResource(R.string.mcp_cancel))
            }
        },
    )
}

@Composable
private fun statusLabel(status: McpStatus, raw: String?, fromConfig: Boolean): String {
    val base = when (status) {
        McpStatus.CONNECTED -> stringResource(R.string.mcp_status_connected)
        McpStatus.FAILED -> stringResource(R.string.mcp_status_failed)
        McpStatus.DISABLED -> stringResource(R.string.mcp_status_disabled)
        McpStatus.NEEDS_AUTH -> stringResource(R.string.mcp_status_needs_auth)
        McpStatus.PENDING -> stringResource(R.string.mcp_status_pending)
        McpStatus.NOT_STARTED -> stringResource(R.string.mcp_status_not_started)
        McpStatus.OTHER -> raw.orEmpty()
    }
    return if (fromConfig) base + stringResource(R.string.mcp_status_from_config) else base
}

@Composable
private fun statusColor(status: McpStatus) = when (McpScreenLogic.toneOf(status)) {
    McpStatusTone.ACCENT -> SuccessGreen
    McpStatusTone.ERROR -> MaterialTheme.colorScheme.error
    McpStatusTone.WARNING -> WarningAmber
    McpStatusTone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun presetNameRes(id: String): Int = when (com.infinitycode.rea.ReaScreenLogic.presetDisplayNameKey(id)) {
    "plugin_developer" -> R.string.mcp_preset_plugin_developer
    "browser" -> R.string.mcp_preset_browser
    "terminal" -> R.string.mcp_preset_terminal
    "notes" -> R.string.mcp_preset_notes
    "theme" -> R.string.mcp_preset_theme
    "language" -> R.string.mcp_preset_language
    "stitch" -> R.string.mcp_preset_stitch
    "analysis_tools" -> R.string.mcp_preset_analysis_tools
    "rea_engine" -> R.string.mcp_preset_rea_engine
    "craft_anything" -> R.string.mcp_preset_craft_anything
    else -> R.string.mcp_preset_custom
}

private fun presetSubtitleRes(id: String): Int = when (id) {
    "plugin_developer" -> R.string.mcp_preset_plugin_developer_subtitle
    "browser" -> R.string.mcp_preset_browser_subtitle
    "terminal" -> R.string.mcp_preset_terminal_subtitle
    "notes" -> R.string.mcp_preset_notes_subtitle
    "theme" -> R.string.mcp_preset_theme_subtitle
    "language" -> R.string.mcp_preset_language_subtitle
    "stitch" -> R.string.mcp_preset_stitch_subtitle
    "rea" -> R.string.mcp_preset_rea_subtitle
    "rea_engine" -> R.string.mcp_preset_rea_engine_subtitle
    "craft_anything" -> R.string.mcp_preset_craft_anything_subtitle
    else -> R.string.mcp_preset_custom_subtitle
}

private fun McpScreenMessage.text(context: Context): String = when (this) {
    is McpScreenMessage.Saved -> context.getString(R.string.mcp_message_saved, name)
    is McpScreenMessage.SaveFailed -> context.getString(R.string.mcp_message_save_failed, detail)
    is McpScreenMessage.Enabled -> context.getString(R.string.mcp_message_enabled, name)
    is McpScreenMessage.Disabled -> context.getString(R.string.mcp_message_disabled, name)
    is McpScreenMessage.ToggleFailed -> context.getString(R.string.mcp_message_toggle_failed, name, detail)
    is McpScreenMessage.Removed -> context.getString(R.string.mcp_message_removed, name)
    is McpScreenMessage.RemoveFailed -> context.getString(R.string.mcp_message_remove_failed, detail)
}
