package com.infinitycode.mcp.local

import android.webkit.WebView
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import com.infinitycode.browser.BrowserAutomationScripts
import com.infinitycode.browser.BrowserConsoleEntry
import com.infinitycode.browser.BrowserSnapshotItem
import com.infinitycode.browser.BrowserTabState
import com.infinitycode.browser.parseBrowserSnapshotJson
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Browser preset (AntiGem-style): drives Infinity Code's in-app browser tabs, reads pages
 * as structured snapshots with stable element refs, and acts on them (click, type, scroll,
 * eval) while the tab shows the agent-lock banner. Batch independent steps with
 * [TOOL_BATCH]. Tab management works whenever the app is open; page actions need the
 * Browser screen composed because the WebView only exists while it is visible.
 */
class BrowserToolset : LocalMcpToolset {

    override val path: String = "/browser"
    override val serverName: String = "browser_mcp"
    override val instructions: String =
        "Control the in-app browser AntiGem-style: browser_read_page returns interactive " +
            "elements with refs; act on them with browser_computer / browser_form_input. " +
            "Open the Browser screen in Infinity Code before page actions."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_OPEN_URL,
            description = "Open a URL in the in-app browser.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("url" to McpSchemas.string("URL to open.")),
                required = listOf("url"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_LIST_TABS,
            description = "List the open browser tabs with their ids, titles and URLs.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_ACTIVE_TAB,
            description = "Return the active browser tab.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_SELECT_TAB,
            description = "Make a tab active by id.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("tab_id" to McpSchemas.string("Tab id from browser_list_tabs.")),
                required = listOf("tab_id"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_SWITCH_TAB,
            description = "Show this tab in the browser (make it the active tab).",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("tab_id" to McpSchemas.string("Tab id from browser_list_tabs.")),
                required = listOf("tab_id"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_CLOSE_TAB,
            description = "Close a tab by id.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("tab_id" to McpSchemas.string("Tab id from browser_list_tabs.")),
                required = listOf("tab_id"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_BACK,
            description = "Go back in the active tab.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_FORWARD,
            description = "Go forward in the active tab.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_RELOAD,
            description = "Reload the active tab.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_PAGE_TEXT,
            description = "Read the visible text of the active page (requires the Browser screen to be open).",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_CONSOLE,
            description = "Return the active tab's console log entries.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_READ_PAGE,
            description = "Snapshot the page's interactive elements with stable refs (e0, e1, …) for browser_computer / browser_form_input.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_FIND,
            description = "Find interactive elements whose visible text contains the query; returns their refs.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("query" to McpSchemas.string("Text to search for.")),
                required = listOf("query"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_COMPUTER,
            description = "Act on the page: click (ref or text), type into a field (ref + value), or scroll (scroll_down/scroll_up).",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "action" to McpSchemas.string("click, type, scroll_down or scroll_up."),
                    "ref" to McpSchemas.string("Element ref from browser_read_page."),
                    "text" to McpSchemas.string("Visible text to click when no ref is given."),
                    "value" to McpSchemas.string("Text to type for the type action."),
                ),
                required = listOf("action"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_FORM_INPUT,
            description = "Fill a form field by ref with a value.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "ref" to McpSchemas.string("Element ref from browser_read_page."),
                    "value" to McpSchemas.string("Value to set."),
                ),
                required = listOf("ref", "value"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_EVAL_JS,
            description = "Evaluate JavaScript in the active page and return its result as a string.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("script" to McpSchemas.string("JavaScript to evaluate.")),
                required = listOf("script"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_SET_VIEW_MODE,
            description = "Switch the active tab between desktop and mobile view mode.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("desktop" to McpSchemas.boolean("True for desktop view mode.")),
                required = listOf("desktop"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_LOCK,
            description = "Lock or unlock agent control of the browser tab (shows/hides the agent banner).",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("locked" to McpSchemas.boolean("True to lock, false to unlock.")),
                required = listOf("locked"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_HANDLE_DIALOG,
            description = "Answer the page's pending JavaScript dialog (alert/confirm/prompt).",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "accept" to McpSchemas.boolean("True to accept/OK, false to cancel."),
                    "prompt_text" to McpSchemas.string("Text for prompt dialogs."),
                ),
                required = listOf("accept"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_UPLOAD_FILE,
            description = "Upload an on-device file through the page's first file input.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("path" to McpSchemas.string("Absolute path of the file on this device.")),
                required = listOf("path"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_BATCH,
            description = "Run several browser tools in order in one call. Each call is {name, arguments}.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "calls" to JSONObject().put("type", "array").put("description", "Array of {name, arguments} calls."),
                ),
                required = listOf("calls"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult {
        val viewModel = BrowserRuntimeBridge.viewModel
            ?: return mcpFail("The in-app browser is not available yet. Open the Browser screen first.")

        if (toolName == TOOL_BATCH) {
            val calls = arguments.optJSONArray("calls") ?: return mcpFail("Pass a calls array.")
            val results = JSONArray()
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val name = call.optString("name", "")
                if (name == TOOL_BATCH) {
                    results.put(JSONObject().put("name", name).put("error", "browser_batch cannot be nested"))
                    continue
                }
                val args = call.optJSONObject("arguments") ?: JSONObject()
                val single = execute(name, args)
                val entry = JSONObject().put("name", name).put("is_error", single.isError)
                runCatching { JSONObject(single.contentText) }.fold(
                    onSuccess = { entry.put("result", it) },
                    onFailure = { entry.put("message", single.contentText) },
                )
                results.put(entry)
            }
            return mcpJson(JSONObject().put("count", results.length()).put("results", results))
        }

        return when (toolName) {
            TOOL_OPEN_URL -> {
                val url = arguments.optString("url", "").trim()
                if (url.isEmpty()) return mcpFail("Pass a url.")
                withContext(Dispatchers.Main) { viewModel.openUrlInBrowserTab(url) }
                val active = viewModel.uiState.value.activeTab
                mcpJson(
                    JSONObject()
                        .put("opened", true)
                        .put("active_tab", tabJson(active)),
                )
            }

            TOOL_LIST_TABS -> {
                val state = viewModel.uiState.value
                val array = JSONArray()
                state.tabs.forEach { array.put(tabJson(it).put("active", it.id == state.activeTabId)) }
                mcpJson(JSONObject().put("count", state.tabs.size).put("tabs", array))
            }

            TOOL_ACTIVE_TAB -> mcpJson(tabJson(viewModel.uiState.value.activeTab))

            TOOL_SELECT_TAB, TOOL_SWITCH_TAB -> {
                val id = arguments.optString("tab_id", "").trim()
                if (id.isEmpty()) return mcpFail("Pass a tab_id.")
                withContext(Dispatchers.Main) { viewModel.selectTab(id) }
                mcpOk("Tab $id selected.")
            }

            TOOL_CLOSE_TAB -> {
                val id = arguments.optString("tab_id", "").trim()
                if (id.isEmpty()) return mcpFail("Pass a tab_id.")
                withContext(Dispatchers.Main) { viewModel.closeTab(id) }
                mcpOk("Tab $id closed.")
            }

            TOOL_BACK -> {
                withContext(Dispatchers.Main) { viewModel.requestBack() }
                mcpOk("Requested back navigation.")
            }

            TOOL_FORWARD -> {
                withContext(Dispatchers.Main) { viewModel.requestForward() }
                mcpOk("Requested forward navigation.")
            }

            TOOL_RELOAD -> {
                withContext(Dispatchers.Main) { viewModel.requestReload() }
                mcpOk("Requested reload.")
            }

            TOOL_PAGE_TEXT -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be read.")
                viewModel.beginAgentAutomation()
                val text = evaluateJs(webView, "document.body ? document.body.innerText : ''")
                mcpJson(JSONObject().put("url", viewModel.uiState.value.activeTab?.url.orEmpty()).put("text", text))
            }

            TOOL_CONSOLE -> {
                val activeId = viewModel.uiState.value.activeTabId
                val logs = viewModel.uiState.value.consoleLogs.filter { it.tabId == activeId }
                val array = JSONArray()
                logs.forEach { array.put(consoleJson(it)) }
                mcpJson(JSONObject().put("count", logs.size).put("entries", array))
            }

            TOOL_READ_PAGE -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be read.")
                viewModel.beginAgentAutomation()
                val items = snapshotItems(webView)
                val array = JSONArray()
                items.forEach { array.put(snapshotItemJson(it)) }
                val active = viewModel.uiState.value.activeTab
                mcpJson(
                    JSONObject()
                        .put("url", active?.url.orEmpty())
                        .put("title", active?.displayTitle.orEmpty())
                        .put("count", items.size)
                        .put("items", array),
                )
            }

            TOOL_FIND -> {
                val query = arguments.optString("query", "").trim()
                if (query.isEmpty()) return mcpFail("Pass a query.")
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be read.")
                viewModel.beginAgentAutomation()
                val matches = snapshotItems(webView).filter {
                    it.text.contains(query, ignoreCase = true) ||
                        it.placeholder.contains(query, ignoreCase = true)
                }
                val array = JSONArray()
                matches.forEach { array.put(snapshotItemJson(it)) }
                mcpJson(JSONObject().put("query", query).put("count", matches.size).put("items", array))
            }

            TOOL_COMPUTER -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be controlled.")
                viewModel.beginAgentAutomation()
                val action = arguments.optString("action", "").trim()
                val ref = arguments.optString("ref", "").trim()
                val text = arguments.optString("text", "").trim()
                val value = arguments.optString("value", "")
                val outcome = when (action) {
                    "click" -> when {
                        ref.isNotBlank() -> evaluateJs(webView, BrowserAutomationScripts.clickByRefScript(ref))
                        text.isNotBlank() -> evaluateJs(webView, BrowserAutomationScripts.clickByTextScript(text))
                        else -> return mcpFail("Pass a ref or text to click.")
                    }
                    "type" -> {
                        if (ref.isBlank()) return mcpFail("Pass a ref to type into.")
                        evaluateJs(webView, BrowserAutomationScripts.fillByRefScript(ref, value))
                    }
                    "scroll_down" -> evaluateJs(webView, BrowserAutomationScripts.scrollScript(600))
                    "scroll_up" -> evaluateJs(webView, BrowserAutomationScripts.scrollScript(-600))
                    else -> return mcpFail("Unknown action '$action'. Use click, type, scroll_down or scroll_up.")
                }
                mcpJson(JSONObject().put("action", action).put("result", outcome))
            }

            TOOL_FORM_INPUT -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be controlled.")
                val ref = arguments.optString("ref", "").trim()
                if (ref.isBlank()) return mcpFail("Pass a ref (from browser_read_page).")
                viewModel.beginAgentAutomation()
                val outcome = evaluateJs(
                    webView,
                    BrowserAutomationScripts.fillByRefScript(ref, arguments.optString("value", "")),
                )
                mcpJson(JSONObject().put("ref", ref).put("result", outcome))
            }

            TOOL_EVAL_JS -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be evaluated.")
                val script = arguments.optString("script", "")
                if (script.isBlank()) return mcpFail("Pass a script.")
                viewModel.beginAgentAutomation()
                val result = evaluateJs(webView, script)
                mcpJson(JSONObject().put("result", result))
            }

            TOOL_SET_VIEW_MODE -> {
                val desktop = arguments.optBoolean("desktop", false)
                withContext(Dispatchers.Main) { viewModel.setDesktopMode(desktop) }
                mcpOk(if (desktop) "Desktop view mode on." else "Mobile view mode on.")
            }

            TOOL_LOCK -> {
                val locked = arguments.optBoolean("locked", false)
                withContext(Dispatchers.Main) {
                    if (locked) viewModel.lockAgentControl() else viewModel.unlockAgentControl()
                }
                mcpOk(if (locked) "Browser locked to agent control." else "Browser unlocked.")
            }

            TOOL_HANDLE_DIALOG -> {
                val pending = viewModel.uiState.value.pendingJsDialog
                    ?: return mcpFail("No JavaScript dialog is waiting.")
                val accept = arguments.optBoolean("accept", false)
                val promptText = if (arguments.has("prompt_text")) arguments.optString("prompt_text", "") else null
                withContext(Dispatchers.Main) { viewModel.answerJsDialog(accept, promptText) }
                mcpOk("Dialog answered (was: ${pending.kind}).")
            }

            TOOL_UPLOAD_FILE -> {
                val webView = BrowserRuntimeBridge.activeWebView()
                    ?: return mcpFail("Open the Browser screen in Infinity Code so the page can be controlled.")
                val path = arguments.optString("path", "").trim()
                if (path.isEmpty()) return mcpFail("Pass a path.")
                viewModel.beginAgentAutomation()
                viewModel.setPendingUploadPath(path)
                val outcome = evaluateJs(webView, BrowserAutomationScripts.clickFirstFileInputScript())
                mcpJson(JSONObject().put("path", path).put("result", outcome))
            }

            else -> mcpFail("Unknown browser tool '$toolName'.")
        }
    }

    private suspend fun snapshotItems(webView: WebView): List<BrowserSnapshotItem> =
        parseBrowserSnapshotJson(evaluateJs(webView, BrowserAutomationScripts.snapshotScript()))

    private fun snapshotItemJson(item: BrowserSnapshotItem): JSONObject = JSONObject()
        .put("ref", item.ref)
        .put("tag", item.tag)
        .put("type", item.type)
        .put("text", item.text)
        .put("href", item.href)
        .put("name", item.name)
        .put("placeholder", item.placeholder)

    private fun tabJson(tab: BrowserTabState?): JSONObject {
        if (tab == null) return JSONObject().put("present", false)
        return JSONObject()
            .put("id", tab.id)
            .put("title", tab.displayTitle)
            .put("url", tab.url)
            .put("loading", tab.isLoading)
            .put("page_error", tab.pageErrorMessage ?: JSONObject.NULL)
    }

    private fun consoleJson(entry: BrowserConsoleEntry): JSONObject = JSONObject()
        .put("level", entry.level.name.lowercase())
        .put("message", entry.message)
        .put("source", entry.source)
        .put("line", entry.lineNumber)

    private suspend fun evaluateJs(webView: WebView, script: String): String =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                webView.evaluateJavascript(script) { result ->
                    continuation.resume(decodeJsString(result))
                }
            }
        }

    private fun decodeJsString(result: String?): String {
        if (result.isNullOrBlank() || result == "null") return ""
        return runCatching {
            (JSONTokener(result).nextValue() as? String) ?: result
        }.getOrDefault(result)
    }

    private companion object {
        const val TOOL_OPEN_URL = "browser_open_url"
        const val TOOL_LIST_TABS = "browser_list_tabs"
        const val TOOL_ACTIVE_TAB = "browser_get_active_tab"
        const val TOOL_SELECT_TAB = "browser_select_tab"
        const val TOOL_SWITCH_TAB = "browser_switch_tab"
        const val TOOL_CLOSE_TAB = "browser_close_tab"
        const val TOOL_BACK = "browser_back"
        const val TOOL_FORWARD = "browser_forward"
        const val TOOL_RELOAD = "browser_reload"
        const val TOOL_PAGE_TEXT = "browser_get_page_text"
        const val TOOL_CONSOLE = "browser_console_logs"
        const val TOOL_READ_PAGE = "browser_read_page"
        const val TOOL_FIND = "browser_find"
        const val TOOL_COMPUTER = "browser_computer"
        const val TOOL_FORM_INPUT = "browser_form_input"
        const val TOOL_EVAL_JS = "browser_eval_js"
        const val TOOL_SET_VIEW_MODE = "browser_set_view_mode"
        const val TOOL_LOCK = "browser_lock"
        const val TOOL_HANDLE_DIALOG = "browser_handle_dialog"
        const val TOOL_UPLOAD_FILE = "browser_upload_file"
        const val TOOL_BATCH = "browser_batch"
    }
}
