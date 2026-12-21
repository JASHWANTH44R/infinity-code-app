package com.infinitycode.ics.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.infinitycode.Routes
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.viewmodel.ProjectsUiState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class WorkspacePanel(val label: String) {
    PREVIEW("Preview"), EXPLORER("Explorer"), SEARCH("Search"), PROJECTS("Projects"),
    GIT("Git"), TERMINAL("Terminal"), BUILDS("Builds"), AI("AI Assist"),
    TOOLS("Tools"), SETTINGS("Settings"),
}

private fun panelIcon(panel: WorkspacePanel): ImageVector = when (panel) {
    WorkspacePanel.PREVIEW -> Icons.Filled.Visibility
    WorkspacePanel.EXPLORER -> Icons.Filled.FolderOpen
    WorkspacePanel.SEARCH -> Icons.Filled.Search
    WorkspacePanel.PROJECTS -> Icons.Filled.Folder
    WorkspacePanel.GIT -> Icons.Filled.AccountTree
    WorkspacePanel.TERMINAL -> Icons.Filled.Terminal
    WorkspacePanel.BUILDS -> Icons.Filled.Build
    WorkspacePanel.AI -> Icons.Filled.SmartToy
    WorkspacePanel.TOOLS -> Icons.Filled.Handyman
    WorkspacePanel.SETTINGS -> Icons.Filled.Settings
}

@Composable
fun IcsWorkspace(
    project: ProjectEntity,
    projects: List<ProjectEntity>,
    prefs: IcsPrefs,
    persistedState: PersistedInstallState,
    callbacks: IcsCallbacks,
    panel: WorkspacePanel,
    onPanelChange: (WorkspacePanel) -> Unit,
    onBack: () -> Unit,
    onOpenBuild: () -> Unit,
    onConfigure: () -> Unit,
    onSwitchProject: (ProjectEntity) -> Unit,
) {
    // Dark editor-workspace shell, matching the design's dark panels.
    Surface(color = IcsColors.EditorBg, contentColor = Color(0xFFE6E0E9), modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            // Left rail
            Column(
                Modifier.width(72.dp).fillMaxHeight().background(IcsColors.EditorSurface)
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Home", tint = Color.White)
                }
                IcsLogo(size = 34.dp)
                Spacer(Modifier.height(8.dp))
                RailItem(Icons.Filled.Code, "Editor", false) { callbacks.onOpenEditor(project) }
                WorkspacePanel.entries.forEach { p ->
                    RailItem(panelIcon(p), p.label, panel == p) {
                        when (p) {
                            WorkspacePanel.GIT -> callbacks.onNavigate(Routes.GIT)
                            WorkspacePanel.TERMINAL -> callbacks.onNavigate(Routes.HOME)
                            WorkspacePanel.EXPLORER -> callbacks.onOpenFiles(project)
                            else -> onPanelChange(p)
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // Workspace header
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(project.name, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            "${projectTypeLabel(project, prefs)} · ${project.linuxGuestPath}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCAC4D0),
                        )
                    }
                    Badge(panel.label, container = IcsColors.EditorSurface, content = IcsColors.EditorAccent)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (panel) {
                        WorkspacePanel.PREVIEW -> PreviewPanel(project, callbacks)
                        WorkspacePanel.SEARCH -> SearchPanel(project, callbacks)
                        WorkspacePanel.PROJECTS -> WorkspaceProjectsPanel(project, projects, prefs, onSwitchProject, callbacks)
                        WorkspacePanel.BUILDS -> BuildsPanel(project, prefs, onOpenBuild)
                        WorkspacePanel.AI -> AiPanel(project, callbacks)
                        WorkspacePanel.TOOLS -> ToolsPanel(callbacks, project)
                        WorkspacePanel.SETTINGS -> WorkspaceSettingsPanel(project, prefs, persistedState, callbacks, onConfigure, onOpenBuild)
                        // Explorer/Git/Terminal navigate to real screens; if we land here, say so.
                        WorkspacePanel.EXPLORER, WorkspacePanel.GIT, WorkspacePanel.TERMINAL -> {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    "Use the rail to open the real ${panel.label} screen.",
                                    color = Color(0xFFCAC4D0),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) Color(0xFF2A2338) else Color.Transparent)
            .clickable { onClick() }
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (selected) IcsColors.EditorAccent else Color(0xFFCAC4D0),
            modifier = Modifier.size(22.dp),
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) IcsColors.EditorAccent else Color(0xFFCAC4D0),
        )
    }
}

@Composable
private fun DarkCard(content: @Composable () -> Unit) {
    Surface(
        color = IcsColors.EditorSurface,
        contentColor = Color(0xFFE6E0E9),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) { Box(Modifier.padding(16.dp)) { content() } }
}

@Composable
private fun PreviewPanel(project: ProjectEntity, callbacks: IcsCallbacks) {
    val indexFile = remember(project.hostRootPath) { File(project.hostRootPath, "index.html") }
    var reloadKey by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Live Preview", fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            if (indexFile.isFile) {
                TextButton(onClick = { reloadKey++ }) { Text("Reload", color = IcsColors.EditorAccent) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (indexFile.isFile) {
            Text(
                "Loading real file: ${indexFile.absolutePath}",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFCAC4D0),
            )
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.weight(1f).fillMaxWidth()) {
                androidx.compose.runtime.key(reloadKey) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewClient = WebViewClient()
                            settings.javaScriptEnabled = true
                            settings.allowFileAccess = true
                            settings.domStorageEnabled = true
                            loadUrl("file://${indexFile.absolutePath}")
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                }
            }
        } else {
            DarkCard {
                Column {
                    Text("No preview available", fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "No index.html was found in this project, so there is nothing real to preview. " +
                            "Web projects preview their index.html here. React Native apps preview by " +
                            "connecting to a running Metro/Expo dev server, which is not wired in this " +
                            "layer — run it in the Linux terminal and open the dev URL when available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCAC4D0),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { callbacks.onOpenEditor(project) }) { Text("Open Editor") }
                        OutlinedButton(onClick = { callbacks.onNavigate(Routes.HOME) }) {
                            Text("Open Terminal", color = IcsColors.EditorAccent)
                        }
                    }
                }
            }
        }
    }
}

private data class SearchHit(val relativePath: String, val line: Int, val text: String)

@Composable
private fun SearchPanel(project: ProjectEntity, callbacks: IcsCallbacks) {
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    val hits by produceState<List<SearchHit>?>(initialValue = null, submitted, project.hostRootPath) {
        if (submitted.isBlank()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val root = File(project.hostRootPath)
            val results = mutableListOf<SearchHit>()
            if (root.isDirectory) {
                var filesSeen = 0
                root.walkTopDown()
                    .onEnter { dir -> dir.name !in setOf("node_modules", ".git", "build", ".gradle") }
                    .forEach { file ->
                        if (results.size >= 200 || filesSeen >= 2000) return@forEach
                        if (!file.isFile || file.length() > 512 * 1024) return@forEach
                        filesSeen++
                        runCatching {
                            file.readLines().forEachIndexed { idx, line ->
                                if (results.size < 200 && line.contains(submitted, ignoreCase = true)) {
                                    results.add(
                                        SearchHit(
                                            file.relativeTo(root).path,
                                            idx + 1,
                                            line.trim().take(160),
                                        ),
                                    )
                                }
                            }
                        }
                    }
            }
            results
        }
    }
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Text("Search in Project", fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search text…", color = Color(0xFF938F99)) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = IcsColors.EditorAccent,
                    unfocusedBorderColor = Color(0xFF49454F),
                ),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { submitted = query.trim() }, enabled = query.isNotBlank()) { Text("Search") }
        }
        Spacer(Modifier.height(10.dp))
        when {
            submitted.isBlank() -> Text(
                "Real text search across this project's files (node_modules and .git are skipped, results capped).",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFCAC4D0),
            )
            hits == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = IcsColors.EditorAccent)
                Spacer(Modifier.width(8.dp))
                Text("Searching…", color = Color(0xFFCAC4D0))
            }
            hits!!.isEmpty() -> Text(
                "No matches for \"$submitted\" in this project.",
                color = Color(0xFFCAC4D0),
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        "${hits!!.size} match(es). Tap a result to open the editor.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCAC4D0),
                    )
                }
                items(hits!!) { hit ->
                    DarkCard {
                        Column(Modifier.clickable { callbacks.onOpenEditor(project) }) {
                            Text(
                                "${hit.relativePath}:${hit.line}",
                                fontWeight = FontWeight.SemiBold,
                                color = IcsColors.EditorAccent,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                hit.text,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE6E0E9),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceProjectsPanel(
    current: ProjectEntity,
    projects: List<ProjectEntity>,
    prefs: IcsPrefs,
    onSwitchProject: (ProjectEntity) -> Unit,
    callbacks: IcsCallbacks,
) {
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Switch Project", fontWeight = FontWeight.Bold, color = Color.White) }
        if (projects.isEmpty()) {
            item { Text("No projects on this device yet.", color = Color(0xFFCAC4D0)) }
        }
        items(projects, key = { it.id }) { p ->
            DarkCard {
                Row(
                    Modifier.clickable { onSwitchProject(p) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(
                            "${projectTypeLabel(p, prefs)} · ${p.linuxGuestPath}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCAC4D0),
                        )
                    }
                    if (p.id == current.id) Badge("Active", container = Color(0xFF2A2338), content = IcsColors.EditorAccent)
                }
            }
        }
        item {
            OutlinedButton(onClick = { callbacks.onOpenFiles(current) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open Files", color = IcsColors.EditorAccent)
            }
        }
    }
}

/** Real local file checks for the Builds/Output panel. No invented errors. */
private fun projectChecks(project: ProjectEntity): List<Triple<String, String, Boolean?>> {
    val root = File(project.hostRootPath)
    val checks = mutableListOf<Triple<String, String, Boolean?>>()
    checks.add(Triple("Project folder", if (root.isDirectory) "Exists" else "Missing on disk", root.isDirectory))
    val pkg = File(root, "package.json")
    if (pkg.isFile) {
        val parsed = runCatching { JSONObject(pkg.readText()) }.getOrNull()
        if (parsed != null) {
            val name = parsed.optString("name", "(no name field)")
            val scripts = parsed.optJSONObject("scripts")?.length() ?: 0
            checks.add(Triple("package.json", "Valid JSON · name=$name · $scripts script(s)", true))
        } else {
            checks.add(Triple("package.json", "Exists but is not valid JSON", false))
        }
    } else {
        checks.add(Triple("package.json", "Not present", null))
    }
    checks.add(
        Triple(
            "index.html",
            if (File(root, "index.html").isFile) "Present (preview available)" else "Not present",
            if (File(root, "index.html").isFile) true else null,
        ),
    )
    checks.add(
        Triple(
            "app.json / app.config",
            if (File(root, "app.json").isFile || File(root, "app.config.js").isFile) "Present" else "Not present",
            if (File(root, "app.json").isFile || File(root, "app.config.js").isFile) true else null,
        ),
    )
    checks.add(
        Triple(
            "node_modules",
            if (File(root, "node_modules").isDirectory) "Present" else "Not installed",
            if (File(root, "node_modules").isDirectory) true else null,
        ),
    )
    checks.add(
        Triple(
            "Git repository",
            if (File(root, ".git").exists()) "Present" else "Not a git repository",
            if (File(root, ".git").exists()) true else null,
        ),
    )
    return checks
}

@Composable
private fun BuildsPanel(project: ProjectEntity, prefs: IcsPrefs, onOpenBuild: () -> Unit) {
    val checks by produceState(initialValue = emptyList<Triple<String, String, Boolean?>>(), project.hostRootPath) {
        value = withContext(Dispatchers.IO) { projectChecks(project) }
    }
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Builds / Output", fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(10.dp))
            DarkCard {
                Column {
                    Text("No build provider configured", fontWeight = FontWeight.Bold, color = Color(0xFFF2B8B5))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "APK builds run on a self-hosted Linux worker or Expo EAS. Neither is " +
                            "connected in this build, so no build can start and no progress or " +
                            "logs are simulated. Provider choice: ${prefs.providerLabel()}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCAC4D0),
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onOpenBuild) { Text("Build Configuration") }
                }
            }
        }
        item {
            Text("Project checks (real local files)", fontWeight = FontWeight.SemiBold, color = Color.White)
            Spacer(Modifier.height(8.dp))
            DarkCard {
                Column {
                    if (checks.isEmpty()) {
                        Text("Checking files…", color = Color(0xFFCAC4D0), style = MaterialTheme.typography.bodySmall)
                    } else {
                        checks.forEach { (label, value, ok) ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusDot(ok)
                                Spacer(Modifier.width(10.dp))
                                Text(label, Modifier.weight(1f), color = Color(0xFFE6E0E9), style = MaterialTheme.typography.bodyMedium)
                                Text(value, color = Color(0xFFCAC4D0), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiPanel(project: ProjectEntity, callbacks: IcsCallbacks) {
    var mode by remember { mutableStateOf("Chat") }
    var prompt by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        Text("AI Assistant", fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text(
            "Sends a real message to the AI workspace chat for \"${project.name}\" and opens it. " +
                "Requires the Linux/OpenCode environment and a configured model.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFCAC4D0),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Chat", "Code", "Explain", "Fix", "Generate").forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { mode = m },
                    label = { Text(m) },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = Color(0xFFE6E0E9),
                        selectedContainerColor = Color(0xFF4F378B),
                        selectedLabelColor = Color.White,
                    ),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            modifier = Modifier.fillMaxWidth().height(140.dp),
            placeholder = { Text("Describe what you want…", color = Color(0xFF938F99)) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = IcsColors.EditorAccent,
                unfocusedBorderColor = Color(0xFF49454F),
            ),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = prompt.isNotBlank(),
            onClick = {
                val prefix = when (mode) {
                    "Code" -> "Write code for this project (${project.name}, ${project.linuxGuestPath}): "
                    "Explain" -> "Explain this in the context of project ${project.name}: "
                    "Fix" -> "Find and fix this problem in project ${project.name} (${project.linuxGuestPath}): "
                    "Generate" -> "Generate this for project ${project.name} (${project.linuxGuestPath}): "
                    else -> ""
                }
                callbacks.onSendAiPrompt(prefix + prompt.trim())
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Send to AI Workspace")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { callbacks.onNavigate(Routes.HOME) }, modifier = Modifier.fillMaxWidth()) {
            Text("Open AI Workspace Chat", color = IcsColors.EditorAccent)
        }
    }
}

@Composable
internal fun ToolsGrid(callbacks: IcsCallbacks, project: ProjectEntity?) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GridRow(
            listOf(
                { m -> ActionTile(Icons.Filled.FolderOpen, "File Manager", "Browse project files", {
                    if (project != null) callbacks.onOpenFiles(project) else callbacks.onNavigate(Routes.FILE_MANAGER)
                }, m) },
                { m -> ActionTile(Icons.Filled.AccountTree, "Git", "Source control", { callbacks.onNavigate(Routes.GIT) }, m) },
            ),
        )
        GridRow(
            listOf(
                { m -> ActionTile(Icons.Filled.Terminal, "Linux Environment", "Terminal & runtime", { callbacks.onNavigate(Routes.LINUX_ENVIRONMENT) }, m) },
                { m -> ActionTile(Icons.Filled.BugReport, "Diagnostics", "Real system checks", { callbacks.onNavigate(Routes.DIAGNOSTICS) }, m) },
            ),
        )
        GridRow(
            listOf(
                { m -> ActionTile(Icons.Filled.SmartToy, "OpenCode Hub", "AI agent tools", { callbacks.onNavigate(Routes.OPENCODE_HUB) }, m) },
                { m -> ActionTile(Icons.Filled.Tune, "Model Settings", "AI models", { callbacks.onNavigate(Routes.MODEL_SETTINGS) }, m) },
            ),
        )
        GridRow(
            listOf(
                { m -> ActionTile(Icons.Filled.Extension, "MCP Servers", "Tool servers", { callbacks.onNavigate(Routes.MCP_SERVERS) }, m) },
                { m -> ActionTile(Icons.Filled.Extension, "Plugins", "Installed plugins", { callbacks.onNavigate(Routes.PLUGIN_MANAGER) }, m) },
            ),
        )
    }
}

@Composable
private fun ToolsPanel(callbacks: IcsCallbacks, project: ProjectEntity) {
    LazyColumn(Modifier.fillMaxSize().padding(14.dp)) {
        item {
            Text("Tools", fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(12.dp))
            ToolsGrid(callbacks, project)
        }
    }
}

@Composable
fun IcsTools(callbacks: IcsCallbacks, onBack: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader("Tools", "Real engine screens", onBack = onBack, backIcon = Icons.AutoMirrored.Filled.ArrowBack)
            ToolsGrid(callbacks, null)
            Spacer(Modifier.height(14.dp))
            OutlinedButton(onClick = { callbacks.onNavigate(Routes.SPLASH) }, modifier = Modifier.fillMaxWidth()) {
                Text("Linux setup (first-run install flow)")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun WorkspaceSettingsPanel(
    project: ProjectEntity,
    prefs: IcsPrefs,
    persistedState: PersistedInstallState,
    callbacks: IcsCallbacks,
    onConfigure: () -> Unit,
    onOpenBuild: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Workspace Settings", fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(12.dp))
            DarkCard {
                Column {
                    Text(project.name, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(
                        "${projectTypeLabel(project, prefs)} · ${project.linuxGuestPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCAC4D0),
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onConfigure, modifier = Modifier.fillMaxWidth()) { Text("Project Configuration") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenBuild, modifier = Modifier.fillMaxWidth()) {
                        Text("Build Configuration", color = IcsColors.EditorAccent)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { callbacks.onNavigate(Routes.MODEL_SETTINGS) }, modifier = Modifier.fillMaxWidth()) {
                        Text("AI Model Settings", color = IcsColors.EditorAccent)
                    }
                }
            }
        }
        item {
            DarkCard {
                Column {
                    Text("Runtime (real state)", fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Linux: ${if (persistedState.linuxInstalled) "installed" else "not installed"} · " +
                            "Build provider: ${prefs.providerLabel()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCAC4D0),
                    )
                }
            }
        }
    }
}
