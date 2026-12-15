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
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.data.db.InstalledPluginEntity
import com.infinitycode.engine.PluginManagerEngine
import com.infinitycode.engine.PluginManifest
import com.infinitycode.viewmodel.PluginViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PluginManagerScreen(
    viewModel: PluginViewModel,
    onBack: () -> Unit,
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    var sourceUrlInput by remember { mutableStateOf(ui.catalogSourceUrl) }
    var showRawManifestDialog by remember { mutableStateOf(false) }
    var pendingInstallManifest by remember { mutableStateOf<PluginManifest?>(null) }
    var configuringPlugin by remember { mutableStateOf<InstalledPluginEntity?>(null) }
    var pendingUninstallPlugin by remember { mutableStateOf<InstalledPluginEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Plugin Manager", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${ui.installedPlugins.size} installed · real manifests & SHA-256 verified",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("plugin_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { showRawManifestDialog = true },
                        modifier = Modifier.testTag("plugin_paste_manifest_button"),
                    ) {
                        Text("Local JSON")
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
                .testTag("plugin_manager_screen"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Trust Boundary Disclosure
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = PluginManagerEngine.TRUST_BOUNDARY_DISCLOSURE,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Real Catalog / Manifest URL Source (NO fake marketplace entries!)
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().testTag("plugin_source_card"),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Load Real Plugin Catalog or Manifest URL", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "No fake marketplace entries are bundled. Enter a real HTTPS plugin catalog JSON URL, direct manifest URL, or use Local JSON above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = sourceUrlInput,
                            onValueChange = { sourceUrlInput = it },
                            label = { Text("Catalog or Manifest URL") },
                            placeholder = { Text("https://example.org/opencode-plugins.json") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("plugin_url_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.fetchCatalogFromUrl(sourceUrlInput) },
                                enabled = !ui.isFetching && sourceUrlInput.isNotBlank(),
                                modifier = Modifier.testTag("plugin_fetch_button"),
                            ) {
                                if (ui.isFetching) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text("Fetch & Validate")
                            }
                        }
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
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                        modifier = Modifier.fillMaxWidth().testTag("plugin_error_banner"),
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

            if (ui.discoveredManifests.isNotEmpty()) {
                item {
                    Text(
                        text = "Validated Manifests (${ui.discoveredManifests.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(ui.discoveredManifests, key = { "manifest_${it.id}_${it.version}" }) { manifest ->
                    val installed = ui.installedPlugins.firstOrNull { it.id == manifest.id }
                    val isBusy = ui.isInstallingId == manifest.id
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("plugin_manifest_${manifest.id}"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${manifest.name} v${manifest.version}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "Publisher: ${manifest.publisher} · Compat: ${manifest.compatibility}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (manifest.description.isNotBlank()) {
                                Text(manifest.description, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                text = "SHA-256: ${manifest.sha256.take(24)}…",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (manifest.requestedPermissions.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    manifest.requestedPermissions.forEach { perm ->
                                        Surface(shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.secondaryContainer) {
                                            Text(perm, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                        }
                                    }
                                }
                            }
                            FilledTonalButton(
                                onClick = { pendingInstallManifest = manifest },
                                enabled = !isBusy,
                                modifier = Modifier.testTag("plugin_install_${manifest.id}"),
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                } else {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(
                                    when {
                                        installed == null -> "Review Permissions & Install"
                                        installed.version != manifest.version -> "Update (${installed.version} → ${manifest.version})"
                                        else -> "Reinstall"
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Installed Plugins (${ui.installedPlugins.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("plugin_trust_boundary"),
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
                            text = PluginManagerEngine.TRUST_BOUNDARY_DISCLOSURE,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (ui.installedPlugins.isEmpty()) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("plugin_empty_installed"),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Extension, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("No plugins installed yet", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                text = "Fetch a real catalog/manifest URL or import a validated local JSON manifest above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(ui.installedPlugins, key = { it.id }) { plugin ->
                    val perms = remember(plugin.permissionsJson) { PluginManagerEngine.parseStringList(plugin.permissionsJson) }
                    val requestedPerms = remember(plugin.requestedPermissionsJson) {
                        PluginManagerEngine.parseStringList(plugin.requestedPermissionsJson)
                    }
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("installed_plugin_${plugin.id}"),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${plugin.name} v${plugin.version}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = "${plugin.publisher} · ${plugin.compatibility}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = plugin.enabled,
                                    onCheckedChange = { viewModel.togglePluginEnabled(plugin.id, it) },
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = "SHA-256 verified: ${plugin.sha256.take(20)}…",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            if (perms.isNotEmpty() || requestedPerms.isNotEmpty()) {
                                Text(
                                    text = "Permissions approved ${perms.size}/${requestedPerms.size}: ${perms.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { configuringPlugin = plugin }) {
                                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Configure")
                                }
                                IconButton(onClick = { pendingUninstallPlugin = plugin }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Uninstall ${plugin.name}", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    // Mandatory Pre-Install Permission & Trust Boundary Review Dialog
    pendingInstallManifest?.let { m ->
        AlertDialog(
            onDismissRequest = { pendingInstallManifest = null },
            title = { Text("Install ${m.name} v${m.version}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Publisher: ${m.publisher}\nCompatibility: ${m.compatibility}\nSHA-256: ${m.sha256.take(24)}…", style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = if (m.requestedPermissions.isEmpty()) {
                            "Requested permissions: None declared"
                        } else {
                            "Requested permissions:\n• " + m.requestedPermissions.joinToString("\n• ")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = PluginManagerEngine.TRUST_BOUNDARY_DISCLOSURE,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.installOrUpdateApproved(m, permissionsApproved = true)
                        pendingInstallManifest = null
                    },
                    modifier = Modifier.testTag("plugin_approve_install_button"),
                ) {
                    Text("Approve & Install")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingInstallManifest = null }) { Text("Deny") }
            },
        )
    }

    if (showRawManifestDialog) {
        var rawJson by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showRawManifestDialog = false },
            title = { Text("Validate Local Plugin Manifest JSON") },
            text = {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    label = { Text("Manifest JSON") },
                    placeholder = { Text("{\"id\":\"my-plugin\",\"name\":\"...\",\"publisher\":\"...\",\"version\":\"1.0.0\",\"downloadUrl\":\"https://...\",\"sha256\":\"...\"}") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth().testTag("plugin_raw_manifest_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importRawManifestJson(rawJson)
                        showRawManifestDialog = false
                    },
                    modifier = Modifier.testTag("plugin_validate_json_button"),
                ) {
                    Text("Validate")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRawManifestDialog = false }) { Text("Cancel") }
            },
        )
    }

    configuringPlugin?.let { plugin ->
        var cfg by remember(plugin.id) { mutableStateOf(plugin.configJson) }
        AlertDialog(
            onDismissRequest = { configuringPlugin = null },
            title = { Text("Configure ${plugin.name}") },
            text = {
                OutlinedTextField(
                    value = cfg,
                    onValueChange = { cfg = it },
                    label = { Text("Plugin Config JSON") },
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updatePluginConfigJson(plugin.id, cfg)
                    configuringPlugin = null
                }) { Text("Save Config") }
            },
            dismissButton = {
                TextButton(onClick = { configuringPlugin = null }) { Text("Cancel") }
            },
        )
    }

    pendingUninstallPlugin?.let { plugin ->
        AlertDialog(
            onDismissRequest = { pendingUninstallPlugin = null },
            title = { Text("Uninstall ${plugin.name}?") },
            text = { Text("This deletes the plugin files from PRoot and removes it from opencode.json.") },
            confirmButton = {
                Button(onClick = {
                    viewModel.uninstallPlugin(plugin.id)
                    pendingUninstallPlugin = null
                }) { Text("Uninstall") }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstallPlugin = null }) { Text("Cancel") }
            },
        )
    }
}
