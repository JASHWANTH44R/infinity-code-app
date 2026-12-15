package com.infinitycode.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.announcements.AnnouncementUiState
import com.infinitycode.data.ProjectSortOrder
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.OpenCodeCommand
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.model.SettingsHubStatus
import com.infinitycode.service.ProcessExitSummary
import com.infinitycode.ui.components.BlockingMaintenanceScreen
import com.infinitycode.ui.components.InfinityLogoMark
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.FormAnswerValue
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import kotlinx.coroutines.launch

enum class WorkspaceTab(val label: String, val tag: String) {
    HOME("Home", "nav_tab_home"),
    PROJECTS("Projects", "nav_tab_projects"),
    TERMINAL("Terminal", "nav_tab_terminal"),
    SETTINGS("Settings", "nav_tab_settings"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainWorkspaceShell(
    persistedState: PersistedInstallState,
    sessionState: InstallSessionUiState = InstallSessionUiState(),
    chatState: ChatScreenUiState,
    modelCatalogState: ModelCatalogUiState,
    providers: List<ProviderConfigEntity>,
    projectsState: ProjectsUiState,
    terminalState: TerminalUiState,
    settingsState: SettingsUiState,
    settingsHubStatus: SettingsHubStatus = SettingsHubStatus(),
    onComposerChange: (String) -> Unit,
    onVoiceResult: (String) -> Unit,
    onAttachFile: (Uri) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSetProjectTag: (String?) -> Unit,
    onSelectProvider: (String) -> Unit,
    onSelectCatalogModel: (String, String) -> Unit,
    onRefreshModels: () -> Unit,
    onRememberModelPickerProvider: (String) -> Unit = {},
    onSend: () -> Unit,
    onStopStreaming: () -> Unit,
    onPermissionReply: (decision: String) -> Unit = {},
    onRemoveQueuedPrompt: (Int) -> Unit = {},
    onLoadOlderMessages: () -> Unit = {},
    onPreviewCheckpoint: (String) -> Unit = {},
    onRestoreCheckpoint: (String) -> Unit = {},
    onDeleteCheckpoint: (String) -> Unit = {},
    onDismissCheckpointPreview: () -> Unit = {},
    onSubmitForm: (Map<String, FormAnswerValue>) -> Unit = {},
    onCancelPendingForm: () -> Unit = {},
    onEditUserMessage: (String) -> Unit = {},
    onRegenerateFromMessage: (String) -> Unit = {},
    onSetResponseTimeoutSec: (Int) -> Unit = {},
    onRetryPrompt: () -> Unit,
    onRegenerate: () -> Unit,
    onContinueInNewSession: () -> Unit,
    onSelectAgentMode: (ChatAgentMode) -> Unit = {},
    onSelectPermissionPolicy: (ChatPermissionPolicy) -> Unit = {},
    onSelectCustomAgent: (String?) -> Unit = {},
    onSaveCustomAgent: (CustomAgentConfig) -> Unit = {},
    onDeleteCustomAgent: (String) -> Unit = {},
    onAttachmentError: (String) -> Unit = {},
    onNewChat: () -> Unit,
    onOpenChatHistory: () -> Unit,
    onOpenOpenCodeManager: () -> Unit,
    onOpenProviderSetup: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenMcpManager: () -> Unit,
    onOpenMcpServers: () -> Unit = {},
    onOpenRea: () -> Unit = {},
    mcpServerCount: Int? = null,
    onOpenPluginManager: () -> Unit,
    onOpenGitClient: () -> Unit,
    onOpenFileManager: () -> Unit,
    onOpenCodeEditor: () -> Unit,
    onOpenLinuxEnvironment: () -> Unit,
    // Projects callbacks
    onProjectSearchChange: (String) -> Unit,
    onProjectSortChange: (ProjectSortOrder) -> Unit,
    onCreateProject: (String, ProjectTemplate) -> Unit,
    onImportProjectSaf: (Uri) -> Unit,
    onSelectProject: (ProjectEntity) -> Unit,
    onOpenProjectInFiles: (ProjectEntity) -> Unit,
    onOpenProjectInEditor: (ProjectEntity) -> Unit,
    onOpenProjectInTerminal: (ProjectEntity) -> Unit,
    onRenameProject: (String, String) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onExportProject: (String, Uri) -> Unit,
    onDeleteProject: (String) -> Unit,
    onDismissProjectBanner: () -> Unit,
    // Terminal callbacks
    onTerminalEnsureTab: () -> Unit,
    onTerminalNewTab: () -> Unit,
    onTerminalSelectTab: (String) -> Unit,
    onTerminalCloseTab: (String) -> Unit,
    onTerminalSendInput: (String, Boolean) -> Unit,
    onTerminalSendRawBytes: (ByteArray) -> Unit,
    onTerminalSendCtrlC: () -> Unit,
    onTerminalToggleCtrl: () -> Unit,
    onTerminalToggleAlt: () -> Unit,
    onTerminalResize: (Int, Int) -> Unit,
    onTerminalClear: () -> Unit,
    onTerminalKill: () -> Unit,
    onTerminalRestart: () -> Unit,
    onTerminalCopyText: () -> String,
    useIdeTerminal: Boolean = false,
    terminalEmulatorFor: (String?) -> com.infinitycode.terminal.emulator.TermuxEmulatorBridge? = { null },
    onTerminalRename: (String, String) -> Unit = { _, _ -> },
    // Settings & lifecycle callbacks
    onRefreshStorage: () -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetEditorFontSize: (Int) -> Unit,
    onSetTerminalFontSize: (Int) -> Unit,
    onSetUseIdeTerminal: (Boolean) -> Unit = {},
    onSetUseIdeEditor: (Boolean) -> Unit = {},
    onSetHapticsEnabled: (Boolean) -> Unit,
    onSetNotificationsEnabled: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onBuildRedactedLogExport: suspend () -> String,
    onClearAppData: () -> Unit,
    onDismissSettingsBanner: () -> Unit,
    onRetryStartServer: () -> Unit,
    onRepairOpenCode: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    runtimeHealth: RuntimeHealthState = sessionState.runtimeHealth,
    lastExitInfo: ProcessExitSummary? = null,
    announcementState: AnnouncementUiState = AnnouncementUiState(),
    onDismissAnnouncement: (String) -> Unit = {},
    onRetryAnnouncements: () -> Unit = {},
    onTickAnnouncementWindow: () -> Unit = {},
    onSetAnnouncementBannersEnabled: (Boolean) -> Unit = {},
    onSetPushAnnouncementsEnabled: (Boolean) -> Unit = {},
    onPushPermissionResult: (Boolean) -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenProviderSetupForModel: (providerId: String, providerName: String) -> Unit = { _, _ -> onOpenProviderSetup() },
    onRenameActiveChat: (String, String) -> Unit = { _, _ -> },
    onDeleteActiveChat: (String) -> Unit = {},
    onBuildChatExportMarkdown: () -> String = { "" },
    onDeleteMessage: (String) -> Unit = {},
    onSelectReasoningVariant: (String?) -> Unit = {},
    onRefreshSlashCommands: () -> Unit = {},
    onExecuteSlashCommand: (OpenCodeCommand, String) -> Unit = { _, _ -> },
    onOpenAutomation: () -> Unit = {},
    onOpenAdbConnect: () -> Unit = {},
    onOpenDataLossProtection: () -> Unit = {},
    onToggleActiveChatAutomation: (Boolean) -> Unit = {},
    onForkActiveChat: (customTitle: String) -> Unit = {},
    onForkFromMessage: (messageId: String, customTitle: String) -> Unit = { _, _ -> },
    expandToHomeNonce: Int = 0,
    openTerminalRequested: Boolean = false,
    onOpenTerminalConsumed: () -> Unit = {},
    openSettingsRequested: Boolean = false,
    onOpenSettingsConsumed: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    onOpenUrlInBrowser: (String) -> Unit = {},
) {
    val blockingMaintenance = announcementState.blockingMaintenanceNotice
    if (blockingMaintenance != null) {
        BlockingMaintenanceScreen(
            notice = blockingMaintenance,
            isRefreshing = announcementState.isRefreshing,
            onRetry = onRetryAnnouncements,
            onTickTimeWindow = onTickAnnouncementWindow,
        )
        return
    }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var selectedTab by rememberSaveable { mutableStateOf(WorkspaceTab.HOME) }
    LaunchedEffect(expandToHomeNonce) {
        if (expandToHomeNonce > 0) {
            selectedTab = WorkspaceTab.HOME
        }
    }
    LaunchedEffect(openTerminalRequested) {
        if (openTerminalRequested) {
            selectedTab = WorkspaceTab.TERMINAL
            onOpenTerminalConsumed()
        }
    }
    LaunchedEffect(openSettingsRequested) {
        if (openSettingsRequested) {
            selectedTab = WorkspaceTab.SETTINGS
            onOpenSettingsConsumed()
        }
    }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showChatOverflowMenu by remember { mutableStateOf(false) }
    var openCommandsNonce by remember { mutableIntStateOf(0) }
    var showRenameSessionDialog by remember { mutableStateOf(false) }
    var showForkSessionDialog by remember { mutableStateOf(false) }
    var showDeleteSessionDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = drawerState.isOpen || selectedTab != WorkspaceTab.HOME) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else {
            selectedTab = WorkspaceTab.HOME
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .testTag("workspace_navigation_drawer"),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val viewportHeightPx = constraints.maxHeight
                    Layout(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        content = {
                            Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                InfinityLogoMark(modifier = Modifier.size(24.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Infinity Code",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            projectsState.activeProject?.let { proj ->
                                Text(
                                    text = proj.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(8.dp))

                    NavigationDrawerItem(
                        label = { Text("New chat") },
                        selected = false,
                        icon = { Icon(Icons.Rounded.AddComment, contentDescription = null) },
                        onClick = {
                            scope.launch { drawerState.close() }
                            selectedTab = WorkspaceTab.HOME
                            onNewChat()
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).height(48.dp).testTag("drawer_new_chat_item"),
                    )

                    NavigationDrawerItem(
                        label = { Text("Chats") },
                        selected = false,
                        icon = { Icon(Icons.Rounded.Forum, contentDescription = null) },
                        onClick = {
                            scope.launch { drawerState.close() }
                            onOpenChatHistory()
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).height(48.dp).testTag("drawer_chats_history_item"),
                    )

                    NavigationDrawerItem(
                        label = { Text("File Manager") },
                        selected = false,
                        icon = { Icon(Icons.Rounded.FolderCopy, contentDescription = null) },
                        onClick = {
                            scope.launch { drawerState.close() }
                            onOpenFileManager()
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).height(48.dp).testTag("drawer_file_manager_item"),
                    )

                    NavigationDrawerItem(
                        label = { Text("Code Editor") },
                        selected = false,
                        icon = { Icon(Icons.Rounded.Code, contentDescription = null) },
                        onClick = {
                            scope.launch { drawerState.close() }
                            onOpenCodeEditor()
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).height(48.dp).testTag("drawer_code_editor_item"),
                    )

                    NavigationDrawerItem(
                        label = { Text("Git Client") },
                        selected = false,
                        icon = { Icon(Icons.Rounded.AccountTree, contentDescription = null) },
                        onClick = {
                            scope.launch { drawerState.close() }
                            onOpenGitClient()
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).height(48.dp).testTag("drawer_git_item"),
                    )

                    Spacer(modifier = Modifier.weight(1f))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(12.dp))

                    Column(
                        modifier = Modifier
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                            .testTag("drawer_appearance_section"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "Appearance",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AppThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = persistedState.themeMode == mode,
                                    onClick = { onSetThemeMode(mode) },
                                    label = { Text(mode.label) },
                                    modifier = Modifier.testTag("drawer_theme_${mode.id}"),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                            }
                        },
                    ) { measurables, childConstraints ->
                        val measurable = measurables.single()
                        val naturalMinHeight = measurable.minIntrinsicHeight(childConstraints.maxWidth)
                        val targetHeight = maxOf(naturalMinHeight, viewportHeightPx)
                        val placeable = measurable.measure(
                            childConstraints.copy(
                                minHeight = targetHeight,
                                maxHeight = targetHeight,
                            ),
                        )
                        layout(placeable.width, placeable.height) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                }
            }
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                CompositionLocalProvider(
                    LocalMinimumInteractiveComponentSize provides 40.dp,
                    LocalMinimumInteractiveComponentEnforcement provides true,
                ) {
                    CompactTopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("home_menu_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Menu,
                                    contentDescription = "Open navigation menu",
                                )
                            }
                        },
                    title = {
                        val activeSession = chatState.activeSession
                        val canRenameTitle = selectedTab == WorkspaceTab.HOME && activeSession != null && chatState.messages.isNotEmpty()
                        val headerTitle = when {
                            canRenameTitle -> activeSession.title
                            selectedTab == WorkspaceTab.HOME -> "Infinity Code"
                            else -> selectedTab.label
                        }
                        val isHomeEmptyState = selectedTab == WorkspaceTab.HOME &&
                            chatState.messages.isEmpty() &&
                            !chatState.isStreaming
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .then(
                                    if (canRenameTitle) {
                                        Modifier.clickable(role = Role.Button) {
                                            showRenameSessionDialog = true
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = 6.dp)
                                .testTag("home_session_title"),
                        ) {
                            if (selectedTab == WorkspaceTab.HOME && !isHomeEmptyState) {
                                InfinityLogoMark(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .testTag("home_header_logo"),
                                )
                            }
                            Text(
                                text = headerTitle,
                                style = if (selectedTab == WorkspaceTab.HOME) {
                                    MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                } else {
                                    MaterialTheme.typography.titleLarge
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        when (selectedTab) {
                            WorkspaceTab.HOME -> {
                                IconButton(
                                    onClick = onOpenCodeEditor,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_open_editor_button"),
                                ) {
                                    Icon(Icons.Rounded.Code, contentDescription = "Open code editor")
                                }
                                IconButton(
                                    onClick = onNewChat,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_new_chat_button"),
                                ) {
                                    Icon(Icons.Rounded.AddComment, contentDescription = "New chat")
                                }
                                Box {
                                    IconButton(
                                        onClick = { showChatOverflowMenu = true },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("home_chat_overflow_button"),
                                    ) {
                                        Icon(Icons.Rounded.MoreVert, contentDescription = "More chat options")
                                    }
                                    DropdownMenu(
                                        expanded = showChatOverflowMenu,
                                        onDismissRequest = { showChatOverflowMenu = false },
                                    ) {
                                        val hasSession = chatState.activeSession != null
                                        val hasMessages = chatState.messages.isNotEmpty()
                                        DropdownMenuItem(
                                            text = { Text("Commands") },
                                            leadingIcon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
                                            onClick = {
                                                showChatOverflowMenu = false
                                                openCommandsNonce++
                                            },
                                            modifier = Modifier.testTag("home_overflow_commands"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Fork from here") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null) },
                                            enabled = hasSession,
                                            onClick = {
                                                showChatOverflowMenu = false
                                                showForkSessionDialog = true
                                            },
                                            modifier = Modifier.testTag("home_overflow_fork"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Rename") },
                                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                            enabled = hasSession,
                                            onClick = {
                                                showChatOverflowMenu = false
                                                showRenameSessionDialog = true
                                            },
                                            modifier = Modifier.testTag("home_overflow_rename"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Share chat") },
                                            leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                            enabled = hasMessages,
                                            onClick = {
                                                showChatOverflowMenu = false
                                                val markdown = onBuildChatExportMarkdown().ifBlank {
                                                    chatState.messages.joinToString("\n\n") { "${it.role}: ${it.content}" }
                                                }
                                                shareTextViaAndroidSheet(
                                                    context = context,
                                                    subject = chatState.activeSession?.title ?: "Infinity Code chat",
                                                    text = markdown,
                                                )
                                            },
                                            modifier = Modifier.testTag("home_overflow_share"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Export markdown") },
                                            leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                            enabled = hasMessages,
                                            onClick = {
                                                showChatOverflowMenu = false
                                                val markdown = onBuildChatExportMarkdown().ifBlank {
                                                    chatState.messages.joinToString("\n\n") { "${it.role}: ${it.content}" }
                                                }
                                                clipboard.setText(AnnotatedString(markdown))
                                                shareTextViaAndroidSheet(
                                                    context = context,
                                                    subject = "${chatState.activeSession?.title ?: "chat"}.md",
                                                    text = markdown,
                                                )
                                            },
                                            modifier = Modifier.testTag("home_overflow_export"),
                                        )
                                        val chatAutomationOn = chatState.activeSession?.automationEnabled == true
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (chatAutomationOn) {
                                                        "Disable phone control for this chat"
                                                    } else {
                                                        "Allow this chat to control my phone"
                                                    },
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Rounded.AccessibilityNew,
                                                    contentDescription = null,
                                                    tint = if (chatAutomationOn) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                )
                                            },
                                            onClick = {
                                                showChatOverflowMenu = false
                                                onToggleActiveChatAutomation(!chatAutomationOn)
                                            },
                                            modifier = Modifier.testTag("home_overflow_automation_toggle"),
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (chatState.agentMode == ChatAgentMode.PLAN) "Exit Plan mode" else "Plan mode",
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Rounded.Map, contentDescription = null) },
                                            onClick = {
                                                showChatOverflowMenu = false
                                                val next = if (chatState.agentMode == ChatAgentMode.PLAN) {
                                                    ChatAgentMode.AGENT
                                                } else {
                                                    ChatAgentMode.PLAN
                                                }
                                                onSelectAgentMode(next)
                                            },
                                            modifier = Modifier.testTag("home_overflow_plan_mode"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete chat", color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            enabled = hasSession,
                                            onClick = {
                                                showChatOverflowMenu = false
                                                showDeleteSessionDialog = true
                                            },
                                            modifier = Modifier.testTag("home_overflow_delete"),
                                        )
                                    }
                                }
                            }
                            WorkspaceTab.PROJECTS -> {
                                TooltipBox(
                                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                                    tooltip = { PlainTooltip { Text("Open Git client") } },
                                    state = rememberTooltipState(),
                                ) {
                                    TextButton(
                                        onClick = onOpenGitClient,
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .semantics { contentDescription = "Open Git client" }
                                            .testTag("projects_open_git_topbar"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AccountTree,
                                            contentDescription = "Open Git client",
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Git", style = MaterialTheme.typography.labelMedium, softWrap = false)
                                    }
                                }
                                TooltipBox(
                                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                                    tooltip = { PlainTooltip { Text("Open file manager") } },
                                    state = rememberTooltipState(),
                                ) {
                                    TextButton(
                                        onClick = onOpenFileManager,
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .semantics { contentDescription = "Open file manager" }
                                            .testTag("projects_open_files_topbar"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.FolderCopy,
                                            contentDescription = "Open file manager",
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Files", style = MaterialTheme.typography.labelMedium, softWrap = false)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    },
                )
                }
            },
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("workspace_bottom_bar"),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .fillMaxWidth()
                                .height(60.dp)
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            WorkspaceTab.entries.forEach { tab ->
                                val isSelected = selectedTab == tab
                                val icon = when (tab) {
                                    WorkspaceTab.HOME -> if (isSelected) Icons.Rounded.Home else Icons.Outlined.Home
                                    WorkspaceTab.PROJECTS -> if (isSelected) Icons.Rounded.Folder else Icons.Outlined.Folder
                                    WorkspaceTab.TERMINAL -> if (isSelected) Icons.Rounded.Terminal else Icons.Outlined.Terminal
                                    WorkspaceTab.SETTINGS -> if (isSelected) Icons.Rounded.Settings else Icons.Outlined.Settings
                                }
                                val tint = if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(MaterialTheme.shapes.medium)
                                        .clickable(role = Role.Tab) { selectedTab = tab }
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = tab.label
                                            selected = isSelected
                                        }
                                        .testTag(tab.tag),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(MaterialTheme.shapes.extraLarge)
                                            .background(
                                                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                                                else Color.Transparent,
                                            )
                                            .padding(horizontal = 12.dp, vertical = 2.dp),
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = tint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tint,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            val tabModifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)

            when (selectedTab) {
                WorkspaceTab.HOME -> {
                    HomeChatScreen(
                        persistedState = persistedState,
                        runtimeHealth = runtimeHealth,
                        chatState = chatState,
                        providers = providers,
                        onComposerChange = onComposerChange,
                        onVoiceResult = onVoiceResult,
                        onAttachFile = onAttachFile,
                        onRemoveAttachment = onRemoveAttachment,
                        onSetProjectTag = onSetProjectTag,
                        onSelectProvider = onSelectProvider,
                        onOpenProviderSetup = onOpenProviderSetup,
                        onStartOpenCodeServer = onRetryStartServer,
                        onSend = onSend,
                        onStop = onStopStreaming,
                        onPermissionReply = onPermissionReply,
                        onRemoveQueuedPrompt = onRemoveQueuedPrompt,
                        onLoadOlderMessages = onLoadOlderMessages,
                        onPreviewCheckpoint = onPreviewCheckpoint,
                        onRestoreCheckpoint = onRestoreCheckpoint,
                        onDeleteCheckpoint = onDeleteCheckpoint,
                        onDismissCheckpointPreview = onDismissCheckpointPreview,
                        onSubmitForm = onSubmitForm,
                        onCancelForm = onCancelPendingForm,
                        onEditUserMessage = onEditUserMessage,
                        onRegenerateFromMessage = onRegenerateFromMessage,
                        onRetry = onRetryPrompt,
                        onRegenerate = onRegenerate,
                        onContinueInNewSession = onContinueInNewSession,
                        modifier = tabModifier,
                        modelCatalogState = modelCatalogState,
                        onSelectCatalogModel = onSelectCatalogModel,
                        onRefreshModels = onRefreshModels,
                        onRememberModelPickerProvider = onRememberModelPickerProvider,
                        onOpenModelSettings = onOpenModelSettings,
                        onRepairOpenCode = onRepairOpenCode,
                        onSelectAgentMode = onSelectAgentMode,
                        onSelectPermissionPolicy = onSelectPermissionPolicy,
                        onSelectCustomAgent = onSelectCustomAgent,
                        onSaveCustomAgent = onSaveCustomAgent,
                        onDeleteCustomAgent = onDeleteCustomAgent,
                        onAttachmentError = onAttachmentError,
                        announcementNotices = announcementState.bannerNotices,
                        onDismissAnnouncement = onDismissAnnouncement,
                        onOpenProviderSetupForModel = onOpenProviderSetupForModel,
                        onSelectReasoningVariant = onSelectReasoningVariant,
                        onDeleteMessage = onDeleteMessage,
                        onForkFromMessage = onForkFromMessage,
                        onRefreshSlashCommands = onRefreshSlashCommands,
                        onExecuteSlashCommand = onExecuteSlashCommand,
                        onToggleActiveChatAutomation = onToggleActiveChatAutomation,
                        openCommandsNonce = openCommandsNonce,
                    )
                }

                WorkspaceTab.PROJECTS -> {
                    ProjectsScreen(
                        uiState = projectsState,
                        onSearchChange = onProjectSearchChange,
                        onSortChange = onProjectSortChange,
                        onCreateProject = onCreateProject,
                        onImportSafFolder = onImportProjectSaf,
                        onSelectProject = onSelectProject,
                        onOpenInFiles = onOpenProjectInFiles,
                        onOpenInEditor = onOpenProjectInEditor,
                        onOpenInTerminal = { project ->
                            onOpenProjectInTerminal(project)
                            selectedTab = WorkspaceTab.TERMINAL
                        },
                        onRenameProject = onRenameProject,
                        onDuplicateProject = onDuplicateProject,
                        onExportProject = onExportProject,
                        onDeleteProject = onDeleteProject,
                        onDismissBanner = onDismissProjectBanner,
                        modifier = tabModifier,
                    )
                }

                WorkspaceTab.TERMINAL -> {
                    if (useIdeTerminal) {
                        IdeTerminalPane(
                            state = terminalState,
                            emulatorFor = terminalEmulatorFor,
                            onEnsureTab = onTerminalEnsureTab,
                            onNewTab = onTerminalNewTab,
                            onSelectTab = onTerminalSelectTab,
                            onCloseTab = onTerminalCloseTab,
                            onRenameTab = onTerminalRename,
                            onSendRawBytes = onTerminalSendRawBytes,
                            onToggleCtrl = onTerminalToggleCtrl,
                            onToggleAlt = onTerminalToggleAlt,
                            onResize = onTerminalResize,
                            onClear = onTerminalClear,
                            onKill = onTerminalKill,
                            onRestart = onTerminalRestart,
                            fontSizeSp = persistedState.terminalFontSizeSp.toFloat(),
                            modifier = tabModifier,
                            onOpenLink = onOpenUrlInBrowser,
                        )
                    } else {
                        TerminalPane(
                            state = terminalState,
                            emulatorFor = terminalEmulatorFor,
                            onEnsureTab = onTerminalEnsureTab,
                            onNewTab = onTerminalNewTab,
                            onSelectTab = onTerminalSelectTab,
                            onCloseTab = onTerminalCloseTab,
                            onSendInput = onTerminalSendInput,
                            onSendRawBytes = onTerminalSendRawBytes,
                            onSendCtrlC = onTerminalSendCtrlC,
                            onToggleCtrl = onTerminalToggleCtrl,
                            onToggleAlt = onTerminalToggleAlt,
                            onResize = onTerminalResize,
                            onClear = onTerminalClear,
                            onKill = onTerminalKill,
                            onRestart = onTerminalRestart,
                            onCopyText = onTerminalCopyText,
                            compactMode = false,
                            fontSizeSp = persistedState.terminalFontSizeSp.toFloat(),
                            modifier = tabModifier,
                            onOpenLocalServerInBrowser = onOpenUrlInBrowser,
                        )
                    }
                }

                WorkspaceTab.SETTINGS -> {
                    SettingsAboutScreen(
                        persistedState = persistedState,
                        sessionState = sessionState,
                        settingsState = settingsState,
                        settingsHubStatus = settingsHubStatus,
                        providers = providers,
                        onRefreshStorage = onRefreshStorage,
                        onSetThemeMode = onSetThemeMode,
                        onSetEditorFontSize = onSetEditorFontSize,
                        onSetTerminalFontSize = onSetTerminalFontSize,
                        onSetUseIdeTerminal = onSetUseIdeTerminal,
                        onSetUseIdeEditor = onSetUseIdeEditor,
                        onSetHapticsEnabled = onSetHapticsEnabled,
                        onSetResponseTimeoutSec = onSetResponseTimeoutSec,
                        onSetNotificationsEnabled = onSetNotificationsEnabled,
                        onClearCache = onClearCache,
                        onBuildRedactedLogExport = onBuildRedactedLogExport,
                        onClearAppData = onClearAppData,
                        onDismissBanner = onDismissSettingsBanner,
                        onOpenOpenCodeManager = onOpenOpenCodeManager,
                        onOpenProviderSetup = onOpenProviderSetup,
                        onOpenModelSettings = onOpenModelSettings,
                        onOpenMcpManager = onOpenMcpManager,
                        onOpenMcpServers = onOpenMcpServers,
                        mcpServerCount = mcpServerCount,
                        onOpenPluginManager = onOpenPluginManager,
                        onOpenGitClient = onOpenGitClient,
                        onOpenLinuxEnvironment = onOpenLinuxEnvironment,
                        onOpenRea = onOpenRea,
                        onOpenFileManager = onOpenFileManager,
                        onOpenCodeEditor = onOpenCodeEditor,
                        onOpenChatHistory = onOpenChatHistory,
                        onOpenDiagnostics = onOpenDiagnostics,
                        modifier = tabModifier,
                        runtimeHealth = runtimeHealth,
                        lastExitInfo = lastExitInfo,
                        onSetAnnouncementBannersEnabled = onSetAnnouncementBannersEnabled,
                        onSetPushAnnouncementsEnabled = onSetPushAnnouncementsEnabled,
                        onPushPermissionResult = onPushPermissionResult,
                        onOpenAbout = onOpenAbout,
                        onOpenAutomation = onOpenAutomation,
                        onOpenAdbConnect = onOpenAdbConnect,
                        onOpenDataLossProtection = onOpenDataLossProtection,
                        onOpenBrowser = onOpenBrowser,
                    )
                }
            }
        }
    }

    val activeSessionForDialogs = chatState.activeSession
    if (showRenameSessionDialog && activeSessionForDialogs != null) {
        RenameSessionDialog(
            currentTitle = activeSessionForDialogs.title,
            onDismiss = { showRenameSessionDialog = false },
            onSave = { newTitle -> onRenameActiveChat(activeSessionForDialogs.localId, newTitle) },
        )
    }
    if (showForkSessionDialog && activeSessionForDialogs != null) {
        ForkChatDialog(
            defaultTitle = com.infinitycode.data.ChatRepository.defaultForkTitle(activeSessionForDialogs.title),
            subtitle = "Creates a new independent chat copied from the latest message with a fresh OpenCode session. The original chat stays untouched.",
            onDismiss = { showForkSessionDialog = false },
            onConfirm = { editedTitle ->
                showForkSessionDialog = false
                onForkActiveChat(editedTitle)
            },
        )
    }
    if (showDeleteSessionDialog && activeSessionForDialogs != null) {
        DeleteSessionConfirmDialog(
            sessionTitle = activeSessionForDialogs.title,
            onDismiss = { showDeleteSessionDialog = false },
            onConfirmDelete = { onDeleteActiveChat(activeSessionForDialogs.localId) },
        )
    }
}

/**
 * Compact replacement for the stock Material3 top app bar: a slim 44dp bar that reclaims
 * vertical space on small phone screens while keeping the same menu / title / actions.
 * The status-bar inset is applied via [WindowInsets.statusBars].
 */
@Composable
private fun CompactTopAppBar(
    navigationIcon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            navigationIcon()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                title()
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}
