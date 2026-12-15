package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.infinitycode.R
import com.infinitycode.browser.LocalDevServerDetector
import com.infinitycode.terminal.TerminalInputEncoder
import com.infinitycode.terminal.TerminalKey
import com.infinitycode.terminal.emulator.TermuxBridgeSessionAdapter
import com.infinitycode.terminal.emulator.TermuxBridgeViewClient
import com.infinitycode.terminal.emulator.TermuxEmulatorBridge
import com.termux.view.TerminalView
import com.infinitycode.ui.theme.LocalTerminalPalette
import com.infinitycode.ui.theme.TerminalPalette
import com.infinitycode.viewmodel.TerminalUiState
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalPane(
    state: TerminalUiState,
    onEnsureTab: () -> Unit,
    onNewTab: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onSendInput: (String, Boolean) -> Unit,
    onSendRawBytes: (ByteArray) -> Unit,
    onSendCtrlC: () -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onKill: () -> Unit,
    onRestart: () -> Unit,
    onCopyText: () -> String,
    emulatorFor: (String?) -> TermuxEmulatorBridge? = { null },
    compactMode: Boolean = false,
    fontSizeSp: Float = 12f,
    modifier: Modifier = Modifier,
    onOpenLocalServerInBrowser: (String) -> Unit = {},
) {
    val palette = LocalTerminalPalette.current
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current
    var commandInput by remember { mutableStateOf("") }
    var copiedFeedback by remember { mutableStateOf(false) }
    var ctrlCFeedback by remember { mutableStateOf(false) }
    var dismissedServerUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        onEnsureTab()
    }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(1_500L)
            copiedFeedback = false
        }
    }

    LaunchedEffect(ctrlCFeedback) {
        if (ctrlCFeedback) {
            delay(350L)
            ctrlCFeedback = false
        }
    }

    val activeTab = state.activeTab
    val clampedFontSp = fontSizeSp.coerceIn(9f, 20f)
    val fallbackListState = rememberLazyListState()
    // The Android view is reused across tabs and receives the new buffer through [update], so the
    // reference must outlive the active tab id.
    val terminalView = remember { mutableStateOf<TerminalView?>(null) }
    val sessionAdapters = remember { mutableMapOf<TermuxEmulatorBridge, TermuxBridgeSessionAdapter>() }
    val latestCtrl by rememberUpdatedState(state.ctrlSticky)
    val latestAlt by rememberUpdatedState(state.altSticky)
    var hasSelection by remember { mutableStateOf(false) }

    LaunchedEffect(activeTab?.id) {
        hasSelection = false
    }

    // The vendored Termux view redraws only on invalidate: follow the bridge revision
    // (bumped on every emulator update) like the IDE pane does.
    val activeBridgeRevision = emulatorFor(activeTab?.id)?.revision?.collectAsStateWithLifecycle(0L)?.value ?: 0L
    LaunchedEffect(activeBridgeRevision) {
        terminalView.value?.invalidate()
    }

    // When the keyboard opens the pane shrinks; keep the live prompt/output in view instead of
    // leaving the last lines hidden behind the IME.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            delay(120)
            terminalView.value?.requestLayout()
            terminalView.value?.setTopRow(0)
        }
    }

    val renderedCount = activeTab?.renderedLines?.size ?: 0
    val lastLineText = activeTab?.renderedLines?.lastOrNull()?.text.orEmpty()
    LaunchedEffect(activeTab?.id, renderedCount, lastLineText) {
        if (renderedCount > 0) {
            fallbackListState.scrollToItem(renderedCount - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(palette.background))
            .imePadding()
            .testTag(if (compactMode) "embedded_terminal_pane" else "terminal_screen"),
    ) {
        // Multi-tab strip + toolbar actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(palette.surface))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.tabs.forEachIndexed { idx, tab ->
                    val selected = tab.id == state.activeTabId
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = if (selected) Color(palette.background) else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (selected) Color(palette.accent) else Color(palette.border),
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectTab(tab.id) }
                            .testTag("terminal_tab_$idx"),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        color = if (tab.isRunning) Color(palette.success) else Color(palette.error),
                                        shape = RoundedCornerShape(4.dp),
                                    ),
                            )
                            Text(
                                text = tab.title,
                                color = Color(palette.foreground),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(
                                onClick = { onCloseTab(tab.id) },
                                modifier = Modifier
                                    .size(24.dp)
                                    .testTag("terminal_close_tab_$idx"),
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.terminal_close_tab),
                                    tint = Color(palette.muted),
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
                IconButton(
                    onClick = onNewTab,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("terminal_new_tab_button"),
                ) {
                    Icon(
                        Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.terminal_new_tab_desc),
                        tint = Color(palette.foreground),
                    )
                }
            }

            IconButton(
                onClick = {
                    val liveView = activeTab?.takeIf { it.buffer != null }?.let { terminalView.value }
                    val selection = liveView?.getSelectedText().orEmpty()
                    val text = if (selection.isNotBlank()) selection else onCopyText()
                    clipboard.setText(AnnotatedString(text))
                    copiedFeedback = true
                    liveView?.stopTextSelectionMode()
                },
                modifier = Modifier
                    .size(36.dp)
                    .testTag("terminal_copy_button"),
            ) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.terminal_copy_output),
                    tint = Color(palette.foreground),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = {
                    val clip = clipboard.getText()?.text.orEmpty()
                    if (clip.isNotEmpty()) {
                        onSendRawBytes(TerminalInputEncoder.paste(clip, activeTab?.bracketedPaste == true))
                    }
                },
                modifier = Modifier
                    .size(36.dp)
                    .testTag("terminal_paste_button"),
            ) {
                Icon(
                    Icons.Rounded.ContentPaste,
                    contentDescription = stringResource(R.string.terminal_paste),
                    tint = Color(palette.foreground),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onClear,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("terminal_clear_button"),
            ) {
                Icon(
                    Icons.Rounded.ClearAll,
                    contentDescription = stringResource(R.string.terminal_clear),
                    tint = Color(palette.foreground),
                    modifier = Modifier.size(18.dp),
                )
            }
            if (activeTab?.isRunning == true) {
                IconButton(
                    onClick = onKill,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("terminal_kill_button"),
                ) {
                    Icon(
                        Icons.Rounded.StopCircle,
                        contentDescription = stringResource(R.string.terminal_kill),
                        tint = Color(palette.error),
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = onRestart,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("terminal_restart_button"),
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.terminal_restart),
                        tint = Color(palette.success),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Environment status bar (shell, pkg manager, PTY mode, cols x rows, exit code)
        if (activeTab != null && !compactMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(palette.background))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.terminal_environment_status,
                        activeTab.shellName,
                        activeTab.packageManager,
                        activeTab.ptyMode,
                        activeTab.cols,
                        activeTab.rows,
                    ),
                    color = Color(palette.muted),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val statusText = when {
                    ctrlCFeedback -> stringResource(R.string.terminal_ctrl_c_sent)
                    copiedFeedback -> stringResource(R.string.terminal_copied)
                    activeTab.exitCode != null -> stringResource(R.string.terminal_exit_code, activeTab.exitCode)
                    activeTab.usingAlternateScreen -> stringResource(R.string.terminal_alt_screen)
                    activeTab.isRunning -> stringResource(R.string.terminal_running)
                    else -> stringResource(R.string.terminal_stopped)
                }
                Text(
                    text = statusText,
                    color = when {
                        ctrlCFeedback -> Color(palette.error)
                        activeTab.exitCode != null && activeTab.exitCode != 0 -> Color(palette.error)
                        activeTab.isRunning -> Color(palette.success)
                        else -> Color(palette.muted)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }

        val scanLines = remember(activeTab?.id, activeTab?.revision, activeTab?.renderedLines) {
            activeTab?.buffer?.getPlainTextLines(120)
                ?: activeTab?.renderedLines?.map { it.text }.orEmpty()
        }
        val detectedServer = remember(scanLines) {
            LocalDevServerDetector.detectLatestLocalUrl(scanLines)
        }
        if (detectedServer != null && detectedServer.url != dismissedServerUrl && !compactMode) {
            Surface(
                color = Color(palette.surface),
                border = BorderStroke(1.dp, Color(palette.accent).copy(alpha = 0.65f)),
                shape = MaterialTheme.shapes.extraSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("terminal_open_in_browser_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = Color(palette.accent),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.terminal_server_on, detectedServer.url),
                        color = Color(palette.foreground),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { onOpenLocalServerInBrowser(detectedServer.url) },
                        modifier = Modifier.testTag("terminal_open_in_browser_button"),
                    ) {
                        Text(
                            stringResource(R.string.terminal_open_in_browser),
                            color = Color(palette.accent),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(
                        onClick = { dismissedServerUrl = detectedServer.url },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.terminal_dismiss_server),
                            tint = Color(palette.muted),
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }

        val errorBanner = activeTab?.errorBanner
        if (!errorBanner.isNullOrBlank()) {
            Surface(
                color = Color(palette.error).copy(alpha = 0.16f),
                border = BorderStroke(1.dp, Color(palette.error).copy(alpha = 0.55f)),
                shape = MaterialTheme.shapes.extraSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("terminal_error_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = Color(palette.error),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = errorBanner,
                        color = Color(palette.foreground),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRestart,
                        modifier = Modifier.testTag("terminal_error_retry_button"),
                    ) {
                        Text(
                            stringResource(R.string.terminal_retry),
                            color = Color(palette.accent),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // ANSI terminal viewport with dynamic BoxWithConstraints resize (rotation, font scale)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            val scale = (clampedFontSp / 12f) * density.fontScale.coerceAtLeast(0.85f)
            val charWidthDp = 7.4f * scale
            val lineHeightDp = 16.5f * scale
            val measuredCols = (maxWidth.value / charWidthDp).toInt().coerceIn(24, 200)
            val measuredRows = (maxHeight.value / lineHeightDp).toInt().coerceIn(6, 90)
            LaunchedEffect(measuredCols, measuredRows, activeTab?.id) {
                onResize(measuredCols, measuredRows)
            }

            val fontSizePx = with(density) { clampedFontSp.sp.toPx() }

            if (activeTab == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Button(onClick = onNewTab) {
                        Text(stringResource(R.string.terminal_open_shell))
                    }
                }
            } else if (activeTab.buffer != null) {
                val terminalHint = stringResource(R.string.terminal_scroll_hint)
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("terminal_output")
                            .semantics { contentDescription = terminalHint },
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
                            emulatorFor(activeTab.id)?.let { bridge ->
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
                    )
                    if (hasSelection) {
                        Surface(
                            onClick = {
                                val selected = terminalView.value?.getSelectedText().orEmpty()
                                if (selected.isNotEmpty()) {
                                    clipboard.setText(AnnotatedString(selected))
                                    copiedFeedback = true
                                }
                                terminalView.value?.stopTextSelectionMode()
                            },
                            shape = MaterialTheme.shapes.large,
                            color = Color(palette.accent),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(12.dp)
                                .testTag("terminal_copy_selection_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.terminal_copy_selection),
                                color = Color(palette.background),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = fallbackListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("terminal_output_list"),
                ) {
                    items(activeTab.renderedLines) { line ->
                        Text(
                            text = line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = clampedFontSp.sp,
                            lineHeight = (clampedFontSp * 1.33f).sp,
                            color = Color(palette.foreground),
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = Color(palette.border), thickness = 1.dp)

        // Sticky modifier & special key row. Scrolling keys stay separated from the right-pinned
        // Ctrl+C button so a horizontal scroll cannot accidentally send a signal.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(palette.surface))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val appCursor = activeTab?.applicationCursorKeys == true
                TerminalKeyButton("Esc", palette = palette, tag = "term_key_esc") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.ESC))
                }
                TerminalKeyButton("Tab", palette = palette, tag = "term_key_tab") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.TAB))
                }
                TerminalKeyButton("Enter", palette = palette, tag = "term_key_enter") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.ENTER))
                }
                TerminalKeyButton("Bksp", palette = palette, tag = "term_key_backspace") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.BACKSPACE))
                }
                TerminalKeyButton("Ctrl", palette = palette, active = state.ctrlSticky, tag = "term_key_ctrl") {
                    onToggleCtrl()
                }
                TerminalKeyButton("Alt", palette = palette, active = state.altSticky, tag = "term_key_alt") {
                    onToggleAlt()
                }
                TerminalKeyButton("←", palette = palette, tag = "term_key_left") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.LEFT, appCursor))
                }
                TerminalKeyButton("↑", palette = palette, tag = "term_key_up") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.UP, appCursor))
                }
                TerminalKeyButton("↓", palette = palette, tag = "term_key_down") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.DOWN, appCursor))
                }
                TerminalKeyButton("→", palette = palette, tag = "term_key_right") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.RIGHT, appCursor))
                }
                TerminalKeyButton("Home", palette = palette, tag = "term_key_home") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.HOME, appCursor))
                }
                TerminalKeyButton("End", palette = palette, tag = "term_key_end") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.END, appCursor))
                }
                TerminalKeyButton("PgUp", palette = palette, tag = "term_key_page_up") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.PAGE_UP, appCursor))
                }
                TerminalKeyButton("PgDn", palette = palette, tag = "term_key_page_down") {
                    onSendRawBytes(TerminalInputEncoder.key(TerminalKey.PAGE_DOWN, appCursor))
                }
                TerminalKeyButton("Ctrl+L", palette = palette, tag = "term_key_ctrl_l") {
                    onSendRawBytes(byteArrayOf(0x0C))
                }
                TerminalKeyButton("Ctrl+D", palette = palette, tag = "term_key_ctrl_d") {
                    onSendRawBytes(byteArrayOf(0x04))
                }
                TerminalKeyButton("|", palette = palette, tag = "term_key_pipe") {
                    onSendInput("|", false)
                }
                TerminalKeyButton("/", palette = palette, tag = "term_key_slash") {
                    onSendInput("/", false)
                }
                TerminalKeyButton("-", palette = palette, tag = "term_key_dash") {
                    onSendInput("-", false)
                }
            }

            // Visual and touch separation so Ctrl+C never crowds or touches adjacent keys.
            Box(
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .width(1.dp)
                    .heightIn(min = 22.dp)
                    .background(Color(palette.border)),
            )

            TerminalKeyButton(
                label = "Ctrl+C",
                palette = palette,
                active = ctrlCFeedback,
                activeColor = Color(palette.error),
                labelTint = Color(palette.error),
                tag = "term_key_ctrl_c",
                onClick = {
                    ctrlCFeedback = true
                    onSendCtrlC()
                },
            )
        }

        if (!compactMode) {
            HorizontalDivider(color = Color(palette.border).copy(alpha = 0.7f), thickness = 1.dp)

            // Quick command / composition bar. The viewport itself now accepts direct typing,
            // but this row remains useful for sticky Ctrl/Alt chords and long pasted commands.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(palette.surface))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = Color(palette.background),
                    border = BorderStroke(1.dp, Color(palette.border)),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .height(44.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = commandInput,
                            onValueChange = { next ->
                                copiedFeedback = false
                                if (state.ctrlSticky || state.altSticky) {
                                    // Immediate single-character control/alt chord (e.g. Ctrl+X in nano)
                                    val added = next.removePrefix(commandInput)
                                    if (added.length == 1) {
                                        onSendInput(added, false)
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
                                    onSendInput(commandInput, true)
                                    commandInput = ""
                                },
                            ),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (commandInput.isEmpty()) {
                                        Text(
                                            text = when {
                                                activeTab != null && !activeTab.isRunning ->
                                                    stringResource(R.string.terminal_placeholder_stopped)
                                                state.ctrlSticky -> stringResource(R.string.terminal_placeholder_ctrl)
                                                state.altSticky -> stringResource(R.string.terminal_placeholder_alt)
                                                else -> stringResource(R.string.terminal_placeholder_input)
                                            },
                                            color = Color(palette.muted),
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("terminal_input_field"),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        onSendInput(commandInput, true)
                        commandInput = ""
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("terminal_send_button"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        contentDescription = stringResource(R.string.terminal_send),
                        tint = Color(palette.accent),
                    )
                }
            }
        }
    }
}

@Composable
private fun TerminalKeyButton(
    label: String,
    palette: TerminalPalette,
    active: Boolean = false,
    activeColor: Color = Color(palette.accent),
    labelTint: Color? = null,
    tag: String,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.extraSmall
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (active) activeColor else Color(palette.background),
        border = BorderStroke(
            width = 1.dp,
            color = if (active) activeColor else Color(palette.border),
        ),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .testTag(tag),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = when {
                    active -> Color(palette.background)
                    labelTint != null -> labelTint
                    else -> Color(palette.foreground)
                },
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (active || labelTint != null) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
