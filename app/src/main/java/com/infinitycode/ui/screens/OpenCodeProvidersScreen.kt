package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.viewmodel.AccountRow
import com.infinitycode.viewmodel.AuthField
import com.infinitycode.viewmodel.AuthIntegration
import com.infinitycode.viewmodel.AuthMethod
import com.infinitycode.viewmodel.OpenCodeProviderPortLogic
import com.infinitycode.viewmodel.OpenCodeProvidersUiState
import com.infinitycode.viewmodel.ProviderSection
import com.infinitycode.viewmodel.SignInState
import kotlinx.coroutines.delay

private data class ConnectTile(
    val id: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val providerId: String?,
)

private val CONNECT_TILES = listOf(
    ConnectTile("openai", R.string.opencode_tile_chatgpt, R.string.opencode_tile_chatgpt_sub, "openai"),
    ConnectTile("github-copilot", R.string.opencode_tile_copilot, R.string.opencode_tile_copilot_sub, null),
    ConnectTile("claude-agent", R.string.opencode_tile_claude, R.string.opencode_tile_claude_sub, "anthropic"),
    ConnectTile("xai", R.string.opencode_tile_grok, R.string.opencode_tile_grok_sub, null),
    ConnectTile("opencode", R.string.opencode_tile_zen, R.string.opencode_tile_zen_sub, "opencode"),
    ConnectTile("opencode-go", R.string.opencode_tile_go, R.string.opencode_tile_go_sub, null),
    ConnectTile("openrouter", R.string.opencode_tile_openrouter, R.string.opencode_tile_openrouter_sub, "openrouter"),
    ConnectTile("anthropic", R.string.opencode_tile_anthropic, R.string.opencode_tile_anthropic_sub, "anthropic"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenCodeProvidersScreen(
    uiState: OpenCodeProvidersUiState,
    providers: List<ProviderConfigEntity>,
    models: List<CachedCatalogModelEntity>,
    onRefresh: () -> Unit,
    onAddAccount: () -> Unit,
    onConnectProvider: (String?) -> Unit,
    onEditProvider: (ProviderConfigEntity) -> Unit,
    onDisconnectProvider: (String) -> Unit,
    onSetActiveProvider: (String) -> Unit,
    onActivateCredential: (String) -> Unit = {},
    onDisconnectCredential: (String) -> Unit,
    onToggleProvider: (String) -> Unit,
    onToggleModel: (String) -> Unit,
    onSignInKey: (String, String, String, Map<String, String>) -> Unit,
    onSignInExternal: (String, String, Map<String, String>) -> Unit,
    onSignInOAuth: (String, String, Map<String, String>) -> Unit = { _, _, _ -> },
    onSubmitOAuthCode: (String) -> Unit = {},
    onCancelSignIn: () -> Unit = {},
    onDismissMessages: () -> Unit,
    onBack: () -> Unit,
) {
    var pendingDisconnectProvider by remember { mutableStateOf<ProviderConfigEntity?>(null) }
    var showAllProviders by remember { mutableStateOf(false) }
    var sheetQuery by remember { mutableStateOf("") }
    var signInTarget by remember { mutableStateOf<AuthIntegration?>(null) }
    var selectedMethodId by remember { mutableStateOf<String?>(null) }
    var methodAnswers by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var apiKey by remember { mutableStateOf("") }
    var pastedCode by remember { mutableStateOf("") }
    var expandedProviders by remember { mutableStateOf(emptySet<String>()) }
    // Real registry size from OpenCode; never a hardcoded number.
    val registryCount = if (uiState.integrations.isNotEmpty()) uiState.integrations.size else providers.size

    fun openSignIn(integration: AuthIntegration) {
        signInTarget = integration
        selectedMethodId = integration.signInMethods.singleOrNull()?.id
        methodAnswers = emptyMap()
        apiKey = ""
        pastedCode = ""
        onCancelSignIn()
    }

    fun startConnect(tile: ConnectTile) {
        val integration = uiState.integrations.firstOrNull { it.id == tile.id }
        if (uiState.integrationSupported && integration != null && integration.signInMethods.isNotEmpty()) {
            openSignIn(integration)
        } else {
            onConnectProvider(tile.providerId)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.opencode_providers_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.opencode_providers_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("opencode_providers_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back_content_desc))
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, modifier = Modifier.testTag("opencode_providers_refresh")) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mcp_refresh))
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
                .testTag("opencode_providers_screen"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!uiState.bannerMessage.isNullOrBlank() || !uiState.errorMessage.isNullOrBlank() || uiState.serverUnavailable) {
                item {
                    val isError = !uiState.errorMessage.isNullOrBlank()
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = uiState.errorMessage
                                    ?: uiState.bannerMessage
                                    ?: stringResource(R.string.opencode_providers_starting),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (isError || !uiState.bannerMessage.isNullOrBlank()) {
                                TextButton(onClick = onDismissMessages) { Text(stringResource(R.string.opencode_skills_ok)) }
                            }
                        }
                    }
                }
            }

            // 1. Your providers
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_providers_accounts_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.opencode_providers_your),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (uiState.loading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                TextButton(
                                    onClick = onAddAccount,
                                    modifier = Modifier.testTag("opencode_providers_add_account"),
                                ) {
                                    Text(stringResource(R.string.opencode_providers_add_account))
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.opencode_providers_your_help, models.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        providers.filter { OpenCodeProviderPortLogic.sectionFor(it.providerType) == ProviderSection.YOUR_PROVIDERS }.forEach { provider ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = provider.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { onEditProvider(provider) },
                                    modifier = Modifier.testTag("opencode_saved_provider_edit_${provider.id}"),
                                ) {
                                    Text(stringResource(R.string.opencode_providers_edit))
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (provider.isDefault) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                                } else {
                                    Spacer(Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.opencode_providers_added_from),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = stringResource(R.string.opencode_providers_api_key_label),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (!provider.isDefault) {
                                    TextButton(onClick = { onSetActiveProvider(provider.id) }) { Text(stringResource(R.string.opencode_providers_use)) }
                                }
                                TextButton(onClick = { pendingDisconnectProvider = provider }) {
                                    Text(stringResource(R.string.opencode_providers_disconnect), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        val connectedIntegrations = uiState.integrations.filter { it.connected }
                        if (connectedIntegrations.isEmpty() && !uiState.loading && uiState.integrationSupported) {
                            Text(
                                text = stringResource(R.string.opencode_providers_nothing_connected),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        connectedIntegrations.forEach { integration ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = integration.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { openSignIn(integration) }) {
                                    Text(stringResource(R.string.opencode_providers_add_account))
                                }
                            }
                            OpenCodeProviderPortLogic.accountRows(integration, uiState.credentials).forEach { row ->
                                AccountRowView(
                                    row = row,
                                    onActivate = { onActivateCredential(it) },
                                    onDisconnect = { onDisconnectCredential(it) },
                                )
                            }
                        }
                    }
                }
            }

            // 2. Models
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_providers_models_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.opencode_providers_models), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = stringResource(R.string.opencode_providers_models_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val byProvider = models.groupBy { it.providerId }.toList()
                            .sortedBy { (_, providerModels) -> providerModels.first().providerName.lowercase() }
                        byProvider.forEach { (providerId, providerModels) ->
                            val providerName = providerModels.first().providerName.ifBlank { providerId }
                            val on = providerId !in uiState.hiddenProviders
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable {
                                            expandedProviders = if (providerId in expandedProviders) {
                                                expandedProviders - providerId
                                            } else {
                                                expandedProviders + providerId
                                            }
                                        },
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(providerName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = stringResource(
                                            R.string.opencode_providers_models_on,
                                            providerModels.count { it.modelId !in uiState.hiddenModels },
                                            providerModels.size,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = on,
                                    onCheckedChange = { onToggleProvider(providerId) },
                                    modifier = Modifier.testTag("opencode_provider_toggle_$providerId"),
                                )
                            }
                            if (providerId in expandedProviders) {
                                providerModels.forEach { model ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 28.dp)) {
                                        Text(
                                            text = model.modelName.ifBlank { model.modelId },
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Switch(
                                            checked = model.modelId !in uiState.hiddenModels,
                                            onCheckedChange = { onToggleModel(model.modelId) },
                                            modifier = Modifier.testTag("opencode_model_toggle_${model.modelId}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Connect
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_providers_connect_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.opencode_providers_connect), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        if (uiState.integrationSupported) {
                            val tiles = if (uiState.integrations.isEmpty()) {
                                CONNECT_TILES
                            } else {
                                CONNECT_TILES.filter { tile -> uiState.integrations.any { it.id == tile.id } }
                            }
                            tiles.chunked(2).forEach { rowTiles ->
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    rowTiles.forEach { tile ->
                                        ConnectTileCard(
                                            tile = tile,
                                            connected = uiState.integrations
                                                .firstOrNull { it.id == tile.id }
                                                ?.connected
                                                ?: providers.any { it.openCodeProviderId == tile.providerId },
                                            modifier = Modifier.weight(1f),
                                            onClick = { startConnect(tile) },
                                        )
                                    }
                                    if (rowTiles.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            Button(
                                onClick = { showAllProviders = true },
                                enabled = uiState.integrations.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth().testTag("opencode_providers_all_button"),
                            ) {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.opencode_providers_all, registryCount))
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.opencode_providers_connect_unsupported),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ProviderType.entries
                                    .filter { it != ProviderType.OLLAMA_LOCAL }
                                    .forEach { type ->
                                        OutlinedButton(onClick = { onConnectProvider(type.openCodeProviderId) }) {
                                            Text(type.displayName)
                                        }
                                    }
                            }
                        }
                    }
                }
            }

            // 4. Manual
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("opencode_providers_manual_card"),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.opencode_providers_manual), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = stringResource(R.string.opencode_providers_manual_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val byProvider = models.groupBy { it.providerId }
                        providers.filter { OpenCodeProviderPortLogic.sectionFor(it.providerType) == ProviderSection.MANUAL }.forEach { provider ->
                            val providerModels = byProvider[provider.openCodeProviderId].orEmpty()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Cloud, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(provider.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    val counts = if (providerModels.isNotEmpty()) {
                                        " · " + stringResource(
                                            R.string.opencode_providers_manual_counts,
                                            providerModels.size,
                                            providerModels.count { it.supportsVision == true },
                                        )
                                    } else {
                                        ""
                                    }
                                    val keyHint = if (provider.maskedKeyHint.isNotBlank()) {
                                        " · " + stringResource(R.string.opencode_providers_key_hint, provider.maskedKeyHint)
                                    } else {
                                        ""
                                    }
                                    Text(
                                        text = provider.providerType.displayName + counts + keyHint,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (provider.baseUrl.isNotBlank()) {
                                        Text(
                                            text = provider.baseUrl,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(onClick = { onEditProvider(provider) }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.opencode_providers_edit))
                                }
                                IconButton(onClick = { pendingDisconnectProvider = provider }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.opencode_providers_disconnect),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                        OutlinedButton(onClick = onAddAccount, modifier = Modifier.testTag("opencode_providers_add_manual")) {
                            Text(stringResource(R.string.opencode_providers_add_manual))
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showAllProviders) {
        ModalBottomSheet(onDismissRequest = { showAllProviders = false }) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.opencode_providers_all, registryCount),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (uiState.integrations.isNotEmpty()) {
                    OutlinedTextField(
                        value = sheetQuery,
                        onValueChange = { sheetQuery = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.opencode_providers_search)) },
                        modifier = Modifier.fillMaxWidth().testTag("opencode_providers_search"),
                    )
                    uiState.integrations
                        .filter { it.signInMethods.isNotEmpty() }
                        .filter { sheetQuery.isBlank() || it.name.contains(sheetQuery, ignoreCase = true) || it.id.contains(sheetQuery, ignoreCase = true) }
                        .let { shown ->
                            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                                items(shown, key = { it.id }) { integ ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showAllProviders = false; openSignIn(integ) }
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(integ.name, style = MaterialTheme.typography.bodyLarge)
                                            val ways = integ.signInMethods
                                                .map { methodTitle(it) }
                                                .distinct()
                                                .joinToString(" · ")
                                            if (ways.isNotBlank()) {
                                                Text(
                                                    text = ways,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        if (integ.connected) {
                                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessGreen)
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                                    }
                                }
                            }
                        }
                } else {
                    Text(
                        text = stringResource(R.string.opencode_providers_connect_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    pendingDisconnectProvider?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDisconnectProvider = null },
            title = { Text(stringResource(R.string.opencode_providers_disconnect_confirm, target.name)) },
            text = { Text(stringResource(R.string.opencode_providers_disconnect_help)) },
            confirmButton = {
                Button(
                    onClick = {
                        onDisconnectProvider(target.id)
                        pendingDisconnectProvider = null
                    },
                    modifier = Modifier.testTag("opencode_providers_disconnect_confirm"),
                ) { Text(stringResource(R.string.opencode_providers_disconnect)) }
            },
            dismissButton = { TextButton(onClick = { pendingDisconnectProvider = null }) { Text(stringResource(R.string.mcp_cancel)) } },
        )
    }

    signInTarget?.let { integration ->
        ProviderSignInSheet(
            integration = integration,
            signIn = uiState.signIn,
            selectedMethodId = selectedMethodId,
            onSelectMethod = { methodId ->
                selectedMethodId = methodId
                methodAnswers = emptyMap()
                apiKey = ""
                pastedCode = ""
                onCancelSignIn()
            },
            answers = methodAnswers,
            onAnswer = { key, value -> methodAnswers = methodAnswers + (key to value) },
            apiKey = apiKey,
            onApiKeyChange = { apiKey = it },
            pastedCode = pastedCode,
            onPastedCodeChange = { pastedCode = it },
            onSignInKey = { methodId -> onSignInKey(integration.id, methodId, apiKey, methodAnswers) },
            onSignInExternal = { methodId -> onSignInExternal(integration.id, methodId, methodAnswers) },
            onSignInOAuth = { methodId -> onSignInOAuth(integration.id, methodId, methodAnswers) },
            onSubmitCode = { onSubmitOAuthCode(pastedCode) },
            onCancel = { onCancelSignIn() },
            onDismiss = {
                onCancelSignIn()
                signInTarget = null
                selectedMethodId = null
            },
            onConnected = {
                signInTarget = null
                selectedMethodId = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ProviderSignInSheet(
    integration: AuthIntegration,
    signIn: SignInState,
    selectedMethodId: String?,
    onSelectMethod: (String) -> Unit,
    answers: Map<String, String>,
    onAnswer: (String, String) -> Unit,
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    pastedCode: String,
    onPastedCodeChange: (String) -> Unit,
    onSignInKey: (String) -> Unit,
    onSignInExternal: (String) -> Unit,
    onSignInOAuth: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onConnected: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val method = integration.signInMethods.firstOrNull { it.id == selectedMethodId }
    val busy = signIn is SignInState.Starting
    val failed = (signIn as? SignInState.Failed)?.message

    LaunchedEffect(signIn) {
        if (signIn is SignInState.Connected) onConnected()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(integration.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                text = if (integration.connected) {
                    stringResource(R.string.opencode_providers_add_another_account)
                } else {
                    stringResource(R.string.opencode_providers_connect_your_account)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(2.dp))

            when {
                signIn is SignInState.WaitingForCode -> {
                    val state = signIn
                    Text(stringResource(R.string.opencode_providers_enter_code_on_site), style = MaterialTheme.typography.bodyMedium)
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = state.code,
                                style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { clipboard.setText(AnnotatedString(state.code)) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.opencode_providers_copy_code))
                            }
                        }
                    }
                    if (state.instructions.isNotBlank()) {
                        Text(state.instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SignInAttemptActions(
                        url = state.url,
                        paste = state.paste || state.mode == "code",
                        pastedCode = pastedCode,
                        onPastedCodeChange = onPastedCodeChange,
                        onSubmitCode = onSubmitCode,
                        onOpenUrl = {
                            val u = state.url.trim()
                            if (u.startsWith("https://", ignoreCase = true) || u.startsWith("http://", ignoreCase = true)) {
                                runCatching { uriHandler.openUri(u) }
                            }
                        },
                        clipboardCode = state.code,
                    )
                    WaitingRow(expiresAtMs = state.expiresAtMs)
                    if (failed != null) ErrorText(failed)
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.mcp_cancel)) }
                }

                signIn is SignInState.WaitingForBrowser -> {
                    val state = signIn
                    if (state.instructions.isNotBlank()) {
                        Text(state.instructions, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text(stringResource(R.string.opencode_providers_waiting_browser), style = MaterialTheme.typography.bodyMedium)
                    }
                    SignInAttemptActions(
                        url = state.url,
                        paste = state.paste || state.mode == "code",
                        pastedCode = pastedCode,
                        onPastedCodeChange = onPastedCodeChange,
                        onSubmitCode = onSubmitCode,
                        onOpenUrl = {
                            val u = state.url.trim()
                            if (u.startsWith("https://", ignoreCase = true) || u.startsWith("http://", ignoreCase = true)) {
                                runCatching { uriHandler.openUri(u) }
                            }
                        },
                        clipboardCode = null,
                    )
                    WaitingRow(expiresAtMs = state.expiresAtMs)
                    if (failed != null) ErrorText(failed)
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.mcp_cancel)) }
                }

                method == null -> {
                    Text(stringResource(R.string.opencode_providers_choose_method), style = MaterialTheme.typography.bodyMedium)
                    if (integration.signInMethods.isEmpty()) {
                        Text(
                            text = stringResource(R.string.opencode_providers_no_sign_in_methods),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    integration.signInMethods.forEach { option ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectMethod(option.id) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = methodIcon(option),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(methodTitle(option), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = methodHint(option),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(methodIcon(method), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = methodTitle(method),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (integration.signInMethods.size > 1) {
                            TextButton(onClick = { onSelectMethod("") }) {
                                Text(stringResource(R.string.opencode_providers_other_ways))
                            }
                        }
                    }
                    Text(
                        text = methodHint(method),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AuthForm(method.fields, answers, onAnswer)
                    if (method.isKey) {
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = onApiKeyChange,
                            singleLine = true,
                            label = { Text(stringResource(R.string.opencode_providers_api_key)) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("opencode_providers_key_input"),
                        )
                        method.envNames.firstOrNull()?.let { envName ->
                            Text(
                                text = stringResource(R.string.opencode_providers_env_hint, envName),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = stringResource(R.string.opencode_providers_key_saved),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val missing = OpenCodeProviderPortLogic.missing(method.fields, answers)
                    if (missing != null) {
                        Text(
                            text = stringResource(R.string.opencode_providers_fill_missing, missing),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (failed != null) ErrorText(failed)
                    Button(
                        onClick = {
                            when {
                                method.isKey -> onSignInKey(method.id)
                                method.isExternal -> onSignInExternal(method.id)
                                else -> onSignInOAuth(method.id)
                            }
                        },
                        enabled = !busy && missing == null && (!method.isKey || apiKey.isNotBlank()),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("opencode_providers_key_connect"),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text(
                                when {
                                    method.isKey -> stringResource(R.string.opencode_providers_connect_action)
                                    method.isExternal -> stringResource(R.string.opencode_providers_use_server_login)
                                    else -> stringResource(R.string.opencode_providers_start_sign_in)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignInAttemptActions(
    url: String,
    paste: Boolean,
    pastedCode: String,
    onPastedCodeChange: (String) -> Unit,
    onSubmitCode: () -> Unit,
    onOpenUrl: () -> Unit,
    clipboardCode: String?,
) {
    val clipboard = LocalClipboardManager.current
    if (url.isNotBlank()) {
        Button(
            onClick = {
                if (clipboardCode != null) clipboard.setText(AnnotatedString(clipboardCode))
                onOpenUrl()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (clipboardCode != null) {
                    stringResource(R.string.opencode_providers_copy_code_open)
                } else {
                    stringResource(R.string.opencode_providers_open_sign_in)
                },
            )
        }
    }
    if (paste) {
        OutlinedTextField(
            value = pastedCode,
            onValueChange = onPastedCodeChange,
            singleLine = true,
            label = { Text(stringResource(R.string.opencode_providers_code_from_provider)) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = onSubmitCode,
            enabled = pastedCode.isNotBlank(),
            modifier = Modifier.testTag("opencode_providers_submit_code"),
        ) {
            Text(stringResource(R.string.opencode_providers_submit_code))
        }
    }
}

@Composable
private fun WaitingRow(expiresAtMs: Long = 0L) {
    var secondsLeft by remember(expiresAtMs) {
        mutableStateOf(
            if (expiresAtMs > 0L) {
                ((expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            },
        )
    }
    LaunchedEffect(expiresAtMs) {
        while (expiresAtMs > 0L && secondsLeft > 0L) {
            delay(1_000L)
            secondsLeft = ((expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (secondsLeft > 0L) {
                stringResource(
                    R.string.opencode_providers_waiting_time_left,
                    "${secondsLeft / 60}:${(secondsLeft % 60).toString().padStart(2, '0')}",
                )
            } else {
                stringResource(R.string.opencode_providers_waiting_browser)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorText(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun methodIcon(method: AuthMethod) = when {
    method.isKey -> Icons.Rounded.Key
    method.isExternal -> Icons.AutoMirrored.Rounded.Login
    method.looksLikeDeviceCode -> Icons.AutoMirrored.Rounded.Login
    else -> Icons.AutoMirrored.Rounded.OpenInNew
}

@Composable
private fun methodTitle(method: AuthMethod): String {
    val label = method.label.takeIf { it.isNotBlank() && it != method.id }
    return label ?: when {
        method.isKey -> stringResource(R.string.opencode_providers_method_api_key)
        method.isExternal -> stringResource(R.string.opencode_providers_method_external)
        else -> stringResource(R.string.opencode_providers_method_sign_in)
    }
}

@Composable
private fun methodHint(method: AuthMethod): String = when {
    method.isKey -> stringResource(R.string.opencode_providers_method_key_hint)
    method.isExternal -> stringResource(R.string.opencode_providers_method_external_hint)
    method.looksLikeDeviceCode -> stringResource(R.string.opencode_providers_method_device_hint)
    else -> stringResource(R.string.opencode_providers_method_oauth_hint)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AuthForm(
    fields: List<AuthField>,
    answers: Map<String, String>,
    onAnswer: (String, String) -> Unit,
) {
    OpenCodeProviderPortLogic.visibleFields(fields, answers).forEach { field ->
        val value = answers[field.key] ?: field.defaultValue.orEmpty()
        Text(
            text = field.title + if (field.required) "" else " " + stringResource(R.string.opencode_providers_optional),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
        )
        field.description?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (field.options.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                field.options.forEach { option ->
                    FilterChip(
                        selected = value == option.value,
                        onClick = { onAnswer(field.key, option.value) },
                        label = { Text(option.label) },
                    )
                }
            }
            if (field.custom) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { onAnswer(field.key, it) },
                    singleLine = true,
                    placeholder = { field.placeholder?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (field.type == "boolean") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = value == "true",
                    onClick = { onAnswer(field.key, "true") },
                    label = { Text(stringResource(R.string.opencode_providers_yes)) },
                )
                FilterChip(
                    selected = value == "false",
                    onClick = { onAnswer(field.key, "false") },
                    label = { Text(stringResource(R.string.opencode_providers_no)) },
                )
            }
        } else {
            OutlinedTextField(
                value = value,
                onValueChange = { onAnswer(field.key, it) },
                singleLine = true,
                placeholder = { field.placeholder?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (field.type == "number" || field.type == "integer") KeyboardType.Number else KeyboardType.Text,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun AccountRowView(
    row: AccountRow,
    onActivate: (String) -> Unit,
    onDisconnect: (String) -> Unit,
) {
    val type = row.credential?.type ?: row.connection.method
    val typeLabel = when (type) {
        "key" -> stringResource(R.string.opencode_providers_account_api_key)
        "oauth" -> stringResource(R.string.opencode_providers_account_signed_in)
        else -> type.orEmpty()
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (row.active) Icons.Rounded.CheckCircle else Icons.AutoMirrored.Rounded.Login,
            contentDescription = null,
            tint = if (row.active) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(row.connection.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(typeLabel.takeIf { it.isNotBlank() }, stringResource(R.string.opencode_providers_in_use).takeIf { row.inUse })
                    .joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val credential = row.credential
        if (credential != null && row.canActivate) {
            TextButton(onClick = { onActivate(credential.id) }) {
                Text(stringResource(R.string.opencode_providers_use_this))
            }
        }
        if (credential != null && row.canDisconnect) {
            TextButton(onClick = { onDisconnect(credential.id) }) {
                Text(stringResource(R.string.opencode_providers_disconnect), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ConnectTileCard(
    tile: ConnectTile,
    connected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, if (connected) SuccessGreen else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.clickable(onClick = onClick).testTag("opencode_connect_${tile.id}"),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Login,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(tile.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (connected) {
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(16.dp))
                    }
                }
                Text(
                    text = if (connected) {
                        stringResource(R.string.opencode_providers_tile_connected)
                    } else {
                        stringResource(tile.subtitleRes)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}