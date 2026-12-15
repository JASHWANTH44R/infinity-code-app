package com.infinitycode.mcp.local

import android.webkit.WebView
import com.infinitycode.viewmodel.BrowserViewModel

/**
 * Process-wide handle to the live in-app browser. The ViewModel is activity-scoped and always
 * available; the WebView pool only exists while the Browser screen is composed.
 */
object BrowserRuntimeBridge {
    @Volatile
    var viewModel: BrowserViewModel? = null

    @Volatile
    var webViewPool: Map<String, WebView> = emptyMap()

    fun activeWebView(): WebView? {
        val id = viewModel?.uiState?.value?.activeTabId ?: return null
        return webViewPool[id]
    }
}