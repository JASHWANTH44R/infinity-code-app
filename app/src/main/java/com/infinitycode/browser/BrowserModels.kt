package com.infinitycode.browser

import java.util.UUID

enum class BrowserConsoleLevel(val label: String) {
    LOG("LOG"),
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR"),
}

data class BrowserConsoleEntry(
    val id: String = UUID.randomUUID().toString(),
    val tabId: String,
    val level: BrowserConsoleLevel,
    val message: String,
    val source: String = "",
    val lineNumber: Int = 0,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class BrowserBookmark(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val isDefaultShortcut: Boolean = false,
)

data class BrowserHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val visitedAtMs: Long = System.currentTimeMillis(),
)

data class BrowserTabState(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New Tab",
    val url: String = "",
    val addressInput: String = "",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val navigateNonce: Int = 0,
    val reloadNonce: Int = 0,
    val goBackNonce: Int = 0,
    val goForwardNonce: Int = 0,
    val stopNonce: Int = 0,
    val blockedUrlMessage: String? = null,
    val pageErrorMessage: String? = null,
) {
    val displayTitle: String
        get() = title.ifBlank { url.ifBlank { "New Tab" } }
}

data class ClosedTabsUndoSnapshot(
    val tabs: List<BrowserTabState>,
    val previousActiveTabId: String?,
)

/** A JavaScript dialog (alert/confirm/prompt) the active page is waiting on. */
data class BrowserJsDialogState(
    val id: String = UUID.randomUUID().toString(),
    val tabId: String,
    val kind: String,
    val message: String,
    val defaultValue: String = "",
)

data class BrowserUiState(
    val tabs: List<BrowserTabState> = listOf(BrowserTabState()),
    val activeTabId: String? = tabs.firstOrNull()?.id,
    val bookmarks: List<BrowserBookmark> = emptyList(),
    val history: List<BrowserHistoryEntry> = emptyList(),
    val consoleLogs: List<BrowserConsoleEntry> = emptyList(),
    val undoCloseAllSnapshot: ClosedTabsUndoSnapshot? = null,
    val bannerMessage: String? = null,
    /** AntiGem-style browser controls. */
    val findActive: Boolean = false,
    val findQuery: String = "",
    val findMatchIndex: Int = 0,
    val findMatches: Int = 0,
    val desktopMode: Boolean = false,
    val javaScriptEnabled: Boolean = true,
    val textZoomPercent: Int = 100,
    val loadImages: Boolean = true,
    val clearDataNonce: Int = 0,
    /** True while an agent (browser MCP tool) is driving the active tab. */
    val agentLocked: Boolean = false,
    val pendingJsDialog: BrowserJsDialogState? = null,
) {
    val activeTab: BrowserTabState?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    fun consoleLogsForActiveTab(): List<BrowserConsoleEntry> {
        val activeId = activeTab?.id ?: return emptyList()
        return consoleLogs.filter { it.tabId == activeId }
    }
}
