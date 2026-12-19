package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.data.ProviderInput
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.security.ProviderUrlValidator
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.ProviderUiState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProviderSetupScreen(
    uiState: ProviderUiState,
    onTestConnection: (ProviderInput) -> Unit,
    onSaveProvider: (ProviderInput) -> Unit,
    onSetDefault: (String) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onClearMessages: () -> Unit,
    onBack: () -> Unit,
    onOpenModelSettings: () -> Unit = {},
    onRetrySync: (String) -> Unit = {},
    onFetchModels: (ProviderInput) -> Unit = {},
    initialProviderId: String? = null,
    initialProviderName: String? = null,
) {
    // The route can pass either a Room provider id (edit) or an OpenCode/provider preset id
    // (add). Resolve the saved row when it exists so edit mode actually edits that provider.
    val matchedExisting = remember(initialProviderId, uiState.providers) {
        val key = initialProviderId?.trim().orEmpty()
        if (key.isEmpty()) {
            null
        } else {
            uiState.providers.firstOrNull {
                it.id.equals(key, ignoreCase = true) ||
                    it.openCodeProviderId.equals(key, ignoreCase = true)
            }
        }
    }
    val resolvedInitialPreset = remember(initialProviderId, matchedExisting) {
        val norm = initialProviderId?.trim().orEmpty()
        matchedExisting?.providerType ?: if (norm.isEmpty()) {
            ProviderType.OPENAI
        } else {
            ProviderType.entries.firstOrNull {
                it.openCodeProviderId.equals(norm, ignoreCase = true) ||
                    it.id.equals(norm, ignoreCase = true)
            } ?: ProviderType.CUSTOM_OPENAI_COMPATIBLE
        }
    }
    val resolvedInitialName = remember(initialProviderId, initialProviderName, resolvedInitialPreset, matchedExisting) {
        matchedExisting?.name ?: if (!initialProviderId.isNullOrBlank() && resolvedInitialPreset == ProviderType.CUSTOM_OPENAI_COMPATIBLE) {
            initialProviderName?.trim().orEmpty().ifBlank { initialProviderId.trim() }
        } else {
            resolvedInitialPreset.displayName
        }
    }

    var editingId by remember { mutableStateOf(matchedExisting?.id) }
    var selectedType by remember(resolvedInitialPreset) { mutableStateOf(resolvedInitialPreset) }
    var name by remember(resolvedInitialName) { mutableStateOf(resolvedInitialName) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var baseUrl by remember(resolvedInitialPreset) {
        mutableStateOf(matchedExisting?.baseUrl ?: resolvedInitialPreset.defaultBaseUrl)
    }
    var modelId by remember(resolvedInitialPreset) {
        mutableStateOf(matchedExisting?.modelId ?: resolvedInitialPreset.defaultModelId)
    }
    var isDefault by remember { mutableStateOf(matchedExisting?.isDefault ?: true) }
    var allowInsecureHttp by remember { mutableStateOf(false) }
    var pendingDeleteProvider by remember { mutableStateOf<ProviderConfigEntity?>(null) }
    var initializedFromProviderId by remember { mutableStateOf(matchedExisting?.id) }

    fun loadForEdit(entity: ProviderConfigEntity) {
        onClearMessages()
        editingId = entity.id
        selectedType = entity.providerType
        name = entity.name
        apiKey = "" // Never pre-fill plaintext; leave blank to keep encrypted key
        baseUrl = entity.baseUrl
        modelId = entity.modelId
        isDefault = entity.isDefault
        allowInsecureHttp = false
        initializedFromProviderId = entity.id
    }

    fun selectPreset(type: ProviderType) {
        onClearMessages()
        editingId = null
        selectedType = type
        name = type.displayName
        apiKey = ""
        baseUrl = type.defaultBaseUrl
        modelId = type.defaultModelId
        isDefault = true
        allowInsecureHttp = false
        initializedFromProviderId = null
    }

    // The provider list loads asynchronously; once the requested row arrives, switch to edit mode.
    LaunchedEffect(matchedExisting?.id) {
        val entity = matchedExisting
        if (entity != null && initializedFromProviderId != entity.id) {
            loadForEdit(entity)
        }
    }

    fun currentInput() = ProviderInput(
        id = editingId,
        name = name,
        type = selectedType,
        apiKey = apiKey,
        baseUrl = baseUrl,
        modelId = modelId,
        isDefault = isDefault,
    )

    val insecureBaseUrl = ProviderUrlValidator.isInsecureCleartext(baseUrl)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (editingId == null) "Add provider" else "Edit Provider",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("provider_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = onOpenModelSettings,
                        modifier = Modifier.testTag("provider_open_model_settings"),
                    ) {
                        Text("Models")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "Android Keystore encryption",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "API keys are encrypted with Android Keystore (AES-256-GCM), never logged or exported, and OpenCode config files use 0600 permissions.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Provider preset selector (OpenAI, Anthropic, Gemini, OpenRouter, DeepSeek, Ollama/Local, Custom)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderType.entries.forEach { preset ->
                        FilterChip(
                            selected = selectedType == preset,
                            onClick = { selectPreset(preset) },
                            label = { Text(preset.displayName) },
                            modifier = Modifier.testTag("provider_preset_${preset.id}"),
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_name_input"),
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            when {
                                editingId != null -> "API key (leave blank to keep existing key)"
                                !selectedType.requiresApiKey -> "API key / Auth token (optional for ${selectedType.displayName})"
                                else -> "API key"
                            }
                        )
                    },
                    placeholder = { Text(selectedType.keyPlaceholder) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKey) "Hide API key" else "Show API key",
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_api_key_input"),
                )

                if (selectedType.requiresBaseUrl || selectedType == ProviderType.OLLAMA_LOCAL || baseUrl != selectedType.defaultBaseUrl) {
                    val liveUrlValidation = remember(baseUrl) {
                        if (baseUrl.isBlank()) null else ProviderUrlValidator.validateBaseUrl(baseUrl)
                    }
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        placeholder = { Text(selectedType.defaultBaseUrl.ifBlank { "https://api.example.com/v1" }) },
                        singleLine = true,
                        isError = liveUrlValidation?.isValid == false,
                        supportingText = {
                            Text(
                                text = when {
                                    liveUrlValidation?.isInsecure == true -> liveUrlValidation.insecureWarning.orEmpty()
                                    liveUrlValidation?.errorMessage != null -> liveUrlValidation.errorMessage
                                    else -> "Use https:// for remote/LAN hosts. Cleartext http:// is allowed only for 127.0.0.1 or localhost (or with the warning below for other hosts)."
                                },
                                color = when {
                                    liveUrlValidation?.isValid == false -> MaterialTheme.colorScheme.error
                                    liveUrlValidation?.isInsecure == true -> WarningAmber
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_base_url_input"),
                    )

                    if (liveUrlValidation?.isInsecure == true) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(WarningAmber.copy(alpha = 0.12f))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .clickable(
                                    role = Role.Checkbox,
                                    onClick = { allowInsecureHttp = !allowInsecureHttp },
                                )
                                .semantics { contentDescription = "Allow insecure HTTP for this provider" },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = allowInsecureHttp,
                                onCheckedChange = { allowInsecureHttp = it },
                                modifier = Modifier.testTag("provider_allow_insecure_checkbox"),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "I understand — allow insecure cleartext HTTP",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Requests to this host will be sent unencrypted. Save is disabled until you confirm.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    placeholder = { Text(selectedType.defaultModelId.ifBlank { "e.g. gpt-4.1 or llama3.2" }) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_model_id_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onFetchModels(currentInput()) },
                        enabled = !uiState.isFetchingModels,
                        modifier = Modifier.testTag("provider_fetch_models_button"),
                    ) {
                        if (uiState.isFetchingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        } else {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            if (uiState.isFetchingModels) {
                                stringResource(R.string.provider_fetching_models)
                            } else {
                                stringResource(R.string.provider_fetch_models)
                            },
                        )
                    }
                    if (uiState.fetchedModels.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.provider_models_listed, uiState.fetchedModels.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (uiState.fetchedModels.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_fetched_models"),
                    ) {
                        uiState.fetchedModels.take(60).forEach { candidate ->
                            FilterChip(
                                selected = modelId.equals(candidate, ignoreCase = true),
                                onClick = { modelId = candidate },
                                label = { Text(candidate) },
                            )
                        }
                    }
                    if (uiState.fetchedModels.size > 60) {
                        Text(
                            text = stringResource(R.string.provider_fetch_models_truncated, uiState.fetchedModels.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Set as default provider",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "New chats use this provider and model automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = isDefault,
                        onCheckedChange = { isDefault = it },
                        modifier = Modifier.testTag("provider_default_switch"),
                    )
                }

                uiState.errorMessage?.let { err ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = "Error",
                                tint = ErrorRed,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                uiState.testResult?.let { res ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (res.success) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_test_result_card"),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = if (res.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = res.summary,
                                tint = if (res.success) SuccessGreen else ErrorRed,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = res.summary,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    text = res.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }

                uiState.statusBanner?.let { banner ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { onTestConnection(currentInput()) },
                        enabled = !uiState.isTesting && !uiState.isSaving,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("provider_test_button"),
                    ) {
                        if (uiState.isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Test connection")
                    }

                    Button(
                        onClick = { onSaveProvider(currentInput()) },
                        enabled = !uiState.isSaving && !uiState.isTesting &&
                            (!insecureBaseUrl || allowInsecureHttp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("provider_save_button"),
                    ) {
                        if (uiState.isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (editingId == null) "Save provider" else "Update")
                    }
                }

                if (uiState.providers.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider()
                    Text(
                        text = "Saved Providers",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    uiState.providers.forEach { saved ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border = BorderStroke(
                                1.dp,
                                if (saved.isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("saved_provider_${saved.id}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = saved.name,
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                        if (saved.isDefault) {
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
                                        if (saved.syncPending) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = WarningAmber.copy(alpha = 0.20f),
                                            ) {
                                                Text(
                                                    text = "Sync pending",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = WarningAmber,
                                                    modifier = Modifier
                                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                                        .testTag("provider_sync_pending_${saved.id}"),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = buildString {
                                            append(saved.providerType.displayName)
                                            if (saved.baseUrl.isNotBlank()) append(" · ${saved.baseUrl}")
                                            append(" · ${saved.modelId} · ${saved.maskedKeyHint.ifBlank { "No key" }}")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (saved.lastTestSummary.isNotBlank()) {
                                        Text(
                                            text = "Last test: ${saved.lastTestSummary}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (saved.lastSyncError.isNotBlank()) {
                                        Text(
                                            text = "Sync error: ${saved.lastSyncError}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.testTag("provider_sync_error_${saved.id}"),
                                        )
                                    }
                                    if (saved.syncPending) {
                                        TextButton(
                                            onClick = { onRetrySync(saved.id) },
                                            modifier = Modifier.testTag("provider_retry_sync_${saved.id}"),
                                        ) {
                                            Text("Retry sync")
                                        }
                                    }
                                }
                                if (!saved.isDefault) {
                                    TextButton(onClick = { onSetDefault(saved.id) }) {
                                        Text("Use")
                                    }
                                }
                                IconButton(
                                    onClick = { loadForEdit(saved) },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit ${saved.name}")
                                }
                                IconButton(
                                    onClick = { pendingDeleteProvider = saved },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Revoke and delete ${saved.name}",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    pendingDeleteProvider?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDeleteProvider = null },
            title = { Text("Revoke & remove ${target.name}?") },
            text = {
                Text("This deletes the encrypted API key from Android Keystore storage, revokes the credential from the local OpenCode server, and updates opencode.json.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProvider(target.id)
                        if (editingId == target.id) editingId = null
                        pendingDeleteProvider = null
                    },
                    modifier = Modifier.testTag("confirm_delete_provider_button"),
                ) {
                    Text("Revoke & Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProvider = null }) { Text("Cancel") }
            },
        )
    }
}
