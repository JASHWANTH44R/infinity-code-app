package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.included.IncludedModelErrors
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsAvailability
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.models.ModelPickerEntry
import com.infinitycode.ui.models.ModelPickerLogic
import com.infinitycode.ui.models.ModelPickerView
import com.infinitycode.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Select model" sheet: full-height modal with provider chips, search, provider-grouped model
 * cards, a refresh action and a footer that leads to the Custom providers page.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ModelPickerSheet(
    modelCatalogState: com.infinitycode.viewmodel.ModelCatalogUiState,
    savedProviders: List<ProviderConfigEntity>,
    projectTag: String?,
    selectedProviderId: String? = null,
    selectedModelId: String? = null,
    rememberedProviderId: String = "",
    defaultProviderId: String = "",
    defaultModelId: String = "",
    hiddenProviderIds: Set<String> = emptySet(),
    hiddenModelIds: Set<String> = emptySet(),
    runtimeHealth: RuntimeHealthState = RuntimeHealthState(),
    onRefresh: () -> Unit,
    onRememberProvider: (String) -> Unit = {},
    onSelectCatalogModel: (providerId: String, modelId: String) -> Unit,
    onSelectSavedProvider: (String) -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenProjectTag: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isStarting = !runtimeHealth.isServerAlive && (
        runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
            runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING
        )
    var query by remember { mutableStateOf("") }
    var freeOnly by remember { mutableStateOf(false) }
    var providerFilter by remember { mutableStateOf(rememberedProviderId) }

    val activeModels: List<CachedCatalogModelEntity> = remember(modelCatalogState.models) {
        modelCatalogState.models.filter { model ->
            !model.status.equals("deprecated", ignoreCase = true) &&
                !model.status.equals("retired", ignoreCase = true) &&
                !model.status.equals("sunset", ignoreCase = true)
        }
    }
    val visibleForUser: List<CachedCatalogModelEntity> = remember(
        activeModels,
        savedProviders,
        modelCatalogState.connectedProviderIds,
    ) {
        ModelCatalogRepository.visibleModelsForUser(
            activeModels,
            savedProviders,
            modelCatalogState.connectedProviderIds,
        )
    }
    val includedById = remember(modelCatalogState.includedModels) {
        modelCatalogState.includedModels.filter { it.enabled }.associateBy { it.id }
    }
    val includedUnavailable = modelCatalogState.includedAvailability == IncludedModelsAvailability.UNAVAILABLE
    val entries: List<ModelPickerEntry> = remember(
        visibleForUser,
        defaultProviderId,
        defaultModelId,
        includedById,
        includedUnavailable,
    ) {
        visibleForUser.map { model ->
            val isIncluded = IncludedModels.isIncludedProvider(model.providerId)
            val included = if (isIncluded) includedById[model.modelId] else null
            ModelPickerEntry(
                providerId = model.providerId,
                providerName = if (isIncluded) INCLUDED_PROVIDER_LABEL else model.providerName,
                modelId = model.modelId,
                modelName = model.modelName,
                contextWindow = model.contextWindow,
                isFree = model.isFree,
                isDefault = model.providerId == defaultProviderId && model.modelId == defaultModelId,
                description = model.modelName,
                status = model.status,
                quotaLabel = included?.let { IncludedModels.formatDailyQuota(it.dailyTokenQuotaPerUser) },
                unavailable = isIncluded && includedUnavailable,
            )
        }
    }

    LaunchedEffect(Unit) { onRefresh() }

    val buildView: () -> ModelPickerView = {
        ModelPickerLogic.build(
            models = entries,
            selectedProviderId = selectedProviderId,
            selectedModelId = selectedModelId,
            rememberedProviderId = providerFilter,
            hiddenProviderIds = hiddenProviderIds,
            hiddenModelIds = hiddenModelIds,
            query = query,
            freeOnly = freeOnly,
        )
    }
    val view by produceState(
        initialValue = buildView(),
        entries,
        providerFilter,
        selectedProviderId,
        selectedModelId,
        hiddenProviderIds,
        hiddenModelIds,
        query,
        freeOnly,
    ) {
        value = if (entries.size > 200) {
            withContext(Dispatchers.Default) { buildView() }
        } else {
            buildView()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .padding(horizontal = 18.dp)
                .navigationBarsPadding()
                .imePadding()
                .testTag("model_picker_sheet"),
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.model_picker_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (view.visibleModels.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.model_picker_detail,
                                context.resources.getQuantityString(
                                    R.plurals.model_picker_model_count,
                                    view.visibleModels.size,
                                    view.visibleModels.size,
                                ),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isStarting && !modelCatalogState.isRefreshing,
                    modifier = Modifier.testTag("model_picker_refresh_button"),
                ) {
                    if (modelCatalogState.isRefreshing || isStarting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.model_picker_refresh))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            if (view.showSearch) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.model_picker_clear_search),
                                )
                            }
                        }
                    },
                    placeholder = { Text(stringResource(R.string.model_picker_search_hint)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("model_picker_search_input"),
                )
                Spacer(Modifier.height(8.dp))
            }

            if (view.chips.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("model_picker_filter_chips"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    view.chips.forEach { chip ->
                        val label = if (chip.providerId.isEmpty()) {
                            stringResource(R.string.model_picker_all, chip.count)
                        } else {
                            "${chip.providerName} (${chip.count})"
                        }
                        TooltipBox(
                            positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                            tooltip = { PlainTooltip { Text(label) } },
                            state = rememberTooltipState(),
                        ) {
                            FilterChip(
                                selected = view.activeProviderId == chip.providerId,
                                onClick = {
                                    providerFilter = chip.providerId
                                    onRememberProvider(chip.providerId)
                                },
                                modifier = if (chip.providerId.isEmpty()) {
                                    Modifier
                                        .widthIn(max = 220.dp)
                                        .testTag("model_picker_all_chip")
                                } else {
                                    Modifier
                                        .widthIn(max = 220.dp)
                                        .testTag("model_picker_provider_chip_${chip.providerId}")
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = if (chip.containsSelection) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (includedUnavailable && modelCatalogState.includedModels.any { it.enabled }) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("model_picker_included_unavailable"),
                ) {
                    Text(
                        text = IncludedModelErrors.TEMPORARILY_UNAVAILABLE_MESSAGE,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            if (modelCatalogState.showNoOpenCodeFreeModelsNotice) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("model_picker_no_free_models"),
                ) {
                    Text(
                        text = "No free models currently available — add your own provider key below to use BYOK models, or ask the admin to allow OpenCode free models.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            modelCatalogState.catalogError?.takeIf { it.isNotBlank() }?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            if (view.hiddenCount > 0 || (entries.any { it.isFree } && view.chips.isNotEmpty())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (entries.any { it.isFree }) {
                        FilterChip(
                            selected = freeOnly,
                            onClick = { freeOnly = !freeOnly },
                            label = { Text(stringResource(R.string.model_picker_free_only)) },
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (view.hiddenCount > 0) {
                        TextButton(onClick = onOpenProviders) {
                            Text(
                                text = context.resources.getQuantityString(
                                    R.plurals.model_picker_hidden_count,
                                    view.hiddenCount,
                                    view.hiddenCount,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            if (view.visibleModels.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp)
                        .testTag("model_picker_empty_reason"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Rounded.SearchOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = stringResource(R.string.model_picker_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("model_picker_lazy_list"),
                ) {
                    view.groups.forEach { group ->
                        item(key = "hdr_${group.providerId}") {
                            Text(
                                text = group.providerName.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp),
                            )
                        }
                        items(group.models, key = { "${it.providerId}/${it.modelId}" }) { entry ->
                            val isSelected = entry.providerId == selectedProviderId && entry.modelId == selectedModelId
                            ModelCard(
                                entry = entry,
                                selected = isSelected,
                                subtitle = subtitleText(context, entry),
                                onClick = {
                                    if (!entry.unavailable) {
                                        onSelectCatalogModel(entry.providerId, entry.modelId)
                                        onDismiss()
                                    }
                                },
                            )
                        }
                    }
                    if (savedProviders.isNotEmpty()) {
                        item(key = "saved_providers_header") {
                            Text(
                                text = stringResource(R.string.model_picker_saved_providers),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                            )
                        }
                        items(savedProviders, key = { "saved_${it.id}" }) { provider ->
                            Surface(
                                onClick = {
                                    onSelectSavedProvider(provider.id)
                                    onDismiss()
                                },
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .testTag("picker_saved_provider_${provider.id}"),
                            ) {
                                Text(
                                    text = "${provider.name} · ${provider.modelId}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }

            TextButton(
                onClick = {
                    onDismiss()
                    onOpenProviders()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("model_picker_connect_providers"),
            ) {
                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.model_picker_connect_footer),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = { onDismiss(); onOpenModelSettings() },
                    modifier = Modifier.testTag("model_picker_model_settings_button"),
                ) {
                    Text(stringResource(R.string.model_picker_model_settings), maxLines = 1)
                }
                TextButton(
                    onClick = { onDismiss(); onOpenProjectTag() },
                    modifier = Modifier.testTag("model_picker_project_tag_button"),
                ) {
                    Text(
                        text = if (projectTag.isNullOrBlank()) {
                            stringResource(R.string.model_picker_tag_project)
                        } else {
                            stringResource(R.string.model_picker_tag_project_value, projectTag)
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private const val INCLUDED_PROVIDER_LABEL = "Included with your account"

private fun subtitleText(context: android.content.Context, entry: ModelPickerEntry): String {
    val parts = ModelPickerLogic.subtitleParts(entry)
    val items = mutableListOf(parts.providerName)
    parts.quotaLabel?.let { items += it }
    parts.contextK?.let { items += context.getString(R.string.model_picker_context, it) }
    if (parts.isFree) items += context.getString(R.string.model_picker_free)
    if (parts.isDefault) items += context.getString(R.string.model_picker_default)
    if (parts.unavailable) items += "Temporarily unavailable"
    return items.joinToString(" · ")
}

@Composable
private fun ModelCard(
    entry: ModelPickerEntry,
    selected: Boolean,
    subtitle: String,
    onClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) accent.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(
            1.dp,
            if (selected) accent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .alpha(if (entry.unavailable) 0.6f else 1f)
            .clip(RoundedCornerShape(14.dp))
            .testTag("picker_model_${entry.providerId}_${entry.modelId}")
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.modelName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
        }
    }
}