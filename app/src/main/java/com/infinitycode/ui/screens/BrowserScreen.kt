package com.infinitycode.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.infinitycode.browser.BrowserConsoleLevel
import com.infinitycode.browser.BrowserTabState
import com.infinitycode.browser.BrowserUiState
import com.infinitycode.mcp.local.BrowserRuntimeBridge
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import java.io.File

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux aarch64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/**
 * In-app browser (AntiGem-style): tabs with a WebView pool, address bar with history,
 * speed-dial start page, console drawer, find-in-page, desktop mode, JS dialogs,
 * agent lock banner, and file-chooser upload support for automation.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(
    uiState: BrowserUiState,
    onAddressInputChange: (String) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    onNewTab: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCloseAllTabs: () -> Unit,
    onUndoCloseAllTabs: () -> Unit,
    onDismissUndoCloseAll: () -> Unit,
    onToggleBookmark: () -> Unit,
    onAddBookmark: (String, String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearConsole: () -> Unit,
    onSetFindActive: (Boolean) -> Unit = {},
    onFindQueryChange: (String) -> Unit = {},
    onFindResult: (Int, Int) -> Unit = { _, _ -> },
    onSetDesktopMode: (Boolean) -> Unit = {},
    onSetJavaScriptEnabled: (Boolean) -> Unit = {},
    onClearBrowsingData: () -> Unit = {},
    onZoomIn: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onResetZoom: () -> Unit = {},
    onSetLoadImages: (Boolean) -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    onWebPageStarted: (tabId: String, url: String) -> Unit,
    onWebProgress: (tabId: String, progress: Int, title: String?) -> Unit,
    onWebPageFinished: (tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    onWebError: (tabId: String, description: String) -> Unit,
    onConsoleMessage: (tabId: String, ConsoleMessage.MessageLevel, String, String, Int) -> Unit,
    onJsDialog: (tabId: String, kind: String, message: String, defaultValue: String, result: JsResult) -> Boolean,
    onAnswerJsDialog: (accepted: Boolean, promptText: String?) -> Unit,
    onUnlockAgent: () -> Unit = {},
    onConsumeUploadPath: () -> String? = { null },
    modifier: Modifier = Modifier,
    enableLiveWebView: Boolean = true,
    onExitBrowser: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val activeTab = uiState.activeTab

    BackHandler(enabled = activeTab?.canGoBack == true) { onBack() }

    val activeLogs = remember(uiState.consoleLogs, activeTab?.id) { uiState.consoleLogsForActiveTab() }
    val errorCount = remember(activeLogs) { activeLogs.count { it.level == BrowserConsoleLevel.ERROR } }
    val isBookmarked = remember(uiState.bookmarks, activeTab?.url) {
        !activeTab?.url.isNullOrBlank() && uiState.bookmarks.any { it.url == activeTab?.url }
    }

    var showTabsSheet by remember { mutableStateOf(false) }
    var showConsolePanel by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var errorsOnly by remember { mutableStateOf(false) }
    var addressText by remember(activeTab?.id) { mutableStateOf(activeTab?.addressInput.orEmpty()) }
    LaunchedEffect(activeTab?.id, activeTab?.url) {
        if (addressText.isBlank()) addressText = activeTab?.addressInput.orEmpty()
    }

    // Pool of live WebViews keyed by tab ID (shared with the browser MCP preset).
    val webViewPool = remember { mutableStateMapOf<String, WebView>() }
    val lastAppliedNavNonces = remember { mutableStateMapOf<String, Int>() }
    LaunchedEffect(webViewPool) { BrowserRuntimeBridge.webViewPool = webViewPool }

    LaunchedEffect(uiState.tabs, uiState.undoCloseAllSnapshot) {
        val keepIds = buildSet {
            uiState.tabs.forEach { add(it.id) }
            uiState.undoCloseAllSnapshot?.tabs?.forEach { add(it.id) }
        }
        webViewPool.keys.filter { it !in keepIds }.forEach { id ->
            lastAppliedNavNonces.remove(id)
            webViewPool.remove(id)?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (BrowserRuntimeBridge.webViewPool === webViewPool) {
                BrowserRuntimeBridge.webViewPool = emptyMap()
            }
            lastAppliedNavNonces.clear()
            webViewPool.values.forEach { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
            webViewPool.clear()
        }
    }

    Column(modifier = modifier.fillMaxSize().testTag("browser_screen")) {
        // Toolbar
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (onExitBrowser != null) {
                        IconButton(onClick = onExitBrowser, modifier = Modifier.testTag("browser_exit_button")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    }
                    IconButton(
                        onClick = onBack,
                        enabled = activeTab?.canGoBack == true,
                        modifier = Modifier.testTag("browser_back_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    IconButton(
                        onClick = onForward,
                        enabled = activeTab?.canGoForward == true,
                        modifier = Modifier.testTag("browser_forward_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                    }
                    IconButton(
                        onClick = if (activeTab?.isLoading == true) onStop else onReload,
                        modifier = Modifier.testTag("browser_reload_button"),
                    ) {
                        if (activeTab?.isLoading == true) {
                            Icon(Icons.Rounded.Close, contentDescription = "Stop loading")
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Reload")
                        }
                    }
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = {
                            addressText = it
                            onAddressInputChange(it)
                        },
                        placeholder = { Text("Search or enter address", maxLines = 1) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("browser_address_input"),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onNavigate(addressText) }),
                    )
                    IconButton(onClick = { showTabsSheet = true }, modifier = Modifier.testTag("browser_tabs_button")) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.List, contentDescription = "Tabs")
                            Text(
                                text = uiState.tabs.size.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onToggleBookmark,
                        enabled = !activeTab?.url.isNullOrBlank(),
                        modifier = Modifier.testTag("browser_bookmark_button"),
                    ) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "Bookmark",
                            tint = if (isBookmarked) WarningAmber else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }, modifier = Modifier.testTag("browser_menu_button")) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Browser menu")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("New tab") },
                                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                                onClick = { showMenu = false; onNewTab() },
                                modifier = Modifier.testTag("browser_menu_new_tab"),
                            )
                            DropdownMenuItem(
                                text = { Text("Find in page") },
                                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                onClick = { showMenu = false; onSetFindActive(true) },
                            )
                            DropdownMenuItem(
                                text = { Text((if (uiState.desktopMode) "✓ " else "") + "Desktop mode") },
                                onClick = { showMenu = false; onSetDesktopMode(!uiState.desktopMode) },
                                modifier = Modifier.testTag("browser_menu_desktop_mode"),
                            )
                            DropdownMenuItem(
                                text = { Text((if (uiState.javaScriptEnabled) "✓ " else "") + "JavaScript") },
                                onClick = { showMenu = false; onSetJavaScriptEnabled(!uiState.javaScriptEnabled) },
                            )
                            DropdownMenuItem(
                                text = { Text((if (uiState.loadImages) "✓ " else "") + "Load images") },
                                onClick = { showMenu = false; onSetLoadImages(!uiState.loadImages) },
                            )
                            DropdownMenuItem(
                                text = { Text("Zoom in") },
                                onClick = { showMenu = false; onZoomIn() },
                            )
                            DropdownMenuItem(
                                text = { Text("Zoom out") },
                                onClick = { showMenu = false; onZoomOut() },
                            )
                            DropdownMenuItem(
                                text = { Text("Reset zoom") },
                                onClick = { showMenu = false; onResetZoom() },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear browsing data") },
                                onClick = { showMenu = false; onClearBrowsingData() },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear history") },
                                onClick = { showMenu = false; onClearHistory() },
                                modifier = Modifier.testTag("browser_menu_clear_history"),
                            )
                            DropdownMenuItem(
                                text = { Text("Close all tabs", color = MaterialTheme.colorScheme.error) },
                                onClick = { showMenu = false; onCloseAllTabs() },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = { showConsolePanel = !showConsolePanel },
                        modifier = Modifier.testTag("browser_console_button"),
                    ) {
                        Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            "Console" + if (errorCount > 0) " ($errorCount)" else "",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    if (activeTab?.isLoading == true) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Loading…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        // Agent-control banner (AntiGem's browser lock indicator)
        if (uiState.agentLocked) {
            Surface(
                color = WarningAmber.copy(alpha = 0.18f),
                modifier = Modifier.fillMaxWidth().testTag("browser_agent_banner"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = WarningAmber, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Agent is controlling this tab",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onUnlockAgent,
                        modifier = Modifier.testTag("browser_agent_stop_button"),
                    ) {
                        Text("Stop")
                    }
                }
            }
        }

        if (activeTab?.isLoading == true && activeTab.progress in 1..99) {
            LinearProgressIndicator(
                progress = { activeTab.progress / 100f },
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }

        if (uiState.undoCloseAllSnapshot != null) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("browser_undo_close_all_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Tabs closed", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = onUndoCloseAllTabs,
                        modifier = Modifier.testTag("browser_undo_close_all_button"),
                    ) {
                        Text("Undo")
                    }
                    IconButton(onClick = onDismissUndoCloseAll) {
                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                    }
                }
            }
        }

        val pageError = activeTab?.pageErrorMessage
        if (!pageError.isNullOrBlank()) {
            Surface(color = ErrorRed.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("browser_error_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(pageError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    TextButton(onClick = onReload) { Text("Retry") }
                }
            }
        }

        if (uiState.findActive) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = uiState.findQuery,
                    onValueChange = onFindQueryChange,
                    placeholder = { Text("Find in page") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("browser_find_input"),
                )
                Text(
                    text = if (uiState.findMatches > 0) "${uiState.findMatchIndex + 1}/${uiState.findMatches}" else "0/0",
                    style = MaterialTheme.typography.labelMedium,
                )
                IconButton(
                    onClick = { onSetFindActive(false) },
                    modifier = Modifier.testTag("browser_find_close_button"),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close find")
                }
            }
        }

        // Content
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val tab = activeTab
            when {
                tab == null || tab.url.isBlank() -> {
                    BrowserStartPage(
                        uiState = uiState,
                        onNavigate = onNavigate,
                        onRemoveBookmark = onRemoveBookmark,
                        onClearHistory = onClearHistory,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                enableLiveWebView -> {
                    // Keyed by tab so AndroidView's factory re-runs per tab and reparents
                    // that tab's pooled WebView instead of keeping the previous tab's view.
                    key(tab.id) {
                    BrowserWebViewHost(
                        tab = tab,
                        webViewPool = webViewPool,
                        lastAppliedNavNonces = lastAppliedNavNonces,
                        context = context,
                        onWebPageStarted = onWebPageStarted,
                        onWebProgress = onWebProgress,
                        onWebPageFinished = onWebPageFinished,
                        onWebError = onWebError,
                        onConsoleMessage = onConsoleMessage,
                        onJsDialog = onJsDialog,
                        onConsumeUploadPath = onConsumeUploadPath,
                        desktopMode = uiState.desktopMode,
                        javaScriptEnabled = uiState.javaScriptEnabled,
                        textZoomPercent = uiState.textZoomPercent,
                        loadImages = uiState.loadImages,
                        findActive = uiState.findActive,
                        findQuery = uiState.findQuery,
                        clearDataNonce = uiState.clearDataNonce,
                        onFindResult = onFindResult,
                        modifier = Modifier.fillMaxSize(),
                    )
                    }
                }
                else -> Box(modifier = Modifier.fillMaxSize().testTag("browser_webview_placeholder"))
            }
        }

        if (showConsolePanel) {
            BrowserConsolePanel(
                logs = if (errorsOnly) activeLogs.filter { it.level == BrowserConsoleLevel.ERROR } else activeLogs,
                errorsOnly = errorsOnly,
                onToggleErrorsOnly = { errorsOnly = it },
                onClear = onClearConsole,
                onClose = { showConsolePanel = false },
                modifier = Modifier.fillMaxWidth().height(220.dp),
            )
        }
    }

    if (showTabsSheet) {
        AlertDialog(
            onDismissRequest = { showTabsSheet = false },
            title = { Text("Tabs (${uiState.tabs.size})") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().height(360.dp).testTag("browser_tabs_sheet").verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    uiState.tabs.forEach { tab ->
                        Surface(
                            color = if (tab.id == uiState.activeTabId) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectTab(tab.id)
                                    showTabsSheet = false
                                }
                                .testTag("browser_tab_row_${tab.id}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tab.displayTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (tab.url.isNotBlank()) {
                                        Text(
                                            tab.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onCloseTab(tab.id) },
                                    modifier = Modifier.testTag("browser_tab_close_${tab.id}"),
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Close tab")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onNewTab()
                        showTabsSheet = false
                    },
                    modifier = Modifier.testTag("browser_new_tab_button"),
                ) {
                    Text("New tab")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onCloseAllTabs()
                        showTabsSheet = false
                    },
                    modifier = Modifier.testTag("browser_close_all_tabs_button"),
                ) {
                    Text("Close all")
                }
            },
        )
    }

    uiState.pendingJsDialog?.let { dialog ->
        var promptText by remember(dialog.id) { mutableStateOf(dialog.defaultValue) }
        AlertDialog(
            onDismissRequest = { onAnswerJsDialog(false, null) },
            title = {
                Text(
                    when (dialog.kind) {
                        "confirm" -> "Confirm"
                        "prompt" -> "Input"
                        else -> "Alert"
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(dialog.message)
                    if (dialog.kind == "prompt") {
                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { promptText = it },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("browser_js_dialog_input"),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onAnswerJsDialog(true, if (dialog.kind == "prompt") promptText else null) },
                    modifier = Modifier.testTag("browser_js_dialog_confirm"),
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                if (dialog.kind != "alert") {
                    TextButton(
                        onClick = { onAnswerJsDialog(false, null) },
                        modifier = Modifier.testTag("browser_js_dialog_cancel"),
                    ) {
                        Text("Cancel")
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserStartPage(
    uiState: BrowserUiState,
    onNavigate: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
            .testTag("browser_start_page"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Speed dial", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            uiState.bookmarks.forEach { bookmark ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clickable { onNavigate(bookmark.url) }.testTag("speed_dial_${bookmark.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(bookmark.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!bookmark.isDefaultShortcut) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove shortcut",
                                modifier = Modifier.size(14.dp).clickable { onRemoveBookmark(bookmark.id) },
                            )
                        }
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("History", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (uiState.history.isNotEmpty()) {
                TextButton(onClick = onClearHistory, modifier = Modifier.testTag("browser_clear_history_button")) {
                    Text("Clear")
                }
            }
        }
        if (uiState.history.isEmpty()) {
            Text(
                "Pages you visit will show up here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            uiState.history.take(30).forEach { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigate(entry.url) }
                        .padding(vertical = 6.dp)
                        .testTag("history_entry_${entry.id}"),
                ) {
                    Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        entry.url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserConsolePanel(
    logs: List<com.infinitycode.browser.BrowserConsoleEntry>,
    errorsOnly: Boolean,
    onToggleErrorsOnly: (Boolean) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = modifier.testTag("browser_console_panel")) {
        Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Console", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { onToggleErrorsOnly(true) },
                    modifier = Modifier.testTag("browser_console_filter_errors"),
                ) {
                    Text(if (errorsOnly) "Errors ✓" else "Errors")
                }
                TextButton(onClick = { onToggleErrorsOnly(false) }) { Text("All") }
                TextButton(onClick = onClear, modifier = Modifier.testTag("browser_console_clear_button")) {
                    Text("Clear")
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close console")
                }
            }
            HorizontalDivider()
            if (logs.isEmpty()) {
                Text(
                    "No console output yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(logs) { entry ->
                        val color = when (entry.level) {
                            BrowserConsoleLevel.ERROR -> ErrorRed
                            BrowserConsoleLevel.WARN -> WarningAmber
                            BrowserConsoleLevel.INFO -> MaterialTheme.colorScheme.primary
                            BrowserConsoleLevel.LOG -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Column {
                            Text(
                                text = "${entry.level.label} · ${entry.source}:${entry.lineNumber}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = color,
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserWebViewHost(
    tab: BrowserTabState,
    webViewPool: MutableMap<String, WebView>,
    lastAppliedNavNonces: MutableMap<String, Int>,
    context: Context,
    onWebPageStarted: (tabId: String, url: String) -> Unit,
    onWebProgress: (tabId: String, progress: Int, title: String?) -> Unit,
    onWebPageFinished: (tabId: String, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    onWebError: (tabId: String, description: String) -> Unit,
    onConsoleMessage: (tabId: String, ConsoleMessage.MessageLevel, String, String, Int) -> Unit,
    onJsDialog: (tabId: String, kind: String, message: String, defaultValue: String, result: JsResult) -> Boolean,
    onConsumeUploadPath: () -> String?,
    desktopMode: Boolean = false,
    javaScriptEnabled: Boolean = true,
    textZoomPercent: Int = 100,
    loadImages: Boolean = true,
    findActive: Boolean = false,
    findQuery: String = "",
    clearDataNonce: Int = 0,
    onFindResult: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val latestTabId by rememberUpdatedState(tab.id)
    val latestFindResult by rememberUpdatedState(onFindResult)

    val webView = remember(tab.id) {
        webViewPool.getOrPut(tab.id) {
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.apply {
                    this.javaScriptEnabled = true
                    this.domStorageEnabled = true
                    this.allowFileAccess = false
                    this.allowContentAccess = false
                    this.builtInZoomControls = true
                    this.displayZoomControls = false
                    this.loadsImagesAutomatically = true
                    this.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    this.mediaPlaybackRequiresUserGesture = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        this.safeBrowsingEnabled = true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val target = request?.url?.toString().orEmpty()
                        val scheme = target.substringBefore(":").lowercase()
                        return when (scheme) {
                            "http", "https", "about", "data", "" -> false
                            else -> {
                                onConsoleMessage(
                                    latestTabId,
                                    ConsoleMessage.MessageLevel.ERROR,
                                    "Blocked external protocol: $target",
                                    "Browser",
                                    0,
                                )
                                true
                            }
                        }
                    }

                    override fun onPageStarted(
                        view: WebView?,
                        url: String?,
                        favicon: android.graphics.Bitmap?,
                    ) {
                        if (!url.isNullOrBlank()) onWebPageStarted(latestTabId, url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        onWebPageFinished(
                            latestTabId,
                            url.orEmpty(),
                            view?.title,
                            view?.canGoBack() == true,
                            view?.canGoForward() == true,
                        )
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            val desc = error?.description?.toString()?.ifBlank { null } ?: "Failed to load page"
                            onWebError(latestTabId, "Load error: $desc (${request.url})")
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        if (request?.isForMainFrame == true && errorResponse != null) {
                            onConsoleMessage(
                                latestTabId,
                                ConsoleMessage.MessageLevel.ERROR,
                                "HTTP ${errorResponse.statusCode} ${errorResponse.reasonPhrase} for ${request.url}",
                                "Network",
                                0,
                            )
                        }
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        onWebProgress(latestTabId, newProgress, view?.title)
                    }

                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        if (consoleMessage != null) {
                            onConsoleMessage(
                                latestTabId,
                                consoleMessage.messageLevel(),
                                consoleMessage.message().orEmpty(),
                                consoleMessage.sourceId().orEmpty(),
                                consoleMessage.lineNumber(),
                            )
                        }
                        return true
                    }

                    override fun onJsAlert(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        val r = result ?: return false
                        return onJsDialog(latestTabId, "alert", message.orEmpty(), "", r)
                    }

                    override fun onJsConfirm(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        val r = result ?: return false
                        return onJsDialog(latestTabId, "confirm", message.orEmpty(), "", r)
                    }

                    override fun onJsPrompt(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        defaultValue: String?,
                        result: android.webkit.JsPromptResult?,
                    ): Boolean {
                        val r = result ?: return false
                        return onJsDialog(latestTabId, "prompt", message.orEmpty(), defaultValue.orEmpty(), r)
                    }

                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                        fileChooserParams: WebChromeClient.FileChooserParams?,
                    ): Boolean {
                        val callback = filePathCallback ?: return false
                        val pendingPath = runCatching { onConsumeUploadPath() }.getOrNull()
                        val file = pendingPath?.let { File(it) }
                        return if (file != null && file.isFile) {
                            callback.onReceiveValue(arrayOf(Uri.fromFile(file)))
                            true
                        } else {
                            false
                        }
                    }
                }
            }
        }
    }

    var lastReloadNonce by remember(tab.id) { mutableIntStateOf(tab.reloadNonce) }
    var lastBackNonce by remember(tab.id) { mutableIntStateOf(tab.goBackNonce) }
    var lastForwardNonce by remember(tab.id) { mutableIntStateOf(tab.goForwardNonce) }
    var lastStopNonce by remember(tab.id) { mutableIntStateOf(tab.stopNonce) }

    LaunchedEffect(tab.id, tab.url, tab.navigateNonce) {
        if (tab.url.isNotBlank() && lastAppliedNavNonces[tab.id] != tab.navigateNonce) {
            lastAppliedNavNonces[tab.id] = tab.navigateNonce
            webView.loadUrl(tab.url)
        }
    }
    LaunchedEffect(tab.id, tab.reloadNonce) {
        if (tab.reloadNonce != lastReloadNonce) {
            lastReloadNonce = tab.reloadNonce
            webView.reload()
        }
    }
    LaunchedEffect(tab.id, tab.goBackNonce) {
        if (tab.goBackNonce != lastBackNonce) {
            lastBackNonce = tab.goBackNonce
            if (webView.canGoBack()) webView.goBack()
        }
    }
    LaunchedEffect(tab.id, tab.goForwardNonce) {
        if (tab.goForwardNonce != lastForwardNonce) {
            lastForwardNonce = tab.goForwardNonce
            if (webView.canGoForward()) webView.goForward()
        }
    }
    LaunchedEffect(tab.id, tab.stopNonce) {
        if (tab.stopNonce != lastStopNonce) {
            lastStopNonce = tab.stopNonce
            webView.stopLoading()
        }
    }

    val defaultUserAgent = remember(webView) { webView.settings.userAgentString }
    LaunchedEffect(webView, desktopMode) {
        webView.settings.userAgentString = if (desktopMode) DESKTOP_USER_AGENT else defaultUserAgent
    }
    LaunchedEffect(webView, javaScriptEnabled) {
        webView.settings.javaScriptEnabled = javaScriptEnabled
    }
    LaunchedEffect(webView, textZoomPercent) {
        webView.settings.textZoom = textZoomPercent
    }
    LaunchedEffect(webView, loadImages) {
        webView.settings.loadsImagesAutomatically = loadImages
        @Suppress("DEPRECATION")
        webView.settings.blockNetworkImage = !loadImages
    }
    LaunchedEffect(webView, findActive, findQuery) {
        if (findActive && findQuery.isNotBlank()) {
            webView.setFindListener(object : WebView.FindListener {
                override fun onFindResultReceived(
                    activeMatchIndex: Int,
                    numberOfMatches: Int,
                    isDoneCounting: Boolean,
                ) {
                    if (isDoneCounting) latestFindResult(activeMatchIndex, numberOfMatches)
                }
            })
            webView.findAllAsync(findQuery)
        } else {
            webView.clearMatches()
        }
    }
    LaunchedEffect(webView, clearDataNonce) {
        if (clearDataNonce > 0) {
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                webView.clearCache(true)
                webView.clearHistory()
                webView.reload()
            }
        }
    }

    val webBgArgb = MaterialTheme.colorScheme.background.toArgb()
    AndroidView(
        factory = {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.setBackgroundColor(webBgArgb)
            webView
        },
        update = { view -> runCatching { view.setBackgroundColor(webBgArgb) } },
        modifier = modifier.testTag("browser_webview"),
    )
}
