package com.infinitycode.ui.components

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.CustomAgentScopeMode

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomAgentEditorDialog(
    initialAgent: CustomAgentConfig? = null,
    onDismiss: () -> Unit,
    onSave: (CustomAgentConfig) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    var name by remember(initialAgent) { mutableStateOf(initialAgent?.name.orEmpty()) }
    var description by remember(initialAgent) { mutableStateOf(initialAgent?.description.orEmpty()) }
    var scopeMode by remember(initialAgent) {
        mutableStateOf(initialAgent?.scopeMode ?: CustomAgentScopeMode.PRIMARY)
    }
    var modelOverride by remember(initialAgent) { mutableStateOf(initialAgent?.modelOverride.orEmpty()) }
    var systemPrompt by remember(initialAgent) { mutableStateOf(initialAgent?.systemPrompt.orEmpty()) }

    val mdPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val fileName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                    }
            }.getOrNull().orEmpty().ifBlank { "Imported Agent" }
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            val parsed = BundledOpenCodeAgents.parseOpenCodeAgentMarkdown(text, fallbackName = fileName)
            if (parsed != null) {
                if (name.isBlank()) name = parsed.name
                description = parsed.description
                scopeMode = parsed.scopeMode
                modelOverride = parsed.modelOverride
                systemPrompt = parsed.systemPrompt
            }
        }
    }

    val previewSlug = remember(name) { CustomAgentConfig.slugify(name) }
    val isEditing = initialAgent != null
    val canSave = name.trim().isNotEmpty() && systemPrompt.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        title = {
            Text(
                text = if (isEditing) "Edit Custom Agent" else "New Custom Agent",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Saved locally and synced into OpenCode as agents/$previewSlug.md.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { mdPickerLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("custom_agent_import_md_button"),
                ) {
                    Text("Import from .md file")
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Agent name *") },
                    placeholder = { Text("e.g. Kotlin Reviewer") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_agent_name_input"),
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Short description (optional)") },
                    placeholder = { Text("Checks null safety, coroutines, and Compose state") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_agent_description_input"),
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "OpenCode agent scope",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        CustomAgentScopeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = scopeMode == mode,
                                onClick = { scopeMode = mode },
                                label = { Text(mode.displayName) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("custom_agent_scope_${mode.id}"),
                            )
                        }
                    }
                    Text(
                        text = scopeMode.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = modelOverride,
                    onValueChange = { modelOverride = it },
                    label = { Text("Preferred model ID (optional)") },
                    placeholder = { Text("e.g. opencode/big-pickle or leave blank") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_agent_model_input"),
                )

                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it },
                    label = { Text("Instructions / system prompt *") },
                    placeholder = { Text("Describe the agent's role, coding style, tools, and guardrails…") },
                    minLines = 3,
                    maxLines = 7,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_agent_prompt_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val saved = if (initialAgent != null) {
                        initialAgent.copy(
                            name = name.trim(),
                            slug = CustomAgentConfig.slugify(name),
                            description = description.trim(),
                            systemPrompt = systemPrompt.trim(),
                            scopeMode = scopeMode,
                            modelOverride = modelOverride.trim(),
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        CustomAgentConfig(
                            name = name.trim(),
                            slug = CustomAgentConfig.slugify(name),
                            description = description.trim(),
                            systemPrompt = systemPrompt.trim(),
                            scopeMode = scopeMode,
                            modelOverride = modelOverride.trim(),
                        )
                    }
                    onSave(saved)
                },
                enabled = canSave,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("custom_agent_save_button"),
            ) {
                Text(if (isEditing) "Save" else "Create Agent")
            }
        },
        dismissButton = {
            Row(modifier = Modifier.padding(end = 4.dp)) {
                if (isEditing && onDelete != null && initialAgent != null) {
                    TextButton(
                        onClick = { onDelete(initialAgent.id) },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("custom_agent_delete_button"),
                    ) {
                        Text("Delete")
                    }
                    Spacer(Modifier.width(4.dp))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("custom_agent_cancel_button"),
                ) {
                    Text("Cancel")
                }
            }
        },
        modifier = Modifier.testTag("custom_agent_editor_dialog"),
    )
}
