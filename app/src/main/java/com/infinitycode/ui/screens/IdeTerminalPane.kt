package com.infinitycode.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.infinitycode.R
import com.infinitycode.terminal.LocalDevServerDetector
import com.infinitycode.terminal.TerminalTabState
import com.infinitycode.terminal.emulator.TermuxEmulatorBridge
import com.infinitycode.terminal.keys.ExtraKey
import com.infinitycode.terminal.keys.ExtraKeysModel
import com.infinitycode.terminal.keys.ExtraKeysRejection
import com.infinitycode.terminal.keys.ExtraKeysResult
import com.infinitycode.terminal.keys.TerminalExtraKeysStore
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import com.infinitycode.terminal.emulator.TermuxBridgeSessionAdapter
import com.infinitycode.terminal.emulator.TermuxBridgeViewClient
import com.termux.view.TerminalView
import com.infinitycode.ui.theme.LocalTerminalPalette
import com.infinitycode.viewmodel.TerminalUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Terminal UI: our own PRoot PTY (via [TerminalUiState]) rendered by the Termux emulator and
 * renderer, with a sessions drawer, extra keys and full-screen app support.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdeTerminalPane(
    state: TerminalUiState,
    emulatorFor: (String?) -> TermuxEmulatorBridge?,
    onEnsureTab: () -> Unit,
    onNewTab: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onRenameTab: (String, String) -> Unit,
    onSendRawBytes: (ByteArray) -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onKill: () -> Unit,
    onRestart: () -> Unit,
    fontSizeSp: Float = 12f,
    modifier: Modifier = Modifier,
    onOpenLink: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val palette = LocalTerminalPalette.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val extraKeysStore = remember { TerminalExtraKeysStore(context) }
    val terminalView = remember { mutableStateOf<TerminalView?>(null) }
    val sessionAdapters = remember { mutableMapOf<TermuxEmulatorBridge, TermuxBridgeSessionAdapter>() }
    val latestCtrl by rememberUpdatedState(state.ctrlSticky)
    val latestAlt by rememberUpdatedState(state.altSticky)
    val density = LocalDensity.current

    var extraKeys by remember { mutableStateOf(extraKeysStore.load()) }
    var showExtraKeysEditor by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<TerminalTabState?>(null) }
    var overflowOpen by remember { mutableStateOf(false) }
    var hasSelection by remember { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }
    var commandInput by remember { mutableStateOf("") }
    var dismissedServerUrl by remember { mutableStateOf<String?>(null) }

    val activeTab = state.activeTab
    val activeBridge = emulatorFor(state.activeTabId)
    val openTabIds = state.tabs.map { it.id }
    LaunchedEffect(openTabIds) {
        val activeBridges = openTabIds.mapNotNull { emulatorFor(it) }.toSet()
        sessionAdapters.keys.retainAll { it in activeBridges }
    }
    val bridgeRevision = activeBridge?.revision?.collectAsStateWithLifecycle(0L)?.value ?: 0L
    val clampedFontSp = fontSizeSp.coerceIn(9f, 20f)
    var detectedServerUrl by remember(activeTab?.id) { mutableStateOf<String?>(null) }
    val exitCode = activeTab?.exitCode
    val statusText = when {
        exitCode != null -> stringResource(R.string.terminal_exit_code, exitCode)
        activeTab?.usingAlternateScreen == true -> stringResource(R.string.terminal_alt_screen)
        activeTab?.isRunning == true -> stringResource(R.string.terminal_running)
        else -> stringResource(R.string.terminal_stopped)
    }

    LaunchedEffect(Unit) { onEnsureTab() }
    LaunchedEffect(activeTab?.id) { hasSelection = false }
    LaunchedEffect(bridgeRevision) { terminalView.value?.invalidate() }
    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1_400L)
            copiedFeedback = false
        }
    }

    // Scan at most once a second so heavy terminal output never stalls the UI thread.
    LaunchedEffect(activeBridge, activeTab?.id) {
        dismissedServerUrl = null
        val bridge = activeBridge ?: return@LaunchedEffect
        while (true) {
            delay(1_000)
            val lines = bridge.transcriptText().lines().takeLast(120)
            detectedServerUrl = LocalDevServerDetector.detectLatestLocalUrl(lines)?.url
        }
    }

    fun copySelection() {
        val view = terminalView.value ?: return
        val text = view.getSelectedText().orEmpty()
        if (text.isNotEmpty()) {
            clipboard.setText(AnnotatedString(text))
            copiedFeedback = true
            Toast.makeText(context, R.string.terminal_copied, Toast.LENGTH_SHORT).show()
        }
        view.stopTextSelectionMode()
        hasSelection = false
    }

    fun paste() {
        val text = clipboard.getText()?.text.orEmpty()
        if (text.isNotEmpty()) onSendRawBytes(text.toByteArray(Charsets.UTF_8))
    }

    fun sendExtraKey(spec: ExtraKey) {
        val normalized = ExtraKeysModel.normalize(spec.key)
        when (normalized) {
            ExtraKeysModel.CTRL -> onToggleCtrl()
            ExtraKeysModel.ALT -> onToggleAlt()
            else -> ExtraKeysModel.sequenceOf(normalized)?.let { sequence ->
                onSendRawBytes(sequence.toByteArray(Charsets.UTF_8))
                if (normalized == "CTRL+C") {
                    Toast.makeText(context, R.string.terminal_ctrl_c_sent, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Mirrors the classic command field: sticky Ctrl/Alt chords apply to a single character. */
    fun sendCommandInput(rawText: String, appendNewline: Boolean) {
        val ctrl = state.ctrlSticky
        val alt = state.altSticky
        if (ctrl && rawText.length == 1) {
            val ch = rawText[0].uppercaseChar()
            if (ch in '@'..'_' || ch in 'A'..'Z') {
                val ctrlByte = (ch.code and 0x1F).toByte()
                onSendRawBytes(if (alt) byteArrayOf(0x1B, ctrlByte) else byteArrayOf(ctrlByte))
                if (ctrl) onToggleCtrl()
                if (alt) onToggleAlt()
                return
            }
        }
        val payload = buildString {
            if (alt) append('\u001b')
            append(rawText)
            if (appendNewline) append('\r')
        }
        onSendRawBytes(payload.toByteArray(Charsets.UTF_8))
        if (ctrl) onToggleCtrl()
        if (alt) onToggleAlt()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null)
                    Text(
                        text = stringResource(R.string.terminal_sessions),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            onNewTab()
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.terminal_new_session))
                    }
                }
                HorizontalDivider()
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(state.tabs, key = { it.id }) { tab ->
                        NavigationDrawerItem(
                            label = {
                                Column {
                                    Text(
                                        text = tab.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = buildString {
                                            append(if (tab.isRunning) stringResource(R.string.terminal_running) else stringResource(R.string.terminal_stopped))
                                            if (tab.workingDir.isNotBlank()) {
                                                append(" · ")
                                                append(tab.workingDir)
                                            }
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            selected = tab.id == state.activeTabId,
                            badge = {
                                IconButton(
                                    onClick = { onCloseTab(tab.id) },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.terminal_close_tab),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            onClick = {
                                onSelectTab(tab.id)
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                        )
                    }
                }
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.terminal_sessions_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        },
    ) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = Color(palette.background),
            contentColor = Color(palette.foreground),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
            ) {
                // Title bar
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(palette.surface),
                    contentColor = Color(palette.foreground),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { scope.launch { drawerState.open() } },
                            modifier = Modifier.size(44.dp),
                        ) {
                            // Distinct from the app drawer's hamburger above: this opens the sessions list.
                            Icon(
                                Icons.Rounded.List,
                                contentDescription = stringResource(R.string.terminal_sessions),
                                tint = Color(palette.foreground),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = if (activeTab?.isRunning == true) Color(palette.success) else Color(palette.error),
                                    shape = RoundedCornerShape(4.dp),
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeTab?.title ?: stringResource(R.string.terminal_open_shell),
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(palette.foreground),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(
                                    activeTab?.workingDir?.takeIf { it.isNotBlank() },
                                    activeTab?.let { "${it.shellName} · ${it.packageManager} · ${it.ptyMode} · ${it.cols}×${it.rows}" },
                                    statusText,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (activeTab?.exitCode != null && activeTab.exitCode != 0) {
                                    Color(palette.error)
                                } else if (activeTab?.isRunning == true) {
                                    Color(palette.success)
                                } else {
                                    Color(palette.muted)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = onNewTab,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.terminal_new_tab_desc),
                                tint = Color(palette.foreground),
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { overflowOpen = true },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.terminal_more_actions),
                                    tint = Color(palette.foreground),
                                )
                            }
                    DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_rename_session)) },
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                activeTab?.let { renameTarget = it }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_extra_keys)) },
                            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                showExtraKeysEditor = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_copy_output)) },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                val text = activeBridge?.transcriptText().orEmpty()
                                if (text.isNotEmpty()) {
                                    clipboard.setText(AnnotatedString(text))
                                    Toast.makeText(context, R.string.terminal_copied, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_clear)) },
                            leadingIcon = { Icon(Icons.Rounded.ClearAll, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                onClear()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_restart)) },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                onRestart()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.terminal_kill)) },
                            leadingIcon = { Icon(Icons.Rounded.StopCircle, contentDescription = null) },
                            onClick = {
                                overflowOpen = false
                                onKill()
                            },
                        )
                    }
                }
            }
            }

            activeTab?.errorBanner?.let { banner ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // The classic pane detected a local dev server URL and offered to open it; keep that.
            val serverUrl = detectedServerUrl
            if (serverUrl != null && serverUrl != dismissedServerUrl) {
                Surface(
                    color = Color(palette.surface),
                    border = BorderStroke(1.dp, Color(palette.accent).copy(alpha = 0.65f)),
                    shape = MaterialTheme.shapes.extraSmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Public,
                            contentDescription = null,
                            tint = Color(palette.accent),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.terminal_server_on, serverUrl),
                            color = Color(palette.foreground),
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onOpenLink(serverUrl) }) {
                            Text(
                                stringResource(R.string.terminal_open_in_browser),
                                color = Color(palette.accent),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        IconButton(
                            onClick = { dismissedServerUrl = serverUrl },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.terminal_dismiss_server),
                                tint = Color(palette.muted),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                AndroidView(
                    factory = { ctx ->
                        TerminalView(ctx, null).also { view ->
                            terminalView.value = view
                            view.setTerminalViewClient(
                                TermuxBridgeViewClient(
                                    viewRef = { terminalView.value },
                                    readControl = { latestCtrl },
                                    readAlt = { latestAlt },
                                    onCopyModeChanged = { hasSelection = it },
                                    onSingleTapUp = {
                                        view.requestFocus()
                                        val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                            as? android.view.inputmethod.InputMethodManager
                                        imm?.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                                    },
                                ),
                            )
                        }
                    },
                    update = { view ->
                        terminalView.value = view
                        val fontSizePx = with(density) { clampedFontSp.sp.toPx() }
                        activeBridge?.let { bridge ->
                            val adapter = sessionAdapters.getOrPut(bridge) { TermuxBridgeSessionAdapter(bridge) }
                            adapter.cellWidthPx = (fontSizePx * 0.6f).toInt().coerceAtLeast(1)
                            adapter.cellHeightPx = (fontSizePx * 1.3f).toInt().coerceAtLeast(1)
                            if (view.getCurrentSession() !== adapter) view.attachSession(adapter)
                            bridge.applyPalette(
                                ansi = palette.ansi,
                                foreground = palette.foreground,
                                background = palette.background,
                                cursor = palette.cursor,
                            )
                        }
                        view.setTextSize(fontSizePx.toInt())
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (hasSelection) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(onClick = { copySelection() }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.terminal_copy_selection))
                            }
                            TextButton(
                                onClick = {
                                    terminalView.value?.stopTextSelectionMode()
                                    hasSelection = false
                                    paste()
                                },
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.terminal_paste))
                            }
                        }
                    }
                }

                if (copiedFeedback) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.inverseSurface,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.terminal_copied),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            // Command field (the classic pane's input row), with sticky Ctrl/Alt chords.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(palette.surface))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Surface(
                    color = Color(palette.background),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(palette.border)),
                    modifier = Modifier.weight(1f),
                ) {
                    BasicTextField(
                        value = commandInput,
                        onValueChange = { next ->
                            if (state.ctrlSticky || state.altSticky) {
                                val added = next.removePrefix(commandInput)
                                if (added.length == 1) {
                                    sendCommandInput(added, appendNewline = false)
                                    commandInput = ""
                                    return@BasicTextField
                                }
                            }
                            commandInput = next
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = Color(palette.foreground),
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(Color(palette.accent)),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                sendCommandInput(commandInput, appendNewline = true)
                                commandInput = ""
                            },
                        ),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (commandInput.isEmpty()) {
                                    Text(
                                        text = when {
                                            activeTab?.isRunning == false ->
                                                stringResource(R.string.terminal_placeholder_stopped)
                                            state.ctrlSticky -> stringResource(R.string.terminal_placeholder_ctrl)
                                            state.altSticky -> stringResource(R.string.terminal_placeholder_alt)
                                            else -> stringResource(R.string.terminal_placeholder_input)
                                        },
                                        color = Color(palette.muted),
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                IconButton(
                    onClick = {
                        sendCommandInput(commandInput, appendNewline = true)
                        commandInput = ""
                    },
                    enabled = commandInput.isNotEmpty() || state.ctrlSticky || state.altSticky,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        contentDescription = stringResource(R.string.terminal_send),
                        tint = Color(palette.accent),
                    )
                }
            }

            // Extra keys
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(palette.surface))
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                extraKeys.forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { spec ->
                            val label = ExtraKeysModel.displayLabel(spec)
                            val active = when (ExtraKeysModel.normalize(spec.key)) {
                                ExtraKeysModel.CTRL -> state.ctrlSticky
                                ExtraKeysModel.ALT -> state.altSticky
                                else -> false
                            }
                            Surface(
                                onClick = { sendExtraKey(spec) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (active) Color(palette.accent) else Color.Transparent,
                                border = BorderStroke(1.dp, if (active) Color(palette.accent) else Color(palette.border)),
                                modifier = Modifier.heightIn(min = 40.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .padding(horizontal = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) Color.White else Color(palette.foreground),
                                        maxLines = 1,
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

    if (showExtraKeysEditor) {
        ExtraKeysEditorDialog(
            rows = extraKeys,
            onDismiss = { showExtraKeysEditor = false },
            onSave = { updated ->
                extraKeys = updated
                extraKeysStore.save(updated)
                showExtraKeysEditor = false
            },
            onReset = {
                extraKeys = extraKeysStore.reset()
            },
        )
    }

    renameTarget?.let { tab ->
        IdeRenameSessionDialog(
            initial = tab.title,
            onDismiss = { renameTarget = null },
            onConfirm = { title ->
                onRenameTab(tab.id, title)
                renameTarget = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtraKeysEditorDialog(
    rows: List<List<ExtraKey>>,
    onDismiss: () -> Unit,
    onSave: (List<List<ExtraKey>>) -> Unit,
    onReset: () -> Unit,
) {
    var working by remember { mutableStateOf(rows) }
    var selectedRow by remember { mutableStateOf(0) }
    var selectedKey by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var labelText by remember { mutableStateOf("") }
    var newKey by remember { mutableStateOf("") }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val clipboard = LocalClipboardManager.current

    fun apply(result: ExtraKeysResult, success: (List<List<ExtraKey>>) -> Unit = { working = it }) {
        when (result) {
            is ExtraKeysResult.Changed -> {
                success(result.rows)
                errorRes = null
            }
            is ExtraKeysResult.Rejected -> errorRes = when (result.reason) {
                ExtraKeysRejection.UNKNOWN_KEY -> R.string.terminal_extra_keys_error_unknown
                ExtraKeysRejection.EMPTY_KEY -> R.string.terminal_extra_keys_error_empty
                ExtraKeysRejection.TOO_MANY_ROWS -> R.string.terminal_extra_keys_error_rows
                ExtraKeysRejection.TOO_MANY_KEYS -> R.string.terminal_extra_keys_error_keys
                ExtraKeysRejection.BAD_INDEX -> R.string.terminal_extra_keys_error_index
                ExtraKeysRejection.EMPTY_LAYOUT -> R.string.terminal_extra_keys_error_layout
                ExtraKeysRejection.LABEL_TOO_LONG -> R.string.terminal_extra_keys_error_label
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_extra_keys)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                working.forEachIndexed { rowIndex, row ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = if (selectedRow == rowIndex) 2.dp else 1.dp,
                                color = if (selectedRow == rowIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable { selectedRow = rowIndex }
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.terminal_extra_keys_row, rowIndex + 1),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            row.forEachIndexed { keyIndex, spec ->
                                val keySelected = selectedKey == (rowIndex to keyIndex)
                                InputChip(
                                    selected = keySelected,
                                    onClick = {
                                        selectedRow = rowIndex
                                        selectedKey = if (keySelected) null else (rowIndex to keyIndex)
                                        labelText = spec.label.orEmpty()
                                    },
                                    label = { Text(ExtraKeysModel.displayLabel(spec)) },
                                    trailingIcon = {
                                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                                    },
                                )
                            }
                            if (row.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.terminal_extra_keys_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                selectedKey?.let { (rowIndex, keyIndex) ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                enabled = keyIndex > 0,
                                onClick = {
                                    apply(ExtraKeysModel.moveKey(working, rowIndex, keyIndex, keyIndex - 1)) {
                                        working = it
                                        selectedKey = rowIndex to (keyIndex - 1)
                                    }
                                },
                            ) { Text(stringResource(R.string.terminal_extra_keys_move_left)) }
                            TextButton(
                                enabled = keyIndex < working.getOrElse(rowIndex) { emptyList() }.lastIndex,
                                onClick = {
                                    apply(ExtraKeysModel.moveKey(working, rowIndex, keyIndex, keyIndex + 1)) {
                                        working = it
                                        selectedKey = rowIndex to (keyIndex + 1)
                                    }
                                },
                            ) { Text(stringResource(R.string.terminal_extra_keys_move_right)) }
                            TextButton(
                                onClick = {
                                    apply(ExtraKeysModel.removeKey(working, rowIndex, keyIndex)) {
                                        working = it
                                        selectedKey = null
                                    }
                                },
                            ) { Text(stringResource(R.string.terminal_extra_keys_remove)) }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = labelText,
                                onValueChange = { labelText = it.take(ExtraKeysModel.MAX_LABEL_LENGTH) },
                                label = { Text(stringResource(R.string.terminal_extra_keys_label)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    apply(ExtraKeysModel.relabel(working, rowIndex, keyIndex, labelText))
                                },
                            ) { Text(stringResource(R.string.terminal_extra_keys_apply_label)) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { apply(ExtraKeysModel.addRow(working)) }) {
                        Text(stringResource(R.string.terminal_extra_keys_add_row))
                    }
                    OutlinedTextField(
                        value = newKey,
                        onValueChange = { newKey = it.take(12) },
                        label = { Text(stringResource(R.string.terminal_extra_keys_add_key)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Button(
                    onClick = {
                        val key = newKey.trim()
                        if (key.isEmpty()) {
                            errorRes = R.string.terminal_extra_keys_error_empty
                        } else {
                            apply(ExtraKeysModel.addKey(working, selectedRow, key)) { updated ->
                                working = updated
                                newKey = ""
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.terminal_extra_keys_add))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(ExtraKeysModel.export(working)))
                        },
                    ) { Text(stringResource(R.string.terminal_extra_keys_export)) }
                    TextButton(
                        onClick = {
                            val text = clipboard.getText()?.text
                            if (!text.isNullOrBlank()) apply(ExtraKeysModel.parse(text))
                        },
                    ) { Text(stringResource(R.string.terminal_extra_keys_import)) }
                }
                Text(
                    text = ExtraKeysModel.knownKeyNames().joinToString("  "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                errorRes?.let {
                    Text(stringResource(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (working.isEmpty()) {
                    errorRes = R.string.terminal_extra_keys_error_layout
                } else {
                    onSave(working)
                }
            }) {
                Text(stringResource(R.string.terminal_extra_keys_save))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onReset) { Text(stringResource(R.string.terminal_extra_keys_reset)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.terminal_extra_keys_cancel)) }
            }
        },
    )
}

@Composable
private fun IdeRenameSessionDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var title by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terminal_rename_session)) },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it.take(40) },
                label = { Text(stringResource(R.string.terminal_rename_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (title.isNotBlank()) onConfirm(title.trim()) },
                enabled = title.isNotBlank(),
            ) { Text(stringResource(R.string.terminal_rename_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.terminal_extra_keys_cancel)) }
        },
    )
}
