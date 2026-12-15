package com.infinitycode.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy

private enum class ExpandedSettingSection {
    NONE,
    MODE,
    PERMISSIONS,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposerAttachmentBottomSheet(
    selectedMode: ChatAgentMode,
    selectedPermission: ChatPermissionPolicy,
    onDismiss: () -> Unit,
    onCameraClick: () -> Unit,
    onPhotosClick: () -> Unit,
    onFilesClick: () -> Unit,
    onSelectMode: (ChatAgentMode) -> Unit,
    onSelectPermission: (ChatPermissionPolicy) -> Unit,
    customAgents: List<CustomAgentConfig> = emptyList(),
    selectedCustomAgentId: String? = null,
    onSelectCustomAgent: (String?) -> Unit = {},
    onOpenCreateCustomAgent: () -> Unit = {},
    onEditCustomAgent: (CustomAgentConfig) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var expandedSection by remember { mutableStateOf(ExpandedSettingSection.NONE) }
    val selectedCustomAgent = remember(customAgents, selectedCustomAgentId) {
        customAgents.firstOrNull { it.id == selectedCustomAgentId }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.52f),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.outline),
            )
        },
        modifier = Modifier.testTag("composer_attachment_bottom_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Top Row: Camera, Photos, Files rounded dark cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AttachmentOptionCard(
                    icon = Icons.Rounded.PhotoCamera,
                    label = "Camera",
                    tag = "attach_sheet_camera",
                    onClick = {
                        onDismiss()
                        onCameraClick()
                    },
                    modifier = Modifier.weight(1f),
                )
                AttachmentOptionCard(
                    icon = Icons.Rounded.PhotoLibrary,
                    label = "Photos",
                    tag = "attach_sheet_photos",
                    onClick = {
                        onDismiss()
                        onPhotosClick()
                    },
                    modifier = Modifier.weight(1f),
                )
                AttachmentOptionCard(
                    icon = Icons.Rounded.FolderOpen,
                    label = "Files",
                    tag = "attach_sheet_files",
                    onClick = {
                        onDismiss()
                        onFilesClick()
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)

            // Below: Mode (Agent selection) & Permissions (Approve for me)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetSettingRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "Mode",
                    valueLabel = selectedCustomAgent?.name ?: selectedMode.displayName,
                    expanded = expandedSection == ExpandedSettingSection.MODE,
                    tag = "attach_sheet_mode_row",
                    onClick = {
                        expandedSection = if (expandedSection == ExpandedSettingSection.MODE) {
                            ExpandedSettingSection.NONE
                        } else {
                            ExpandedSettingSection.MODE
                        }
                    },
                )

                AnimatedVisibility(visible = expandedSection == ExpandedSettingSection.MODE) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ChatAgentMode.entries.forEach { mode ->
                            SheetChoiceItem(
                                title = mode.displayName,
                                subtitle = mode.subtitle,
                                selected = selectedCustomAgent == null && mode == selectedMode,
                                tag = "attach_sheet_mode_${mode.id}",
                                onClick = {
                                    onSelectCustomAgent(null)
                                    onSelectMode(mode)
                                    expandedSection = ExpandedSettingSection.NONE
                                },
                            )
                        }

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            thickness = 1.dp,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Custom Agents",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            TextButton(
                                onClick = {
                                    onDismiss()
                                    onOpenCreateCustomAgent()
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("attach_sheet_add_custom_agent_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Agent", color = MaterialTheme.colorScheme.primary)
                            }
                        }

                        if (customAgents.isEmpty()) {
                            Text(
                                text = "Create reusable OpenCode personas with custom instructions.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        } else {
                            customAgents.forEach { agent ->
                                val isSelected = agent.id == selectedCustomAgent?.id
                                val detailText = buildString {
                                    append(agent.scopeMode.displayName)
                                    if (agent.description.isNotBlank()) {
                                        append(" · ")
                                        append(agent.description)
                                    } else {
                                        append(" · @")
                                        append(agent.slug)
                                    }
                                }
                                CustomAgentSheetItem(
                                    title = agent.name,
                                    subtitle = detailText,
                                    selected = isSelected,
                                    tag = "attach_sheet_custom_agent_${agent.slug}",
                                    editTag = "attach_sheet_edit_custom_agent_${agent.slug}",
                                    onClick = {
                                        onSelectCustomAgent(agent.id)
                                        expandedSection = ExpandedSettingSection.NONE
                                    },
                                    onEdit = {
                                        onDismiss()
                                        onEditCustomAgent(agent)
                                    },
                                )
                            }
                        }
                    }
                }

                SheetSettingRow(
                    icon = Icons.Rounded.VerifiedUser,
                    title = "Permissions",
                    valueLabel = selectedPermission.displayName,
                    expanded = expandedSection == ExpandedSettingSection.PERMISSIONS,
                    tag = "attach_sheet_permissions_row",
                    onClick = {
                        expandedSection = if (expandedSection == ExpandedSettingSection.PERMISSIONS) {
                            ExpandedSettingSection.NONE
                        } else {
                            ExpandedSettingSection.PERMISSIONS
                        }
                    },
                )

                AnimatedVisibility(visible = expandedSection == ExpandedSettingSection.PERMISSIONS) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ChatPermissionPolicy.entries.forEach { policy ->
                            SheetChoiceItem(
                                title = policy.displayName,
                                subtitle = policy.subtitle,
                                selected = policy == selectedPermission,
                                tag = "attach_sheet_permission_${policy.id}",
                                onClick = {
                                    onSelectPermission(policy)
                                    expandedSection = ExpandedSettingSection.NONE
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun AttachmentOptionCard(
    icon: ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .height(86.dp)
            .minimumInteractiveComponentSize()
            .testTag(tag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(26.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SheetSettingRow(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    expanded: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (expanded) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        border = if (expanded) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                contentDescription = if (expanded) "Collapse $title" else "Change $title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SheetChoiceItem(
    title: String,
    subtitle: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Spacer(modifier = Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "$title selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CustomAgentSheetItem(
    title: String,
    subtitle: String,
    selected: Boolean,
    tag: String,
    editTag: String,
    onClick: () -> Unit,
    onEdit: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "$title selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(editTag),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Edit $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
