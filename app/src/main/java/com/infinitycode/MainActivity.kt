package com.infinitycode

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.infinitycode.ui.motion.InfinityMotion
import com.infinitycode.ui.motion.LocalAnimatedVisibilityScope
import com.infinitycode.ui.motion.LocalSharedTransitionScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.infinitycode.announcements.AnnouncementPushManager
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.SettingsHubStatus
import com.infinitycode.floatingchat.FloatingChatBridge
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.ExitSafetyRegistry
import com.infinitycode.service.LinuxEnvironmentService
import com.infinitycode.ui.components.AppUpdateDialogHost
import com.infinitycode.ui.screens.AboutScreen
import com.infinitycode.ui.screens.AppUpdatesScreen
import com.infinitycode.ui.screens.ChatHistoryScreen
import com.infinitycode.ui.screens.ChooseLinuxScreen
import com.infinitycode.ui.screens.DataLossProtectionScreen
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.FileManagerScreen
import com.infinitycode.ui.screens.IdeEditorScreen
import com.infinitycode.ui.screens.GitScreen
import com.infinitycode.ui.screens.InstallCompleteScreen
import com.infinitycode.ui.screens.InstallingLinuxScreen
import com.infinitycode.ui.screens.InstallingOpenCodeScreen
import com.infinitycode.ui.screens.LinuxEnvironmentScreen
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.screens.McpManagerScreen
import com.infinitycode.ui.screens.McpServersScreen
import com.infinitycode.ui.screens.ModelSettingsScreen
import com.infinitycode.ui.screens.OpenCodeHubScreen
import com.infinitycode.ui.screens.OpenCodeManagerScreen
import com.infinitycode.ui.screens.OpenCodePermissionsScreen
import com.infinitycode.ui.screens.OpenCodeProvidersScreen
import com.infinitycode.ui.screens.OpenCodeSkillsScreen
import com.infinitycode.viewmodel.OpenCodeProvidersViewModel
import com.infinitycode.viewmodel.OpenCodeSkillsViewModel
import com.infinitycode.ui.screens.PermissionsScreen
import com.infinitycode.ui.screens.PluginManagerScreen
import com.infinitycode.ui.screens.ProviderSetupScreen
import com.infinitycode.ui.screens.BloodBrowserScreen
import com.infinitycode.ui.screens.ReaScreen
import com.infinitycode.ui.screens.SplashScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatViewModel
import com.infinitycode.viewmodel.EditorViewModel
import com.infinitycode.viewmodel.FileManagerViewModel
import com.infinitycode.viewmodel.GitViewModel
import com.infinitycode.viewmodel.InfinityViewModel
import com.infinitycode.viewmodel.LinuxEnvironmentViewModel
import com.infinitycode.viewmodel.McpViewModel
import com.infinitycode.viewmodel.McpServersViewModel
import com.infinitycode.viewmodel.OpenCodeManagerViewModel
import com.infinitycode.viewmodel.PluginViewModel
import com.infinitycode.viewmodel.ProjectsViewModel
import com.infinitycode.viewmodel.SettingsViewModel
import com.infinitycode.viewmodel.TerminalViewModel
import com.infinitycode.updates.AppUpdateNotifier
import com.infinitycode.updates.AppUpdateViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object Routes {
    const val SPLASH = "splash"
    const val PERMISSIONS = "permissions"
    const val CHOOSE_LINUX = "choose_linux"
    const val INSTALLING_LINUX = "installing_linux"
    const val INSTALLING_OPENCODE = "installing_opencode"
    const val INSTALL_COMPLETE = "install_complete"
    const val HOME = "home"
    const val CHAT_HISTORY = "chat_history"
    const val OPENCODE_MANAGER = "opencode_manager"
    const val OPENCODE_HUB = "opencode_hub"
    const val OPENCODE_PERMISSIONS = "opencode_permissions"
    const val OPENCODE_SKILLS = "opencode_skills"
    const val OPENCODE_PROVIDERS = "opencode_providers"
    const val PROVIDER_SETUP = "provider_setup"
    const val PROVIDER_SETUP_ROUTE = "provider_setup?providerId={providerId}&providerName={providerName}"
    fun providerSetup(providerId: String? = null, providerName: String? = null): String {
        if (providerId.isNullOrBlank()) return PROVIDER_SETUP
        return "provider_setup?providerId=${Uri.encode(providerId)}&providerName=${Uri.encode(providerName.orEmpty())}"
    }
    const val MODEL_SETTINGS = "model_settings"
    const val MCP_MANAGER = "mcp_manager"
    const val MCP_SERVERS = "mcp_servers"
    const val PLUGIN_MANAGER = "plugin_manager"
    const val GIT = "git"
    const val FILE_MANAGER = "file_manager"
    const val EDITOR = "editor"
    const val LINUX_ENVIRONMENT = "linux_environment"
    const val DIAGNOSTICS = "diagnostics"
    const val ABOUT = "about"
    const val DATA_LOSS_PROTECTION = "data_loss_protection"
    const val REA = "rea"
    const val BLOOD_BROWSER = "blood_browser"
    const val UPDATES = "updates"
}

class MainActivity : ComponentActivity() {
    private val pushRefreshNonce = MutableStateFlow(0)
    private val expandFromBubbleNonce = MutableStateFlow(0)
    private val floatRequestNonce = MutableStateFlow(0)
    private val openUpdatesNonce = MutableStateFlow(0)
    private val exitConfirmReasons = MutableStateFlow<List<String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            EnvironmentCoordinator.exitRequests.collect { finishAndRemoveTask() }
        }
        if (AnnouncementPushManager.shouldRefreshOnIntent(intent)) {
            pushRefreshNonce.value += 1
        }
        if (intent?.getBooleanExtra(FloatingChatBubbleController.EXTRA_EXPAND_FROM_BUBBLE, false) == true) {
            expandFromBubbleNonce.value += 1
        }
        if (intent?.getBooleanExtra(LinuxEnvironmentService.EXTRA_FLOAT_FROM_NOTIFICATION, false) == true) {
            floatRequestNonce.value += 1
        }
        if (intent?.getBooleanExtra(AppUpdateNotifier.EXTRA_OPEN_UPDATES, false) == true) {
            openUpdatesNonce.value += 1
        }
        intent?.let(::captureExitConfirmationIntent)
        enableEdgeToEdge()
        setContent {
            val refreshNonce by pushRefreshNonce.collectAsStateWithLifecycle()
            val expandNonce by expandFromBubbleNonce.collectAsStateWithLifecycle()
            val floatRequest by floatRequestNonce.collectAsStateWithLifecycle()
            val openUpdates by openUpdatesNonce.collectAsStateWithLifecycle()
            val exitReasons by exitConfirmReasons.collectAsStateWithLifecycle()
            InfinityCodeAppRoot(
                pushRefreshNonce = refreshNonce,
                expandFromBubbleNonce = expandNonce,
                floatRequestNonce = floatRequest,
                openUpdatesNonce = openUpdates,
            )
            exitReasons?.let { reasons ->
                ExitConfirmationDialog(
                    reasons = reasons,
                    onCancel = { exitConfirmReasons.value = null },
                    onConfirm = {
                        exitConfirmReasons.value = null
                        LinuxEnvironmentService.requestConfirmedExit(this, reasons)
                    },
                )
            }
        }
    }

    private fun captureExitConfirmationIntent(intent: Intent) {
        val validNonce = LinuxEnvironmentService.isValidExitIntentNonce(
            intent.getStringExtra(LinuxEnvironmentService.EXTRA_EXIT_NONCE),
        )
        if (intent.getBooleanExtra(LinuxEnvironmentService.EXTRA_EXIT_FROM_NOTIFICATION, false)) {
            intent.removeExtra(LinuxEnvironmentService.EXTRA_EXIT_FROM_NOTIFICATION)
            intent.removeExtra(LinuxEnvironmentService.EXTRA_EXIT_NONCE)
            if (!validNonce) return
            val reasons = currentExitRiskReasons()
            if (reasons.isEmpty()) {
                LinuxEnvironmentService.requestConfirmedExit(this)
            } else {
                exitConfirmReasons.value = reasons
            }
            return
        }
        if (!intent.getBooleanExtra(LinuxEnvironmentService.EXTRA_EXIT_CONFIRM_REQUEST, false)) return
        val requestedReasons = intent.getStringArrayListExtra(LinuxEnvironmentService.EXTRA_EXIT_REASONS)
            ?.toList()
            .orEmpty()
        // Do not re-show the same dialog after a configuration change.
        intent.removeExtra(LinuxEnvironmentService.EXTRA_EXIT_CONFIRM_REQUEST)
        intent.removeExtra(LinuxEnvironmentService.EXTRA_EXIT_REASONS)
        intent.removeExtra(LinuxEnvironmentService.EXTRA_EXIT_NONCE)
        if (!validNonce) return
        exitConfirmReasons.value = requestedReasons
    }

    private fun currentExitRiskReasons(): List<String> {
        val session = EnvironmentCoordinator.sessionState.value
        val health = EnvironmentCoordinator.runtimeHealthFlow.value
        ExitSafetyRegistry.setInstallOrMaintenanceInProgress(
            session.isLinuxInstalling ||
                session.isOpenCodeInstalling ||
                session.isDiagnosticsRunning ||
                !health.activeMaintenanceTask.isNullOrBlank(),
        )
        return ExitSafetyRegistry.riskReasons()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (AnnouncementPushManager.shouldRefreshOnIntent(intent)) {
            pushRefreshNonce.value += 1
        }
        if (intent.getBooleanExtra(FloatingChatBubbleController.EXTRA_EXPAND_FROM_BUBBLE, false)) {
            expandFromBubbleNonce.value += 1
        }
        if (intent.getBooleanExtra(LinuxEnvironmentService.EXTRA_FLOAT_FROM_NOTIFICATION, false)) {
            floatRequestNonce.value += 1
        }
        if (intent.getBooleanExtra(AppUpdateNotifier.EXTRA_OPEN_UPDATES, false)) {
            openUpdatesNonce.value += 1
        }
        captureExitConfirmationIntent(intent)
    }
}

@Composable
internal fun ExitConfirmationDialog(
    reasons: List<String>,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val hasUnsavedEditorChanges = reasons.any { it.contains("unsaved editor file", ignoreCase = true) }
    val details = buildString {
        reasons.forEach { reason ->
            append("• ")
            append(reason)
            append('\n')
        }
        if (reasons.isNotEmpty()) append('\n')
        append("Exiting will stop OpenCode, the Linux environment, and the foreground service.")
    }
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag("exit_confirmation_dialog"),
        title = { Text("Exit Infinity Code?") },
        text = { Text(details.trimEnd()) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("exit_confirm_button"),
            ) {
                Text(if (hasUnsavedEditorChanges) "Discard & exit" else "Exit anyway")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("exit_cancel_button"),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
fun InfinityCodeAppRoot(
    viewModel: InfinityViewModel = viewModel(),
    chatViewModel: ChatViewModel = viewModel(),
    projectsViewModel: ProjectsViewModel = viewModel(),
    fileManagerViewModel: FileManagerViewModel = viewModel(),
    editorViewModel: EditorViewModel = viewModel(),
    terminalViewModel: TerminalViewModel = viewModel(),
    linuxEnvViewModel: LinuxEnvironmentViewModel = viewModel(),
    openCodeManagerViewModel: OpenCodeManagerViewModel = viewModel(),
    mcpViewModel: McpViewModel = viewModel(),
    mcpServersViewModel: McpServersViewModel = viewModel(factory = McpServersViewModel.Factory),
    pluginViewModel: PluginViewModel = viewModel(),
    gitViewModel: GitViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel(),
    appUpdateViewModel: AppUpdateViewModel = viewModel(),
    pushRefreshNonce: Int = 0,
    expandFromBubbleNonce: Int = 0,
    floatRequestNonce: Int = 0,
    openUpdatesNonce: Int = 0,
) {
    val themeAndHapticsFlow = remember(viewModel) {
        viewModel.persistedState.map { it.themeMode to it.hapticsEnabled }.distinctUntilChanged()
    }
    LaunchedEffect(Unit) {
        // Start OpenCode as early as the app opens so it is ready when the user starts a chat.
        viewModel.autoStartOpenCodeIfInstalled()
    }
    val themeAndHaptics by themeAndHapticsFlow.collectAsStateWithLifecycle(
        initialValue = AppThemeMode.SYSTEM to true,
    )
    var pendingThemeMode by remember { mutableStateOf<AppThemeMode?>(null) }
    LaunchedEffect(themeAndHaptics.first) {
        if (pendingThemeMode == null || pendingThemeMode == themeAndHaptics.first) {
            pendingThemeMode = null
        }
    }
    val activeThemeMode = pendingThemeMode ?: themeAndHaptics.first

    InfinityCodeTheme(themeMode = activeThemeMode, hapticsEnabled = themeAndHaptics.second) {
        val isDark = com.infinitycode.ui.theme.LocalInfinityDarkTheme.current
        LaunchedEffect(isDark) {
            FloatingChatBubbleController.setDarkTheme(isDark)
        }
        InfinityCodeApp(
            viewModel = viewModel,
            chatViewModel = chatViewModel,
            projectsViewModel = projectsViewModel,
            fileManagerViewModel = fileManagerViewModel,
            editorViewModel = editorViewModel,
            terminalViewModel = terminalViewModel,
            linuxEnvViewModel = linuxEnvViewModel,
            openCodeManagerViewModel = openCodeManagerViewModel,
            mcpViewModel = mcpViewModel,
            mcpServersViewModel = mcpServersViewModel,
            pluginViewModel = pluginViewModel,
            gitViewModel = gitViewModel,
            settingsViewModel = settingsViewModel,
            appUpdateViewModel = appUpdateViewModel,
            onSetThemeMode = { mode ->
                pendingThemeMode = mode.takeUnless { it == themeAndHaptics.first }
                viewModel.setThemeMode(mode)
            },
            pushRefreshNonce = pushRefreshNonce,
            expandFromBubbleNonce = expandFromBubbleNonce,
            floatRequestNonce = floatRequestNonce,
            openUpdatesNonce = openUpdatesNonce,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun InfinityCodeApp(
    viewModel: InfinityViewModel = viewModel(),
    chatViewModel: ChatViewModel = viewModel(),
    projectsViewModel: ProjectsViewModel = viewModel(),
    fileManagerViewModel: FileManagerViewModel = viewModel(),
    editorViewModel: EditorViewModel = viewModel(),
    terminalViewModel: TerminalViewModel = viewModel(),
    linuxEnvViewModel: LinuxEnvironmentViewModel = viewModel(),
    openCodeManagerViewModel: OpenCodeManagerViewModel = viewModel(),
    mcpViewModel: McpViewModel = viewModel(),
    mcpServersViewModel: McpServersViewModel = viewModel(factory = McpServersViewModel.Factory),
    pluginViewModel: PluginViewModel = viewModel(),
    gitViewModel: GitViewModel = viewModel(),
    settingsViewModel: SettingsViewModel = viewModel(),
    appUpdateViewModel: AppUpdateViewModel = viewModel(),
    onSetThemeMode: (AppThemeMode) -> Unit = viewModel::setThemeMode,
    openCodeSkillsViewModel: OpenCodeSkillsViewModel = viewModel(),
    openCodeProvidersViewModel: OpenCodeProvidersViewModel = viewModel(),
    pushRefreshNonce: Int = 0,
    expandFromBubbleNonce: Int = 0,
    floatRequestNonce: Int = 0,
    openUpdatesNonce: Int = 0,
) {
    val navController = rememberNavController()
    // One-shot request: after "Open in Terminal Here" the workspace shell should switch to its
    // Terminal tab without the editor embedding a terminal of its own.
    var pendingOpenTerminal by remember { mutableStateOf(false) }
    var pendingOpenSettings by remember { mutableStateOf(false) }
    val appContext = LocalContext.current

    // "Float" from the foreground-service notification.
    LaunchedEffect(floatRequestNonce) {
        if (floatRequestNonce <= 0) return@LaunchedEffect
        when {
            !FloatingChatBubbleController.hasOverlayPermission(appContext) -> {
                runCatching {
                    appContext.startActivity(FloatingChatBubbleController.buildOverlayPermissionIntent(appContext))
                }
            }
            !FloatingChatBubbleController.uiState.value.isEnabled ||
                !FloatingChatBridge.snapshot.value.hasActiveChat -> {
                navController.popBackStack(Routes.HOME, inclusive = false)
                pendingOpenSettings = true
            }
            else -> {
                (appContext as? Activity)?.moveTaskToBack(true)
            }
        }
    }
    val persistedState by viewModel.persistedState.collectAsStateWithLifecycle()
    val selectedDistro by viewModel.selectedDistro.collectAsStateWithLifecycle()
    val mcpServerCountFlow = remember(mcpServersViewModel) {
        mcpServersViewModel.state.map { it.hubCount }.distinctUntilChanged()
    }
    val mcpServerCount by mcpServerCountFlow.collectAsStateWithLifecycle(initialValue = null)
    val settingsHubStatusFlow = remember(pluginViewModel) {
        pluginViewModel.uiState
            .map { SettingsHubStatus(installedPluginCount = it.installedPlugins.size) }
            .distinctUntilChanged()
    }
    val settingsHubStatus by settingsHubStatusFlow
        .collectAsStateWithLifecycle(initialValue = SettingsHubStatus())

    LaunchedEffect(pushRefreshNonce) {
        if (pushRefreshNonce > 0) {
            chatViewModel.refreshAnnouncements(force = true)
        }
    }

    LaunchedEffect(expandFromBubbleNonce) {
        if (expandFromBubbleNonce > 0) {
            navController.popBackStack(Routes.HOME, inclusive = false)
        }
    }

    LaunchedEffect(openUpdatesNonce) {
        if (openUpdatesNonce > 0) {
            navController.navigate(Routes.UPDATES) { launchSingleTop = true }
        }
    }

    val appUpdateState by appUpdateViewModel.uiState.collectAsStateWithLifecycle()

    val activeProjectFlow = remember(projectsViewModel) {
        projectsViewModel.uiState.map { it.activeProject }.distinctUntilChanged()
    }
    val activeProject by activeProjectFlow.collectAsStateWithLifecycle(initialValue = null)

    // Keep the single shared workspace root synchronized across Files, Editor, Terminal, and Git.
    LaunchedEffect(activeProject) {
        fileManagerViewModel.bindProject(activeProject)
        editorViewModel.bindProject(activeProject)
        terminalViewModel.bindProject(activeProject)
        gitViewModel.bindProject(activeProject)
    }

    // Automatically refresh open editor tabs after mutating Git operations without overwriting unsaved edits.
    LaunchedEffect(gitViewModel, editorViewModel) {
        gitViewModel.setWorkspaceMutationListener {
            editorViewModel.checkExternalDiskChanges()
        }
    }

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val suspiciousStartupNotice by viewModel.suspiciousStartupNotice.collectAsStateWithLifecycle()
    val canShowSuspiciousNotice = currentRoute != null &&
        currentRoute != Routes.SPLASH &&
        currentRoute != Routes.DATA_LOSS_PROTECTION
    if (canShowSuspiciousNotice) {
        suspiciousStartupNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = viewModel::dismissSuspiciousStartupNotice,
            title = { Text(notice.title) },
            text = {
                Text(
                    text = notice.message +
                        if (notice.detectedPaths.isNotEmpty()) {
                            "\n\nDetected path(s):\n${notice.detectedPaths.joinToString("\n")}"
                        } else {
                            ""
                        },
                    modifier = Modifier.testTag("suspicious_startup_notice_dialog"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissSuspiciousStartupNotice()
                        navController.navigate(Routes.DATA_LOSS_PROTECTION) {
                            launchSingleTop = true
                        }
                    },
                    modifier = Modifier.testTag("suspicious_startup_open_protection_button"),
                ) {
                    Text("Inspect & Export Projects")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissSuspiciousStartupNotice,
                    modifier = Modifier.testTag("suspicious_startup_dismiss_button"),
                ) {
                    Text("Dismiss")
                }
            },
        )
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
    NavHost(
        navController = navController,
        startDestination = Routes.SPLASH,
        enterTransition = { InfinityMotion.stackEnter() },
        exitTransition = { InfinityMotion.stackExitRecede() },
        popEnterTransition = { InfinityMotion.stackPopEnter() },
        popExitTransition = { InfinityMotion.stackPopExit() },
    ) {
        composable(Routes.SPLASH) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
            SplashScreen(
                persistedState = persistedState,
                onNavigateToPermissions = {
                    navController.navigate(Routes.PERMISSIONS) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                },
                onNavigateToOpenCodeInstall = {
                    navController.navigate(Routes.INSTALLING_OPENCODE) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                },
                onNavigateToDashboard = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                },
            )
            }
        }

        composable(Routes.PERMISSIONS) {
            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { viewModel.refreshSystemPermissionChecks() }
            PermissionsScreen(
                permissionsState = permissions,
                onRefreshSystemChecks = viewModel::refreshSystemPermissionChecks,
                onNotificationResult = viewModel::onNotificationPermissionResult,
                onWorkspaceFolderSelected = viewModel::onWorkspaceFolderSelected,
                onAcknowledgeBackground = viewModel::acknowledgeBackgroundGuidance,
                onContinue = { navController.navigate(Routes.CHOOSE_LINUX) },
                onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
            )
        }

        composable(Routes.CHOOSE_LINUX) {
            val preflight by viewModel.preflight.collectAsStateWithLifecycle()
            LaunchedEffect(selectedDistro) { viewModel.refreshPreflight(selectedDistro) }
            ChooseLinuxScreen(
                selectedDistro = selectedDistro,
                preflight = preflight,
                onSelectDistro = viewModel::selectDistro,
                onRefreshPreflight = { viewModel.refreshPreflight() },
                onBack = { navController.popBackStack() },
                onInstallLinux = { navController.navigate(Routes.INSTALLING_LINUX) },
            )
        }

        composable(Routes.INSTALLING_LINUX) {
            val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
            InstallingLinuxScreen(
                selectedDistro = selectedDistro,
                persistedState = persistedState,
                sessionState = sessionState,
                onStartInstall = { viewModel.startLinuxInstall(selectedDistro) },
                onCancel = viewModel::cancelActiveInstall,
                onRepairClean = {
                    viewModel.startLinuxInstall(selectedDistro, forceClean = true)
                },
                onBack = { navController.popBackStack() },
                onLinuxReadyNavigateNext = {
                    val openCodeSupported = com.infinitycode.model.DeviceArch.fromSupportedAbis(
                        android.os.Build.SUPPORTED_ABIS.toList(),
                    ).isOpenCodeSupported
                    if (openCodeSupported) {
                        navController.navigate(Routes.INSTALLING_OPENCODE) {
                            popUpTo(Routes.INSTALLING_LINUX) { inclusive = true }
                        }
                    } else {
                        // 32-bit ARM: no OpenCode build exists, so Linux-only setup is done.
                        navController.navigate(Routes.HOME) {
                            popUpTo(Routes.PERMISSIONS) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
            )
        }

        composable(Routes.INSTALLING_OPENCODE) {
            val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
            InstallingOpenCodeScreen(
                selectedDistro = selectedDistro,
                persistedState = persistedState,
                sessionState = sessionState,
                onStartOpenCodeInstall = { viewModel.startOpenCodeInstall(selectedDistro) },
                onCancel = viewModel::cancelActiveInstall,
                onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                onOpenCodeComplete = {
                    navController.navigate(Routes.INSTALL_COMPLETE) {
                        popUpTo(Routes.INSTALLING_OPENCODE) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.INSTALL_COMPLETE) {
            val runtimeHealth by viewModel.runtimeHealth.collectAsStateWithLifecycle()
            InstallCompleteScreen(
                persistedState = persistedState,
                runtimeHealth = runtimeHealth,
                onGoToDashboard = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.PERMISSIONS) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onRetryStart = { viewModel.restartOpenCodeServer(selectedDistro) },
                onRepairOpenCode = { viewModel.repairOpenCode(selectedDistro) },
            )
        }

        composable(Routes.HOME) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
            val runtimeHealth by viewModel.runtimeHealth.collectAsStateWithLifecycle()
            val lastExitFlow = remember(viewModel) {
                viewModel.telemetryState.map { it.lastExitInfo }.distinctUntilChanged()
            }
            val lastExitInfo by lastExitFlow.collectAsStateWithLifecycle(initialValue = null)
            val chatState by chatViewModel.chatUiState.collectAsStateWithLifecycle()
            val modelCatalogState by chatViewModel.modelCatalogUiState.collectAsStateWithLifecycle()
            val providerState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            val projectsState by projectsViewModel.uiState.collectAsStateWithLifecycle()
            val terminalState by terminalViewModel.uiState.collectAsStateWithLifecycle()
            val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
            val announcementState by chatViewModel.announcementUiState.collectAsStateWithLifecycle()

            MainWorkspaceShell(
                persistedState = persistedState,
                chatState = chatState,
                modelCatalogState = modelCatalogState,
                providers = providerState.providers,
                projectsState = projectsState,
                terminalState = terminalState,
                settingsState = settingsState,
                settingsHubStatus = settingsHubStatus,
                onComposerChange = chatViewModel::updateComposerText,
                onVoiceResult = chatViewModel::appendVoiceTranscript,
                onAttachFile = chatViewModel::addAttachment,
                onRemoveAttachment = chatViewModel::removeAttachment,
                onSetProjectTag = chatViewModel::setPendingProjectTag,
                onSelectProvider = chatViewModel::selectProviderForChat,
                onSelectCatalogModel = chatViewModel::selectCatalogModelForChat,
                onRefreshModels = chatViewModel::refreshModelCatalog,
                onRememberModelPickerProvider = settingsViewModel::setModelPickerProviderId,
                onSend = chatViewModel::sendMessage,
                onStopStreaming = chatViewModel::stopStreaming,
                onPermissionReply = chatViewModel::replyToPendingPermission,
                onRemoveQueuedPrompt = chatViewModel::removeQueuedPrompt,
                onLoadOlderMessages = chatViewModel::loadOlderMessages,
                onSubmitForm = chatViewModel::submitPendingForm,
                onCancelPendingForm = chatViewModel::cancelPendingForm,
                onEditUserMessage = chatViewModel::editUserMessage,
                onRegenerateFromMessage = chatViewModel::regenerateFromMessage,
                onSetResponseTimeoutSec = settingsViewModel::setResponseTimeoutSec,
                onRetryPrompt = chatViewModel::retryLastFailedPrompt,
                onRegenerate = chatViewModel::regenerateLastReply,
                onContinueInNewSession = chatViewModel::continueInNewSession,
                onSelectAgentMode = chatViewModel::setAgentMode,
                onSelectPermissionPolicy = chatViewModel::setPermissionPolicy,
                onSelectCustomAgent = chatViewModel::selectCustomAgent,
                onSaveCustomAgent = { chatViewModel.saveCustomAgent(it) },
                onDeleteCustomAgent = chatViewModel::deleteCustomAgent,
                onAttachmentError = chatViewModel::reportUiError,
                onNewChat = { chatViewModel.startNewChat(eagerCreateRemoteSession = true) },
                onOpenChatHistory = { navController.navigate(Routes.CHAT_HISTORY) },
                onOpenOpenCodeManager = { navController.navigate(Routes.OPENCODE_HUB) },
                onOpenProviderSetup = { navController.navigate(Routes.OPENCODE_PROVIDERS) },
                onOpenModelSettings = { navController.navigate(Routes.MODEL_SETTINGS) },
                onOpenMcpManager = { navController.navigate(Routes.MCP_MANAGER) },
                onOpenMcpServers = { navController.navigate(Routes.MCP_SERVERS) },
                onOpenRea = { navController.navigate(Routes.REA) },
                onOpenBloodBrowser = { navController.navigate(Routes.BLOOD_BROWSER) },
                mcpServerCount = mcpServerCount,
                onOpenPluginManager = { navController.navigate(Routes.PLUGIN_MANAGER) },
                onOpenGitClient = { navController.navigate(Routes.GIT) },
                onOpenFileManager = { navController.navigate(Routes.FILE_MANAGER) },
                onOpenCodeEditor = { navController.navigate(Routes.EDITOR) },
                onOpenLinuxEnvironment = { navController.navigate(Routes.LINUX_ENVIRONMENT) },
                onProjectSearchChange = projectsViewModel::setSearchQuery,
                onProjectSortChange = projectsViewModel::setSortOrder,
                onCreateProject = { name, template -> projectsViewModel.createProject(name, template) },
                onImportProjectSaf = { uri -> projectsViewModel.importFromSaf(uri) },
                onSelectProject = projectsViewModel::openProject,
                onOpenProjectInFiles = { project ->
                    projectsViewModel.openProject(project)
                    fileManagerViewModel.bindProject(project)
                    navController.navigate(Routes.FILE_MANAGER)
                },
                onOpenProjectInEditor = { project ->
                    projectsViewModel.openProject(project)
                    editorViewModel.bindProject(project)
                    navController.navigate(Routes.EDITOR)
                },
                onOpenProjectInTerminal = { project ->
                    projectsViewModel.openProject(project)
                    terminalViewModel.bindProject(project)
                    terminalViewModel.createTab(workingDirOverride = project.linuxGuestPath)
                },
                onRenameProject = projectsViewModel::renameProject,
                onDuplicateProject = projectsViewModel::duplicateProject,
                onExportProject = projectsViewModel::exportProjectToSaf,
                onDeleteProject = projectsViewModel::deleteProject,
                onDismissProjectBanner = projectsViewModel::clearBanner,
                onTerminalEnsureTab = { terminalViewModel.ensureAtLeastOneTab() },
                onTerminalNewTab = { terminalViewModel.createTab() },
                onTerminalSelectTab = terminalViewModel::selectTab,
                onTerminalCloseTab = terminalViewModel::closeTab,
                onTerminalSendRawBytes = terminalViewModel::sendSpecialSequence,
                onTerminalToggleCtrl = terminalViewModel::toggleCtrlSticky,
                onTerminalToggleAlt = terminalViewModel::toggleAltSticky,
                onTerminalResize = terminalViewModel::resizeActiveTab,
                onTerminalClear = terminalViewModel::clearActiveTab,
                onTerminalKill = terminalViewModel::killActiveProcess,
                onTerminalRestart = terminalViewModel::restartActiveTab,
                terminalEmulatorFor = terminalViewModel::emulatorFor,
                onTerminalRename = terminalViewModel::renameTab,
                onRefreshStorage = settingsViewModel::refreshStorage,
                onSetThemeMode = onSetThemeMode,
                onSetEditorFontSize = settingsViewModel::setEditorFontSizeSp,
                onSetTerminalFontSize = settingsViewModel::setTerminalFontSizeSp,
                onSetHapticsEnabled = settingsViewModel::setHapticsEnabled,
                onSetNotificationsEnabled = settingsViewModel::setNotificationsEnabled,
                onClearCache = settingsViewModel::clearCaches,
                onBuildRedactedLogExport = settingsViewModel::buildRedactedLogExport,
                onClearAppData = settingsViewModel::clearAppDataPreservingLinux,
                onDismissSettingsBanner = settingsViewModel::dismissMessages,
                onRetryStartServer = { viewModel.restartOpenCodeServer(selectedDistro) },
                onRepairOpenCode = { viewModel.repairOpenCode(selectedDistro) },
                onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                runtimeHealth = runtimeHealth,
                lastExitInfo = lastExitInfo,
                announcementState = announcementState,
                onDismissAnnouncement = chatViewModel::dismissAnnouncementBanner,
                onRetryAnnouncements = { chatViewModel.refreshAnnouncements(force = true) },
                onTickAnnouncementWindow = chatViewModel::tickAnnouncementTimeWindow,
                onSetAnnouncementBannersEnabled = settingsViewModel::setAnnouncementBannersEnabled,
                onSetPushAnnouncementsEnabled = settingsViewModel::setPushAnnouncementsEnabled,
                onPushPermissionResult = settingsViewModel::onPushPermissionResult,
                onOpenAbout = { navController.navigate(Routes.ABOUT) },
                onOpenUpdates = { navController.navigate(Routes.UPDATES) },
                onOpenProviderSetupForModel = { pid, pname ->
                    navController.navigate(Routes.providerSetup(pid, pname))
                },
                onRenameActiveChat = chatViewModel::renameChat,
                onDeleteActiveChat = chatViewModel::deleteChat,
                onBuildChatExportMarkdown = chatViewModel::buildChatExportMarkdown,
                onDeleteMessage = chatViewModel::deleteMessage,
                onSelectReasoningVariant = chatViewModel::selectReasoningVariant,
                onRefreshSlashCommands = chatViewModel::refreshSlashCommands,
                onExecuteSlashCommand = chatViewModel::executeSlashCommand,
                onOpenDataLossProtection = { navController.navigate(Routes.DATA_LOSS_PROTECTION) },
                onForkActiveChat = { title ->
                    chatViewModel.forkActiveChatFromMessage(messageId = null, customTitle = title)
                },
                onForkFromMessage = { msgId, title ->
                    chatViewModel.forkActiveChatFromMessage(messageId = msgId, customTitle = title)
                },
                expandToHomeNonce = expandFromBubbleNonce,
                openTerminalRequested = pendingOpenTerminal,
                onOpenTerminalConsumed = { pendingOpenTerminal = false },
                openSettingsRequested = pendingOpenSettings,
                onOpenSettingsConsumed = { pendingOpenSettings = false },
                onOpenExternalUrl = { url ->
                    runCatching {
                        val parsed = android.net.Uri.parse(url.trim())
                        val scheme = parsed.scheme?.lowercase()
                        if (scheme == "https" || scheme == "http") {
                            appContext.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_VIEW, parsed)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                },
                openCodeSupported = DevicePreflightChecker.currentArch().isOpenCodeSupported,
            )
            }
        }

        composable(Routes.OPENCODE_HUB) {
            val persisted by viewModel.persistedState.collectAsStateWithLifecycle()
            val chat by chatViewModel.chatUiState.collectAsStateWithLifecycle()
            val providerState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            val modelCatalog by chatViewModel.modelCatalogUiState.collectAsStateWithLifecycle()
            val pluginState by pluginViewModel.uiState.collectAsStateWithLifecycle()
            val mcpState by mcpServersViewModel.state.collectAsStateWithLifecycle()
            val skillsState by openCodeSkillsViewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { openCodeSkillsViewModel.refresh() }
            OpenCodeHubScreen(
                linuxInstalled = persisted.linuxInstalled,
                cliInstalled = persisted.openCodeInstalled,
                cliVersion = persisted.openCodeVersion,
                permissionMode = chat.permissionPolicy,
                modelCount = modelCatalog.models.size,
                pluginCount = pluginState.installedPlugins.size,
                providerCount = providerState.providers.size,
                mcpServerCount = mcpState.hubCount,
                skillsCount = skillsState.skillCount,
                onOpenCli = { navController.navigate(Routes.OPENCODE_MANAGER) },
                onOpenModels = { navController.navigate(Routes.MODEL_SETTINGS) },
                onOpenPlugins = { navController.navigate(Routes.PLUGIN_MANAGER) },
                onOpenProviders = { navController.navigate(Routes.OPENCODE_PROVIDERS) },
                onOpenMcpServers = { navController.navigate(Routes.MCP_SERVERS) },
                onOpenPermissions = { navController.navigate(Routes.OPENCODE_PERMISSIONS) },
                onOpenSkills = { navController.navigate(Routes.OPENCODE_SKILLS) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.OPENCODE_SKILLS) {
            val skillsState by openCodeSkillsViewModel.uiState.collectAsStateWithLifecycle()
            OpenCodeSkillsScreen(
                uiState = skillsState,
                onSourceChange = openCodeSkillsViewModel::onSourceChange,
                onFind = openCodeSkillsViewModel::findSkills,
                onToggleFolder = openCodeSkillsViewModel::toggleFolder,
                onAddSelected = openCodeSkillsViewModel::addSelected,
                onToggleSkill = openCodeSkillsViewModel::setEnabled,
                onUpdateSkill = openCodeSkillsViewModel::update,
                onRemoveSkill = openCodeSkillsViewModel::remove,
                onRefresh = openCodeSkillsViewModel::refresh,
                onDismissMessages = openCodeSkillsViewModel::clearMessages,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.OPENCODE_PROVIDERS) {
            val providersState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            val modelCatalog by chatViewModel.modelCatalogUiState.collectAsStateWithLifecycle()
            val providersUi by openCodeProvidersViewModel.uiState.collectAsStateWithLifecycle()
            // A provider was connected/disconnected or another account was activated: refresh
            // the catalog so its authenticated models become (un)selectable in the model picker.
            LaunchedEffect(
                providersUi.integrations.map { it.id to it.connections.size },
                providersUi.credentials.map { it.id to it.active },
            ) {
                chatViewModel.refreshModelCatalog()
            }
            OpenCodeProvidersScreen(
                uiState = providersUi,
                providers = providersState.providers,
                models = modelCatalog.models,
                onRefresh = openCodeProvidersViewModel::refresh,
                onAddAccount = { navController.navigate(Routes.PROVIDER_SETUP) },
                onConnectProvider = { providerId ->
                    navController.navigate(Routes.providerSetup(providerId, null))
                },
                onEditProvider = { provider ->
                    navController.navigate(Routes.providerSetup(provider.id, provider.name))
                },
                onDisconnectProvider = chatViewModel::deleteProvider,
                onSetActiveProvider = chatViewModel::setDefaultProvider,
                onSignInKey = openCodeProvidersViewModel::signInWithKey,
                onSignInExternal = openCodeProvidersViewModel::signInExternal,
                onSignInOAuth = { integrationId, methodId, answers ->
                    openCodeProvidersViewModel.signInOAuth(integrationId, methodId, answers)
                },
                onSubmitOAuthCode = openCodeProvidersViewModel::submitOAuthCode,
                onCancelSignIn = openCodeProvidersViewModel::cancelSignIn,
                onActivateCredential = openCodeProvidersViewModel::activateCredential,
                onDisconnectCredential = openCodeProvidersViewModel::disconnectCredential,
                onToggleProvider = openCodeProvidersViewModel::toggleProvider,
                onToggleModel = openCodeProvidersViewModel::toggleModel,
                onDismissMessages = openCodeProvidersViewModel::clearMessages,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.OPENCODE_PERMISSIONS) {
            val chat by chatViewModel.chatUiState.collectAsStateWithLifecycle()
            OpenCodePermissionsScreen(
                mode = chat.permissionPolicy,
                agent = chat.agentMode,
                onSelectMode = chatViewModel::setPermissionPolicy,
                onSelectAgent = chatViewModel::setAgentMode,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.OPENCODE_MANAGER) {
            val chatForCli by chatViewModel.chatUiState.collectAsStateWithLifecycle()
            OpenCodeManagerScreen(
                viewModel = openCodeManagerViewModel,
                onBack = { navController.popBackStack() },
                onOpenProviders = { navController.navigate(Routes.OPENCODE_PROVIDERS) },
                onOpenModels = { navController.navigate(Routes.MODEL_SETTINGS) },
                onOpenRea = { navController.navigate(Routes.REA) },
                isChatStreaming = chatForCli.isStreaming || chatForCli.runningChatIds.isNotEmpty(),
            )
        }

        composable(Routes.UPDATES) {
            AppUpdatesScreen(
                state = appUpdateState,
                onCheckForUpdates = appUpdateViewModel::checkForUpdates,
                onSetBetaUpdatesEnabled = appUpdateViewModel::setBetaUpdatesEnabled,
                onDownloadAndInstall = appUpdateViewModel::downloadAndInstallUpdate,
                onOpenInstallPermissionSettings = appUpdateViewModel::openInstallPermissionSettings,
                onDismissMessages = appUpdateViewModel::clearMessages,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.MODEL_SETTINGS) {
            val modelCatalogState by chatViewModel.modelCatalogUiState.collectAsStateWithLifecycle()
            val providerState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            ModelSettingsScreen(
                uiState = modelCatalogState,
                savedProviders = providerState.providers,
                onRefreshModels = chatViewModel::refreshModelCatalog,
                onSetDefaultModel = chatViewModel::setGlobalDefaultModel,
                onSetProjectOverride = chatViewModel::setProjectModelOverride,
                onClearProjectOverride = chatViewModel::clearProjectModelOverride,
                onValidateAndSaveTypedModel = chatViewModel::validateAndSaveTypedModel,
                onClearValidation = chatViewModel::clearModelValidation,
                onOpenProviders = { navController.navigate(Routes.OPENCODE_PROVIDERS) },
                onBack = { navController.popBackStack() },
                onOpenProviderSetupForModel = { pid, pname ->
                    navController.navigate(Routes.providerSetup(pid, pname))
                },
                directChatMode = !com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported,
            )
        }

        composable(Routes.MCP_MANAGER) {
            McpManagerScreen(
                viewModel = mcpViewModel,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.MCP_SERVERS) {
            McpServersScreen(
                viewModel = mcpServersViewModel,
                onBack = { navController.popBackStack() },
                onOpenMcpManager = { navController.navigate(Routes.MCP_MANAGER) },
                onOpenRea = { navController.navigate(Routes.REA) },
            )
        }

        composable(Routes.PLUGIN_MANAGER) {
            PluginManagerScreen(
                viewModel = pluginViewModel,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.GIT) {
            val gitState by gitViewModel.uiState.collectAsStateWithLifecycle()
            GitScreen(
                state = gitState,
                onBack = { navController.popBackStack() },
                onRefresh = gitViewModel::refreshAll,
                onInitRepo = gitViewModel::initRepo,
                onCloneRepo = gitViewModel::cloneRepo,
                onStageFile = gitViewModel::stageFile,
                onStageAll = gitViewModel::stageAll,
                onUnstageFile = gitViewModel::unstageFile,
                onCommit = gitViewModel::commit,
                onCreateBranch = gitViewModel::createBranch,
                onSwitchBranch = gitViewModel::switchBranch,
                onRenameBranch = gitViewModel::renameBranch,
                onDeleteBranch = gitViewModel::deleteBranch,
                onPull = gitViewModel::pull,
                onPush = gitViewModel::push,
                onHardReset = gitViewModel::hardReset,
                onSetIdentity = gitViewModel::setIdentity,
                onSetOriginUrl = gitViewModel::setOriginUrl,
                onSaveCredentials = gitViewModel::saveCredentials,
                onClearCredentials = gitViewModel::clearCredentials,
                onDismissMessages = gitViewModel::dismissMessages,
            )
        }

        composable(Routes.FILE_MANAGER) {
            val fileManagerState by fileManagerViewModel.uiState.collectAsStateWithLifecycle()
            // Refresh on entry so the listing always reflects the currently bound project
            // (binding alone only runs when the active project changes).
            LaunchedEffect(Unit) { fileManagerViewModel.refreshActiveTab() }
            FileManagerScreen(
                uiState = fileManagerState,
                onBack = { navController.popBackStack() },
                onSelectTab = fileManagerViewModel::setTab,
                onToggleShowHidden = fileManagerViewModel::toggleShowHidden,
                onSearchChange = fileManagerViewModel::setSearchQuery,
                onToggleSearchContents = fileManagerViewModel::toggleSearchContents,
                onDismissBanner = fileManagerViewModel::dismissBanner,
                onClosePreview = fileManagerViewModel::closePreview,
                onOpenLinuxDir = fileManagerViewModel::navigateLinuxTo,
                onNavigateLinuxUp = fileManagerViewModel::navigateLinuxUp,
                onPreviewLinuxFile = fileManagerViewModel::previewLinuxFile,
                onOpenLinuxInEditor = { relativePath ->
                    val proj = fileManagerState.project ?: activeProject
                    if (proj != null) {
                        editorViewModel.openFile(proj, relativePath)
                        navController.navigate(Routes.EDITOR)
                    }
                },
                onCreateLinuxEntry = fileManagerViewModel::createLinuxEntry,
                onRenameLinuxEntry = fileManagerViewModel::renameLinuxEntry,
                onCopyOrMoveLinux = fileManagerViewModel::copyOrMoveLinuxEntry,
                onDeleteLinuxEntry = fileManagerViewModel::deleteLinuxEntry,
                onExportLinuxToAndroid = fileManagerViewModel::bridgeLinuxItemToAndroid,
                onApproveAndroidFolder = fileManagerViewModel::approveAndroidFolder,
                onSelectAndroidRoot = fileManagerViewModel::openAndroidFolderRoot,
                onNavigateAndroidInto = fileManagerViewModel::navigateAndroidInto,
                onNavigateAndroidUp = fileManagerViewModel::navigateAndroidUp,
                onCreateAndroidEntry = fileManagerViewModel::createAndroidEntry,
                onRenameAndroidEntry = fileManagerViewModel::renameAndroidEntry,
                onDeleteAndroidEntry = fileManagerViewModel::deleteAndroidEntry,
                onCopyAndroidToLinux = fileManagerViewModel::bridgeAndroidItemToLinux,
            )
        }

        composable(Routes.EDITOR) {
            val editorState by editorViewModel.uiState.collectAsStateWithLifecycle()
            val projectsState by projectsViewModel.uiState.collectAsStateWithLifecycle()
            val terminalState by terminalViewModel.uiState.collectAsStateWithLifecycle()
            val importFileLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) {
                    editorViewModel.importAndroidFileUri(uri)
                }
            }
            val importFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree(),
            ) { uri ->
                if (uri != null) {
                    editorViewModel.importAndroidFolderUri(uri)
                }
            }
            IdeEditorScreen(
                state = editorState,
                onBack = { navController.popBackStack() },
                onOpenFiles = { navController.navigate(Routes.FILE_MANAGER) },
                onSelectTab = editorViewModel::selectTab,
                onCloseTab = editorViewModel::closeTab,
                onContentEdited = editorViewModel::onContentEdited,
                onSave = { editorViewModel.saveActiveTab() },
                onCheckExternalChanges = editorViewModel::checkExternalDiskChanges,
                onInspectExternalDiff = editorViewModel::inspectExternalConflictDiff,
                onReloadFromDisk = editorViewModel::reloadTabFromDisk,
                onKeepLocalEdits = editorViewModel::keepLocalEditsOverExternal,
                onForceLoadLargeFile = { relPath ->
                    val proj = editorState.project ?: activeProject
                    if (proj != null) editorViewModel.openFile(proj, relPath, forceLoadLarge = true)
                },
                onRunAiAction = editorViewModel::runAiAction,
                onCancelAiAction = editorViewModel::cancelAiAction,
                onApplyDiff = editorViewModel::applyPendingDiff,
                onRejectDiff = editorViewModel::rejectPendingDiff,
                onDismissExplanation = editorViewModel::dismissExplanation,
                onSetTheme = editorViewModel::setThemePreset,
                onAdjustFontSize = editorViewModel::adjustFontSize,
                onToggleLineNumbers = editorViewModel::toggleLineNumbers,
                onToggleSearchBar = editorViewModel::toggleSearchBar,
                onSearchQueryChange = editorViewModel::setSearchQuery,
                onReplaceQueryChange = editorViewModel::setReplaceQuery,
                onToggleCaseSensitive = editorViewModel::toggleSearchCaseSensitive,
                onToggleRegex = editorViewModel::toggleSearchRegex,
                onDismissBanner = editorViewModel::dismissBanner,
                projects = projectsState.projects,
                onSelectProject = { proj ->
                    projectsViewModel.openProject(proj)
                    editorViewModel.bindProject(proj)
                },
                onSetFontFamily = editorViewModel::setFontFamily,
                onPinchFontSizeChanged = editorViewModel::onPinchFontSize,
                onSetTabWidth = editorViewModel::setTabWidth,
                onToggleWordWrap = editorViewModel::toggleWordWrap,
                onToggleShowWhitespace = editorViewModel::toggleShowWhitespace,
                onToggleWholeWord = editorViewModel::toggleSearchWholeWord,
                onSearchStatsChanged = editorViewModel::updateSearchStats,
                onCursorPositionChanged = editorViewModel::updateCursorPosition,
                onOpenExplorerFile = { relPath ->
                    val proj = editorState.project ?: activeProject
                    if (proj != null) editorViewModel.openFile(proj, relPath)
                },
                onRefreshExplorer = editorViewModel::refreshExplorerRoot,
                onToggleExplorerFolder = editorViewModel::toggleExplorerFolder,
                onCreateExplorerFile = editorViewModel::createNewFile,
                onCreateExplorerFolder = editorViewModel::createNewFolder,
                onImportFileFromAndroid = { importFileLauncher.launch(arrayOf("*/*")) },
                onImportFolderFromAndroid = { importFolderLauncher.launch(null) },
                onGoToFileQueryChange = editorViewModel::setGoToFileQuery,
                onToggleIncludeIgnored = editorViewModel::toggleGoToFileIncludeIgnored,
                onRenameExplorerEntry = editorViewModel::renameEntry,
                onDuplicateExplorerEntry = editorViewModel::duplicateEntry,
                onRequestDeleteExplorerEntry = editorViewModel::requestDeleteEntry,
                onConfirmForceDirtyDelete = editorViewModel::confirmForceDirtyDelete,
                onDismissDirtyDeletePrompt = editorViewModel::dismissDirtyDeletePrompt,
                onOpenInTerminalHere = { relDir ->
                    val proj = editorState.project ?: activeProject
                    val guestDir = if (proj != null && relDir.isNotBlank()) {
                        "${proj.linuxGuestPath.trimEnd('/')}/$relDir"
                    } else {
                        proj?.linuxGuestPath
                    }
                    terminalViewModel.createTab(workingDirOverride = guestDir)
                    // The editor no longer embeds a terminal; open the workspace Terminal tab instead.
                    pendingOpenTerminal = true
                    navController.popBackStack()
                },
                onRevealInFileManager = { relDir ->
                    val proj = editorState.project ?: activeProject
                    if (proj != null) {
                        fileManagerViewModel.bindProject(proj)
                        if (relDir.isNotBlank()) fileManagerViewModel.navigateLinuxTo(relDir)
                    }
                    navController.navigate(Routes.FILE_MANAGER)
                },
                onCreateProject = { name, template ->
                    projectsViewModel.createProject(name, template) { created ->
                        projectsViewModel.openProject(created)
                        editorViewModel.bindProject(created)
                    }
                },
            )
        }

        composable(Routes.REA) {
            ReaScreen(
                viewModel = viewModel(),
                persistedState = persistedState,
                onAcknowledge = { settingsViewModel.setAnalysisAcknowledged(true) },
                onOpenMcpServers = { navController.navigate(Routes.MCP_SERVERS) },
                onBack = { navController.popBackStack() },
                archSupported = DevicePreflightChecker.currentArch().isOpenCodeSupported,
            )
        }

        composable(Routes.BLOOD_BROWSER) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                BloodBrowserScreen(
                    onBack = { navController.popBackStack() },
                )
            }
        }

        composable(Routes.LINUX_ENVIRONMENT) {
            val linuxEnvState by linuxEnvViewModel.uiState.collectAsStateWithLifecycle()
            val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()
            LinuxEnvironmentScreen(
                state = linuxEnvState,
                onBack = { navController.popBackStack() },
                onRefresh = { linuxEnvViewModel.refreshStorageAndDistros() },
                onSelectActiveDistro = linuxEnvViewModel::selectActiveDistro,
                onStart = linuxEnvViewModel::startRuntime,
                onStop = linuxEnvViewModel::stopRuntime,
                onRestart = linuxEnvViewModel::restartRuntime,
                onHealthCheck = linuxEnvViewModel::runHealthCheck,
                onRepair = linuxEnvViewModel::repairDistro,
                onPackageUpdate = linuxEnvViewModel::runPackageUpdate,
                onReinstall = { distro ->
                    viewModel.selectDistro(distro)
                    linuxEnvViewModel.reinstallDistro(distro) {
                        navController.navigate(Routes.INSTALLING_LINUX)
                    }
                },
                onUninstall = linuxEnvViewModel::uninstallDistro,
                onSaveEnvVar = linuxEnvViewModel::saveEnvVar,
                onDeleteEnvVar = linuxEnvViewModel::deleteEnvVar,
                onClearLogs = linuxEnvViewModel::clearLogs,
                onDismissBanner = linuxEnvViewModel::dismissBanner,
                logsOverride = logs,
            )
        }

        composable(Routes.CHAT_HISTORY) {
            val historyState by chatViewModel.historyUiState.collectAsStateWithLifecycle()
            val runtimeHealth by viewModel.runtimeHealth.collectAsStateWithLifecycle()
            val providerState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            val modelCatalogState by chatViewModel.modelCatalogUiState.collectAsStateWithLifecycle()
            ChatHistoryScreen(
                historyState = historyState,
                runtimeHealth = runtimeHealth,
                hasConfiguredProvider = providerState.providers.isNotEmpty() ||
                    modelCatalogState.models.any { ModelCatalogRepository.isUsableNow(it, providerState.providers) },
                directChatMode = !com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported,
                onBack = { navController.popBackStack() },
                onNewChat = {
                    chatViewModel.startNewChat(eagerCreateRemoteSession = true)
                    navController.popBackStack()
                },
                onOpenChat = { localId ->
                    chatViewModel.openChat(localId)
                    navController.popBackStack()
                },
                onSearchChange = chatViewModel::setSearchQuery,
                onFilterChange = chatViewModel::setHistoryFilter,
                onProjectFilterChange = chatViewModel::setProjectFilter,
                onRenameChat = chatViewModel::renameChat,
                onArchiveChat = chatViewModel::setChatArchived,
                onDeleteChat = chatViewModel::deleteChat,
                onRetryLoad = chatViewModel::retryHistoryLoad,
                onStartOpenCodeServer = { viewModel.restartOpenCodeServer(selectedDistro) },
                onOpenProviderSetup = { navController.navigate(Routes.OPENCODE_PROVIDERS) },
                onForkChat = { localId, title ->
                    chatViewModel.forkChat(
                        sourceLocalId = localId,
                        upToMessageId = null,
                        customTitle = title,
                        onForkOpened = { navController.popBackStack() },
                    )
                },
            )
        }

        composable(
            route = Routes.PROVIDER_SETUP_ROUTE,
            arguments = listOf(
                navArgument("providerId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("providerName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            val providerState by chatViewModel.providerUiState.collectAsStateWithLifecycle()
            val initialProviderId = backStackEntry.arguments?.getString("providerId")
            val initialProviderName = backStackEntry.arguments?.getString("providerName")
            ProviderSetupScreen(
                uiState = providerState,
                initialProviderId = initialProviderId,
                initialProviderName = initialProviderName,
                onTestConnection = chatViewModel::testProviderConnection,
                onSaveProvider = { input ->
                    chatViewModel.saveProvider(input)
                },
                onSetDefault = chatViewModel::setDefaultProvider,
                onDeleteProvider = chatViewModel::deleteProvider,
                onClearMessages = chatViewModel::clearProviderTestResult,
                onBack = { navController.popBackStack() },
                onOpenModelSettings = { navController.navigate(Routes.MODEL_SETTINGS) },
                onRetrySync = chatViewModel::retrySyncProvider,
                onFetchModels = chatViewModel::fetchProviderModels,
            )
        }

        composable(Routes.DIAGNOSTICS) {
            val preflight by viewModel.preflight.collectAsStateWithLifecycle()
            val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
            val telemetry by viewModel.telemetryState.collectAsStateWithLifecycle()
            val logs by EnvironmentCoordinator.logsFlow.collectAsStateWithLifecycle()
            LaunchedEffect(selectedDistro) { viewModel.refreshPreflight(selectedDistro) }
            DiagnosticsScreen(
                preflight = preflight,
                sessionState = sessionState,
                onRunAllSteps = viewModel::runMilestone0Diagnostics,
                onStop = viewModel::cancelActiveInstall,
                onProbeHealthNow = viewModel::probeHealthNow,
                onBuildMarkdownReport = viewModel::buildFeasibilityMarkdown,
                onBack = { navController.popBackStack() },
                telemetrySnapshot = telemetry,
                logsOverride = logs,
                onRefreshExitInfo = viewModel::refreshExitInfo,
            )
        }

        composable(Routes.ABOUT) {
            AboutScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.DATA_LOSS_PROTECTION) {
            val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
            DataLossProtectionScreen(
                inventory = settingsState.dataLossInventory,
                isRefreshing = settingsState.isRefreshingInventory,
                isExporting = settingsState.isExportingProjects,
                exportProgressLabel = settingsState.exportProgressLabel,
                lastExportResult = settingsState.lastExportResult,
                onRefresh = settingsViewModel::refreshStorage,
                onExportProjectsToUri = settingsViewModel::exportAllProjectsToZip,
                onDismissExportResult = settingsViewModel::clearExportResult,
                onBack = { navController.popBackStack() },
            )
        }

    }
        }
    }
    }

    if (currentRoute != null && currentRoute != Routes.SPLASH) {
        AppUpdateDialogHost(
            state = appUpdateState,
            onDownloadAndInstall = appUpdateViewModel::downloadAndInstallUpdate,
            onOpenInstallPermissionSettings = appUpdateViewModel::openInstallPermissionSettings,
            onDismiss = appUpdateViewModel::dismissUpdateDialog,
        )
    }
}
