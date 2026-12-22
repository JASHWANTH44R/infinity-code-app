package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.ModelValidationResult
import com.infinitycode.included.IncludedModelErrors
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsAvailability
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.ModelCatalogUiState
import java.text.NumberFormat
import java.util.Locale

/** User-facing model name: admin displayName for included models, catalog modelName otherwise. */
private fun modelDisplayLabel(
    providerId: String,
    modelId: String,
    uiState: ModelCatalogUiState,
    savedProviders: List<ProviderConfigEntity>,
): String {
    val catalogModel = uiState.models.firstOrNull {
        it.providerId.equals(providerId, ignoreCase = true) &&
            it.modelId.equals(modelId, ignoreCase = true)
    }
    if (catalogModel != null && catalogModel.modelName.isNotBlank()) return catalogModel.modelName
    if (IncludedModels.isIncludedProvider(providerId)) {
        uiState.includedModels.firstOrNull { it.id.equals(modelId, ignoreCase = true) }
            ?.displayName
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
    }
    val saved = savedProviders.firstOrNull {
        it.id.equals(providerId, ignoreCase = true) ||
            it.openCodeProviderId.equals(providerId, ignoreCase = true)
    }
    if (saved != null) return "${saved.name} · ${saved.modelId}"
    return modelId
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelSettingsScreen(
    uiState: ModelCatalogUiState,
    savedProviders: List<ProviderConfigEntity>,
    onRefreshModels: () -> Unit,
    onSetDefaultModel: (providerId: String, modelId: String) -> Unit,
    onSetProjectOverride: (projectId: String, providerId: String, modelId: String, label: String) -> Unit,
    onClearProjectOverride: (projectId: String) -> Unit,
    onValidateAndSaveTypedModel: (providerId: String, modelId: String, applyToProjectId: String?) -> Unit,
    onClearValidation: () -> Unit,
    onOpenProviders: () -> Unit,
    onBack: () -> Unit,
    onOpenProviderSetupForModel: (providerId: String, providerName: String) -> Unit = { _, _ -> onOpenProviders() },
    directChatMode: Boolean = false,
) {
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ModelCatalogFilter.ALL) }
    // Strict visibility rule: ONLY OpenCode free models + providers for which the user entered an API key.
    val visibleModels = remember(uiState.models, savedProviders, uiState.connectedProviderIds) {
        com.infinitycode.data.ModelCatalogRepository.visibleModelsForUser(
            uiState.models,
            savedProviders,
            uiState.connectedProviderIds,
        )
    }

    var typedProviderId by remember {
        mutableStateOf(
            savedProviders.firstOrNull { it.isDefault }?.openCodeProviderId
                ?: savedProviders.firstOrNull()?.openCodeProviderId
                ?: visibleModels.firstOrNull()?.providerId
                ?: "opencode"
        )
    }
    var typedModelId by remember { mutableStateOf("") }
    var applyTypedToProject by remember { mutableStateOf(false) }

    val freeCount = remember(visibleModels) { visibleModels.count { it.isFree } }

    val filteredModels = remember(visibleModels, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        visibleModels.filter { m ->
            val matchesFilter = when (activeFilter) {
                ModelCatalogFilter.ALL, ModelCatalogFilter.READY_TO_USE -> true
                ModelCatalogFilter.FREE -> m.isFree
            }
            val matchesQuery = q.isEmpty() ||
                m.modelId.lowercase().contains(q) ||
                m.modelName.lowercase().contains(q) ||
                m.providerId.lowercase().contains(q) ||
                m.providerName.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    val groupedModels = remember(filteredModels) {
        filteredModels
            .groupBy { it.providerId.trim().lowercase() }
            .entries
            .map { (_, list) ->
                val first = list.first()
                val provId = first.providerId.ifBlank { "opencode" }
                val provName = first.providerName.ifBlank { provId }
                (provId to provName) to list
            }
            .sortedWith(
                compareByDescending<Pair<Pair<String, String>, List<CachedCatalogModelEntity>>> {
                    IncludedModels.isIncludedProvider(it.first.first)
                }.thenByDescending {
                    com.infinitycode.data.ModelCatalogRepository.isOpenCodeBuiltInProvider(it.first.first)
                }.thenByDescending {
                    it.second.any { m -> m.isFree }
                }.thenBy { it.first.second.lowercase() }
            )
    }

    val activeProjectOverride = remember(uiState.projectOverrides, uiState.activeProjectId) {
        val pid = uiState.activeProjectId
        if (pid.isNullOrBlank()) null else uiState.projectOverrides.firstOrNull { it.projectId == pid }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Model Settings",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (uiState.isShowingCached && uiState.isRefreshing) {
                                "Showing cached list · refreshing…"
                            } else {
                                "${visibleModels.size} available model${if (visibleModels.size == 1) "" else "s"}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("model_settings_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = onOpenProviders) { Text("Providers") }
                    IconButton(
                        onClick = onRefreshModels,
                        modifier = Modifier.testTag("model_settings_refresh"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh models")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshing,
            onRefresh = onRefreshModels,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 720.dp)
                    .align(Alignment.TopCenter)
                    .testTag("model_settings_screen"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 1. Current Default & Active Project Override Summary
                item(key = "active_model_routing_card") {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("model_defaults_card"),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Active Model Routing",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val globalDefaultLabel = if (
                                uiState.defaultCatalogProviderId.isNotBlank() &&
                                uiState.defaultCatalogModelId.isNotBlank()
                            ) {
                                modelDisplayLabel(
                                    providerId = uiState.defaultCatalogProviderId,
                                    modelId = uiState.defaultCatalogModelId,
                                    uiState = uiState,
                                    savedProviders = savedProviders,
                                )
                            } else {
                                savedProviders.firstOrNull { it.isDefault }?.let { saved ->
                                    modelDisplayLabel(
                                        providerId = saved.openCodeProviderId,
                                        modelId = saved.modelId,
                                        uiState = uiState,
                                        savedProviders = savedProviders,
                                    )
                                } ?: if (directChatMode) {
                                    "Automatic (Infinity Models free model if available)"
                                } else {
                                    "Automatic (OpenCode free model if available)"
                                }
                            }
                            Text(
                                text = "Global default: $globalDefaultLabel",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (!uiState.activeProjectId.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Folder,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Project (${uiState.activeProjectName ?: uiState.activeProjectId}): " +
                                                (activeProjectOverride?.let {
                                                    modelDisplayLabel(
                                                        providerId = it.openCodeProviderId,
                                                        modelId = it.modelId,
                                                        uiState = uiState,
                                                        savedProviders = savedProviders,
                                                    )
                                                } ?: "Inherits global default"),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                    if (activeProjectOverride != null) {
                                        TextButton(
                                            onClick = { onClearProjectOverride(uiState.activeProjectId) },
                                            modifier = Modifier.testTag("clear_project_override_button"),
                                        ) {
                                            Text("Clear")
                                        }
                                    }
                                }
                            }
                            if (!uiState.firstRunNoFreeModelsNotice.isNullOrBlank()) {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = uiState.firstRunNoFreeModelsNotice,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = onOpenProviders,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        ) { Text("Add Key", style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                            }
                        }
                    }
                }

                if (uiState.includedAvailability == IncludedModelsAvailability.UNAVAILABLE &&
                    uiState.includedModels.any { it.enabled }
                ) {
                    item(key = "included_models_unavailable_banner") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("model_settings_included_unavailable"),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = IncludedModelErrors.TEMPORARILY_UNAVAILABLE_MESSAGE,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                uiState.includedError?.takeIf { it.isNotBlank() }?.let { detail ->
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.showNoOpenCodeFreeModelsNotice) {
                    item(key = "no_free_models_notice") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("model_settings_no_free_models"),
                        ) {
                            Text(
                                text = if (directChatMode) {
                                    "No free models currently available — add a provider key to use BYOK models, or ask the admin to add Infinity Models free models to the allowlist."
                                } else {
                                    "No free models currently available — add a provider key to use BYOK models, or ask the admin to add OpenCode free models to the allowlist."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                // 2. Typed Model ID with Live Validation before saving
                item(key = "typed_model_validation_card") {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().testTag("typed_model_validation_card"),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Validate & Save Custom Model ID",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (directChatMode) {
                                    "Validates the model against the provider API before saving. Retired or unauthorized models are rejected."
                                } else {
                                    "Validates the model against OpenCode's live catalog or provider API before saving. Retired or unauthorized models are rejected."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = typedProviderId,
                                    onValueChange = {
                                        typedProviderId = it
                                        onClearValidation()
                                    },
                                    label = { Text("Provider ID", style = MaterialTheme.typography.labelSmall) },
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.medium,
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(0.42f).testTag("typed_provider_id_input"),
                                )
                                OutlinedTextField(
                                    value = typedModelId,
                                    onValueChange = {
                                        typedModelId = it
                                        onClearValidation()
                                    },
                                    label = { Text("Model ID", style = MaterialTheme.typography.labelSmall) },
                                    placeholder = { Text("e.g. gpt-4.1", style = MaterialTheme.typography.bodySmall) },
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.medium,
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(0.58f).testTag("typed_model_id_input"),
                                )
                            }
                            if (!uiState.activeProjectId.isNullOrBlank()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = !applyTypedToProject,
                                        onClick = { applyTypedToProject = false },
                                        label = { Text("Global Default", style = MaterialTheme.typography.labelSmall) },
                                    )
                                    FilterChip(
                                        selected = applyTypedToProject,
                                        onClick = { applyTypedToProject = true },
                                        label = { Text("Project: ${uiState.activeProjectName ?: "Active"}", style = MaterialTheme.typography.labelSmall) },
                                    )
                                }
                            }
                            uiState.validationResult?.let { vr ->
                                val (bg, fg, icon, detail) = when (vr) {
                                    is ModelValidationResult.Valid ->
                                        Quad(MaterialTheme.colorScheme.primaryContainer, SuccessGreen, Icons.Rounded.CheckCircle, vr.detail)
                                    is ModelValidationResult.RetiredOrDeprecated ->
                                        Quad(MaterialTheme.colorScheme.errorContainer, WarningAmber, Icons.Rounded.WarningAmber, vr.detail)
                                    is ModelValidationResult.Unauthorized ->
                                        Quad(MaterialTheme.colorScheme.errorContainer, ErrorRed, Icons.Rounded.ErrorOutline, vr.detail)
                                    is ModelValidationResult.NotFound ->
                                        Quad(MaterialTheme.colorScheme.errorContainer, ErrorRed, Icons.Rounded.ErrorOutline, vr.detail)
                                    is ModelValidationResult.NetworkError ->
                                        Quad(MaterialTheme.colorScheme.errorContainer, ErrorRed, Icons.Rounded.ErrorOutline, vr.detail)
                                }
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = bg,
                                    modifier = Modifier.fillMaxWidth().testTag("model_validation_result"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(text = detail, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    onValidateAndSaveTypedModel(
                                        typedProviderId.trim(),
                                        typedModelId.trim(),
                                        if (applyTypedToProject) uiState.activeProjectId else null,
                                    )
                                },
                                enabled = !uiState.isValidating && typedProviderId.isNotBlank() && typedModelId.isNotBlank(),
                                modifier = Modifier.height(42.dp).testTag("validate_save_model_button"),
                            ) {
                                if (uiState.isValidating) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = if (applyTypedToProject) "Validate & Set for Project" else "Validate & Set Default",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }

                // 3. Search & Filter bar
                item(key = "model_search_and_filter_bar") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search models or providers…", style = MaterialTheme.typography.bodySmall) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                            shape = MaterialTheme.shapes.medium,
                            textStyle = MaterialTheme.typography.bodySmall,
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("model_search_input"),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = activeFilter == ModelCatalogFilter.ALL || activeFilter == ModelCatalogFilter.READY_TO_USE,
                                onClick = { activeFilter = ModelCatalogFilter.ALL },
                                label = { Text("All (${visibleModels.size})", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("model_filter_all_chip"),
                            )
                            if (freeCount > 0) {
                                FilterChip(
                                    selected = activeFilter == ModelCatalogFilter.FREE,
                                    onClick = { activeFilter = ModelCatalogFilter.FREE },
                                    label = { Text("Free ($freeCount)", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.testTag("model_filter_free_chip"),
                                )
                            }
                        }
                        if (savedProviders.isEmpty()) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("model_settings_api_key_hint"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = if (directChatMode) {
                                            "Infinity Models free models and your saved providers are shown. Enter a provider API key in Providers to connect another provider."
                                        } else {
                                            "Only OpenCode free models are shown. Enter a provider API key in Providers to view and use models from other providers."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = onOpenProviders,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) { Text("Add Key", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                    }
                }

                // 4. Explicit Honest Empty State (never silent!)
                if (groupedModels.isEmpty()) {
                    item(key = "model_catalog_empty_state_item") {
                        Card(
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth().testTag("model_catalog_empty_state"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp),
                                )
                                Text(
                                    text = if (visibleModels.isEmpty()) {
                                        if (uiState.models.isNotEmpty()) {
                                            if (directChatMode) {
                                                "No Infinity Models free models are currently available. Enter a provider API key in Providers to use its models."
                                            } else {
                                                "No OpenCode free models are currently available. Enter a provider API key in Providers to unlock its models."
                                            }
                                        } else {
                                            uiState.emptyReason ?: if (directChatMode) {
                                                "No models loaded yet. Use an Infinity Models model or connect an AI provider key in Providers."
                                            } else {
                                                "No models returned by OpenCode."
                                            }
                                        }
                                    } else {
                                        "No models match your current filter."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = onRefreshModels,
                                        modifier = Modifier.testTag("model_catalog_retry_button"),
                                    ) {
                                        Text("Retry")
                                    }
                                    OutlinedButton(onClick = onOpenProviders) {
                                        Text("Connect Provider")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // 5. Real Models Grouped by Provider — emitted as individual LazyColumn items
                    // so providers with hundreds of models render lazily without oversized RenderNodes or duplicate keys.
                    groupedModels.forEachIndexed { groupIdx, (provKey, provModels) ->
                        val (provId, provName) = provKey
                        item(key = "provider_group_${groupIdx}_$provId") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("model_group_$provId"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        // Admin-provided models show only the public group name
                                        // (never the internal provider id in parentheses).
                                        text = if (IncludedModels.isIncludedProvider(provId)) {
                                            INCLUDED_PROVIDER_DISPLAY_NAME
                                        } else {
                                            "$provName ($provId)"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("model_group_label_$provId"),
                                    )
                                    Text(
                                        text = "${provModels.size} model${if (provModels.size == 1) "" else "s"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.testTag("model_group_count_$provId"),
                                    )
                                }
                            }
                        }
                        itemsIndexed(
                            items = provModels,
                            key = { idx, model -> "catalog_row_${groupIdx}_${idx}_${model.compositeId}" },
                        ) { _, model ->
                            Card(
                                shape = MaterialTheme.shapes.medium,
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    val usableNow = com.infinitycode.data.ModelCatalogRepository.isUsableNow(model, savedProviders)
                                    val isIncluded = IncludedModels.isIncludedProvider(model.providerId)
                                    val includedModel = if (isIncluded) {
                                        uiState.includedModels.firstOrNull { it.id == model.modelId && it.enabled }
                                    } else null
                                    CatalogModelRow(
                                        model = model,
                                        usableNow = usableNow,
                                        includedQuotaLabel = includedModel?.let {
                                            IncludedModels.formatDailyQuota(it.dailyTokenQuotaPerUser)
                                        },
                                        includedUnavailable = isIncluded &&
                                            uiState.includedAvailability == IncludedModelsAvailability.UNAVAILABLE,
                                        isGlobalDefault = uiState.defaultCatalogProviderId.equals(model.providerId, true) &&
                                            uiState.defaultCatalogModelId.equals(model.modelId, true),
                                        isProjectOverride = activeProjectOverride != null &&
                                            activeProjectOverride.openCodeProviderId.equals(model.providerId, true) &&
                                            activeProjectOverride.modelId.equals(model.modelId, true),
                                        hasActiveProject = !uiState.activeProjectId.isNullOrBlank(),
                                        onSetDefault = { onSetDefaultModel(model.providerId, model.modelId) },
                                        onSetForProject = {
                                            uiState.activeProjectId?.let { pid ->
                                                onSetProjectOverride(
                                                    pid,
                                                    model.providerId,
                                                    model.modelId,
                                                    "${model.providerName} · ${model.modelName}",
                                                )
                                            }
                                        },
                                        onSetupProvider = {
                                            onOpenProviderSetupForModel(model.providerId, model.providerName)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "model_settings_bottom_spacer") { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogModelRow(
    model: CachedCatalogModelEntity,
    usableNow: Boolean,
    includedQuotaLabel: String? = null,
    includedUnavailable: Boolean = false,
    isGlobalDefault: Boolean,
    isProjectOverride: Boolean,
    hasActiveProject: Boolean,
    onSetDefault: () -> Unit,
    onSetForProject: () -> Unit,
    onSetupProvider: () -> Unit,
) {
    val isRetired = model.status.equals("deprecated", ignoreCase = true) ||
        model.status.equals("retired", ignoreCase = true)
    val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .testTag("catalog_model_${model.providerId}_${model.modelId}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.modelName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = model.modelId,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (model.isFree) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SuccessGreen.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.4f)),
                    modifier = Modifier.testTag("free_badge_${model.modelId}"),
                ) {
                    Text(
                        text = "Free",
                        style = MaterialTheme.typography.labelSmall,
                        color = SuccessGreen,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (includedQuotaLabel != null) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.testTag("included_badge_${model.modelId}"),
                ) {
                    Text(
                        text = "Included",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (!usableNow) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.testTag("needs_setup_badge_${model.modelId}"),
                ) {
                    Text(
                        text = "Needs setup",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (isGlobalDefault) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = "Default",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (isProjectOverride) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                ) {
                    Text(
                        text = "Project",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }

        // Capability & cost notes rendered STRICTLY from real OpenCode metadata (never hardcoded)
        val notes = buildList {
            includedQuotaLabel?.let { add("$INCLUDED_PROVIDER_DISPLAY_NAME · $it") }
            if (includedUnavailable) add("Temporarily unavailable")
            model.contextWindow?.let { add("Context: ${nf.format(it)}") }
            model.maxOutputTokens?.let { add("Max out: ${nf.format(it)}") }
            if (model.costInputPerMillion != null && model.costOutputPerMillion != null && !model.isFree) {
                add(String.format(Locale.US, "$%.2f / $%.2f per 1M", model.costInputPerMillion, model.costOutputPerMillion))
            }
            if (model.supportsReasoning == true) add("Reasoning")
            if (model.supportsTools == true) add("Tools")
            if (model.supportsVision == true) add("Vision")
            if (!model.status.isNullOrBlank()) add("Status: ${model.status}")
        }
        if (notes.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                notes.forEach { note ->
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!usableNow) {
                TextButton(
                    onClick = onSetupProvider,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("setup_provider_btn_${model.providerId}_${model.modelId}"),
                ) {
                    Text("Set up provider")
                }
            } else {
                // Every usable model row exposes the same Set Default action. The current
                // global default keeps the button in place but disabled (with the Default tag
                // above), so admin-provided, OpenCode free, and BYOK rows are consistent.
                TextButton(
                    onClick = onSetDefault,
                    enabled = !isRetired && !isGlobalDefault,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.testTag(
                        "set_default_btn_${model.providerId}_${model.modelId}",
                    ),
                ) {
                    Text(if (isRetired) "Retired" else "Set Default")
                }
                if (hasActiveProject && !isProjectOverride && !isRetired) {
                    TextButton(
                        onClick = onSetForProject,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag(
                            "use_for_project_btn_${model.providerId}_${model.modelId}",
                        ),
                    ) {
                        Text("Use for Project")
                    }
                }
            }
        }
    }
}
