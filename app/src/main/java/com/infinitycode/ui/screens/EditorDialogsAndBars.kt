package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.infinitycode.editor.DiffLineKind
import com.infinitycode.editor.EditorFontFamily
import com.infinitycode.editor.EditorThemePreset
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.viewmodel.EditorUiState
import com.infinitycode.viewmodel.PendingDirtyDeletePrompt
import com.infinitycode.viewmodel.PendingEditorDiff
import kotlin.math.roundToInt

@Composable
fun EditorSymbolBar(
    tabWidth: Int,
    onInsertSymbol: (String) -> Unit,
) {
    val tabSpaces = " ".repeat(tabWidth.coerceIn(2, 8))
    val keys = remember(tabSpaces) {
        listOf(
            "Tab" to tabSpaces,
            "{" to "{",
            "}" to "}",
            "(" to "(",
            ")" to ")",
            "[" to "[",
            "]" to "]",
            "<" to "<",
            ">" to ">",
            "\"" to "\"",
            "'" to "'",
            "/" to "/",
            "\\" to "\\",
            "=" to "=",
            ":" to ":",
            ";" to ";",
            "->" to " -> ",
            "=>" to " => ",
            "!" to "!",
            "&" to "&",
            "|" to "|",
            "_" to "_",
        )
    }

    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .testTag("editor_symbol_bar"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            keys.forEach { (label, payload) ->
                Surface(
                    onClick = { onInsertSymbol(payload) },
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun EditorFindReplaceBar(
    state: EditorUiState,
    onSearchQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onToggleCaseSensitive: () -> Unit,
    onToggleWholeWord: () -> Unit,
    onToggleRegex: () -> Unit,
    onFindPrevious: () -> Unit,
    onFindNext: () -> Unit,
    onReplaceOne: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_find_replace_bar"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Find") },
                    singleLine = true,
                    isError = state.searchRegexError != null,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_find_input"),
                )
                val countText = when {
                    state.searchQuery.isEmpty() -> "0/0"
                    state.searchMatchCount <= 0 -> "0/0"
                    state.searchCurrentIndex >= 0 -> "${state.searchCurrentIndex + 1}/${state.searchMatchCount}"
                    else -> "0/${state.searchMatchCount}"
                }
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = onFindPrevious) {
                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous match")
                }
                IconButton(onClick = onFindNext) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next match")
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close find bar")
                }
            }

            if (state.searchRegexError != null) {
                Text(
                    text = state.searchRegexError,
                    style = MaterialTheme.typography.labelSmall,
                    color = ErrorRed,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = state.replaceQuery,
                    onValueChange = onReplaceQueryChange,
                    placeholder = { Text("Replace") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_replace_input"),
                )
                TextButton(
                    onClick = onReplaceOne,
                    enabled = state.searchQuery.isNotEmpty() && state.searchRegexError == null,
                ) { Text("Replace") }
                TextButton(
                    onClick = onReplaceAll,
                    enabled = state.searchQuery.isNotEmpty() && state.searchRegexError == null,
                ) { Text("All") }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.searchCaseSensitive,
                    onClick = onToggleCaseSensitive,
                    label = { Text("Aa") },
                )
                FilterChip(
                    selected = state.searchWholeWord,
                    onClick = onToggleWholeWord,
                    label = { Text("Word") },
                )
                FilterChip(
                    selected = state.searchRegex,
                    onClick = onToggleRegex,
                    label = { Text(".* Regex") },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorSettingsDialog(
    state: EditorUiState,
    onSetTheme: (EditorThemePreset) -> Unit,
    onSetFontFamily: (EditorFontFamily) -> Unit,
    onAdjustFontSize: (Float) -> Unit,
    onSetTabWidth: (Int) -> Unit,
    onToggleWordWrap: () -> Unit,
    onToggleShowWhitespace: () -> Unit,
    onToggleLineNumbers: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Editor Settings") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Color Theme", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EditorThemePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.themePreset == preset,
                            onClick = { onSetTheme(preset) },
                            label = { Text(preset.label) },
                        )
                    }
                }

                Text("Font Family", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EditorFontFamily.entries.forEach { family ->
                        FilterChip(
                            selected = state.fontFamily == family,
                            onClick = { onSetFontFamily(family) },
                            label = { Text(family.label) },
                        )
                    }
                }

                Text("Font Size: ${state.fontSizeSp.roundToInt()} sp", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = state.fontSizeSp,
                    onValueChange = { target ->
                        val delta = target - state.fontSizeSp
                        if (kotlin.math.abs(delta) >= 0.5f) onAdjustFontSize(delta)
                    },
                    valueRange = 10f..28f,
                )

                Text("Tab Width", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 4, 8).forEach { w ->
                        FilterChip(
                            selected = state.tabWidth == w,
                            onClick = { onSetTabWidth(w) },
                            label = { Text("$w spaces") },
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Word Wrap", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.wordWrap, onCheckedChange = { onToggleWordWrap() })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Show Whitespace", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.showWhitespace, onCheckedChange = { onToggleShowWhitespace() })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Line Numbers", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.showLineNumbers, onCheckedChange = { onToggleLineNumbers() })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}

@Composable
fun EditorNewFileDialog(
    targetFolderRelPath: String,
    onCreate: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var useTemplate by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Parent folder: /${targetFolderRelPath.ifBlank { "" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Filename") },
                    placeholder = { Text("e.g. Main.kt or script.py") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = useTemplate, onCheckedChange = { useTemplate = it })
                    Text("Populate starter template by extension", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name.trim(), useTemplate) },
                enabled = name.trim().isNotEmpty(),
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun EditorNewFolderDialog(
    targetFolderRelPath: String,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Parent folder: /${targetFolderRelPath.ifBlank { "" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name.trim()) },
                enabled = name.trim().isNotEmpty(),
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun EditorRenameDialog(
    currentName: String,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember(currentName) { mutableStateOf(currentName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text("New name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onRename(newName.trim()) },
                enabled = newName.trim().isNotEmpty() && newName.trim() != currentName,
            ) { Text("Rename") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun EditorDeleteConfirmDialog(
    displayName: String,
    isDirectory: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isDirectory) "Delete Folder?" else "Delete File?") },
        text = {
            Text(
                if (isDirectory) {
                    "Delete folder \"$displayName\" and all contents inside the workspace? This cannot be undone."
                } else {
                    "Delete file \"$displayName\" from the project workspace? This cannot be undone."
                }
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
            ) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun EditorDirtyDeleteDialog(
    prompt: PendingDirtyDeletePrompt,
    onForceDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unsaved Open Changes") },
        text = {
            Text(
                "\"${prompt.displayName}\" has ${prompt.affectedDirtyTabIds.size} open tab(s) with unsaved edits. Deleting will discard those edits."
            )
        },
        confirmButton = {
            Button(
                onClick = onForceDelete,
                colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
            ) { Text("Discard Edits & Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Keep Open") }
        },
    )
}

@Composable
fun EditorDiffReviewDialog(
    pending: PendingEditorDiff,
    onApply: () -> Unit,
    onReject: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onReject,
        title = {
            Column {
                Text(pending.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    text = "${pending.subtitle} (+${pending.diff.addedCount} / -${pending.diff.removedCount})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(10.dp))
                    .padding(8.dp)
                    .testTag("editor_diff_review_list"),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(pending.diff.lines) { line ->
                    val bg = when (line.kind) {
                        DiffLineKind.ADDED -> SuccessGreen.copy(alpha = 0.16f)
                        DiffLineKind.REMOVED -> ErrorRed.copy(alpha = 0.16f)
                        DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                    }
                    val prefix = when (line.kind) {
                        DiffLineKind.ADDED -> "+"
                        DiffLineKind.REMOVED -> "-"
                        DiffLineKind.CONTEXT -> " "
                    }
                    val fg = when (line.kind) {
                        DiffLineKind.ADDED -> SuccessGreen
                        DiffLineKind.REMOVED -> ErrorRed
                        DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = "$prefix ${line.text}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = fg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onApply,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("diff_apply_button"),
            ) { Text(if (pending.isExternalReloadDiff) "Reload Disk" else "Apply Diff") }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onReject,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("diff_reject_button"),
            ) { Text("Reject") }
        },
    )
}
