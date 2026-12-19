package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.CountKey
import com.infinitycode.viewmodel.HubRow
import com.infinitycode.viewmodel.HubRowState
import com.infinitycode.viewmodel.HubValue
import com.infinitycode.viewmodel.OpenCodeHubInputs
import com.infinitycode.viewmodel.OpenCodeHubLogic
import kotlinx.coroutines.launch

/**
 * OpenCode hub: one row for the CLI and one per section (Permissions, Custom providers,
 * MCP servers, Skills), each with a live summary. Sections not built yet show "Coming soon".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenCodeHubScreen(
    linuxInstalled: Boolean,
    cliInstalled: Boolean,
    cliVersion: String,
    permissionMode: ChatPermissionPolicy,
    modelCount: Int?,
    pluginCount: Int?,
    providerCount: Int?,
    mcpServerCount: Int?,
    skillsCount: Int? = null,
    onOpenCli: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenPlugins: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenMcpServers: () -> Unit,
    onOpenPermissions: (() -> Unit)? = null,
    onOpenSkills: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val inputs = OpenCodeHubInputs(
        linuxInstalled = linuxInstalled,
        cliInstalled = cliInstalled,
        cliVersion = cliVersion,
        permissionMode = permissionMode,
        modelCount = modelCount,
        pluginCount = pluginCount,
        providerCount = providerCount,
        mcpServerCount = mcpServerCount,
        skillsCount = skillsCount,
    )
    val rows = remember(inputs) { OpenCodeHubLogic.rows(inputs) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val comingSoon = stringResource(R.string.open_code_coming_soon)

    fun notBuilt(): () -> Unit = { scope.launch { snackbar.showSnackbar(comingSoon) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.open_code_hub_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.open_code_hub_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("open_code_hub_back")) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back_content_desc),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                HubCard {
                    val cli = rows.first { it.row == HubRow.CLI }
                    HubRowItem(
                        icon = Icons.Rounded.Terminal,
                        title = stringResource(R.string.open_code_hub_cli),
                        row = cli,
                        statusDot = cliInstalled,
                        tag = "open_code_hub_cli",
                        onClick = onOpenCli,
                    )
                }
                Spacer(Modifier.size(12.dp))
                HubCard {
                    val permissions = rows.first { it.row == HubRow.PERMISSIONS }
                    HubRowItem(
                        icon = Icons.Rounded.Tune,
                        title = stringResource(R.string.open_code_hub_permissions),
                        row = permissions,
                        tag = "open_code_hub_permissions",
                        onClick = onOpenPermissions ?: notBuilt(),
                    )
                    HubDivider()
                    val models = rows.first { it.row == HubRow.MODELS }
                    HubRowItem(
                        icon = Icons.Rounded.AutoAwesome,
                        title = stringResource(R.string.open_code_hub_models),
                        row = models,
                        tag = "open_code_hub_models",
                        onClick = onOpenModels,
                    )
                    HubDivider()
                    val plugins = rows.first { it.row == HubRow.PLUGINS }
                    HubRowItem(
                        icon = Icons.Rounded.Extension,
                        title = stringResource(R.string.open_code_hub_plugins),
                        row = plugins,
                        tag = "open_code_hub_plugins",
                        onClick = onOpenPlugins,
                    )
                    HubDivider()
                    val providers = rows.first { it.row == HubRow.PROVIDERS }
                    HubRowItem(
                        icon = Icons.Rounded.Cloud,
                        title = stringResource(R.string.open_code_hub_custom_providers),
                        row = providers,
                        tag = "open_code_hub_providers",
                        onClick = onOpenProviders,
                    )
                    HubDivider()
                    val mcp = rows.first { it.row == HubRow.MCP }
                    HubRowItem(
                        icon = Icons.Rounded.Hub,
                        title = stringResource(R.string.open_code_hub_mcp_servers),
                        row = mcp,
                        tag = "open_code_hub_mcp",
                        onClick = onOpenMcpServers,
                    )
                    HubDivider()
                    val skills = rows.first { it.row == HubRow.SKILLS }
                    HubRowItem(
                        icon = Icons.Rounded.Lightbulb,
                        title = stringResource(R.string.open_code_hub_skills),
                        row = skills,
                        tag = "open_code_hub_skills",
                        onClick = onOpenSkills ?: notBuilt(),
                    )
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun HubCard(content: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            content()
        }
    }
}

@Composable
private fun HubDivider() {
    androidx.compose.material3.HorizontalDivider(
        modifier = Modifier.padding(start = 54.dp, end = 12.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun HubRowItem(
    icon: ImageVector,
    title: String,
    row: HubRowState,
    tag: String,
    onClick: () -> Unit,
    statusDot: Boolean = false,
) {
    val clickable = row.enabled
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        HubValueText(row.value, showDot = statusDot)
        Spacer(Modifier.width(6.dp))
        if (clickable) {
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HubValueText(value: HubValue, showDot: Boolean) {
    when (value) {
        HubValue.Loading -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        is HubValue.CliVersion -> {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (value.installed) SuccessGreen else MaterialTheme.colorScheme.outline),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = if (value.installed && value.version.isNotBlank()) {
                    stringResource(R.string.open_code_hub_version, value.version)
                } else {
                    stringResource(R.string.open_code_hub_not_installed)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is HubValue.Mode -> Text(
            text = value.mode.displayName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is HubValue.Count -> Text(
            text = when (value.key) {
                CountKey.PROVIDERS -> stringResource(R.string.open_code_hub_providers_connected, value.value)
                CountKey.MCP_SERVERS -> pluralStringResource(R.plurals.mcp_server_count, value.value, value.value)
                CountKey.SKILLS -> stringResource(R.string.open_code_hub_skills_count, value.value)
                CountKey.MODELS -> stringResource(R.string.open_code_hub_models_count, value.value)
                CountKey.PLUGINS -> stringResource(R.string.open_code_hub_plugins_count, value.value)
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HubValue.ComingSoon -> Text(
            text = stringResource(R.string.open_code_coming_soon),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}