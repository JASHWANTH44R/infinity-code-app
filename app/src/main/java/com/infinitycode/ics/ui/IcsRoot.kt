package com.infinitycode.ics.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.infinitycode.Routes
import com.infinitycode.data.ProjectSortOrder
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.viewmodel.ProjectsUiState
import kotlinx.coroutines.delay

/** Real engine callbacks supplied by MainActivity. No fake data flows through here. */
data class IcsCallbacks(
    val onNavigate: (String) -> Unit,
    val onOpenEditor: (ProjectEntity) -> Unit,
    val onOpenFiles: (ProjectEntity) -> Unit,
    val onCreateProject: (String, ProjectTemplate, (ProjectEntity) -> Unit) -> Unit,
    val onImportProject: (Uri, (ProjectEntity) -> Unit) -> Unit,
    val onOpenProject: (ProjectEntity) -> Unit,
    val onRenameProject: (String, String) -> Unit,
    val onDuplicateProject: (String) -> Unit,
    val onDeleteProject: (String) -> Unit,
    val onExportProject: (String, Uri) -> Unit,
    val onSearchQuery: (String) -> Unit,
    val onSortOrder: (ProjectSortOrder) -> Unit,
    val onClearBanner: () -> Unit,
    val onSendAiPrompt: (String) -> Unit,
)

enum class IcsScreen {
    SPLASH, WELCOME, SETUP_ENV, SETUP_DONE, HOME, PROJECTS, NEW_PROJECT,
    CONFIG, IMPORT, WORKSPACE, BUILD, TOOLS, SETTINGS,
}

enum class IcsProjectType(val label: String, val sub: String) {
    REACT_NATIVE("React Native", "Mobile app (Node/JS skeleton)"),
    REACT("React", "Web app (Node/JS skeleton)"),
    WEB("Web", "HTML / CSS / JavaScript"),
    EMPTY("Empty", "Blank project folder"),
}

fun IcsProjectType.template(): ProjectTemplate = when (this) {
    IcsProjectType.WEB -> ProjectTemplate.WEB
    IcsProjectType.EMPTY -> ProjectTemplate.BLANK
    // Honest mapping: no React/RN scaffolding template exists in the engine yet,
    // so these start as the real Node/JS skeleton (package.json + index.js).
    IcsProjectType.REACT, IcsProjectType.REACT_NATIVE -> ProjectTemplate.NODE_TS
}

fun projectTypeLabel(project: ProjectEntity, prefs: IcsPrefs): String {
    val stored = prefs.meta(project.slug, "type")
    if (stored.isNotBlank()) return stored
    return when {
        project.languageHint.contains("HTML", true) -> "Web"
        project.languageHint.contains("JavaScript", true) -> "Node / JS"
        else -> project.languageHint.ifBlank { "Project" }
    }
}

@Composable
fun IcsRoot(
    projectsState: ProjectsUiState,
    persistedState: PersistedInstallState,
    themeMode: AppThemeMode,
    onSetThemeMode: (AppThemeMode) -> Unit,
    callbacks: IcsCallbacks,
) {
    val dark = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    MaterialTheme(colorScheme = if (dark) icsDarkScheme() else icsLightScheme()) {
        val prefs = rememberIcsPrefs()
        var screen by remember { mutableStateOf(IcsScreen.SPLASH) }
        var settingsSub by remember { mutableStateOf<String?>(null) }
        var selected by remember { mutableStateOf<ProjectEntity?>(null) }
        var newType by remember { mutableStateOf(IcsProjectType.REACT_NATIVE) }
        var workspacePanel by remember { mutableStateOf(WorkspacePanel.PREVIEW) }
        val active = selected ?: projectsState.activeProject

        fun openWorkspace(project: ProjectEntity, panel: WorkspacePanel = WorkspacePanel.PREVIEW) {
            selected = project
            callbacks.onOpenProject(project)
            workspacePanel = panel
            screen = IcsScreen.WORKSPACE
        }

        val showBottomNav = screen in listOf(IcsScreen.HOME, IcsScreen.PROJECTS, IcsScreen.SETTINGS) && settingsSub == null
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (showBottomNav) {
                    NavigationBar {
                        NavigationBarItem(
                            selected = screen == IcsScreen.HOME,
                            onClick = { screen = IcsScreen.HOME },
                            icon = { Icon(Icons.Filled.Home, contentDescription = "Home") },
                            label = { Text("Home") },
                        )
                        NavigationBarItem(
                            selected = screen == IcsScreen.PROJECTS,
                            onClick = { screen = IcsScreen.PROJECTS },
                            icon = { Icon(Icons.Filled.Folder, contentDescription = "Projects") },
                            label = { Text("Projects") },
                        )
                        NavigationBarItem(
                            selected = false,
                            onClick = {
                                val p = active
                                if (p != null) callbacks.onOpenEditor(p) else screen = IcsScreen.PROJECTS
                            },
                            icon = { Icon(Icons.Filled.Code, contentDescription = "Editor") },
                            label = { Text("Editor") },
                        )
                        NavigationBarItem(
                            selected = screen == IcsScreen.SETTINGS,
                            onClick = { screen = IcsScreen.SETTINGS },
                            icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (screen) {
                    IcsScreen.SPLASH -> IcsSplash {
                        screen = if (prefs.onboardingDone) IcsScreen.HOME else IcsScreen.WELCOME
                    }
                    IcsScreen.WELCOME -> IcsWelcome(
                        onGetStarted = { screen = IcsScreen.SETUP_ENV },
                        onSkip = {
                            prefs.onboardingDone = true
                            screen = IcsScreen.HOME
                        },
                    )
                    IcsScreen.SETUP_ENV -> IcsSetupEnvironment(
                        prefs = prefs,
                        persistedState = persistedState,
                        callbacks = callbacks,
                        onContinue = { screen = IcsScreen.SETUP_DONE },
                    )
                    IcsScreen.SETUP_DONE -> IcsSetupComplete(
                        prefs = prefs,
                        persistedState = persistedState,
                        onOpen = {
                            prefs.onboardingDone = true
                            screen = IcsScreen.HOME
                        },
                    )
                    IcsScreen.HOME -> IcsHome(
                        projectsState = projectsState,
                        persistedState = persistedState,
                        prefs = prefs,
                        callbacks = callbacks,
                        onNewProject = { type -> newType = type; screen = IcsScreen.NEW_PROJECT },
                        onImport = { screen = IcsScreen.IMPORT },
                        onBuild = { screen = IcsScreen.BUILD },
                        onTools = { screen = IcsScreen.TOOLS },
                        onAllProjects = { screen = IcsScreen.PROJECTS },
                        onOpenProject = { openWorkspace(it) },
                    )
                    IcsScreen.PROJECTS -> IcsProjects(
                        projectsState = projectsState,
                        prefs = prefs,
                        callbacks = callbacks,
                        onNewProject = { screen = IcsScreen.NEW_PROJECT },
                        onImport = { screen = IcsScreen.IMPORT },
                        onOpenProject = { openWorkspace(it) },
                        onConfigure = { selected = it; screen = IcsScreen.CONFIG },
                    )
                    IcsScreen.NEW_PROJECT -> IcsNewProject(
                        initialType = newType,
                        prefs = prefs,
                        callbacks = callbacks,
                        isBusy = projectsState.isBusy,
                        onBack = { screen = IcsScreen.HOME },
                        onCreated = { project -> openWorkspace(project) },
                    )
                    IcsScreen.CONFIG -> {
                        val p = active
                        if (p == null) {
                            Column(Modifier.padding(16.dp)) {
                                EmptyState("No project selected", "Create or open a project first.")
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = { screen = IcsScreen.PROJECTS }) { Text("Go to Projects") }
                            }
                        } else {
                            IcsProjectConfig(
                                project = p,
                                prefs = prefs,
                                persistedState = persistedState,
                                callbacks = callbacks,
                                onBack = { screen = IcsScreen.PROJECTS },
                            )
                        }
                    }
                    IcsScreen.IMPORT -> IcsImport(
                        callbacks = callbacks,
                        isBusy = projectsState.isBusy,
                        onBack = { screen = IcsScreen.HOME },
                        onImported = { project -> openWorkspace(project) },
                    )
                    IcsScreen.WORKSPACE -> {
                        val p = active
                        if (p == null) {
                            Column(Modifier.padding(16.dp)) {
                                EmptyState("No active project", "Create or import a project to open the workspace.")
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = { screen = IcsScreen.NEW_PROJECT }) { Text("New Project") }
                            }
                        } else {
                            IcsWorkspace(
                                project = p,
                                projects = projectsState.projects,
                                prefs = prefs,
                                persistedState = persistedState,
                                callbacks = callbacks,
                                panel = workspacePanel,
                                onPanelChange = { workspacePanel = it },
                                onBack = { screen = IcsScreen.HOME },
                                onOpenBuild = { screen = IcsScreen.BUILD },
                                onConfigure = { screen = IcsScreen.CONFIG },
                                onSwitchProject = { selected = it; callbacks.onOpenProject(it) },
                            )
                        }
                    }
                    IcsScreen.BUILD -> IcsBuild(
                        project = active,
                        prefs = prefs,
                        callbacks = callbacks,
                        onBack = { screen = if (active != null) IcsScreen.WORKSPACE else IcsScreen.HOME },
                    )
                    IcsScreen.TOOLS -> IcsTools(
                        callbacks = callbacks,
                        onBack = { screen = IcsScreen.HOME },
                    )
                    IcsScreen.SETTINGS -> IcsSettings(
                        sub = settingsSub,
                        onSubChange = { settingsSub = it },
                        projectsState = projectsState,
                        persistedState = persistedState,
                        prefs = prefs,
                        themeMode = themeMode,
                        onSetThemeMode = onSetThemeMode,
                        callbacks = callbacks,
                        activeProject = active,
                    )
                }
            }
        }

        // Real status/error banner from the projects engine.
        val banner = projectsState.errorMessage ?: projectsState.statusMessage
        if (banner != null && screen != IcsScreen.SPLASH) {
            AlertDialog(
                onDismissRequest = callbacks.onClearBanner,
                title = { Text(if (projectsState.errorMessage != null) "Something went wrong" else "Done") },
                text = { Text(banner) },
                confirmButton = { TextButton(onClick = callbacks.onClearBanner) { Text("OK") } },
            )
        }
    }
}

@Composable
private fun IcsSplash(onDone: () -> Unit) {
    LaunchedEffect(Unit) {
        delay(1400)
        onDone()
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            IcsLogo(size = 120.dp)
            Spacer(Modifier.height(20.dp))
            Text("Infinity ICS", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text("Infinity Code Studio", color = IcsColors.Primary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Mobile IDE for Developers",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))
            CircularProgressIndicator(color = IcsColors.Primary)
        }
    }
}

@Composable
private fun IcsWelcome(onGetStarted: () -> Unit, onSkip: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Spacer(Modifier.height(36.dp))
            IcsLogo(size = 110.dp)
            Spacer(Modifier.height(18.dp))
            Text("Welcome to Infinity ICS", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Build Web and React Native apps from your phone. Code in the real editor, " +
                    "and produce APKs through a configured remote Linux worker or Expo EAS. " +
                    "Phase 1 has no native Java/Kotlin project template.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Code", "Build APK", "Debug", "Projects").forEach { Badge(it) }
            }
            Spacer(Modifier.height(24.dp))
            IcsCard {
                Column {
                    StatusRow("Editor", "Ready (Sora Editor)", true)
                    StatusRow("Projects", "Stored on this device", true)
                    StatusRow("APK builds", "Remote provider required", false)
                    StatusRow("Node / Android SDK", "Not installed on device", false)
                }
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onGetStarted, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Get Started")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Skip")
            }
        }
    }
}

@Composable
private fun ProviderChoiceCard(
    title: String,
    body: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    IcsCard(
        onClick = onClick,
        container = if (selected) IcsColors.LavenderSoft else MaterialTheme.colorScheme.surface,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = onClick)
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = IcsColors.Primary)
        }
    }
}

@Composable
internal fun BuildProviderChoices(prefs: IcsPrefs, onChanged: () -> Unit = {}) {
    var choice by remember { mutableStateOf(prefs.buildProvider) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ProviderChoiceCard(
            "Self-hosted Linux worker",
            "Your own Linux machine runs Node, the Android SDK and Gradle. Not configured yet — no worker is connected in this build.",
            choice == "worker",
        ) { choice = "worker"; prefs.buildProvider = "worker"; onChanged() }
        ProviderChoiceCard(
            "Expo EAS",
            "Expo's cloud builds your React Native APK/AAB. Not configured yet — no Expo account is connected in this build.",
            choice == "eas",
        ) { choice = "eas"; prefs.buildProvider = "eas"; onChanged() }
        ProviderChoiceCard(
            "Decide later",
            "Explore the editor and projects now. Builds stay unavailable until a provider is configured.",
            choice == "later",
        ) { choice = "later"; prefs.buildProvider = "later"; onChanged() }
    }
}

@Composable
private fun IcsSetupEnvironment(
    prefs: IcsPrefs,
    persistedState: PersistedInstallState,
    callbacks: IcsCallbacks,
    onContinue: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader("Setup Environment", "Choose how APK builds will run")
            Text(
                "Infinity ICS does not compile APKs on this phone. Builds run on a remote " +
                    "Linux worker or Expo EAS once one is configured.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SectionTitle("Build provider")
            BuildProviderChoices(prefs)
            SectionTitle("On this device (real state)")
            IcsCard {
                Column {
                    StatusRow("Code editor (Sora)", "Ready", true)
                    StatusRow(
                        "Linux environment / terminal",
                        if (persistedState.linuxInstalled) {
                            persistedState.linuxPrettyName.ifBlank { "Installed" }
                        } else "Not installed",
                        persistedState.linuxInstalled,
                    )
                    StatusRow("Node.js", "Not installed on device", false)
                    StatusRow("Android SDK / Gradle", "Not installed on device", false)
                    StatusRow("Build provider", prefs.providerLabel(), false)
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = { callbacks.onNavigate(Routes.SPLASH) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Linux setup (terminal environment)") }
            Spacer(Modifier.height(18.dp))
            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Continue")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun IcsSetupComplete(prefs: IcsPrefs, persistedState: PersistedInstallState, onOpen: () -> Unit) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Spacer(Modifier.height(32.dp))
            Box(
                Modifier.size(88.dp).clip(RoundedCornerShape(50)).background(IcsColors.LavenderSoft),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, contentDescription = null, tint = IcsColors.Success, modifier = Modifier.size(44.dp)) }
            Spacer(Modifier.height(16.dp))
            Text("Setup Complete", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            IcsCard {
                Column {
                    StatusRow("Build provider choice", prefs.providerLabel(), false)
                    StatusRow(
                        "Linux environment",
                        if (persistedState.linuxInstalled) "Installed" else "Not installed",
                        persistedState.linuxInstalled,
                    )
                    StatusRow("Editor", "Ready", true)
                    StatusRow("App version", appVersion(context), true)
                    StatusRow("Device", deviceSummary(), true)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "No build provider is configured yet, so APK builds are unavailable until " +
                    "a remote Linux worker or Expo EAS is connected in a later phase.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(22.dp))
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Open Infinity ICS")
            }
        }
    }
}

@Composable
internal fun SystemStatusCard(persistedState: PersistedInstallState, prefs: IcsPrefs) {
    val context = LocalContext.current
    val free = remember { freeSpaceBytes(context.filesDir) }
    val total = remember { totalSpaceBytes(context.filesDir) }
    IcsCard {
        Column {
            StatusRow(
                "Linux environment",
                if (persistedState.linuxInstalled) {
                    persistedState.linuxPrettyName.ifBlank { "Installed" }
                } else "Not installed",
                persistedState.linuxInstalled,
            )
            StatusRow(
                "OpenCode (AI agent)",
                if (persistedState.openCodeInstalled) {
                    persistedState.openCodeVersion.ifBlank { "Installed" }
                } else "Not installed",
                persistedState.openCodeInstalled,
            )
            StatusRow("Node / Android SDK", "Not installed on device", false)
            StatusRow("Build provider", prefs.providerLabel(), false)
            StatusRow("Storage free", "${formatBytes(free)} of ${formatBytes(total)}", free > 0)
            StatusRow("Device", deviceSummary(), true)
            StatusRow("Infinity ICS", appVersion(context), true)
        }
    }
}

@Composable
private fun IcsHome(
    projectsState: ProjectsUiState,
    persistedState: PersistedInstallState,
    prefs: IcsPrefs,
    callbacks: IcsCallbacks,
    onNewProject: (IcsProjectType) -> Unit,
    onImport: () -> Unit,
    onBuild: () -> Unit,
    onTools: () -> Unit,
    onAllProjects: () -> Unit,
    onOpenProject: (ProjectEntity) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IcsLogo(size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Infinity ICS", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    Text("Infinity Code Studio", style = MaterialTheme.typography.bodySmall, color = IcsColors.Primary)
                }
                IconButton(onClick = onAllProjects) {
                    Icon(Icons.Filled.Search, contentDescription = "Search projects")
                }
                IconButton(onClick = {}, enabled = false) {
                    Icon(Icons.Filled.Notifications, contentDescription = "Notifications (not available yet)")
                }
            }
            IcsCard(container = IcsColors.LavenderCard) {
                Column {
                    Text("Welcome Back 👋", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            projectsState.projects.isEmpty() ->
                                "Create your first Web or React Native project to get started."
                            projectsState.activeProject != null ->
                                "Continue working on ${projectsState.activeProject.name}."
                            else -> "Pick a project below to continue."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val active = projectsState.activeProject
                    if (active != null) {
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { onOpenProject(active) }) { Text("Open ${active.name}") }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            GridRow(
                listOf(
                    { m -> ActionTile(Icons.Filled.Add, "New Project", "Web / React Native", { onNewProject(IcsProjectType.REACT_NATIVE) }, m) },
                    { m -> ActionTile(Icons.Filled.CloudUpload, "Import Project", "From device folder", onImport, m) },
                ),
            )
            Spacer(Modifier.height(12.dp))
            GridRow(
                listOf(
                    { m -> ActionTile(Icons.Filled.Build, "Build APK", "No provider configured", onBuild, m) },
                    { m -> ActionTile(Icons.Filled.Handyman, "Tools", "Git, terminal, AI & more", onTools, m) },
                ),
            )
            SectionTitle("Quick Start")
            GridRow(
                listOf(
                    { m -> ActionTile(Icons.Filled.PhoneAndroid, "React Native", "Mobile app", { onNewProject(IcsProjectType.REACT_NATIVE) }, m) },
                    { m -> ActionTile(Icons.Filled.Widgets, "React", "Web app", { onNewProject(IcsProjectType.REACT) }, m) },
                ),
            )
            Spacer(Modifier.height(12.dp))
            GridRow(
                listOf(
                    { m -> ActionTile(Icons.Filled.Language, "Web", "HTML / CSS / JS", { onNewProject(IcsProjectType.WEB) }, m) },
                    { m -> ActionTile(Icons.Filled.Folder, "Empty", "Blank folder", { onNewProject(IcsProjectType.EMPTY) }, m) },
                ),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("Recent Projects") }
                TextButton(onClick = onAllProjects) { Text("See all") }
            }
            if (projectsState.isBusy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Working…", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (projectsState.projects.isEmpty()) {
            item {
                EmptyState(
                    "No projects yet",
                    "Projects you create or import will appear here. Nothing is pre-filled.",
                )
            }
        } else {
            items(projectsState.projects.take(5), key = { it.id }) { project ->
                ProjectRow(
                    project = project,
                    prefs = prefs,
                    isFavorite = project.id in prefs.favorites(),
                    onClick = { onOpenProject(project) },
                    onToggleFavorite = null,
                    trailing = { Badge(projectTypeLabel(project, prefs)) },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        item {
            SectionTitle("System Status")
            SystemStatusCard(persistedState, prefs)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun ProjectRow(
    project: ProjectEntity,
    prefs: IcsPrefs,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: (() -> Unit)?,
    trailing: @Composable () -> Unit = {},
) {
    IcsCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(IcsColors.LavenderSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    project.name.trim().firstOrNull()?.uppercase() ?: "?",
                    fontWeight = FontWeight.Bold,
                    color = IcsColors.Primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(project.name, fontWeight = FontWeight.SemiBold)
                Text(
                    "${projectTypeLabel(project, prefs)} · ${project.linuxGuestPath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Last opened ${formatDate(project.lastOpenedAtMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onToggleFavorite != null) {
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                        tint = if (isFavorite) Color(0xFFF9A825) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            trailing()
        }
    }
}

@Composable
private fun IcsProjects(
    projectsState: ProjectsUiState,
    prefs: IcsPrefs,
    callbacks: IcsCallbacks,
    onNewProject: () -> Unit,
    onImport: () -> Unit,
    onOpenProject: (ProjectEntity) -> Unit,
    onConfigure: (ProjectEntity) -> Unit,
) {
    var filter by remember { mutableStateOf("All") }
    var favorites by remember { mutableStateOf(prefs.favorites()) }
    var renameTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var exportTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        val target = exportTarget
        if (uri != null && target != null) callbacks.onExportProject(target.id, uri)
        exportTarget = null
    }
    val filtered = projectsState.projects.filter { p ->
        when (filter) {
            "Web" -> projectTypeLabel(p, prefs) == "Web"
            "React Native" -> projectTypeLabel(p, prefs) == "React Native"
            "Other" -> projectTypeLabel(p, prefs) !in listOf("Web", "React Native")
            else -> true
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader("All Projects", "${projectsState.projects.size} project(s) on this device") {
                IconButton(onClick = onImport) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = "Import project")
                }
                IconButton(onClick = onNewProject) {
                    Icon(Icons.Filled.Add, contentDescription = "New project")
                }
            }
            OutlinedTextField(
                value = projectsState.searchQuery,
                onValueChange = callbacks.onSearchQuery,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search projects") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("All", "Web", "React Native", "Other").forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Sorted by ${projectsState.sortOrder.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                var sortOpen by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { sortOpen = true }) { Text("Sort") }
                    DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                        ProjectSortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                onClick = { callbacks.onSortOrder(order); sortOpen = false },
                            )
                        }
                    }
                }
            }
            if (projectsState.isBusy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Working…", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (filtered.isEmpty()) {
            item {
                EmptyState(
                    if (projectsState.projects.isEmpty()) "No projects yet" else "No matches",
                    if (projectsState.projects.isEmpty()) {
                        "Create a Web or React Native project, or import a folder from your device."
                    } else {
                        "No project matches this search/filter."
                    },
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = onNewProject, modifier = Modifier.fillMaxWidth()) { Text("New Project") }
            }
        } else {
            items(filtered, key = { it.id }) { project ->
                var menuOpen by remember(project.id) { mutableStateOf(false) }
                ProjectRow(
                    project = project,
                    prefs = prefs,
                    isFavorite = project.id in favorites,
                    onClick = { onOpenProject(project) },
                    onToggleFavorite = { favorites = prefs.toggleFavorite(project.id) },
                    trailing = {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Project actions")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(text = { Text("Open Workspace") }, onClick = { menuOpen = false; onOpenProject(project) })
                                DropdownMenuItem(text = { Text("Open in Editor") }, onClick = { menuOpen = false; callbacks.onOpenEditor(project) })
                                DropdownMenuItem(text = { Text("Files") }, onClick = { menuOpen = false; callbacks.onOpenFiles(project) })
                                DropdownMenuItem(text = { Text("Project Configuration") }, onClick = { menuOpen = false; onConfigure(project) })
                                DropdownMenuItem(text = { Text("Rename") }, onClick = { menuOpen = false; renameTarget = project })
                                DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menuOpen = false; callbacks.onDuplicateProject(project.id) })
                                DropdownMenuItem(
                                    text = { Text("Export to Folder") },
                                    onClick = { menuOpen = false; exportTarget = project; exportLauncher.launch(null) },
                                )
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; deleteTarget = project })
                            }
                        }
                    },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
        item { Spacer(Modifier.height(20.dp)) }
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename project") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Project name") })
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = { callbacks.onRenameProject(target.id, name.trim()); renameTarget = null },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete \"${target.name}\"?") },
            text = { Text("This deletes the project files from the Linux workspace on this device. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { callbacks.onDeleteProject(target.id); deleteTarget = null }) {
                    Text("Delete", color = IcsColors.Error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun IcsNewProject(
    initialType: IcsProjectType,
    prefs: IcsPrefs,
    callbacks: IcsCallbacks,
    isBusy: Boolean,
    onBack: () -> Unit,
    onCreated: (ProjectEntity) -> Unit,
) {
    var type by remember { mutableStateOf(initialType) }
    var name by remember { mutableStateOf("") }
    var packageId by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("1.0.0") }
    var language by remember { mutableStateOf("JavaScript") }
    val packageValid = packageId.isBlank() ||
        Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$").matches(packageId.trim())
    val versionValid = Regex("^\\d+\\.\\d+\\.\\d+$").matches(version.trim())
    val canCreate = name.trim().length >= 2 && packageValid && versionValid && !isBusy

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader("New Project", "Phase 1: Web, React and React Native", onBack = onBack, backIcon = Icons.AutoMirrored.Filled.ArrowBack)
            SectionTitle("Project type")
            GridRow(
                listOf(
                    { m -> TypeCard(IcsProjectType.REACT_NATIVE, type, m) { type = it } },
                    { m -> TypeCard(IcsProjectType.REACT, type, m) { type = it } },
                ),
            )
            Spacer(Modifier.height(12.dp))
            GridRow(
                listOf(
                    { m -> TypeCard(IcsProjectType.WEB, type, m) { type = it } },
                    { m -> TypeCard(IcsProjectType.EMPTY, type, m) { type = it } },
                ),
            )
            if (type == IcsProjectType.REACT || type == IcsProjectType.REACT_NATIVE) {
                Spacer(Modifier.height(10.dp))
                IcsCard(container = IcsColors.LavenderSoft) {
                    Text(
                        "Honest note: React / React Native scaffolding templates are not included yet. " +
                            "This creates a real Node/JS skeleton (package.json, index.js, README.md) " +
                            "that you can grow, or scaffold fully in the Linux terminal.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            SectionTitle("Template")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TemplateRow("Blank", "Real starter files for the selected type", enabled = true, selected = true)
                TemplateRow("Expo", "Expo managed workflow scaffold", enabled = false, selected = false)
                TemplateRow("Navigation", "React Navigation starter", enabled = false, selected = false)
                TemplateRow("Firebase", "Firebase services starter", enabled = false, selected = false)
                TemplateRow("Starter", "Full app starter kit", enabled = false, selected = false)
            }
            SectionTitle("Details")
            OutlinedTextField(
                value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Project name *") }, singleLine = true,
                supportingText = { Text(if (name.isNotEmpty() && name.trim().length < 2) "At least 2 characters" else "Shown in your project list") },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = packageId, onValueChange = { packageId = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Package ID (metadata)") }, singleLine = true,
                placeholder = { Text("com.example.myapp") },
                isError = !packageValid,
                supportingText = { Text(if (!packageValid) "Use lowercase dot format, e.g. com.example.myapp" else "Saved as project metadata until a build provider is configured") },
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = version, onValueChange = { version = it }, modifier = Modifier.weight(1f),
                    label = { Text("Version") }, singleLine = true, isError = !versionValid,
                    supportingText = { Text(if (!versionValid) "Use x.y.z" else "") },
                )
                OutlinedTextField(
                    value = language, onValueChange = { language = it }, modifier = Modifier.weight(1f),
                    label = { Text("Language") }, singleLine = true,
                )
            }
            Spacer(Modifier.height(18.dp))
            Button(
                enabled = canCreate,
                onClick = {
                    callbacks.onCreateProject(name.trim(), type.template()) { created ->
                        prefs.setMeta(created.slug, "type", type.label)
                        if (packageId.isNotBlank()) prefs.setMeta(created.slug, "package", packageId.trim())
                        prefs.setMeta(created.slug, "version", version.trim())
                        prefs.setMeta(created.slug, "language", language.trim())
                        onCreated(created)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White)
                    Spacer(Modifier.width(8.dp))
                }
                Text("Create Project")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TypeCard(type: IcsProjectType, selected: IcsProjectType, modifier: Modifier, onSelect: (IcsProjectType) -> Unit) {
    val isSelected = type == selected
    IcsCard(
        modifier = modifier,
        onClick = { onSelect(type) },
        container = if (isSelected) IcsColors.LavenderCard else MaterialTheme.colorScheme.surface,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (type) {
                        IcsProjectType.REACT_NATIVE -> Icons.Filled.PhoneAndroid
                        IcsProjectType.REACT -> Icons.Filled.Widgets
                        IcsProjectType.WEB -> Icons.Filled.Language
                        IcsProjectType.EMPTY -> Icons.Filled.Folder
                    },
                    contentDescription = type.label,
                    tint = IcsColors.Primary,
                )
                Spacer(Modifier.weight(1f))
                if (isSelected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = IcsColors.Primary)
            }
            Spacer(Modifier.height(8.dp))
            Text(type.label, fontWeight = FontWeight.SemiBold)
            Text(type.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TemplateRow(title: String, sub: String, enabled: Boolean, selected: Boolean) {
    IcsCard(container = if (selected) IcsColors.LavenderSoft else MaterialTheme.colorScheme.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!enabled) Badge("Coming in a later phase")
        }
    }
}

@Composable
private fun IcsProjectConfig(
    project: ProjectEntity,
    prefs: IcsPrefs,
    persistedState: PersistedInstallState,
    callbacks: IcsCallbacks,
    onBack: () -> Unit,
) {
    var name by remember(project.id) { mutableStateOf(project.name) }
    var packageId by remember(project.id) { mutableStateOf(prefs.meta(project.slug, "package")) }
    var version by remember(project.id) { mutableStateOf(prefs.meta(project.slug, "version").ifBlank { "1.0.0" }) }
    val features = listOf(
        "firebase" to "Firebase",
        "auth" to "Authentication",
        "push" to "Push Notifications",
        "cloud" to "Cloud Storage",
        "location" to "Location",
        "upi" to "UPI Payments",
    )
    var featureState by remember(project.id) {
        mutableStateOf(features.associate { it.first to prefs.feature(project.slug, it.first) })
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader(
                "Project Configuration",
                "${projectTypeLabel(project, prefs)} · ${project.linuxGuestPath}",
                onBack = onBack,
                backIcon = Icons.AutoMirrored.Filled.ArrowBack,
            )
            SectionTitle("Identity (metadata)")
            OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Project name") }, singleLine = true)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = packageId, onValueChange = { packageId = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Package ID") }, singleLine = true, placeholder = { Text("com.example.myapp") })
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = version, onValueChange = { version = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Version") }, singleLine = true)
            Spacer(Modifier.height(12.dp))
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    if (name.trim() != project.name) callbacks.onRenameProject(project.id, name.trim())
                    prefs.setMeta(project.slug, "package", packageId.trim())
                    prefs.setMeta(project.slug, "version", version.trim())
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save Configuration") }
            Text(
                "Package ID and version are stored as local project metadata. They are applied " +
                    "to a real build only when a build provider is configured.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            SectionTitle("Features")
            Text(
                "Toggles record your intent locally. No SDK is added to the project until " +
                    "scaffolding for these features ships in a later phase.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            IcsCard {
                Column {
                    features.forEach { (key, label) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            Switch(
                                checked = featureState[key] == true,
                                onCheckedChange = { v ->
                                    prefs.setFeature(project.slug, key, v)
                                    featureState = featureState + (key to v)
                                },
                            )
                        }
                    }
                }
            }
            SectionTitle("Development setup (real state)")
            IcsCard {
                Column {
                    StatusRow("Editor", "Ready", true)
                    StatusRow(
                        "Linux environment",
                        if (persistedState.linuxInstalled) "Installed" else "Not installed",
                        persistedState.linuxInstalled,
                    )
                    StatusRow("Node / Android SDK", "Not installed on device", false)
                    StatusRow("Build provider", prefs.providerLabel(), false)
                    StatusRow("Created", formatDate(project.createdAtMs), true)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun IcsImport(
    callbacks: IcsCallbacks,
    isBusy: Boolean,
    onBack: () -> Unit,
    onImported: (ProjectEntity) -> Unit,
) {
    var notice by remember { mutableStateOf<String?>(null) }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) callbacks.onImportProject(uri, onImported)
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader("Import Project", "Bring an existing project into Infinity ICS", onBack = onBack, backIcon = Icons.AutoMirrored.Filled.ArrowBack)
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                IcsCard(onClick = { folderLauncher.launch(null) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, contentDescription = null, tint = IcsColors.Primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("From Device Folder", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Pick a folder; its files are copied into the Linux workspace.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Badge("Works now")
                    }
                }
                IcsCard(onClick = {
                    notice = "ZIP import is not wired yet in this layer. Unzip the project on your " +
                        "device and use folder import, or clone/extract it in the Linux environment."
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CloudUpload, contentDescription = null, tint = IcsColors.Primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("From ZIP File", fontWeight = FontWeight.SemiBold)
                            Text("Not wired yet — tap for the honest status.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Badge("Not wired yet")
                    }
                }
                IcsCard(onClick = {
                    notice = "GitHub import is not wired yet in this layer. Use the Git screen or " +
                        "the Linux environment terminal to clone, then import the folder."
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Code, contentDescription = null, tint = IcsColors.Primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("From GitHub", fontWeight = FontWeight.SemiBold)
                            Text("Not wired yet — tap for the honest status.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Badge("Not wired yet")
                    }
                }
            }
            if (isBusy) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Importing…", style = MaterialTheme.typography.bodySmall)
                }
            }
            SectionTitle("Auto-detect")
            IcsCard {
                Text(
                    "After a folder import, Infinity ICS inspects real files (for example " +
                        "index.html for Web, package.json for Node/React projects) in the " +
                        "workspace Checks panel. It does not guess a project type it cannot see.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    notice?.let { text ->
        AlertDialog(
            onDismissRequest = { notice = null },
            title = { Text("Not wired yet") },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { notice = null; callbacks.onNavigate(Routes.LINUX_ENVIRONMENT) }) {
                    Text("Open Linux Environment")
                }
            },
            dismissButton = { TextButton(onClick = { notice = null }) { Text("OK") } },
        )
    }
}
