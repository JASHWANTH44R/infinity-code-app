package com.infinitycode.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.BuildConfig
import com.infinitycode.R
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.automation.DeviceShellAccess
import com.infinitycode.engine.DeviceAccessDetector
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.model.SettingsHubStatus
import com.infinitycode.service.ProcessExitSummary
import com.infinitycode.ui.components.PushAnnouncementPermissionDialog
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.SettingsUiState
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAboutScreen(
    persistedState: PersistedInstallState,
    sessionState: InstallSessionUiState,
    settingsState: SettingsUiState,
    settingsHubStatus: SettingsHubStatus = SettingsHubStatus(),
    providers: List<ProviderConfigEntity>,
    onRefreshStorage: () -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetEditorFontSize: (Int) -> Unit,
    onSetTerminalFontSize: (Int) -> Unit,
    onSetUseIdeTerminal: (Boolean) -> Unit = {},
    onSetUseIdeEditor: (Boolean) -> Unit = {},
    onSetHapticsEnabled: (Boolean) -> Unit,
    onSetResponseTimeoutSec: (Int) -> Unit = {},
    onSetNotificationsEnabled: (Boolean) -> Unit,
    onClearCache: () -> Unit,
    onBuildRedactedLogExport: suspend () -> String,
    onClearAppData: () -> Unit,
    onDismissBanner: () -> Unit,
    onOpenOpenCodeManager: () -> Unit,
    onOpenProviderSetup: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenMcpManager: () -> Unit,
    onOpenMcpServers: () -> Unit = {},
    mcpServerCount: Int? = null,
    onOpenAdbConnect: () -> Unit = {},
    onOpenPluginManager: () -> Unit,
    onOpenGitClient: () -> Unit,
    onOpenLinuxEnvironment: () -> Unit,
    onOpenFileManager: () -> Unit,
    onOpenCodeEditor: () -> Unit,
    onOpenChatHistory: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    runtimeHealth: RuntimeHealthState = sessionState.runtimeHealth,
    lastExitInfo: ProcessExitSummary? = null,
    onSetAnnouncementBannersEnabled: (Boolean) -> Unit = {},
    onSetPushAnnouncementsEnabled: (Boolean) -> Unit = {},
    onPushPermissionResult: (Boolean) -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenAutomation: () -> Unit = {},
    onOpenDataLossProtection: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    onOpenRea: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var showClearDataConfirm by remember { mutableStateOf(false) }
    var showPushPermissionRationale by remember { mutableStateOf(false) }
    var showFloatingBubbleRationale by remember { mutableStateOf(false) }
    var awaitingOverlayPermissionResult by remember { mutableStateOf(false) }
    var exportedPreview by remember { mutableStateOf<String?>(null) }

    val floatingBubbleState by FloatingChatBubbleController.uiState.collectAsStateWithLifecycle()

    val pushNotificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        onPushPermissionResult(granted)
    }

    if (showPushPermissionRationale) {
        PushAnnouncementPermissionDialog(
            onConfirmRequestPermission = {
                showPushPermissionRationale = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pushNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    onPushPermissionResult(true)
                }
            },
            onDeclineKeepBannersOnly = {
                showPushPermissionRationale = false
                onPushPermissionResult(false)
            },
        )
    }

    if (showFloatingBubbleRationale) {
        AlertDialog(
            onDismissRequest = {
                showFloatingBubbleRationale = false
                FloatingChatBubbleController.recordPermissionDenied()
            },
            title = { Text("Enable Floating Chat Bubble?") },
            text = {
                Text(
                    text = "Infinity Code needs Android's \"Display over other apps\" permission to show a small draggable circular app-icon chat bubble when you switch to another app during an active chat.\n\nIt disappears automatically when you return to Infinity Code, end the chat, or close the app — with zero background polling.",
                    modifier = Modifier.testTag("floating_chat_bubble_rationale_dialog"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showFloatingBubbleRationale = false
                        awaitingOverlayPermissionResult = true
                        val launched = runCatching {
                            context.startActivity(
                                FloatingChatBubbleController.buildOverlayPermissionIntent(context),
                            )
                        }.isSuccess
                        if (!launched) {
                            awaitingOverlayPermissionResult = false
                            FloatingChatBubbleController.recordPermissionDenied()
                        }
                    },
                    modifier = Modifier.testTag("floating_chat_bubble_grant_button"),
                ) {
                    Text("Allow in Settings")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showFloatingBubbleRationale = false
                        FloatingChatBubbleController.recordPermissionDenied()
                    },
                    modifier = Modifier.testTag("floating_chat_bubble_cancel_button"),
                ) {
                    Text("Not now")
                }
            },
        )
    }

    LaunchedEffect(Unit) {
        onRefreshStorage()
        FloatingChatBubbleController.refreshPermissionState(context)
    }

    LaunchedEffect(persistedState.isLoaded, persistedState.pushPermissionAsked) {
        if (BuildConfig.PUSH_FCM_SUPPORTED && persistedState.isLoaded && !persistedState.pushPermissionAsked) {
            val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            if (needsRuntimePermission) {
                showPushPermissionRationale = true
            } else {
                onPushPermissionResult(true)
            }
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = FloatingChatBubbleController.refreshPermissionState(context)
                if (awaitingOverlayPermissionResult) {
                    awaitingOverlayPermissionResult = false
                    if (granted) {
                        FloatingChatBubbleController.enable(context)
                    } else {
                        FloatingChatBubbleController.recordPermissionDenied()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showClearDataConfirm) {
        val inv = settingsState.dataLossInventory
        val effectiveProvidersCount = maxOf(inv.savedProviderKeysCount, providers.count { it.encryptedApiKey.isNotBlank() })
        AlertDialog(
            onDismissRequest = { showClearDataConfirm = false },
            title = { Text("Clear App Data?") },
            text = {
                Text(
                    text = "This will permanently delete:\n" +
                        "• ${inv.chatSessionsCount} local chat session(s)\n" +
                        "• $effectiveProvidersCount saved provider API key(s)\n" +
                        "• ${inv.mcpServersCount} MCP server config(s) and ${inv.pluginsCount} plugin(s)\n" +
                        "• Saved Git tokens and cached model catalog\n\n" +
                        "Kept intact: Linux rootfs (${formatBytesMb(inv.totalRootfsBytes.takeIf { it > 0L } ?: settingsState.storage.linuxRootfsBytes)}) and ${inv.totalProjectCount} workspace project(s). " +
                        "(Note: Android's system \"Clear data\" erases those too.)",
                    modifier = Modifier.testTag("settings_clear_data_summary"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDataConfirm = false
                        onClearAppData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    modifier = Modifier.testTag("settings_confirm_clear_data_button"),
                ) { Text("Clear Data") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDataConfirm = false }) { Text("Cancel") }
            },
        )
    }


    exportedPreview?.let { text ->
        AlertDialog(
            onDismissRequest = { exportedPreview = null },
            title = { Text("Redacted Log Export") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "API keys, PATs, Bearer/Basic headers, MCP env secrets, and loopback passwords have been redacted.",
                        style = MaterialTheme.typography.labelSmall,
                        color = SuccessGreen,
                    )
                    Text(
                        text = text.take(4000),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Infinity Code Redacted Diagnostics")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(sendIntent, "Share Redacted Logs"))
                        }
                    },
                ) { Text("Share") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(text))
                            exportedPreview = null
                        },
                    ) { Text("Copy") }
                    TextButton(onClick = { exportedPreview = null }) { Text("Close") }
                }
            },
        )
    }

    val health = runtimeHealth
    val deviceAccess = remember { DeviceAccessDetector.detect(context) }
    val versionSuffix = persistedState.openCodeVersion
        .takeIf { it.isNotBlank() }
        ?.let { stringResource(R.string.settings_opencode_version_suffix, it) }
        .orEmpty()
    val openCodeSubtitle = if (health.isServerAlive) {
        stringResource(R.string.settings_opencode_healthy, health.port) + versionSuffix
    } else {
        stringResource(R.string.settings_opencode_phase, health.lifecyclePhase.name.lowercase()) + versionSuffix
    }
    val defaultProvider = providers.firstOrNull { it.id == persistedState.defaultCatalogProviderId }
    val providersSubtitle = when {
        providers.isEmpty() -> stringResource(R.string.settings_providers_empty)
        defaultProvider != null -> stringResource(R.string.settings_providers_default, providers.size, defaultProvider.name)
        else -> stringResource(R.string.settings_providers_configured, providers.size)
    }
    val modelSubtitle = persistedState.defaultCatalogModelId
        .takeIf { it.isNotBlank() }
        ?.let { stringResource(R.string.settings_models_default, it) }
        ?: stringResource(R.string.settings_models_none)
    val automationSubtitle = when {
        !settingsHubStatus.automationAccessibilityEnabled -> stringResource(R.string.settings_automation_off)
        settingsHubStatus.automationServiceConnected ->
            stringResource(R.string.settings_automation_connected, settingsHubStatus.automationProtectedPackageCount)
        else -> stringResource(R.string.settings_automation_waiting)
    }
    val adbSubtitle = when {
        persistedState.automationShellAccessEnabled && deviceAccess.anyAccessAvailable ->
            stringResource(R.string.settings_adb_shell_on, DeviceShellAccess.describe(context))
        deviceAccess.anyAccessAvailable -> stringResource(R.string.settings_adb_shell_off)
        deviceAccess.wirelessAdbSupported && deviceAccess.wirelessAdbEnabled ->
            stringResource(R.string.settings_adb_wireless_on)
        deviceAccess.wirelessAdbSupported -> stringResource(R.string.settings_adb_wireless_off)
        else -> stringResource(R.string.settings_adb_none)
    }
    val pluginSubtitle = if (settingsHubStatus.installedPluginCount == 0) {
        stringResource(R.string.settings_plugins_none)
    } else {
        stringResource(R.string.settings_plugins_count, settingsHubStatus.installedPluginCount)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            var settingsQuery by remember { mutableStateOf("") }
            val runtimeKeywords = listOf("runtime", "ai", "opencode", "server", "provider", "model", "manager", "health", "linux")
            val workspaceKeywords = listOf("workspace", "tools", "browser", "projects", "editor", "terminal", "git", "files", "automation")
            val appearanceKeywords = listOf("appearance", "theme", "font", "haptics", "notifications", "announcements", "timeout", "response", "floating", "bubble", "dark", "light")
            val storageKeywords = listOf("storage", "maintenance", "cache", "clear", "data", "logs", "export", "backup", "loss", "protection")
            val developerKeywords = listOf("developer", "ide", "terminal", "editor", "preview", "experimental")
            val aboutKeywords = listOf("about", "version", "developer info", "licenses")
            val anySettingsMatch = listOf(
                runtimeKeywords, workspaceKeywords, appearanceKeywords,
                storageKeywords, developerKeywords, aboutKeywords,
            ).any { settingsCardMatches(settingsQuery, it) }
            OutlinedTextField(
                value = settingsQuery,
                onValueChange = { settingsQuery = it },
                placeholder = { Text("Search settings") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_search_input"),
            )
            settingsState.bannerMessage?.let { msg ->
                SettingsStatusBanner(msg = msg, isError = false, onDismiss = onDismissBanner)
            }
            settingsState.errorMessage?.let { msg ->
                SettingsStatusBanner(msg = msg, isError = true, onDismiss = onDismissBanner)
            }

            // 1. Runtime & AI Management
            SettingsCard(title = "Runtime & AI Management", visible = settingsCardMatches(settingsQuery, runtimeKeywords)) {
                val healthLine = if (health.isServerAlive) {
                    "OpenCode healthy on 127.0.0.1:${health.port}"
                } else {
                    "OpenCode ${health.lifecyclePhase.name.lowercase()} · ${health.startupStageLabel.ifBlank { health.lastError ?: "Check OpenCode Manager" }}"
                }
                Text(
                    text = healthLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (health.isServerAlive) SuccessGreen else WarningAmber,
                )
                if (lastExitInfo != null && (lastExitInfo.isLowMemoryKill || lastExitInfo.isAnr || lastExitInfo.isCrash)) {
                    Surface(
                        onClick = onOpenDiagnostics,
                        shape = MaterialTheme.shapes.small,
                        color = ErrorRed.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_last_exit_notice"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Previous session exit: ${lastExitInfo.reasonLabel}",
                                style = MaterialTheme.typography.labelLarge,
                                color = ErrorRed,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (lastExitInfo.isLowMemoryKill) {
                                    "Android killed the app due to low memory. Tap to open Diagnostics for details and memory tips."
                                } else {
                                    "Tap Diagnostics to inspect timeline and copy redacted exit details."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                SettingsNavRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "OpenCode Manager",
                    subtitle = openCodeSubtitle,
                    tag = "settings_opencode_manager_button",
                    onClick = onOpenOpenCodeManager,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Tune,
                    title = "Model Settings",
                    subtitle = modelSubtitle,
                    tag = "settings_model_settings_button",
                    onClick = onOpenModelSettings,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Hub,
                    title = stringResource(R.string.settings_mcp_servers),
                    subtitle = stringResource(R.string.settings_mcp_servers_subtitle),
                    tag = "settings_mcp_servers_button",
                    onClick = onOpenMcpServers,
                    trailingText = mcpServerCount?.let {
                        pluralStringResource(R.plurals.mcp_server_count, it, it)
                    },
                    showChevron = true,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Science,
                    title = stringResource(R.string.rea_title),
                    subtitle = when {
                        "craft" in persistedState.reaInstalledComponents ->
                            stringResource(R.string.rea_status_both)
                        "rea" in persistedState.reaInstalledComponents ->
                            stringResource(R.string.rea_status_rea, "7.1.0")
                        else -> stringResource(R.string.rea_status_not_installed)
                    },
                    tag = "settings_rea_button",
                    onClick = onOpenRea,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    title = "Automation",
                    subtitle = automationSubtitle,
                    tag = "settings_automation_button",
                    onClick = onOpenAutomation,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Terminal,
                    title = stringResource(R.string.settings_adb_connect),
                    subtitle = adbSubtitle,
                    tag = "settings_adb_connect_button",
                    onClick = onOpenAdbConnect,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Extension,
                    title = "Plugin Manager",
                    subtitle = pluginSubtitle,
                    tag = "settings_plugin_manager_button",
                    onClick = onOpenPluginManager,
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Memory,
                    title = "Linux Environment",
                    subtitle = persistedState.linuxPrettyName.ifBlank { persistedState.selectedDistro.displayName },
                    tag = "settings_linux_env_button",
                    onClick = onOpenLinuxEnvironment,
                )
            }

            // 2. Workspace Tools (FlowRow prevents truncation like "Fi..." / "E..." at any screen width or font scale)
            SettingsCard(title = "Workspace Tools", visible = settingsCardMatches(settingsQuery, workspaceKeywords)) {
                SettingsNavRow(
                    icon = Icons.Rounded.Public,
                    title = "Browser",
                    subtitle = "Local dev server preview, console logs & agent browser tools",
                    tag = "settings_browser_button",
                    onClick = onOpenBrowser,
                )
                val toolPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_workspace_tools_flow"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenGitClient,
                        contentPadding = toolPadding,
                        modifier = Modifier.testTag("settings_git_button"),
                    ) {
                        Icon(Icons.Rounded.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Git", softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenFileManager,
                        contentPadding = toolPadding,
                        modifier = Modifier.testTag("settings_files_button"),
                    ) {
                        Icon(Icons.Rounded.FolderCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Files", softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenCodeEditor,
                        contentPadding = toolPadding,
                        modifier = Modifier.testTag("settings_editor_button"),
                    ) {
                        Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Editor", softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenChatHistory,
                        contentPadding = toolPadding,
                        modifier = Modifier.testTag("settings_chat_history_button"),
                    ) {
                        Icon(Icons.Rounded.Forum, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Chat History", softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        contentPadding = toolPadding,
                        modifier = Modifier.testTag("settings_diagnostics_button"),
                    ) {
                        Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Diagnostics", softWrap = false)
                    }
                }
            }

            // 3. Appearance & Preferences
            SettingsCard(title = "Appearance & Preferences", contentPadding = 12.dp, spacing = 2.dp, visible = settingsCardMatches(settingsQuery, appearanceKeywords)) {
                Text("Theme", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AppThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = persistedState.themeMode == mode,
                            onClick = { onSetThemeMode(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(30.dp).testTag("settings_theme_${mode.id}"),
                        )
                    }
                }

                Text("Model response timeout", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    text = "If the model stays silent for this long while waiting, the turn is interrupted with an error. Off lets OpenCode decide.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(0 to "Off", 60 to "60s", 90 to "90s", 180 to "3 min", 300 to "5 min").forEach { (seconds, label) ->
                        FilterChip(
                            selected = persistedState.responseTimeoutSec == seconds,
                            onClick = { onSetResponseTimeoutSec(seconds) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.height(30.dp).testTag("settings_timeout_$seconds"),
                        )
                    }
                }

                Text(
                    text = "Editor font size: ${persistedState.editorFontSizeSp} sp",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                )
                Slider(
                    value = persistedState.editorFontSizeSp.toFloat(),
                    onValueChange = { onSetEditorFontSize(it.roundToInt()) },
                    valueRange = 10f..24f,
                    steps = 13,
                    modifier = Modifier.fillMaxWidth().height(32.dp).testTag("settings_editor_font_slider"),
                )

                Text(
                    text = "Terminal font size: ${persistedState.terminalFontSizeSp} sp",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                )
                Slider(
                    value = persistedState.terminalFontSizeSp.toFloat(),
                    onValueChange = { onSetTerminalFontSize(it.roundToInt()) },
                    valueRange = 9f..20f,
                    steps = 10,
                    modifier = Modifier.fillMaxWidth().height(32.dp).testTag("settings_terminal_font_slider"),
                )

                SettingsToggleRow(
                    title = "Haptic feedback",
                    subtitle = "Subtle tactile confirmation on key IDE actions",
                    checked = persistedState.hapticsEnabled,
                    onCheckedChange = onSetHapticsEnabled,
                    tag = "settings_haptics_switch",
                )
                SettingsToggleRow(
                    title = "Foreground service notifications",
                    subtitle = "Show status updates while Linux & OpenCode run in the background",
                    checked = persistedState.notificationsEnabled,
                    onCheckedChange = onSetNotificationsEnabled,
                    tag = "settings_notifications_switch",
                )
                SettingsToggleRow(
                    title = "Announcement banners",
                    subtitle = "Show public update, info, and maintenance banners on Home",
                    checked = persistedState.announcementBannersEnabled,
                    onCheckedChange = onSetAnnouncementBannersEnabled,
                    tag = "settings_announcement_banners_switch",
                )
                if (floatingBubbleState.shouldShowToggle) {
                    SettingsToggleRow(
                        title = "Floating chat bubble",
                        subtitle = "Show a draggable app-icon chat bubble when backgrounded during an active chat",
                        checked = floatingBubbleState.isEnabled,
                        onCheckedChange = { wantEnabled ->
                            if (!wantEnabled) {
                                FloatingChatBubbleController.disable()
                            } else if (FloatingChatBubbleController.hasOverlayPermission(context)) {
                                FloatingChatBubbleController.enable(context)
                            } else {
                                showFloatingBubbleRationale = true
                            }
                        },
                        tag = "floating_chat_bubble_toggle",
                    )
                } else {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = WarningAmber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("floating_chat_bubble_denied_explanation"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Floating chat bubble unavailable",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = floatingBubbleState.permissionDeniedExplanation
                                    ?: "Overlay permission was denied, so the Floating chat bubble toggle is hidden.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = {
                                    awaitingOverlayPermissionResult = true
                                    val launched = runCatching {
                                        context.startActivity(
                                            FloatingChatBubbleController.buildOverlayPermissionIntent(context),
                                        )
                                    }.isSuccess
                                    if (!launched) {
                                        awaitingOverlayPermissionResult = false
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("floating_chat_bubble_open_settings_button"),
                            ) {
                                Text("Open Android Overlay Settings")
                            }
                        }
                    }
                }
                if (BuildConfig.PUSH_FCM_SUPPORTED) {
                    SettingsToggleRow(
                        title = "Push notifications",
                        subtitle = "Subscribe to the public 'announcements' topic (no login or personal data)",
                        checked = persistedState.pushAnnouncementsEnabled,
                        onCheckedChange = { wantEnabled ->
                            if (!wantEnabled) {
                                onSetPushAnnouncementsEnabled(false)
                            } else {
                                val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ) != PackageManager.PERMISSION_GRANTED
                                if (needsRuntimePermission) {
                                    showPushPermissionRationale = true
                                } else {
                                    onSetPushAnnouncementsEnabled(true)
                                }
                            }
                        },
                        tag = "settings_push_announcements_switch",
                    )
                }
            }

            // 4. Storage, Diagnostics Export & Maintenance
            SettingsCard(title = "Storage & Maintenance", contentPadding = 12.dp, spacing = 2.dp, visible = settingsCardMatches(settingsQuery, storageKeywords)) {
                val st = settingsState.storage
                val inv = settingsState.dataLossInventory
                val rootfsDisplay = formatBytesMb(inv.totalRootfsBytes.takeIf { it > 0L } ?: st.linuxRootfsBytes)
                SettingsNavRow(
                    icon = Icons.Rounded.Security,
                    title = "Data Loss Protection",
                    subtitle = "Rootfs: $rootfsDisplay · ${inv.totalProjectCount} project(s) · Export ZIP backup",
                    onClick = onOpenDataLossProtection,
                    tag = "settings_data_loss_protection_button",
                    compact = true,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Text(
                    text = "Linux rootfs: ${formatBytesMb(st.linuxRootfsBytes)} · " +
                        "Cache: ${formatBytesMb(st.totalCacheBytes)} · " +
                        "Free device space: ${formatBytesMb(st.freeDeviceBytes)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onClearCache,
                        modifier = Modifier.weight(1f).height(36.dp).testTag("settings_clear_cache_button"),
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_clear_cache), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                exportedPreview = onBuildRedactedLogExport()
                            }
                        },
                        modifier = Modifier.weight(1f).height(36.dp).testTag("settings_export_logs_button"),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_export_logs), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                Surface(
                    onClick = { showClearDataConfirm = true },
                    shape = MaterialTheme.shapes.extraSmall,
                    color = ErrorRed.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("settings_clear_app_data_button"),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(
                            text = stringResource(R.string.settings_clear_app_data),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ErrorRed,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.settings_clear_app_data_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 5. Developer previews
            SettingsCard(title = stringResource(R.string.settings_developer), contentPadding = 12.dp, spacing = 2.dp, visible = settingsCardMatches(settingsQuery, developerKeywords)) {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_use_ide_terminal),
                    subtitle = stringResource(R.string.settings_use_ide_terminal_subtitle),
                    checked = persistedState.useIdeTerminal,
                    onCheckedChange = onSetUseIdeTerminal,
                    tag = "settings_use_ide_terminal",
                )
                SettingsToggleRow(
                    title = stringResource(R.string.settings_use_ide_editor),
                    subtitle = stringResource(R.string.settings_use_ide_editor_subtitle),
                    checked = persistedState.useIdeEditor,
                    onCheckedChange = onSetUseIdeEditor,
                    tag = "settings_use_ide_editor",
                )
            }

            // 6. About
            SettingsCard(title = "About", visible = settingsCardMatches(settingsQuery, aboutKeywords)) {
                SettingsNavRow(
                    icon = Icons.Rounded.Info,
                    title = "About",
                    subtitle = "Developer information",
                    tag = "settings_about_button",
                    onClick = onOpenAbout,
                    emphasized = true,
                )
            }

            if (settingsQuery.isNotBlank() && !anySettingsMatch) {
                Text(
                    text = "No settings match \"$settingsQuery\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_search_no_results"),
                )
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
    emphasized: Boolean = false,
    trailingText: String? = null,
    showChevron: Boolean = false,
    compact: Boolean = false,
) {
    val rowColor = if (emphasized) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = rowColor,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (compact) 44.dp else 52.dp)
                .padding(
                    horizontal = if (compact) 10.dp else 12.dp,
                    vertical = if (compact) 4.dp else 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (emphasized) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                modifier = Modifier.size(if (compact) 30.dp else 34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (emphasized) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(if (compact) 17.dp else 18.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (emphasized) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingText != null) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (showChevron) {
                Icon(
                    Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier.minimumInteractiveComponentSize(),
            contentAlignment = Alignment.Center,
        ) {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                // Keep the tag on the Switch itself so its toggleable state stays observable;
                // the wrapping Box only guarantees the 48dp minimum touch target.
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

/** True when [query] is blank or appears in any of the card's [keywords] (AntiGem-style settings search). */
private fun settingsCardMatches(query: String, keywords: List<String>): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    return keywords.any { it.lowercase().contains(q) }
}

@Composable
private fun SettingsCard(
    title: String,
    contentPadding: Dp = 12.dp,
    spacing: Dp = 4.dp,
    visible: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (!visible) return
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            content()
        }
    }
}

@Composable
private fun SettingsStatusBanner(
    msg: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val accent = if (isError) ErrorRed else SuccessGreen
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(msg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

private fun formatBytesMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}
