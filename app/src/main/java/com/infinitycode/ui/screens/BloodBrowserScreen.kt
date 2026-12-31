package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.browser.BloodBrowserAction
import com.infinitycode.browser.BloodBrowserManager
import com.infinitycode.browser.BloodBrowserRunResult
import com.infinitycode.browser.BloodBrowserSpec
import com.infinitycode.browser.BloodBrowserStatus
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Installs, manages OpenCode MCP registration for, and runs Blood Browser
 * (`context-dot-dev/blood-browser` v0.1.14) inside the PRoot Linux environment.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BloodBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val manager = remember { BloodBrowserManager(context) }

    var status by remember { mutableStateOf(BloodBrowserStatus()) }
    var statusLoaded by remember { mutableStateOf(false) }
    val installState by BloodBrowserManager.installState.collectAsStateWithLifecycle()
    val installing = installState.installing
    val logLines = installState.logLines
    var working by remember { mutableStateOf(false) }
    var actionStatusLine by remember { mutableStateOf("") }
    var actionStatusIsError by remember { mutableStateOf(false) }
    val statusLine = actionStatusLine.ifBlank { installState.statusLine }
    val statusIsError = if (actionStatusLine.isNotBlank()) actionStatusIsError else installState.statusIsError

    var selectedAction by remember { mutableStateOf(BloodBrowserAction.MARKDOWN) }
    var urlInput by remember { mutableStateOf("https://example.com") }
    var scriptInput by remember { mutableStateOf("document.title") }
    var screenshotPath by remember { mutableStateOf("screenshots/page.png") }
    var noJs by remember { mutableStateOf(false) }
    var lastRun by remember { mutableStateOf<BloodBrowserRunResult?>(null) }

    fun refresh() {
        scope.launch {
            status = manager.inspectStatus()
            statusLoaded = true
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(installState.completionSeq) {
        if (installState.completionSeq > 0L) {
            actionStatusLine = ""
            refresh()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Blood Browser", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("blood_browser_back")) {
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
                "Lightweight Blood-native headless browser",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "Single ~26 MB Linux binary (no Chromium) written in Blood. Extracts Markdown, HTML, " +
                    "text, links, JS eval results, and screenshots inside your Linux environment, and " +
                    "exposes an optional OpenCode MCP server.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // --- Security notice acknowledgement ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = ErrorRed.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, ErrorRed),
                modifier = Modifier.fillMaxWidth().testTag("blood_browser_ack_card"),
            ) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = status.acknowledged,
                        onCheckedChange = { checked ->
                            manager.setAcknowledged(checked)
                            status = status.copy(acknowledged = checked)
                        },
                        modifier = Modifier.testTag("blood_browser_ack_checkbox"),
                    )
                    Column {
                        Text(
                            text = BloodBrowserSpec.SECURITY_NOTICE,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            if (status.acknowledged) "Acknowledged." else "Tick this before installing or running Blood Browser.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // --- Compatibility / Install card ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        com.infinitycode.ui.motion.infinitySharedBoundsModifier("blood_browser_hero"),
                    ),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Setup (v${BloodBrowserSpec.VERSION})", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    com.infinitycode.ui.motion.SkeletonHandoff(
                        loading = !statusLoaded,
                        skeleton = { com.infinitycode.ui.motion.SkeletonCardPlaceholder(lines = 2) },
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                when {
                                    !status.linuxInstalled -> "Linux environment is not installed yet."
                                    !status.compatibility.supported -> status.compatibility.reason ?: "Unsupported environment."
                                    status.installed -> "Installed: ${status.versionOutput.ifBlank { "v${BloodBrowserSpec.VERSION}" }} (${status.distro.displayName})"
                                    else -> "Not installed yet (${status.distro.displayName}, ~13.7 MB download, SHA-256 verified)."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    status.installed -> SuccessGreen
                                    !status.linuxInstalled || !status.compatibility.supported -> ErrorRed
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.testTag("blood_browser_status_text"),
                            )
                            Text(
                                "Pinned asset: ${BloodBrowserSpec.ARM64_ASSET_NAME} (MIT License). SHA-256 verified before extraction.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = status.acknowledged && status.linuxInstalled && status.compatibility.supported && !installing && !working,
                            onClick = {
                                actionStatusLine = ""
                                actionStatusIsError = false
                                if (!manager.startInstall()) {
                                    actionStatusIsError = false
                                    actionStatusLine = "Blood Browser install is already running."
                                }
                            },
                            modifier = Modifier.testTag("blood_browser_install_button"),
                        ) {
                            if (installing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.size(8.dp))
                            }
                            Text(if (status.installed) "Reinstall" else "Install")
                        }
                        if (status.installed) {
                            OutlinedButton(
                                enabled = !installing && !working,
                                onClick = {
                                    working = true
                                    scope.launch {
                                        val res = manager.uninstall()
                                        working = false
                                        actionStatusIsError = res.isFailure
                                        actionStatusLine = if (res.isSuccess) {
                                            "Blood Browser uninstalled."
                                        } else {
                                            "Uninstall failed: ${res.exceptionOrNull()?.message}"
                                        }
                                        lastRun = null
                                        refresh()
                                    }
                                },
                                modifier = Modifier.testTag("blood_browser_uninstall_button"),
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Uninstall")
                            }
                        }
                    }
                    if (installing && installState.totalBytes > 0L) {
                        val total = installState.totalBytes.coerceAtLeast(1L)
                        val downloaded = installState.downloadedBytes.coerceIn(0L, total)
                        val fraction = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        val pct = (fraction * 100f).toInt()
                        val dlMb = downloaded / (1024.0 * 1024.0)
                        val totalMb = total / (1024.0 * 1024.0)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().testTag("blood_browser_install_progress"),
                            )
                            Text(
                                text = String.format(Locale.US, "Downloading: %.1f / %.1f MB (%d%%)", dlMb, totalMb, pct),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (statusLine.isNotBlank()) {
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusIsError) ErrorRed else SuccessGreen,
                        )
                    }
                }
            }

            // --- OpenCode MCP registration ---
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("OpenCode MCP server", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text(
                            "Registers '${BloodBrowserSpec.MCP_SERVER_NAME}' (${BloodBrowserSpec.GUEST_SYMLINK_PATH} mcp) in opencode.json.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = status.mcpRegistered,
                        enabled = status.installed && !installing && !working,
                        onCheckedChange = { enabled ->
                            working = true
                            scope.launch {
                                val res = manager.setMcpRegistered(enabled)
                                working = false
                                actionStatusIsError = res.isFailure
                                actionStatusLine = res.fold(
                                    onSuccess = { if (enabled) "Blood Browser MCP enabled in OpenCode." else "Blood Browser MCP removed." },
                                    onFailure = { "MCP update failed: ${it.message}" },
                                )
                                refresh()
                            }
                        },
                        modifier = Modifier.testTag("blood_browser_mcp_switch"),
                    )
                }
            }

            // --- Quick runner ---
            if (status.installed) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Quick Run", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BloodBrowserAction.entries.forEach { action ->
                                FilterChip(
                                    selected = selectedAction == action,
                                    onClick = { selectedAction = action },
                                    label = { Text(action.label) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("URL (http:// or https://)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("blood_browser_url_input"),
                        )
                        if (selectedAction == BloodBrowserAction.EVAL) {
                            OutlinedTextField(
                                value = scriptInput,
                                onValueChange = { scriptInput = it },
                                label = { Text("JavaScript expression") },
                                singleLine = false,
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (selectedAction == BloodBrowserAction.SCREENSHOT) {
                            OutlinedTextField(
                                value = screenshotPath,
                                onValueChange = { screenshotPath = it },
                                label = { Text("Output path under /root/workspace") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (selectedAction != BloodBrowserAction.EVAL) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Disable page JavaScript (--no-js)", style = MaterialTheme.typography.bodySmall)
                                Switch(checked = noJs, onCheckedChange = { noJs = it })
                            }
                        }
                        Button(
                            enabled = status.acknowledged && !working && !installing,
                            onClick = {
                                working = true
                                actionStatusLine = ""
                                scope.launch {
                                    val res = manager.runAction(
                                        action = selectedAction,
                                        rawUrl = urlInput,
                                        noJs = noJs,
                                        script = scriptInput,
                                        screenshotRelPath = screenshotPath,
                                    )
                                    working = false
                                    res.fold(
                                        onSuccess = {
                                            lastRun = it
                                            actionStatusIsError = it.exitCode != 0
                                            actionStatusLine = if (it.exitCode == 0) {
                                                "Completed in ${it.elapsedMs} ms."
                                            } else {
                                                "Exited ${it.exitCode} in ${it.elapsedMs} ms."
                                            }
                                        },
                                        onFailure = {
                                            actionStatusIsError = true
                                            actionStatusLine = "Run failed: ${it.message}"
                                        },
                                    )
                                }
                            },
                            modifier = Modifier.testTag("blood_browser_run_button"),
                        ) {
                            if (working) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.size(8.dp))
                            }
                            Text("Run ${selectedAction.label}")
                        }
                    }
                }
            }

            // --- Output viewer ---
            lastRun?.let { run ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Output (exit ${run.exitCode}, ${run.elapsedMs} ms)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            IconButton(
                                onClick = { clipboard.setText(AnnotatedString(run.output)) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy output", modifier = Modifier.size(16.dp))
                            }
                        }
                        if (run.screenshotHostPath != null && run.screenshotSizeBytes > 0L) {
                            Text(
                                "Saved screenshot: ${run.screenshotHostPath} (${run.screenshotSizeBytes} bytes)",
                                style = MaterialTheme.typography.bodySmall,
                                color = SuccessGreen,
                            )
                        }
                        Text(
                            text = run.output.ifBlank { "(no output)" },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }

            if (logLines.isNotEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Install Log", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = logLines.joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }
}
