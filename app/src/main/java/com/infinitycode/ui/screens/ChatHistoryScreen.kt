package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.infinitycode.data.ChatHistoryFilter
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.db.ChatSearchHit
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.HistoryScreenUiState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal enum class DateBucket(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    PREVIOUS_7_DAYS("Previous 7 Days"),
    OLDER("Older"),
}

internal fun classifyDateBucket(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): DateBucket {
    val startOfToday = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val dayMs = 24L * 60L * 60L * 1000L
    val startOfYesterday = startOfToday - dayMs
    val startOf7DaysAgo = startOfToday - (7L * dayMs)

    return when {
        timestampMs >= startOfToday -> DateBucket.TODAY
        timestampMs >= startOfYesterday -> DateBucket.YESTERDAY
        timestampMs >= startOf7DaysAgo -> DateBucket.PREVIOUS_7_DAYS
        else -> DateBucket.OLDER
    }
}

private fun formatChatTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val bucket = classifyDateBucket(timestampMs, nowMs)
    val pattern = when (bucket) {
        DateBucket.TODAY, DateBucket.YESTERDAY -> "h:mm a"
        DateBucket.PREVIOUS_7_DAYS -> "EEE"
        DateBucket.OLDER -> "MMM d"
    }
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestampMs))
}

internal fun highlightMatches(
    text: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    val tokens = query.trim()
        .split(Regex("\\s+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (tokens.isEmpty() || text.isEmpty()) return AnnotatedString(text)

    val regex = Regex(tokens.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    return buildAnnotatedString {
        var cursor = 0
        for (match in regex.findAll(text)) {
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            withStyle(
                SpanStyle(
                    background = highlightBg,
                    color = highlightFg,
                    fontWeight = FontWeight.SemiBold,
                )
            ) {
                append(match.value)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatHistoryScreen(
    historyState: HistoryScreenUiState,
    runtimeHealth: RuntimeHealthState,
    hasConfiguredProvider: Boolean,
    onBack: () -> Unit,
    onNewChat: () -> Unit,
    onOpenChat: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onFilterChange: (ChatHistoryFilter) -> Unit,
    onProjectFilterChange: (String?) -> Unit,
    onRenameChat: (String, String) -> Unit,
    onArchiveChat: (String, Boolean) -> Unit,
    onDeleteChat: (String) -> Unit,
    onRetryLoad: () -> Unit,
    onStartOpenCodeServer: () -> Unit,
    onOpenProviderSetup: () -> Unit,
    onForkChat: (sourceLocalId: String, customTitle: String) -> Unit = { _, _ -> },
    directChatMode: Boolean = false,
) {
    var chatToRename by remember { mutableStateOf<ChatSearchHit?>(null) }
    var chatToFork by remember { mutableStateOf<ChatSearchHit?>(null) }
    var chatToDelete by remember { mutableStateOf<ChatSearchHit?>(null) }

    chatToRename?.let { target ->
        RenameChatDialog(
            initialTitle = target.title,
            onDismiss = { chatToRename = null },
            onConfirm = { newTitle ->
                onRenameChat(target.localId, newTitle)
                chatToRename = null
            },
        )
    }

    chatToFork?.let { target ->
        ForkChatDialog(
            defaultTitle = ChatRepository.defaultForkTitle(target.title),
            subtitle = when {
                target.isArchived && directChatMode ->
                    "Creates a new active chat copied from this archived conversation. The original archived chat stays untouched."
                target.isArchived ->
                    "Creates a new active chat copied from this archived conversation with a fresh OpenCode session. The original archived chat stays untouched."
                directChatMode ->
                    "Creates a new independent chat copied from the latest message. The original chat stays untouched."
                else ->
                    "Creates a new independent chat copied from the latest message with a fresh OpenCode session. The original chat stays untouched."
            },
            onDismiss = { chatToFork = null },
            onConfirm = { editedTitle ->
                chatToFork = null
                onForkChat(target.localId, editedTitle)
            },
        )
    }

    chatToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { chatToDelete = null },
            title = { Text("Delete chat?") },
            text = {
                Text(
                    if (directChatMode) {
                        "\"${target.title}\" and its local messages will be permanently deleted."
                    } else {
                        "\"${target.title}\" and its local messages will be permanently deleted, and its OpenCode session will be removed."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteChat(target.localId)
                        chatToDelete = null
                    },
                    modifier = Modifier.testTag("confirm_delete_chat_button"),
                ) {
                    Text("Delete", color = ErrorRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { chatToDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    val grouped = remember(historyState.items) {
        val now = System.currentTimeMillis()
        DateBucket.entries.mapNotNull { bucket ->
            val itemsInBucket = historyState.items.filter { classifyDateBucket(it.updatedAtMs, now) == bucket }
            if (itemsInBucket.isEmpty()) null else bucket to itemsInBucket
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Chats",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("history_screen_title"),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = onNewChat,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .testTag("history_new_chat_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New chat")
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
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                // Search field (Room FTS across titles and message bodies)
                OutlinedTextField(
                    value = historyState.searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Search chat titles and messages") },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = "Search chats")
                    },
                    trailingIcon = {
                        if (historyState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onSearchChange("") },
                                modifier = Modifier.testTag("history_clear_search_button"),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_search_input"),
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Filter chips: All, Projects, Archived
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = historyState.filter == ChatHistoryFilter.ALL,
                        onClick = { onFilterChange(ChatHistoryFilter.ALL) },
                        label = { Text("All") },
                        modifier = Modifier.testTag("history_filter_all"),
                    )
                    FilterChip(
                        selected = historyState.filter == ChatHistoryFilter.PROJECTS,
                        onClick = { onFilterChange(ChatHistoryFilter.PROJECTS) },
                        label = { Text("Projects") },
                        modifier = Modifier.testTag("history_filter_projects"),
                    )
                    FilterChip(
                        selected = historyState.filter == ChatHistoryFilter.ARCHIVED,
                        onClick = { onFilterChange(ChatHistoryFilter.ARCHIVED) },
                        label = { Text("Archived") },
                        modifier = Modifier.testTag("history_filter_archived"),
                    )
                }

                // Optional sub-filter row for specific project names when Projects filter is active
                if (historyState.filter == ChatHistoryFilter.PROJECTS && historyState.distinctProjects.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = historyState.selectedProjectFilter == null,
                            onClick = { onProjectFilterChange(null) },
                            label = { Text("All projects") },
                        )
                        historyState.distinctProjects.forEach { proj ->
                            FilterChip(
                                selected = historyState.selectedProjectFilter == proj,
                                onClick = { onProjectFilterChange(proj) },
                                label = { Text(proj) },
                            )
                        }
                    }
                }

                // Contextual runtime banners (OpenCode stopped / No provider configured).
                // 32-bit direct chat mode does not depend on the local OpenCode server.
                if (!directChatMode && !runtimeHealth.isServerAlive) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HistoryStatusBanner(
                        text = "OpenCode server is stopped. You can read saved chats now or start OpenCode to continue messaging.",
                        actionLabel = "Start",
                        onAction = onStartOpenCodeServer,
                        tag = "history_opencode_stopped_banner",
                    )
                } else if (!hasConfiguredProvider) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HistoryStatusBanner(
                        text = "No AI provider connected yet. Connect a provider to send new messages.",
                        actionLabel = "Connect",
                        onAction = onOpenProviderSetup,
                        tag = "history_no_provider_banner",
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                when {
                    historyState.isLoading -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("history_loading_state"),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            repeat(5) {
                                com.infinitycode.ui.motion.SkeletonCardPlaceholder(lines = 2)
                            }
                        }
                    }

                    historyState.errorMessage != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("history_error_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = "Error",
                                    tint = ErrorRed,
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(
                                    text = historyState.errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                )
                                OutlinedButton(
                                    onClick = onRetryLoad,
                                    modifier = Modifier.testTag("history_retry_button"),
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }

                    historyState.items.isEmpty() -> {
                        val isSearching = historyState.searchQuery.isNotBlank()
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(if (isSearching) "history_no_results_state" else "history_empty_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Icon(
                                    imageVector = if (isSearching) Icons.Rounded.Search else Icons.Rounded.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(40.dp),
                                )
                                Text(
                                    text = when {
                                        isSearching -> "No chats match \"${historyState.searchQuery.trim()}\""
                                        historyState.filter == ChatHistoryFilter.ARCHIVED -> "No archived chats"
                                        historyState.filter == ChatHistoryFilter.PROJECTS -> "No project-tagged chats yet"
                                        else -> "No conversations yet"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = if (isSearching) {
                                        "Try another keyword from a chat title or message."
                                    } else if (directChatMode) {
                                        "Start a new AI chat and your conversation will appear here."
                                    } else {
                                        "Start a new chat with OpenCode and your conversation will appear here."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (!isSearching && historyState.filter != ChatHistoryFilter.ARCHIVED) {
                                    Button(onClick = onNewChat) {
                                        Text("Start a new chat")
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("history_chat_list"),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            grouped.forEach { (bucket, chats) ->
                                item(key = "header_${bucket.name}") {
                                    Text(
                                        text = bucket.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp),
                                    )
                                }

                                items(chats, key = { it.localId }) { chat ->
                                    ChatHistoryRow(
                                        chat = chat,
                                        searchQuery = historyState.searchQuery,
                                        isRunning = chat.localId in historyState.runningChatIds,
                                        onClick = { onOpenChat(chat.localId) },
                                        onForkClick = { chatToFork = chat },
                                        onRenameClick = { chatToRename = chat },
                                        onArchiveToggle = { onArchiveChat(chat.localId, !chat.isArchived) },
                                        onDeleteRequest = { chatToDelete = chat },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ChatHistoryRow(
    chat: ChatSearchHit,
    searchQuery: String,
    isRunning: Boolean = false,
    onClick: () -> Unit,
    onForkClick: () -> Unit,
    onRenameClick: () -> Unit,
    onArchiveToggle: () -> Unit,
    onDeleteRequest: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val latestOnArchiveToggle by rememberUpdatedState(onArchiveToggle)
    val latestOnDeleteRequest by rememberUpdatedState(onDeleteRequest)

    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            when (target) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    latestOnArchiveToggle()
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    latestOnDeleteRequest()
                    false
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )

    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.primary
    val previewRaw = chat.matchedSnippet?.takeIf { searchQuery.isNotBlank() && it.isNotBlank() }
        ?: chat.lastPreview.ifBlank { "No messages yet" }

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val bgColor = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                else -> Color.Transparent
            }
            val alignment = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                Alignment.CenterStart
            } else {
                Alignment.CenterEnd
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgColor, MaterialTheme.shapes.large)
                    .padding(horizontal = 20.dp),
                contentAlignment = alignment,
            ) {
                if (direction == SwipeToDismissBoxValue.StartToEnd) {
                    Icon(
                        imageVector = if (chat.isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                        contentDescription = if (chat.isArchived) "Restore chat" else "Archive chat",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                } else if (direction == SwipeToDismissBoxValue.EndToStart) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete chat",
                        tint = ErrorRed,
                    )
                }
            }
        },
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Fork from here") {
                            onForkClick()
                            true
                        },
                        CustomAccessibilityAction("Rename chat") {
                            onRenameClick()
                            true
                        },
                        CustomAccessibilityAction(if (chat.isArchived) "Restore chat" else "Archive chat") {
                            onArchiveToggle()
                            true
                        },
                        CustomAccessibilityAction("Delete chat") {
                            onDeleteRequest()
                            true
                        },
                    )
                }
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true },
                )
                .testTag("history_chat_row_${chat.localId}"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = highlightMatches(chat.title, searchQuery, highlightBg, highlightFg),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        if (isRunning) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(com.infinitycode.ui.theme.SuccessGreen, androidx.compose.foundation.shape.CircleShape)
                                    .testTag("history_running_dot_${chat.localId}"),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Running",
                                style = MaterialTheme.typography.labelSmall,
                                color = com.infinitycode.ui.theme.SuccessGreen,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = formatChatTime(chat.updatedAtMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (!chat.projectName.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = "Project",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = chat.projectName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    Text(
                        text = highlightMatches(previewRaw.replace('\n', ' '), searchQuery, highlightBg, highlightFg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_chat_menu_${chat.localId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "More actions for ${chat.title}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Fork from here") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onForkClick()
                            },
                            modifier = Modifier.testTag("history_action_fork_${chat.localId}"),
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRenameClick()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (chat.isArchived) "Restore" else "Archive") },
                            leadingIcon = {
                                Icon(
                                    if (chat.isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onArchiveToggle()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = ErrorRed) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ErrorRed,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDeleteRequest()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryStatusBanner(
    text: String,
    actionLabel: String,
    onAction: () -> Unit,
    tag: String,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun RenameChatDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                label = { Text("Chat title") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_chat_input"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(title) },
                enabled = title.trim().isNotEmpty(),
                modifier = Modifier.testTag("confirm_rename_chat_button"),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun ForkChatDialog(
    defaultTitle: String,
    subtitle: String = "Creates a new independent chat. The original chat stays untouched.",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var title by remember(defaultTitle) { mutableStateOf(defaultTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Fork from here") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.testTag("fork_chat_dialog"),
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("New chat title") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fork_chat_title_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(title.trim().ifBlank { defaultTitle }) },
                enabled = title.trim().isNotEmpty(),
                modifier = Modifier.testTag("confirm_fork_chat_button"),
            ) {
                Text("Fork")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
