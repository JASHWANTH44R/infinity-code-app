package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.components.MarkdownMessageView
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.ComposerAttachment
import com.infinitycode.viewmodel.FormAnswerValue
import com.infinitycode.viewmodel.PendingForm
import com.infinitycode.viewmodel.PendingPermission
import com.infinitycode.viewmodel.ToolCardStatus
import com.infinitycode.viewmodel.ToolCardUiState
import org.json.JSONArray
import kotlinx.coroutines.delay

@Composable
internal fun RealStatusLine(
    persistedState: PersistedInstallState,
    runtimeHealth: RuntimeHealthState,
    activeModelLabel: String?,
    activeModelIsFree: Boolean,
    onRetryStart: () -> Unit,
    onRepairOpenCode: () -> Unit,
) {
    val distroLabel = when {
        persistedState.linuxPrettyName.contains("Ubuntu", ignoreCase = true) -> "Ubuntu"
        persistedState.linuxPrettyName.contains("Alpine", ignoreCase = true) -> "Alpine"
        persistedState.linuxInstalled -> persistedState.selectedDistro.displayName
        else -> "Linux not installed"
    }

    val isReady = runtimeHealth.isServerAlive
    val isFailed = !isReady && runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.FAILED
    val isRecovering = !isReady && runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING
    val isStartingOrRecovering = !isReady && !isFailed && (
        runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
            runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING ||
            runtimeHealth.lifecyclePhase == OpenCodeLifecyclePhase.STOPPED
        )

    var nowMs by remember(runtimeHealth.startupStartedAtMs) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(isStartingOrRecovering, runtimeHealth.startupStartedAtMs) {
        if (isStartingOrRecovering && runtimeHealth.startupStartedAtMs > 0L) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    val elapsedSec = if (isStartingOrRecovering && runtimeHealth.startupStartedAtMs > 0L) {
        ((nowMs - runtimeHealth.startupStartedAtMs) / 1000L).coerceAtLeast(0L)
    } else {
        0L
    }
    val stageSuffix = runtimeHealth.startupStageLabel
        .takeIf { it.isNotBlank() }
        ?.let { " ($it)" }
        .orEmpty()

    val serverLabel = when {
        isReady -> "Ready"
        isRecovering -> if (runtimeHealth.startupStartedAtMs > 0L) {
            "Recovering (${runtimeHealth.watchdogAttempts}/${runtimeHealth.maxWatchdogAttempts})$stageSuffix… ${elapsedSec}s"
        } else {
            "Recovering (${runtimeHealth.watchdogAttempts}/${runtimeHealth.maxWatchdogAttempts})…"
        }
        isFailed -> "Failed"
        else -> if (runtimeHealth.startupStartedAtMs > 0L) {
            "Starting$stageSuffix… ${elapsedSec}s"
        } else {
            "Starting…"
        }
    }

    val modelSuffix = when {
        !activeModelLabel.isNullOrBlank() -> if (activeModelIsFree) "$activeModelLabel (Free)" else activeModelLabel
        isReady -> "Select model"
        else -> null
    }

    val dotColor = when {
        isReady -> SuccessGreen
        isFailed -> ErrorRed
        else -> WarningAmber
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("home_status_line"),
        shape = MaterialTheme.shapes.extraSmall,
        color = if (isFailed) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (isFailed) MaterialTheme.colorScheme.error.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = buildString {
                            append("$distroLabel · OpenCode $serverLabel")
                            if (!modelSuffix.isNullOrBlank()) append(" · $modelSuffix")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isFailed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isFailed) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(
                            onClick = onRetryStart,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .testTag("status_retry_opencode_button")
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text("Retry", style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(
                            onClick = onRepairOpenCode,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .testTag("status_repair_opencode_button")
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text("Repair", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (isFailed && !runtimeHealth.lastError.isNullOrBlank()) {
                Text(
                    text = runtimeHealth.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun CompactRuntimeAlertBanner(
    runtimeHealth: RuntimeHealthState,
    onRetryStart: () -> Unit,
    onRepairOpenCode: () -> Unit,
) {
    val phase = runtimeHealth.lifecyclePhase
    val isFailed = phase == OpenCodeLifecyclePhase.FAILED
    val isStopped = phase == OpenCodeLifecyclePhase.STOPPED
    val isRecovering = phase == OpenCodeLifecyclePhase.RECOVERING
    val dotColor = if (isFailed) ErrorRed else WarningAmber
    val stageSuffix = runtimeHealth.startupStageLabel
        .takeIf { it.isNotBlank() }
        ?.let { " ($it)" }
        .orEmpty()
    val summaryText = when {
        isFailed -> {
            val detail = runtimeHealth.lastError?.takeIf { it.isNotBlank() }
            if (detail != null) "OpenCode error — $detail" else "OpenCode failed — retry or repair."
        }
        isStopped -> {
            val detail = runtimeHealth.lastError?.takeIf { it.isNotBlank() }
            if (detail != null) "OpenCode stopped — $detail" else "OpenCode stopped."
        }
        isRecovering -> {
            "OpenCode recovering (${runtimeHealth.watchdogAttempts}/${runtimeHealth.maxWatchdogAttempts})$stageSuffix…"
        }
        else -> {
            "OpenCode starting$stageSuffix…"
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .testTag("chat_opencode_status_banner"),
        shape = MaterialTheme.shapes.extraSmall,
        color = if (isFailed) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(
            1.dp,
            if (isFailed) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            } else {
                WarningAmber.copy(alpha = 0.6f)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelSmall,
                color = if (isFailed) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isFailed || isStopped) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = onRetryStart,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier
                            .testTag("status_retry_opencode_button")
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Text(
                            text = if (isStopped) "Start" else "Retry",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (isFailed) {
                        TextButton(
                            onClick = onRepairOpenCode,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .testTag("status_repair_opencode_button")
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text("Repair", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

private fun formatReasoningLevelLabel(variant: String?): String =
    com.infinitycode.model.ReasoningVariantLabels.label(variant)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ComposerCard(
    text: String,
    attachments: List<ComposerAttachment>,
    projectTag: String?,
    agentMode: ChatAgentMode = ChatAgentMode.AGENT,
    permissionPolicy: ChatPermissionPolicy = ChatPermissionPolicy.APPROVE_FOR_ME,
    activeCustomAgentName: String? = null,
    activeModelLabel: String?,
    activeModelIsFree: Boolean,
    isRefreshingModels: Boolean,
    isStreaming: Boolean,
    hasSpeechRecognizer: Boolean,
    onTextChange: (String) -> Unit,
    onOpenAttachMenu: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onOpenProjectTagDialog: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onLaunchVoice: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    activeModelVariants: List<String> = emptyList(),
    activeModelSupportsReasoning: Boolean = false,
    selectedReasoningVariant: String? = null,
    onSelectReasoningVariant: (String?) -> Unit = {},
    onLongPressModel: () -> Unit = {},
    hasWebSearchTool: Boolean = false,
    onWebSearchClick: () -> Unit = {},
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    var textFieldValue by remember {
        mutableStateOf(TextFieldValue(text = text, selection = TextRange(text.length)))
    }
    val pendingLocalTexts = remember { ArrayDeque<String>() }

    LaunchedEffect(text) {
        val echoIndex = pendingLocalTexts.indexOfFirst { it == text }
        if (echoIndex >= 0) {
            repeat(echoIndex + 1) { pendingLocalTexts.removeFirst() }
        } else if (text != textFieldValue.text) {
            pendingLocalTexts.clear()
            textFieldValue = TextFieldValue(
                text = text,
                selection = TextRange(text.length),
            )
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag("composer_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            val hasCustomAgent = !activeCustomAgentName.isNullOrBlank()
            val showModeChip = !hasCustomAgent && agentMode != ChatAgentMode.AGENT
            val showPermChip = permissionPolicy != ChatPermissionPolicy.APPROVE_FOR_ME
            if (attachments.isNotEmpty() || !projectTag.isNullOrBlank() || showModeChip || showPermChip || hasCustomAgent || activeModelVariants.isNotEmpty() || activeModelSupportsReasoning) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 3.dp)
                        .testTag("composer_context_chip_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasCustomAgent) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClick = onOpenAttachMenu,
                                )
                                .testTag("composer_active_custom_agent_chip"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "Agent: ${activeCustomAgentName.orEmpty()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    if (showModeChip) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button, onClick = onOpenAttachMenu)
                                .testTag("composer_active_mode_chip"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "Mode: ${agentMode.displayName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    if (showPermChip) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button, onClick = onOpenAttachMenu)
                                .testTag("composer_active_permission_chip"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Text(
                                    text = permissionPolicy.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    if (!projectTag.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button, onClick = onOpenProjectTagDialog),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Tag,
                                        contentDescription = "Project tag",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = projectTag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    attachments.forEach { att ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AttachFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = att.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                )
                                IconButton(
                                    onClick = { onRemoveAttachment(att.uriString) },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove ${att.name}",
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }

                    // Thinking effort selector lives in the scrollable context row so it never
                    // squeezes the model chip on narrow phones (360dp and below).
                    if (activeModelVariants.isNotEmpty() || activeModelSupportsReasoning) {
                        var variantMenuExpanded by remember { mutableStateOf(false) }
                        val sanitizedVariant = com.infinitycode.model.ReasoningVariantLabels.sanitize(selectedReasoningVariant)
                        val thinkingLevelLabel = formatReasoningLevelLabel(sanitizedVariant)
                        val isThinkingActive = sanitizedVariant != null
                        Box {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("composer_thinking_chip"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable(role = Role.Button) { variantMenuExpanded = true }
                                        .semantics {
                                            contentDescription = "Thinking level: $thinkingLevelLabel"
                                        }
                                        .testTag("composer_variant_selector"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (isThinkingActive) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (isThinkingActive) {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                            } else {
                                                MaterialTheme.colorScheme.outline
                                            },
                                        ),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AutoAwesome,
                                                contentDescription = null,
                                                tint = if (isThinkingActive) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = "Thinking: $thinkingLevelLabel",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isThinkingActive) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (isThinkingActive) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 112.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = variantMenuExpanded,
                                onDismissRequest = { variantMenuExpanded = false },
                                modifier = Modifier.testTag("thinking_level_picker"),
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (sanitizedVariant == null) "Default (active)" else "Default",
                                            fontWeight = if (sanitizedVariant == null) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                    },
                                    onClick = {
                                        variantMenuExpanded = false
                                        onSelectReasoningVariant(null)
                                    },
                                    modifier = Modifier.testTag("variant_option_default"),
                                )
                                activeModelVariants
                                    .filter { com.infinitycode.model.ReasoningVariantLabels.isValid(it) }
                                    .forEach { variant ->
                                    val isChosen = sanitizedVariant == variant
                                    val optionLabel = formatReasoningLevelLabel(variant)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (isChosen) "$optionLabel (active)" else optionLabel,
                                                fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            variantMenuExpanded = false
                                            onSelectReasoningVariant(variant)
                                        },
                                        modifier = Modifier.testTag("variant_option_$variant"),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 28.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    }
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = textFieldValue,
                    onValueChange = { updated ->
                        val textChanged = updated.text != textFieldValue.text
                        textFieldValue = updated
                        if (textChanged) {
                            if (pendingLocalTexts.size >= 64) {
                                pendingLocalTexts.removeFirst()
                            }
                            pendingLocalTexts.addLast(updated.text)
                            onTextChange(updated.text)
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        autoCorrectEnabled = true,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Default,
                    ),
                    minLines = 1,
                    maxLines = 6,
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (textFieldValue.text.isEmpty()) {
                                Text(
                                    text = "Ask OpenCode to build something...",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            innerTextField()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag("composer_text_input"),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("composer_bottom_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClick = onOpenAttachMenu,
                        )
                        .testTag("composer_attach_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.size(30.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Add attachments or change mode",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .combinedClickable(
                                role = Role.Button,
                                onClick = onOpenModelPicker,
                                onLongClick = onLongPressModel,
                            )
                            .testTag("composer_provider_selector"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isRefreshingModels) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.6.dp,
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                }
                                Text(
                                    text = activeModelLabel ?: "Select model",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (activeModelIsFree && !activeModelLabel.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = SuccessGreen.copy(alpha = 0.16f),
                                    ) {
                                        Text(
                                            text = "Free",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SuccessGreen,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Select model or provider",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }

                // Web-search globe button rendered ONLY when OpenCode explicitly exposes a real web-search tool
                if (hasWebSearchTool) {
                    IconButton(
                        onClick = onWebSearchClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("composer_web_search_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = "Web search",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                if (hasSpeechRecognizer) {
                    IconButton(
                        onClick = onLaunchVoice,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("composer_voice_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Voice input",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                val canSend = textFieldValue.text.isNotBlank() || attachments.isNotEmpty()
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = isStreaming || canSend,
                            role = Role.Button,
                            onClick = if (isStreaming) onStop else onSend,
                        )
                        .semantics {
                            contentDescription = if (isStreaming) "Stop streaming" else "Send message"
                        }
                        .testTag(if (isStreaming) "composer_stop_button" else "composer_send_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isStreaming) {
                            MaterialTheme.colorScheme.error
                        } else if (canSend) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isStreaming) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMessageBubble(
    message: ChatMessageEntity,
    showRegenerate: Boolean,
    onRegenerate: (ChatMessageEntity) -> Unit = {},
    onShare: (ChatMessageEntity) -> Unit = {},
    onSelectText: (ChatMessageEntity) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onForkFromMessage: (ChatMessageEntity) -> Unit = {},
    onEditMessage: (ChatMessageEntity) -> Unit = {},
    isDark: Boolean = LocalInfinityDarkTheme.current,
) {
    val clipboard = LocalClipboardManager.current
    val isUser = message.messageRole == MessageRole.USER
    var moreExpanded by remember(message.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_message_${message.role}"),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (isUser) {
            Box {
                key(isDark) {
                    Surface(
                        shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { moreExpanded = true },
                            )
                            .testTag("user_message_bubble_${message.id}"),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            if (message.attachmentNames.isNotBlank()) {
                                Text(
                                    text = "Attached: ${message.attachmentNames}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                )
                            }
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                DropdownMenu(
                    expanded = moreExpanded,
                    onDismissRequest = { moreExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Edit & resend") },
                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        onClick = {
                            moreExpanded = false
                            onEditMessage(message)
                        },
                        modifier = Modifier.testTag("more_action_edit_message"),
                    )
                    DropdownMenuItem(
                        text = { Text("Fork from here") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null) },
                        onClick = {
                            moreExpanded = false
                            onForkFromMessage(message)
                        },
                        modifier = Modifier.testTag("more_action_fork_from_message"),
                    )
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                        onClick = {
                            moreExpanded = false
                            clipboard.setText(AnnotatedString(message.content))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete message", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            moreExpanded = false
                            onDeleteMessage(message.id)
                        },
                    )
                }
            }
        } else {
            // Full-width assistant response without a heavy bubble frame
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
            ) {
                val timestamp = remember(message.createdAtMs) {
                    formatMessageTimestamp(message.createdAtMs)
                }
                val agentBadge = message.agentLabel?.takeIf { it.isNotBlank() } ?: "Build"

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp)
                        .testTag("assistant_message_header"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = agentBadge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (timestamp.isNotBlank()) {
                        Text(
                            text = timestamp,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Thought block rendered ONLY when OpenCode returned real reasoning content
                if (!message.reasoningText.isNullOrBlank()) {
                    CollapsibleThoughtBlock(
                        reasoningText = message.reasoningText,
                        durationMs = message.reasoningDurationMs,
                        isLive = false,
                        keyId = message.id,
                        toggleTestTag = "thought_block_toggle",
                    )
                }

                MarkdownMessageView(markdown = message.content)

                val persistedTools = remember(message.id, message.toolsJson) {
                    parsePersistedToolCards(message.toolsJson)
                }
                if (persistedTools.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    ToolCardsColumn(cards = persistedTools)
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    TextButton(
                        onClick = { clipboard.setText(AnnotatedString(message.content)) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("copy_response_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy response",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy", style = MaterialTheme.typography.labelMedium)
                    }

                    TextButton(
                        onClick = { onShare(message) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("share_response_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share response",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Share", style = MaterialTheme.typography.labelMedium)
                    }

                    if (showRegenerate) {
                        TextButton(
                            onClick = { onRegenerate(message) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("regenerate_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Regenerate response",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Regenerate", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { moreExpanded = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("more_response_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More message actions",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = moreExpanded,
                            onDismissRequest = { moreExpanded = false },
                        ) {
                            if (showRegenerate) {
                                DropdownMenuItem(
                                    text = { Text("Regenerate") },
                                    leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                    onClick = {
                                        moreExpanded = false
                                        onRegenerate(message)
                                    },
                                    modifier = Modifier.testTag("more_action_regenerate"),
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Fork from here") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null) },
                                onClick = {
                                    moreExpanded = false
                                    onForkFromMessage(message)
                                },
                                modifier = Modifier.testTag("more_action_fork_from_message"),
                            )
                            DropdownMenuItem(
                                text = { Text("Copy as markdown") },
                                leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                onClick = {
                                    moreExpanded = false
                                    clipboard.setText(AnnotatedString(message.content))
                                },
                                modifier = Modifier.testTag("more_action_copy_markdown"),
                            )
                            DropdownMenuItem(
                                text = { Text("Select text") },
                                leadingIcon = { Icon(Icons.Rounded.SelectAll, contentDescription = null) },
                                onClick = {
                                    moreExpanded = false
                                    onSelectText(message)
                                },
                                modifier = Modifier.testTag("more_action_select_text"),
                            )
                            DropdownMenuItem(
                                text = { Text("Delete message", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    moreExpanded = false
                                    onDeleteMessage(message.id)
                                },
                                modifier = Modifier.testTag("more_action_delete_message"),
                            )
                        }
                    }
                }

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun StreamingAssistantBubble(
    streamingText: String,
    statusLabel: String,
    onStop: () -> Unit,
    streamingReasoning: String = "",
    reasoningStartedAtMs: Long? = null,
    toolCards: List<ToolCardUiState> = emptyList(),
) {
    // Elapsed time since this bubble appeared, so a long-working turn visibly progresses
    // instead of looking stuck on a static "Running …" label.
    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val startedAt = System.currentTimeMillis()
        while (true) {
            delay(1_000L)
            elapsedSec = (System.currentTimeMillis() - startedAt) / 1_000L
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("streaming_assistant_bubble"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusLabel.ifBlank { "Streaming…" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (elapsedSec > 0L) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "%d:%02d".format(elapsedSec / 60, elapsedSec % 60),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag("streaming_elapsed_label"),
                    )
                }
            }
            TextButton(
                onClick = onStop,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("streaming_stop_button"),
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = "Stop", modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Stop")
            }
        }

        if (toolCards.isNotEmpty()) {
            ToolCardsColumn(cards = toolCards)
            Spacer(modifier = Modifier.height(6.dp))
        }

        if (streamingReasoning.isNotBlank()) {
            CollapsibleThoughtBlock(
                reasoningText = streamingReasoning,
                durationMs = null,
                isLive = true,
                startedAtMs = reasoningStartedAtMs,
                keyId = "streaming_thought",
                toggleTestTag = "streaming_thought_block_toggle",
            )
        }

        if (streamingText.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            MarkdownMessageView(markdown = streamingText)
        }
    }
}

@Composable
internal fun SessionMissingBanner(
    message: String,
    isBusy: Boolean,
    onContinueInNewSession: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session_missing_banner"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                onClick = onContinueInNewSession,
                enabled = !isBusy,
                modifier = Modifier.testTag("continue_new_session_button"),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text("Continue in a new session")
            }
        }
    }
}

@Composable
internal fun InlineAlertBanner(
    icon: ImageVector,
    text: String,
    actionLabel: String?,
    onAction: () -> Unit,
    isError: Boolean,
    tag: String,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag(tag),
        shape = MaterialTheme.shapes.small,
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isError) ErrorRed else WarningAmber,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (actionLabel != null) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.testTag("chat_retry_button"),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

/**
 * Shown while the agent is paused on a `permission.asked` request. The turn cannot
 * continue (or finish) until the user answers, so this must never be hidden behind
 * the streaming bubble. [onReply] receives the OpenCode decision: once/always/reject.
 */
@Composable
internal fun PendingPermissionBanner(
    pending: PendingPermission,
    onReply: (decision: String) -> Unit,
) {
    val detail = pending.resources.filter { it.isNotBlank() }.joinToString(", ")
        .ifBlank { pending.message.trim() }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("pending_permission_banner"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = WarningAmber,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Approval needed",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = if (detail.isBlank()) {
                    "The agent is waiting for permission to use: ${pending.action}"
                } else {
                    "${pending.action}: $detail"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(
                    onClick = { onReply("reject") },
                    modifier = Modifier.testTag("permission_deny_button"),
                ) {
                    Text("Deny")
                }
                TextButton(
                    onClick = { onReply("always") },
                    modifier = Modifier.testTag("permission_always_button"),
                ) {
                    Text("Always allow")
                }
                TextButton(
                    onClick = { onReply("once") },
                    modifier = Modifier.testTag("permission_allow_once_button"),
                ) {
                    Text("Allow once")
                }
            }
        }
    }
}

/** Parses the persisted tool-card JSON ([ChatMessageEntity.toolsJson]) written at turn end. */
internal fun parsePersistedToolCards(json: String?): List<ToolCardUiState> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id", "")
            if (id.isBlank()) {
                null
            } else {
                ToolCardUiState(
                    id = id,
                    name = o.optString("name", "tool"),
                    status = runCatching { ToolCardStatus.valueOf(o.optString("status", "RUNNING")) }
                        .getOrDefault(ToolCardStatus.RUNNING),
                    input = o.optString("input", ""),
                    output = o.optString("output", ""),
                )
            }
        }
    } catch (_: Throwable) {
        emptyList()
    }
}

@Composable
internal fun ToolCardsColumn(cards: List<ToolCardUiState>) {
    if (cards.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth().testTag("tool_cards_column"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        cards.forEach { card ->
            ToolCardRow(card = card)
        }
    }
}

@Composable
internal fun ToolCardRow(card: ToolCardUiState) {
    var expanded by remember(card.id) { mutableStateOf(false) }
    val (icon, tint, statusText) = when (card.status) {
        ToolCardStatus.SUCCESS -> Triple(Icons.Rounded.CheckCircle, SuccessGreen, "Done")
        ToolCardStatus.FAILED -> Triple(Icons.Rounded.Error, ErrorRed, "Failed")
        ToolCardStatus.WAITING_PERMISSION -> Triple(Icons.Rounded.Lock, WarningAmber, "Waiting for approval")
        ToolCardStatus.RUNNING -> Triple(Icons.Rounded.PlayArrow, WarningAmber, "Running")
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .testTag("tool_card_${card.id}"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = card.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                )
            }
            if (expanded) {
                if (card.input.isNotBlank()) {
                    Text(
                        text = card.input,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (card.output.isNotBlank()) {
                    Text(
                        text = card.output,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * Dialog for a `form.created` the agent is paused on. Collects typed answers per field
 * type and hands them to [onSubmit]; [onCancel] skips the question entirely.
 */
@Composable
internal fun PendingFormDialog(
    form: PendingForm,
    onSubmit: (Map<String, FormAnswerValue>) -> Unit,
    onCancel: () -> Unit,
) {
    var answers by remember(form.formId) {
        mutableStateOf<Map<String, FormAnswerValue>>(
            form.fields.mapNotNull { field ->
                field.defaultText.takeIf { it.isNotBlank() }?.let { field.key to FormAnswerValue.Text(it) }
            }.toMap(),
        )
    }
    var customByKey by remember(form.formId) { mutableStateOf<Map<String, String>>(emptyMap()) }

    fun setAnswer(key: String, value: FormAnswerValue?) {
        answers = if (value == null) answers - key else answers + (key to value)
    }

    fun isSatisfied(field: com.infinitycode.engine.OpenCodeFormField): Boolean {
        if (!field.required) return true
        val v = answers[field.key]
        return when (v) {
            is FormAnswerValue.Text -> v.value.isNotBlank()
            is FormAnswerValue.Multi -> v.values.isNotEmpty()
            is FormAnswerValue.Number -> true
            is FormAnswerValue.Integer -> true
            is FormAnswerValue.Bool -> true
            null -> false
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(form.title.ifBlank { "Question" }) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().testTag("pending_form_dialog"),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                form.fields.forEach { field ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = field.title + if (field.required) " *" else "",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (field.description.isNotBlank()) {
                            Text(
                                text = field.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        when (field.type) {
                            "boolean" -> {
                                val checked = (answers[field.key] as? FormAnswerValue.Bool)?.value ?: false
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(
                                        checked = checked,
                                        onCheckedChange = { setAnswer(field.key, FormAnswerValue.Bool(it)) },
                                        modifier = Modifier.testTag("form_field_${field.key}"),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(if (checked) "Yes" else "No", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            "multiselect" -> {
                                val selected = (answers[field.key] as? FormAnswerValue.Multi)?.values.orEmpty()
                                field.options.forEach { option ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = option.value in selected,
                                            onCheckedChange = { on ->
                                                val next = if (on) selected + option.value else selected - option.value
                                                setAnswer(field.key, FormAnswerValue.Multi(next))
                                            },
                                            modifier = Modifier.testTag("form_field_${field.key}_${option.value}"),
                                        )
                                        Text(option.label, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                                if (field.custom) {
                                    OutlinedTextField(
                                        value = customByKey[field.key].orEmpty(),
                                        onValueChange = { customByKey = customByKey + (field.key to it) },
                                        label = { Text("Custom answer") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                    )
                                }
                            }
                            "number", "integer" -> {
                                val text = (answers[field.key] as? FormAnswerValue.Text)?.value.orEmpty()
                                OutlinedTextField(
                                    value = text,
                                    onValueChange = { setAnswer(field.key, FormAnswerValue.Text(it)) },
                                    label = { Text(field.placeholder.ifBlank { field.title }) },
                                    modifier = Modifier.fillMaxWidth().testTag("form_field_${field.key}"),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                            }
                            else -> {
                                if (field.options.isNotEmpty()) {
                                    val selected = (answers[field.key] as? FormAnswerValue.Text)?.value.orEmpty()
                                    field.options.forEach { option ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(
                                                selected = selected == option.value,
                                                onClick = { setAnswer(field.key, FormAnswerValue.Text(option.value)) },
                                                modifier = Modifier.testTag("form_field_${field.key}_${option.value}"),
                                            )
                                            Text(option.label, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = if (field.options.isEmpty()) {
                                        (answers[field.key] as? FormAnswerValue.Text)?.value.orEmpty()
                                    } else {
                                        customByKey[field.key].orEmpty()
                                    },
                                    onValueChange = {
                                        if (field.options.isEmpty()) {
                                            setAnswer(field.key, FormAnswerValue.Text(it))
                                        } else {
                                            customByKey = customByKey + (field.key to it)
                                        }
                                    },
                                    label = {
                                        Text(
                                            if (field.options.isNotEmpty()) "Custom answer"
                                            else field.placeholder.ifBlank { field.title },
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("form_field_${field.key}"),
                                    singleLine = field.options.isNotEmpty(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val allSatisfied = form.fields.all { isSatisfied(it) }
            val merged = buildMap<String, FormAnswerValue> {
                putAll(
                    answers.entries.mapNotNull { (k, v) ->
                        val f = form.fields.firstOrNull { it.key == k }
                        when {
                            f?.type == "number" -> (v as? FormAnswerValue.Text)?.value?.toDoubleOrNull()
                                ?.let { k to FormAnswerValue.Number(it) }
                            f?.type == "integer" -> (v as? FormAnswerValue.Text)?.value?.toLongOrNull()
                                ?.let { k to FormAnswerValue.Integer(it) }
                            else -> k to v
                        }
                    },
                )
                customByKey.forEach { (key, text) ->
                    val trimmed = text.trim()
                    if (trimmed.isNotBlank()) {
                        val f = form.fields.firstOrNull { it.key == key }
                        if (f?.type == "multiselect") {
                            val existing = (answers[key] as? FormAnswerValue.Multi)?.values.orEmpty()
                            put(key, FormAnswerValue.Multi(existing + trimmed))
                        } else {
                            put(key, FormAnswerValue.Text(trimmed))
                        }
                    }
                }
            }
            TextButton(
                onClick = { onSubmit(merged) },
                enabled = allSatisfied,
                modifier = Modifier.testTag("form_submit_button"),
            ) {
                Text("Submit")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("form_cancel_button"),
            ) {
                Text("Skip")
            }
        },
    )
}
