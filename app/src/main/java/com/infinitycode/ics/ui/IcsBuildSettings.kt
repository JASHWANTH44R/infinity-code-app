package com.infinitycode.ics.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infinitycode.Routes
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.viewmodel.ProjectsUiState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Build Configuration + honest progress/results state.
 * No provider is wired in this layer, so Start Build is disabled with an
 * explanation. Nothing here simulates progress, logs, or artifacts.
 */
@Composable
fun IcsBuild(
    project: ProjectEntity?,
    prefs: IcsPrefs,
    callbacks: IcsCallbacks,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var variant by remember { mutableStateOf(prefs.buildVariant) }
    var artifact by remember { mutableStateOf(prefs.buildArtifact) }
    var providerTick by remember { mutableStateOf(0) }
    val artifacts by produceState(initialValue = emptyList<File>(), providerTick) {
        value = withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "ics-workspace/artifacts")
            if (!dir.isDirectory) emptyList()
            else dir.walkTopDown()
                .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
                .sortedByDescending { it.lastModified() }
                .take(50)
                .toList()
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader(
                "Build APK",
                project?.let { "Project: ${it.name}" } ?: "No active project",
                onBack = onBack,
                backIcon = Icons.AutoMirrored.Filled.ArrowBack,
            )
            IcsCard(container = IcsColors.LavenderSoft) {
                Column {
                    Text("No build provider configured", fontWeight = FontWeight.Bold, color = IcsColors.Error)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Infinity ICS does not compile APKs on this phone. A build needs a " +
                            "configured self-hosted Linux worker (Node + Android SDK + Gradle) " +
                            "or an Expo EAS account. Neither is connected in this build, so " +
                            "there is no build to start, and no progress or logs are simulated.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Current choice: ${prefs.providerLabel()}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            SectionTitle("Build provider choice")
            BuildProviderChoices(prefs) { providerTick++ }
            SectionTitle("Variant")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("debug" to "Debug", "release" to "Release").forEach { (id, label) ->
                    FilterChip(
                        selected = variant == id,
                        onClick = { variant = id; prefs.buildVariant = id },
                        label = { Text(label) },
                    )
                }
            }
            SectionTitle("Artifact")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("apk" to "APK", "aab" to "AAB (Play Store)").forEach { (id, label) ->
                    FilterChip(
                        selected = artifact == id,
                        onClick = { artifact = id; prefs.buildArtifact = id },
                        label = { Text(label) },
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Filled.Build, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Start Build (unavailable)")
            }
            Text(
                "Disabled because no build provider is configured. Variant/artifact choices " +
                    "above are saved locally and will apply once a provider is connected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            SectionTitle("Artifacts on this device")
        }
        if (artifacts.isEmpty()) {
            item {
                EmptyState(
                    "No APK artifacts yet",
                    "Real .apk files found in the app artifacts folder will be listed here with their actual size.",
                )
            }
        } else {
            items(artifacts, key = { it.absolutePath }) { apk ->
                IcsCard {
                    Column {
                        Text(apk.name, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${formatBytes(apk.length())} · ${formatDate(apk.lastModified())}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            apk.absolutePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { callbacks.onNavigate(Routes.LINUX_ENVIRONMENT) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Open Linux Environment") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    IcsCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = title, tint = IcsColors.Primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun IcsSettings(
    sub: String?,
    onSubChange: (String?) -> Unit,
    projectsState: ProjectsUiState,
    persistedState: PersistedInstallState,
    prefs: IcsPrefs,
    themeMode: AppThemeMode,
    onSetThemeMode: (AppThemeMode) -> Unit,
    callbacks: IcsCallbacks,
    activeProject: ProjectEntity?,
) {
    when (sub) {
        null -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                IcsHeader("Settings", "Infinity ICS ${appVersion(LocalContext.current)}")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsRow(Icons.Filled.Palette, "Appearance", "Theme: ${themeMode.label}") { onSubChange("appearance") }
                    SettingsRow(Icons.Filled.Code, "Editor", "Sora editor, font ${persistedState.editorFontSizeSp}sp") { onSubChange("editor") }
                    SettingsRow(Icons.Filled.Build, "Build & Runtime", prefs.providerLabel()) { onSubChange("build") }
                    SettingsRow(Icons.Filled.SmartToy, "AI Provider", "Models and providers") { onSubChange("ai") }
                    SettingsRow(Icons.Filled.Storage, "Storage", "Projects size, free space, cache") { onSubChange("storage") }
                    SettingsRow(Icons.Filled.Info, "About", "Infinity Code Studio") { onSubChange("about") }
                    SettingsRow(Icons.Filled.Settings, "Developer Info", "Your local profile") { onSubChange("developer") }
                    SettingsRow(Icons.Filled.Info, "Open-Source Licenses", "Third-party notices") { onSubChange("licenses") }
                }
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { callbacks.onNavigate(Routes.SPLASH) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Linux setup (first-run install flow)") }
                Spacer(Modifier.height(24.dp))
            }
        }
        else -> SettingsSubScreen(
            sub = sub,
            onBack = { onSubChange(null) },
            projectsState = projectsState,
            persistedState = persistedState,
            prefs = prefs,
            themeMode = themeMode,
            onSetThemeMode = onSetThemeMode,
            callbacks = callbacks,
            activeProject = activeProject,
        )
    }
}

@Composable
private fun SettingsSubScreen(
    sub: String,
    onBack: () -> Unit,
    projectsState: ProjectsUiState,
    persistedState: PersistedInstallState,
    prefs: IcsPrefs,
    themeMode: AppThemeMode,
    onSetThemeMode: (AppThemeMode) -> Unit,
    callbacks: IcsCallbacks,
    activeProject: ProjectEntity?,
) {
    val context = LocalContext.current
    val title = when (sub) {
        "appearance" -> "Appearance"
        "editor" -> "Editor Settings"
        "build" -> "Build & Runtime"
        "ai" -> "AI Provider"
        "storage" -> "Storage"
        "about" -> "About"
        "developer" -> "Developer Info"
        "licenses" -> "Open-Source Licenses"
        else -> "Settings"
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            IcsHeader(title, null, onBack = onBack, backIcon = Icons.AutoMirrored.Filled.ArrowBack)
        }
        item {
            when (sub) {
                "appearance" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppThemeMode.entries.forEach { mode ->
                        IcsCard(
                            onClick = { onSetThemeMode(mode) },
                            container = if (themeMode == mode) IcsColors.LavenderSoft else MaterialTheme.colorScheme.surface,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = themeMode == mode, onClick = { onSetThemeMode(mode) })
                                Column {
                                    Text(mode.label, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        when (mode) {
                                            AppThemeMode.SYSTEM -> "Follow the device theme"
                                            AppThemeMode.LIGHT -> "Light lavender shell"
                                            AppThemeMode.DARK -> "Dark shell (editor is always dark)"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                "editor" -> Column {
                    IcsCard {
                        Column {
                            StatusRow("Editor engine", "Sora Editor", true)
                            StatusRow("Font size", "${persistedState.editorFontSizeSp}sp", true)
                            StatusRow("Terminal font size", "${persistedState.terminalFontSizeSp}sp", true)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (activeProject != null) callbacks.onOpenEditor(activeProject)
                            else callbacks.onNavigate(Routes.EDITOR)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Editor") }
                    Text(
                        "Editor preferences are managed by the existing editor/settings engine.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                "build" -> Column {
                    BuildProviderChoices(prefs)
                    Spacer(Modifier.height(14.dp))
                    SystemStatusCard(persistedState, prefs)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { callbacks.onNavigate(Routes.LINUX_ENVIRONMENT) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Linux Environment") }
                }
                "ai" -> Column {
                    IcsCard {
                        Column {
                            StatusRow(
                                "OpenCode agent",
                                if (persistedState.openCodeInstalled) {
                                    persistedState.openCodeVersion.ifBlank { "Installed" }
                                } else "Not installed",
                                persistedState.openCodeInstalled,
                            )
                            StatusRow(
                                "Default model",
                                listOf(persistedState.defaultCatalogProviderId, persistedState.defaultCatalogModelId)
                                    .filter { it.isNotBlank() }.joinToString("/")
                                    .ifBlank { "Not configured" },
                                persistedState.defaultCatalogModelId.isNotBlank(),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { callbacks.onNavigate(Routes.MODEL_SETTINGS) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open Model Settings")
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = { callbacks.onNavigate(Routes.OPENCODE_HUB) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open OpenCode Hub")
                    }
                }
                "storage" -> StorageSettings(projectsState)
                "about" -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IcsLogo(size = 88.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("Infinity ICS", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Infinity Code Studio", color = IcsColors.Primary, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "A mobile IDE for Web and React Native development. Code on-device in " +
                            "the Sora editor; APK builds run on a configured remote Linux worker " +
                            "or Expo EAS. Phase 1 includes no native Java/Kotlin template.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    IcsCard {
                        Column {
                            StatusRow("Version", appVersion(context), true)
                            StatusRow("Device", deviceSummary(), true)
                            StatusRow("Projects", "${projectsState.projects.size} on this device", true)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { callbacks.onNavigate(Routes.ABOUT) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Engine About Screen")
                    }
                }
                "developer" -> DeveloperInfo(prefs)
                "licenses" -> LicensesList()
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StorageSettings(projectsState: ProjectsUiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }
    val sizes by produceState(initialValue = null as Pair<Long, Long>?, refresh, projectsState.projects) {
        value = withContext(Dispatchers.IO) {
            val projectsBytes = projectsState.projects.sumOf { dirSizeBytes(File(it.hostRootPath)) }
            val cacheBytes = dirSizeBytes(context.cacheDir)
            projectsBytes to cacheBytes
        }
    }
    Column {
        IcsCard {
            Column {
                StatusRow(
                    "Projects total size",
                    sizes?.let { formatBytes(it.first) } ?: "Calculating…",
                    sizes != null,
                )
                StatusRow(
                    "App cache",
                    sizes?.let { formatBytes(it.second) } ?: "Calculating…",
                    sizes != null,
                )
                StatusRow(
                    "Storage free",
                    "${formatBytes(freeSpaceBytes(context.filesDir))} of ${formatBytes(totalSpaceBytes(context.filesDir))}",
                    true,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = !clearing,
            onClick = {
                clearing = true
                scope.launch {
                    val freed = withContext(Dispatchers.IO) {
                        val before = dirSizeBytes(context.cacheDir)
                        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                        before
                    }
                    message = "Cache cleared. Freed approximately ${formatBytes(freed)}."
                    clearing = false
                    refresh++
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (clearing) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Icon(Icons.Filled.Delete, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Clear Cache")
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun DeveloperInfo(prefs: IcsPrefs) {
    var name by remember { mutableStateOf(prefs.dev("name")) }
    var email by remember { mutableStateOf(prefs.dev("email")) }
    var website by remember { mutableStateOf(prefs.dev("website")) }
    var github by remember { mutableStateOf(prefs.dev("github")) }
    var saved by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Stored only on this device. Used as local project metadata; nothing is uploaded.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(value = name, onValueChange = { name = it; saved = false }, modifier = Modifier.fillMaxWidth(), label = { Text("Developer name") }, singleLine = true)
        OutlinedTextField(value = email, onValueChange = { email = it; saved = false }, modifier = Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true)
        OutlinedTextField(value = website, onValueChange = { website = it; saved = false }, modifier = Modifier.fillMaxWidth(), label = { Text("Website") }, singleLine = true)
        OutlinedTextField(value = github, onValueChange = { github = it; saved = false }, modifier = Modifier.fillMaxWidth(), label = { Text("GitHub username") }, singleLine = true)
        Button(
            onClick = {
                prefs.setDev("name", name.trim())
                prefs.setDev("email", email.trim())
                prefs.setDev("website", website.trim())
                prefs.setDev("github", github.trim())
                saved = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (saved) "Saved" else "Save Developer Info") }
    }
}

@Composable
private fun LicensesList() {
    // Accurate summary of THIRD_PARTY_NOTICES.md in the project root.
    val licenses = listOf(
        "Rosemoe Sora Editor" to "LGPL-2.1",
        "Termux terminal-emulator" to "Apache-2.0",
        "AndroidX / Jetpack Compose" to "Apache-2.0",
        "Kotlin & Kotlinx Coroutines" to "Apache-2.0",
        "OkHttp & Okio" to "Apache-2.0",
        "libandroid-shmem (Termux)" to "Apache-2.0",
        "PRoot" to "GPL-2.0-or-later",
        "talloc (libtalloc)" to "LGPL-3.0-or-later",
        "AntiGem (terminal & editor UX)" to "GPL-3.0",
        "OpenCode" to "MIT",
        "Node.js (REA runtime)" to "MIT",
        "XZ for Java" to "Public Domain",
        "Ubuntu / Debian / Alpine (downloaded at runtime)" to "Their respective upstream licenses",
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Infinity ICS is built on the Infinity Code engine. Full notices are in " +
                "THIRD_PARTY_NOTICES.md in the project source.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        licenses.forEach { (name, license) ->
            IcsCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Badge(license)
                }
            }
        }
    }
}
