package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.infinitycode.R
import com.infinitycode.data.ProviderInput
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.viewmodel.ProviderUiState

/**
 * AntiGem-style Add/Edit provider editor. Keeps Infinity Code's encrypted provider storage:
 * the key is only held in memory here and saved through the existing repository.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderEditorScreen(
    uiState: ProviderUiState,
    initialProviderId: String?,
    initialProviderName: String?,
    onTestConnection: (ProviderInput) -> Unit,
    onSaveProvider: (ProviderInput) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onFetchModels: (ProviderInput) -> Unit,
    onClearMessages: () -> Unit,
    onBack: () -> Unit,
) {
    val existing: ProviderConfigEntity? = remember(initialProviderId, uiState.providers) {
        initialProviderId?.let { id -> uiState.providers.firstOrNull { it.id == id } }
    }
    var type by remember(existing?.id) {
        mutableStateOf(existing?.providerType ?: ProviderType.OPENAI)
    }
    var name by remember(existing?.id) {
        mutableStateOf(existing?.name ?: initialProviderName.orEmpty())
    }
    var apiKey by remember(existing?.id) { mutableStateOf("") }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var modelId by remember(existing?.id) {
        mutableStateOf(existing?.modelId ?: type.defaultModelId)
    }
    var isDefault by remember(existing?.id) { mutableStateOf(existing?.isDefault ?: false) }
    var revealKey by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf(false) }

    fun input() = ProviderInput(
        id = existing?.id,
        name = name,
        type = type,
        apiKey = apiKey,
        baseUrl = baseUrl,
        modelId = modelId,
        isDefault = isDefault,
    )

    val needsUrl = type.requiresBaseUrl || type == ProviderType.CUSTOM_OPENAI_COMPATIBLE || type == ProviderType.OLLAMA_LOCAL
    val canSave = name.isNotBlank() && modelId.isNotBlank() &&
        (!type.requiresApiKey || apiKey.isNotBlank() || existing != null) &&
        (!needsUrl || baseUrl.isNotBlank())

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (existing == null) {
                            stringResource(R.string.provider_editor_add)
                        } else {
                            stringResource(R.string.provider_editor_edit)
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("provider_editor_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back_content_desc))
                    }
                },
                actions = {
                    if (existing != null) {
                        IconButton(onClick = { pendingDelete = true }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.provider_editor_delete), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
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
            Column(modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = stringResource(R.string.provider_editor_security),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderType.entries.forEach { t ->
                        FilterChip(
                            selected = type == t,
                            onClick = {
                                type = t
                                if (modelId.isBlank() || modelId == existing?.modelId) modelId = t.defaultModelId
                                if (baseUrl.isBlank()) baseUrl = t.defaultBaseUrl
                                if (name.isBlank() || name == existing?.name) name = t.displayName
                            },
                            label = { Text(t.displayName) },
                            modifier = Modifier.testTag("provider_type_${t.id}"),
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.provider_editor_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("provider_editor_name"),
                )

                if (needsUrl) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text(stringResource(R.string.provider_editor_base_url)) },
                        placeholder = { Text(type.defaultBaseUrl.ifBlank { "https://api.example.com/v1" }) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("provider_editor_base_url"),
                    )
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(if (existing == null) stringResource(R.string.provider_editor_key) else stringResource(R.string.provider_editor_key_keep)) },
                    singleLine = true,
                    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { revealKey = !revealKey }) {
                            Icon(
                                if (revealKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.provider_editor_reveal_key),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("provider_editor_key"),
                )

                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text(stringResource(R.string.provider_editor_model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("provider_editor_model"),
                )

                OutlinedButton(
                    onClick = { onFetchModels(input()) },
                    enabled = !uiState.isFetchingModels,
                    modifier = Modifier.testTag("provider_editor_fetch"),
                ) {
                    if (uiState.isFetchingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.provider_fetch_models))
                }

                if (uiState.fetchedModels.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.provider_models_listed, uiState.fetchedModels.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    uiState.fetchedModels.take(80).forEach { candidate ->
                        Surface(
                            onClick = { modelId = candidate },
                            shape = MaterialTheme.shapes.extraSmall,
                            color = if (candidate == modelId) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = candidate,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.provider_editor_default), style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = stringResource(R.string.provider_editor_default_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = isDefault,
                        onCheckedChange = { isDefault = it },
                        modifier = Modifier.testTag("provider_editor_default"),
                    )
                }

                val test = uiState.testResult
                if (test != null) {
                    Text(
                        text = test.summary + if (test.detail.isNotBlank()) "\n${test.detail}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (test.success) SuccessGreen else ErrorRed,
                    )
                }
                uiState.errorMessage?.let { message ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(message, style = MaterialTheme.typography.bodySmall, color = ErrorRed, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClearMessages) { Text(stringResource(R.string.opencode_skills_ok)) }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { onTestConnection(input()) },
                        enabled = !uiState.isTesting,
                        modifier = Modifier.weight(1f).testTag("provider_editor_test"),
                    ) {
                        Text(stringResource(R.string.provider_editor_test))
                    }
                    Button(
                        onClick = { onSaveProvider(input()) },
                        enabled = canSave && !uiState.isSaving,
                        modifier = Modifier.weight(1f).testTag("provider_editor_save"),
                    ) {
                        if (uiState.isSaving) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(stringResource(R.string.provider_save))
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (pendingDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = false },
            title = { Text(stringResource(R.string.provider_editor_delete_confirm, existing.name)) },
            text = { Text(stringResource(R.string.provider_editor_delete_help)) },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProvider(existing.id)
                        pendingDelete = false
                        onBack()
                    },
                    modifier = Modifier.testTag("provider_editor_delete_confirm"),
                ) { Text(stringResource(R.string.provider_editor_delete)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = false }) { Text(stringResource(R.string.mcp_cancel)) } },
        )
    }
}