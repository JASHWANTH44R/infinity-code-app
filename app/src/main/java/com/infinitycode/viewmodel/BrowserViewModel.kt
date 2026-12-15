package com.infinitycode.viewmodel

import android.app.Application
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.browser.BrowserBookmark
import com.infinitycode.browser.BrowserConsoleEntry
import com.infinitycode.browser.BrowserConsoleLevel
import com.infinitycode.browser.BrowserHistoryEntry
import com.infinitycode.browser.BrowserJsDialogState
import com.infinitycode.browser.BrowserTabState
import com.infinitycode.browser.BrowserUiState
import com.infinitycode.browser.BrowserUrl
import com.infinitycode.browser.ClosedTabsUndoSnapshot
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        BrowserUiState(
            bookmarks = loadBookmarks(),
            history = loadHistory(),
        ),
    )
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    fun openNewTab(initialUrl: String = "") {
        val freshTab = BrowserTabState(title = "New Tab")
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs + freshTab,
                activeTabId = freshTab.id,
            )
        }
        if (initialUrl.isNotBlank()) {
            navigateTo(initialUrl, tabId = freshTab.id)
        }
    }

    fun openUrlInBrowserTab(rawUrl: String) {
        val active = _uiState.value.activeTab
        if (active != null && active.url.isBlank()) {
            navigateTo(rawUrl, tabId = active.id)
        } else {
            openNewTab(initialUrl = rawUrl)
        }
    }

    fun selectTab(tabId: String) {
        _uiState.update { state ->
            if (state.tabs.any { it.id == tabId }) {
                state.copy(activeTabId = tabId)
            } else {
                state
            }
        }
    }

    fun closeTab(tabId: String) {
        cancelLoadingWatchdog(tabId)
        _uiState.update { state ->
            val remaining = state.tabs.filterNot { it.id == tabId }
            val nextTabs = remaining.ifEmpty { listOf(BrowserTabState()) }
            val nextActive = if (state.activeTabId == tabId || nextTabs.none { it.id == state.activeTabId }) {
                nextTabs.last().id
            } else {
                state.activeTabId
            }
            val prunedLogs = state.consoleLogs.filterNot { it.tabId == tabId }
            state.copy(
                tabs = nextTabs,
                activeTabId = nextActive,
                consoleLogs = prunedLogs,
            )
        }
    }

    fun closeAllTabs() {
        _uiState.update { state ->
            val previousTabs = state.tabs
            val previousActive = state.activeTabId
            val replacement = BrowserTabState()
            state.copy(
                tabs = listOf(replacement),
                activeTabId = replacement.id,
                undoCloseAllSnapshot = ClosedTabsUndoSnapshot(
                    tabs = previousTabs,
                    previousActiveTabId = previousActive,
                ),
            )
        }
    }

    fun undoCloseAllTabs() {
        _uiState.update { state ->
            val snap = state.undoCloseAllSnapshot ?: return@update state
            if (snap.tabs.isEmpty()) {
                return@update state.copy(undoCloseAllSnapshot = null)
            }
            val restoredActive = snap.previousActiveTabId
                ?.takeIf { id -> snap.tabs.any { it.id == id } }
                ?: snap.tabs.first().id
            state.copy(
                tabs = snap.tabs,
                activeTabId = restoredActive,
                undoCloseAllSnapshot = null,
            )
        }
    }

    fun dismissUndoCloseAll() {
        _uiState.update { it.copy(undoCloseAllSnapshot = null) }
    }

    fun updateAddressInput(input: String) {
        val activeId = _uiState.value.activeTab?.id ?: return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) tab.copy(addressInput = input) else tab
                },
            )
        }
    }

    fun navigateTo(rawInput: String, tabId: String? = null) {
        val targetId = tabId ?: _uiState.value.activeTab?.id ?: return
        val normalized = BrowserUrl.normalize(rawInput)
        if (normalized.isBlank()) {
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map { tab ->
                        if (tab.id == targetId) {
                            tab.copy(
                                url = "",
                                addressInput = "",
                                title = "New Tab",
                                blockedUrlMessage = null,
                                pageErrorMessage = null,
                            )
                        } else tab
                    },
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == targetId) {
                        tab.copy(
                            url = normalized,
                            addressInput = normalized,
                            blockedUrlMessage = null,
                            pageErrorMessage = null,
                            isLoading = true,
                            progress = 10,
                            navigateNonce = tab.navigateNonce + 1,
                        )
                    } else tab
                },
            )
        }
    }

    fun requestBack() {
        val activeId = _uiState.value.activeTab?.id ?: return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) tab.copy(goBackNonce = tab.goBackNonce + 1) else tab
                },
            )
        }
    }

    fun requestForward() {
        val activeId = _uiState.value.activeTab?.id ?: return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) tab.copy(goForwardNonce = tab.goForwardNonce + 1) else tab
                },
            )
        }
    }

    fun requestReload() {
        val active = _uiState.value.activeTab ?: return
        if (active.url.isBlank()) return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == active.id) {
                        tab.copy(
                            blockedUrlMessage = null,
                            pageErrorMessage = null,
                            reloadNonce = tab.reloadNonce + 1,
                        )
                    } else tab
                },
            )
        }
    }

    fun requestStop() {
        val activeId = _uiState.value.activeTab?.id ?: return
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == activeId) {
                        tab.copy(isLoading = false, stopNonce = tab.stopNonce + 1)
                    } else tab
                },
            )
        }
    }

    fun recordWebPageStarted(tabId: String, url: String) {
        armLoadingWatchdog(tabId)
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(
                            url = url,
                            addressInput = url,
                            isLoading = true,
                            blockedUrlMessage = null,
                            pageErrorMessage = null,
                        )
                    } else tab
                },
            )
        }
    }

    fun recordWebProgress(tabId: String, progress: Int, title: String?) {
        _uiState.update { state ->
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(
                            progress = progress.coerceIn(0, 100),
                            title = title?.takeIf { it.isNotBlank() } ?: tab.title,
                        )
                    } else tab
                },
            )
        }
    }

    fun recordWebPageFinished(
        tabId: String,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) {
        cancelLoadingWatchdog(tabId)
        var resolvedTitle = title?.trim().orEmpty()
        if (resolvedTitle.isBlank()) {
            resolvedTitle = url
        }
        _uiState.update { state ->
            val updatedTabs = state.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        url = url,
                        addressInput = url,
                        title = resolvedTitle,
                        isLoading = false,
                        progress = 100,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                    )
                } else tab
            }
            val nextHistory = if (url.isNotBlank() && url != "about:blank") {
                val filtered = state.history.filterNot { it.url == url }.take(MAX_HISTORY_ENTRIES - 1)
                val next = listOf(BrowserHistoryEntry(title = resolvedTitle, url = url)) + filtered
                saveHistory(next)
                next
            } else {
                state.history
            }
            state.copy(tabs = updatedTabs, history = nextHistory)
        }
    }

    fun recordWebError(tabId: String, description: String) {
        cancelLoadingWatchdog(tabId)
        _uiState.update { state ->
            val log = BrowserConsoleEntry(
                tabId = tabId,
                level = BrowserConsoleLevel.ERROR,
                message = description,
                source = "WebView",
            )
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(
                            isLoading = false,
                            pageErrorMessage = description,
                        )
                    } else tab
                },
                consoleLogs = (state.consoleLogs + log).takeLast(MAX_CONSOLE_LOGS),
            )
        }
    }

    fun recordConsoleMessage(
        tabId: String,
        level: ConsoleMessage.MessageLevel,
        message: String,
        sourceId: String,
        lineNumber: Int,
    ) {
        val mapped = when (level) {
            ConsoleMessage.MessageLevel.ERROR -> BrowserConsoleLevel.ERROR
            ConsoleMessage.MessageLevel.WARNING -> BrowserConsoleLevel.WARN
            ConsoleMessage.MessageLevel.LOG,
            ConsoleMessage.MessageLevel.DEBUG,
            -> BrowserConsoleLevel.LOG
            ConsoleMessage.MessageLevel.TIP -> BrowserConsoleLevel.INFO
        }
        recordConsoleEntry(
            tabId = tabId,
            level = mapped,
            message = message,
            source = sourceId,
            lineNumber = lineNumber,
        )
    }

    fun recordConsoleEntry(
        tabId: String,
        level: BrowserConsoleLevel,
        message: String,
        source: String = "",
        lineNumber: Int = 0,
    ) {
        if (message.isBlank()) return
        val entry = BrowserConsoleEntry(
            tabId = tabId,
            level = level,
            message = message,
            source = source,
            lineNumber = lineNumber,
        )
        _uiState.update { state ->
            state.copy(consoleLogs = (state.consoleLogs + entry).takeLast(MAX_CONSOLE_LOGS))
        }
    }

    // -------------------------------------------------------------------------
    // AntiGem-style session controls: loading watchdog, agent lock, JS dialogs, upload
    // -------------------------------------------------------------------------

    private val loadingWatchdogs = mutableMapOf<String, Job>()
    private var agentUnlockJob: Job? = null
    private var pendingJsResult: JsResult? = null

    @Volatile
    private var pendingUploadPath: String? = null

    private fun armLoadingWatchdog(tabId: String) {
        loadingWatchdogs.remove(tabId)?.cancel()
        loadingWatchdogs[tabId] = viewModelScope.launch {
            delay(LOAD_WATCHDOG_MS)
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
            if (tab != null && tab.isLoading) {
                recordWebError(tabId, "Page is taking too long to load")
                _uiState.update { state ->
                    state.copy(
                        tabs = state.tabs.map { t ->
                            if (t.id == tabId) t.copy(isLoading = false, stopNonce = t.stopNonce + 1) else t
                        },
                    )
                }
            }
            loadingWatchdogs.remove(tabId)
        }
    }

    private fun cancelLoadingWatchdog(tabId: String) {
        loadingWatchdogs.remove(tabId)?.cancel()
    }

    /** Locks the browser to agent control (shown as a banner with a Stop action). */
    fun lockAgentControl() {
        agentUnlockJob?.cancel()
        _uiState.update { it.copy(agentLocked = true) }
    }

    fun unlockAgentControl() {
        agentUnlockJob?.cancel()
        agentUnlockJob = null
        _uiState.update { it.copy(agentLocked = false) }
    }

    /** Marks an automation action: locks the tab and auto-unlocks after inactivity. */
    fun beginAgentAutomation() {
        lockAgentControl()
        agentUnlockJob = viewModelScope.launch {
            delay(AGENT_LOCK_TIMEOUT_MS)
            _uiState.update { it.copy(agentLocked = false) }
        }
    }

    /** Registers a page JS dialog; returns true when the screen shows it (always). */
    fun onJsDialog(
        tabId: String,
        kind: String,
        message: String,
        defaultValue: String,
        result: JsResult,
    ): Boolean {
        pendingJsResult = result
        _uiState.update { state ->
            state.copy(
                pendingJsDialog = BrowserJsDialogState(
                    tabId = tabId,
                    kind = kind,
                    message = message,
                    defaultValue = defaultValue,
                ),
            )
        }
        return true
    }

    fun answerJsDialog(accepted: Boolean, promptText: String? = null) {
        val result = pendingJsResult
        pendingJsResult = null
        _uiState.update { it.copy(pendingJsDialog = null) }
        if (result != null) {
            if (accepted) {
                if (promptText != null && result is JsPromptResult) {
                    result.confirm(promptText)
                } else {
                    result.confirm()
                }
            } else {
                result.cancel()
            }
        }
    }

    /** Arms the next file chooser to receive [path] instead of opening the system picker. */
    fun setPendingUploadPath(path: String) {
        pendingUploadPath = path.takeIf { it.isNotBlank() }
    }

    fun consumePendingUploadPath(): String? {
        val path = pendingUploadPath
        pendingUploadPath = null
        return path
    }

    fun setFindActive(active: Boolean) {
        _uiState.update {
            it.copy(findActive = active, findQuery = if (active) it.findQuery else "", findMatches = 0, findMatchIndex = 0)
        }
    }

    fun updateFindQuery(query: String) {
        _uiState.update { it.copy(findQuery = query) }
    }

    fun recordFindResult(activeMatchIndex: Int, matches: Int) {
        _uiState.update { it.copy(findMatchIndex = activeMatchIndex, findMatches = matches) }
    }

    fun setDesktopMode(enabled: Boolean) {
        _uiState.update { it.copy(desktopMode = enabled) }
    }

    fun setJavaScriptEnabled(enabled: Boolean) {
        _uiState.update { it.copy(javaScriptEnabled = enabled) }
    }

    fun setTextZoomPercent(percent: Int) {
        _uiState.update { it.copy(textZoomPercent = percent.coerceIn(50, 200)) }
    }

    fun zoomIn() = setTextZoomPercent(_uiState.value.textZoomPercent + 10)

    fun zoomOut() = setTextZoomPercent(_uiState.value.textZoomPercent - 10)

    fun resetZoom() = setTextZoomPercent(100)

    fun setLoadImages(enabled: Boolean) {
        _uiState.update { it.copy(loadImages = enabled) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(bannerMessage = message) }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun requestClearBrowsingData() {
        _uiState.update { it.copy(clearDataNonce = it.clearDataNonce + 1) }
    }

    fun clearConsoleForActiveTab() {        val activeId = _uiState.value.activeTab?.id ?: return
        _uiState.update { state ->
            state.copy(consoleLogs = state.consoleLogs.filterNot { it.tabId == activeId })
        }
    }

    fun toggleBookmarkForActiveTab() {
        val active = _uiState.value.activeTab ?: return
        val currentUrl = active.url.trim()
        if (currentUrl.isBlank() || currentUrl == "about:blank") return

        _uiState.update { state ->
            val existing = state.bookmarks.firstOrNull { it.url == currentUrl }
            val nextBookmarks = if (existing != null) {
                state.bookmarks.filterNot { it.id == existing.id }
            } else {
                listOf(
                    BrowserBookmark(
                        title = active.displayTitle,
                        url = currentUrl,
                        isDefaultShortcut = false,
                    ),
                ) + state.bookmarks
            }
            saveBookmarks(nextBookmarks)
            state.copy(bookmarks = nextBookmarks)
        }
    }

    fun addBookmark(title: String, rawUrl: String) {
        val normalized = BrowserUrl.normalize(rawUrl)
        if (normalized.isBlank()) return
        val cleanTitle = title.trim().ifBlank { normalized }
        _uiState.update { state ->
            if (state.bookmarks.any { it.url == normalized }) return@update state
            val next = listOf(
                BrowserBookmark(title = cleanTitle, url = normalized, isDefaultShortcut = false),
            ) + state.bookmarks
            saveBookmarks(next)
            state.copy(bookmarks = next)
        }
    }

    fun removeBookmark(bookmarkId: String) {
        _uiState.update { state ->
            val next = state.bookmarks.filterNot { it.id == bookmarkId }
            saveBookmarks(next)
            state.copy(bookmarks = next)
        }
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY_JSON).apply()
        _uiState.update { it.copy(history = emptyList()) }
    }

    private fun loadBookmarks(): List<BrowserBookmark> {
        val raw = prefs.getString(KEY_BOOKMARKS_JSON, null)
        if (raw.isNullOrBlank()) {
            val defaults = defaultLocalBookmarks()
            saveBookmarks(defaults)
            return defaults
        }
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val url = obj.optString("url")
                    if (url.isNotBlank()) {
                        add(
                            BrowserBookmark(
                                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                                title = obj.optString("title").ifBlank { url },
                                url = url,
                                isDefaultShortcut = obj.optBoolean("default", false),
                            ),
                        )
                    }
                }
            }
        }.getOrElse { defaultLocalBookmarks() }
    }

    private fun saveBookmarks(bookmarks: List<BrowserBookmark>) {
        val arr = JSONArray()
        bookmarks.forEach { bm ->
            arr.put(
                JSONObject().apply {
                    put("id", bm.id)
                    put("title", bm.title)
                    put("url", bm.url)
                    put("default", bm.isDefaultShortcut)
                },
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS_JSON, arr.toString()).apply()
    }

    private fun loadHistory(): List<BrowserHistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val url = obj.optString("url")
                    if (url.isNotBlank()) {
                        add(
                            BrowserHistoryEntry(
                                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                                title = obj.optString("title").ifBlank { url },
                                url = url,
                                visitedAtMs = obj.optLong("visitedAtMs", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(history: List<BrowserHistoryEntry>) {
        val arr = JSONArray()
        history.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("url", item.url)
                    put("visitedAtMs", item.visitedAtMs)
                },
            )
        }
        prefs.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "infinity_browser_prefs"
        private const val KEY_BOOKMARKS_JSON = "bookmarks_json"
        private const val KEY_HISTORY_JSON = "history_json"
        private const val MAX_CONSOLE_LOGS = 250
        private const val MAX_HISTORY_ENTRIES = 80
        private const val LOAD_WATCHDOG_MS = 15_000L
        private const val AGENT_LOCK_TIMEOUT_MS = 120_000L

        fun defaultLocalBookmarks(): List<BrowserBookmark> = listOf(
            BrowserBookmark(
                id = "preset_3000",
                title = "Local Dev :3000",
                url = "http://127.0.0.1:3000",
                isDefaultShortcut = true,
            ),
            BrowserBookmark(
                id = "preset_5173",
                title = "Vite :5173",
                url = "http://localhost:5173",
                isDefaultShortcut = true,
            ),
            BrowserBookmark(
                id = "preset_8000",
                title = "Python / API :8000",
                url = "http://127.0.0.1:8000",
                isDefaultShortcut = true,
            ),
            BrowserBookmark(
                id = "preset_8080",
                title = "Web Server :8080",
                url = "http://127.0.0.1:8080",
                isDefaultShortcut = true,
            ),
        )
    }
}
