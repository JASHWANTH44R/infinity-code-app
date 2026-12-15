package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.analysis.AnalysisToolCatalog
import com.infinitycode.analysis.AnalysisToolManager
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Optional setup screen for the pinned static analysis tools (JADX, apktool,
 * binutils) inside the Linux environment and requires a one-time acknowledgement that the user
 * may only analyze apps/files they own or are authorized to analyze.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalysisToolsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefsRepo = remember { InstallPreferencesRepository(context) }
    val prefs by prefsRepo.stateFlow.collectAsStateWithLifecycle(initialValue = PersistedInstallState())
    val scope = rememberCoroutineScope()
    val manager = remember { AnalysisToolManager(context) }

    var installing by remember { mutableStateOf(false) }
    var statusLine by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    val logFlow = remember { MutableStateFlow<List<String>>(emptyList()) }
    val logLines by logFlow.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Android Analysis Tools", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("analysis_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Static APK & binary analysis",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "Installs open-source, read-only tools (JADX, apktool, binutils) inside your Linux " +
                    "environment and exposes them to the connected agent as local MCP tools. They only " +
                    "read a file already inside your workspace — they never run, install, modify or " +
                    "repackage the analyzed app.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // --- Required acknowledgement (once per install) ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = ErrorRed.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, ErrorRed),
                modifier = Modifier.fillMaxWidth().testTag("analysis_acknowledge_card"),
            ) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = prefs.analysisAcknowledged,
                        onCheckedChange = { checked ->
                            scope.launch { prefsRepo.setAnalysisAcknowledged(checked) }
                        },
                        modifier = Modifier.testTag("analysis_acknowledge_checkbox"),
                    )
                    Column {
                        Text(
                            text = AnalysisToolCatalog.ACK_NOTICE,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            if (prefs.analysisAcknowledged) {
                                "Acknowledged."
                            } else {
                                "You must tick this before the tools can be installed or used."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // --- Install / status ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Setup", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text(
                        when {
                            prefs.analysisToolsInstalled -> "Installed: ${prefs.analysisInstallSummary.ifBlank { "ready" }}"
                            else -> "Not installed yet."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (prefs.analysisToolsInstalled) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Installs: Java (JRE) + binutils via the guest package manager, then JADX " +
                            "${AnalysisToolManager.JADX_VERSION} and apktool ${AnalysisToolManager.APKTOOL_VERSION} " +
                            "(pinned, SHA-256 verified). ~250 MB downloaded; 5–15 min.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        enabled = prefs.analysisAcknowledged && !installing,
                        onClick = {
                            installing = true
                            statusLine = ""
                            logFlow.value = emptyList()
                            scope.launch {
                                val result = manager.install { line ->
                                    logFlow.update { (it + line).takeLast(200) }
                                }
                                installing = false
                                statusIsError = result.isFailure
                                statusLine = result.getOrElse { "Failed: ${it.message}" }
                            }
                        },
                        modifier = Modifier.testTag("analysis_install_button"),
                    ) {
                        if (installing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.size(8.dp))
                        }
                        Text(if (prefs.analysisToolsInstalled) "Reinstall / Repair" else "Install tools")
                    }
                    if (statusLine.isNotBlank()) {
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusIsError) ErrorRed else SuccessGreen,
                            modifier = Modifier.testTag("analysis_status_line"),
                        )
                    }
                }
            }

            if (logLines.isNotEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Install log", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            logLines.joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // --- Tools the agent gets ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Agent tools (local MCP)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text("analysis_decompile_java — JADX Java/Kotlin decompilation → source tree path.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("analysis_read_manifest — apktool manifest/resources → permissions & components.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("analysis_inspect_native_lib — objdump/readelf info for a .so library.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Inputs are confined to your Linux workspace; nothing is executed or modified.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
