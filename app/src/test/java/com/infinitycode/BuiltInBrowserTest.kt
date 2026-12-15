package com.infinitycode

import android.app.Application
import android.webkit.ConsoleMessage
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.browser.BrowserAutomationScripts
import com.infinitycode.browser.BrowserUrl
import com.infinitycode.browser.LocalDevServerDetector
import com.infinitycode.browser.parseBrowserSnapshotJson
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.terminal.TerminalTabState
import com.infinitycode.ui.screens.BrowserScreen
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.screens.TerminalPane
import com.infinitycode.ui.screens.WorkspaceTab
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.BrowserViewModel
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BuiltInBrowserTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        appContext.getSharedPreferences("infinity_browser_prefs", android.content.Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun browserUrlNormalizesHostsLocalhostAndSearchFallbacks() {
        assertEquals("http://127.0.0.1:3000", BrowserUrl.normalize("127.0.0.1:3000"))
        assertEquals("http://localhost:5173/dashboard", BrowserUrl.normalize("localhost:5173/dashboard"))
        assertEquals("https://developer.android.com", BrowserUrl.normalize("https://developer.android.com"))
        assertEquals("http://example.com", BrowserUrl.normalize("example.com"))
        assertEquals("http://192.168.1.42:3000", BrowserUrl.normalize("192.168.1.42:3000"))
        assertEquals("", BrowserUrl.normalize("  "))
        assertTrue(BrowserUrl.normalize("hello world").startsWith("https://www.google.com/search?q="))
        // Non-web schemes never pass through as-is: they fall into the host/search rules.
        assertFalse(BrowserUrl.normalize("file:///etc/passwd").startsWith("file://"))
        assertFalse(BrowserUrl.normalize("intent://scan/#Intent;end").startsWith("intent://"))
    }

    @Test
    fun browserAutomationSnapshotParsesItemsAndScriptsEmbedRefsSafely() {
        val items = parseBrowserSnapshotJson(
            """[{"ref":"e0","tag":"a","text":"Home","href":"https://x.test/"},{"ref":"e1","tag":"input","type":"text","placeholder":"Search"}]""",
        )
        assertEquals(2, items.size)
        assertEquals("e0", items[0].ref)
        assertEquals("Home", items[0].text)
        assertEquals("https://x.test/", items[0].href)
        assertEquals("Search", items[1].placeholder)
        assertTrue(parseBrowserSnapshotJson("").isEmpty())
        assertTrue(parseBrowserSnapshotJson("not json").isEmpty())

        assertTrue(BrowserAutomationScripts.snapshotScript().contains("data-inf-ref"))
        assertTrue(BrowserAutomationScripts.clickByRefScript("e3").contains("data-inf-ref"))
        assertTrue(BrowserAutomationScripts.clickByTextScript("O'Brien").contains("O'Brien"))
        assertTrue(BrowserAutomationScripts.fillByRefScript("e1", "hi").contains("hi"))
        assertTrue(BrowserAutomationScripts.clickFirstFileInputScript().contains("input[type=\"file\"]"))
    }

    @Test
    fun viewModelSupportsMultipleTabsReloadCloseAllUndoAndAgentLock() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = thread(start = true) {
            runCatching {
                val client = server.accept()
                client.use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "<html><title>Local Preview</title><body>OK</body></html>"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\n\r\n$body"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }
        try {
            val vm = BrowserViewModel(appContext)
            val localUrl = "http://127.0.0.1:$port"

            // Verify real loopback HTTP server responds
            val httpResp = OkHttpClient().newCall(Request.Builder().url(localUrl).build()).execute()
            assertEquals(200, httpResp.code)
            httpResp.close()

            vm.navigateTo(localUrl)
            assertEquals(localUrl, vm.uiState.value.activeTab?.url)
            val firstTabId = vm.uiState.value.activeTab!!.id
            val initialReload = vm.uiState.value.activeTab!!.reloadNonce
            vm.requestReload()
            assertEquals(initialReload + 1, vm.uiState.value.activeTab!!.reloadNonce)

            // Open second tab and bookmark a custom local URL
            vm.openNewTab("localhost:4321")
            assertEquals(2, vm.uiState.value.tabs.size)
            assertEquals("http://localhost:4321", vm.uiState.value.activeTab?.url)
            vm.toggleBookmarkForActiveTab()
            assertTrue(vm.uiState.value.bookmarks.any { it.url == "http://localhost:4321" })

            // Record finished page -> enters history
            vm.recordWebPageFinished(
                tabId = vm.uiState.value.activeTab!!.id,
                url = "http://localhost:4321",
                title = "Astro App",
                canGoBack = true,
                canGoForward = false,
            )
            assertEquals("Astro App", vm.uiState.value.history.firstOrNull()?.title)

            // Close all tabs -> undo snapshot available -> Undo restores both tabs!
            vm.selectTab(firstTabId)
            vm.closeAllTabs()
            assertEquals(1, vm.uiState.value.tabs.size)
            assertEquals("", vm.uiState.value.activeTab?.url)
            assertNotNull(vm.uiState.value.undoCloseAllSnapshot)

            vm.undoCloseAllTabs()
            assertNull(vm.uiState.value.undoCloseAllSnapshot)
            assertEquals(2, vm.uiState.value.tabs.size)
            assertEquals(firstTabId, vm.uiState.value.activeTabId)

            // External http navigates directly (no policy toggle in the AntiGem-style browser)
            vm.navigateTo("http://192.168.1.42:3000")
            assertEquals("http://192.168.1.42:3000", vm.uiState.value.activeTab?.url)

            // Agent lock lifecycle: automation locks, Stop/unlock releases
            vm.beginAgentAutomation()
            assertTrue(vm.uiState.value.agentLocked)
            vm.unlockAgentControl()
            assertFalse(vm.uiState.value.agentLocked)

            // Bookmarks persist across a new ViewModel instance
            val freshVm = BrowserViewModel(appContext)
            assertTrue(freshVm.uiState.value.bookmarks.any { it.url == "http://localhost:4321" })
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000)
        }
    }

    @Test
    fun localDevServerDetectorParsesCommonFrameworksAndNormalizesZeroHost() {
        val vite = LocalDevServerDetector.detectLatestLocalUrl(
            listOf(
                "  VITE v5.4.0  ready in 210 ms",
                "  ➜  Local:   http://localhost:5173/",
                "  ➜  Network: use --host to expose",
            ),
        )
        assertNotNull(vite)
        assertEquals("http://localhost:5173", vite!!.url)
        assertEquals(5173, vite.port)

        val pyHttp = LocalDevServerDetector.detectLatestLocalUrl(
            listOf("Serving HTTP on 0.0.0.0 port 8000 (http://0.0.0.0:8000/) ..."),
        )
        assertNotNull(pyHttp)
        assertEquals("http://127.0.0.1:8000", pyHttp!!.url)
        assertEquals(8000, pyHttp.port)
    }

    @Test
    fun browserScreenShowsStartPageAgentBannerTabsConsoleAndCloseAllUndo() {
        val vm = BrowserViewModel(appContext)

        composeRule.setContent {
            val state = vm.uiState.collectAsStateWithLifecycle().value
            InfinityCodeTheme {
                BrowserScreen(
                    uiState = state,
                    onAddressInputChange = vm::updateAddressInput,
                    onNavigate = { url -> vm.navigateTo(url) },
                    onBack = vm::requestBack,
                    onForward = vm::requestForward,
                    onReload = vm::requestReload,
                    onStop = vm::requestStop,
                    onNewTab = { vm.openNewTab() },
                    onSelectTab = vm::selectTab,
                    onCloseTab = vm::closeTab,
                    onCloseAllTabs = vm::closeAllTabs,
                    onUndoCloseAllTabs = vm::undoCloseAllTabs,
                    onDismissUndoCloseAll = vm::dismissUndoCloseAll,
                    onToggleBookmark = vm::toggleBookmarkForActiveTab,
                    onAddBookmark = vm::addBookmark,
                    onRemoveBookmark = vm::removeBookmark,
                    onClearHistory = vm::clearHistory,
                    onClearConsole = vm::clearConsoleForActiveTab,
                    onWebPageStarted = vm::recordWebPageStarted,
                    onWebProgress = vm::recordWebProgress,
                    onWebPageFinished = vm::recordWebPageFinished,
                    onWebError = vm::recordWebError,
                    onConsoleMessage = vm::recordConsoleMessage,
                    onJsDialog = vm::onJsDialog,
                    onAnswerJsDialog = vm::answerJsDialog,
                    onUnlockAgent = vm::unlockAgentControl,
                    onConsumeUploadPath = vm::consumePendingUploadPath,
                    enableLiveWebView = false,
                )
            }
        }

        // Start page with speed dial is shown for a blank tab
        composeRule.onNodeWithTag("browser_start_page").assertIsDisplayed()

        // External plain http:// navigates directly (no policy gate)
        composeRule.onNodeWithTag("browser_address_input").performTextReplacement("http://192.168.1.90:3000")
        composeRule.onNodeWithTag("browser_address_input").performImeAction()
        composeRule.onNodeWithTag("browser_blocked_banner").assertDoesNotExist()
        assertEquals("http://192.168.1.90:3000", vm.uiState.value.activeTab?.url)

        // Agent lock banner appears while locked; Stop unlocks
        vm.lockAgentControl()
        composeRule.onNodeWithTag("browser_agent_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_agent_stop_button").performClick()
        composeRule.onNodeWithTag("browser_agent_banner").assertDoesNotExist()
        assertFalse(vm.uiState.value.agentLocked)

        // Console panel displays recorded console output
        vm.recordConsoleMessage(
            tabId = vm.uiState.value.activeTab!!.id,
            level = ConsoleMessage.MessageLevel.ERROR,
            message = "Uncaught ReferenceError: foo is not defined",
            sourceId = "app.js",
            lineNumber = 42,
        )
        composeRule.onNodeWithTag("browser_console_button").performClick()
        composeRule.onNodeWithTag("browser_console_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Uncaught ReferenceError: foo is not defined").assertIsDisplayed()

        // Tabs sheet -> Close All -> Undo restores tabs
        composeRule.onNodeWithTag("browser_tabs_button").performClick()
        composeRule.onNodeWithTag("browser_tabs_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_new_tab_button").performClick()
        composeRule.onNodeWithTag("browser_tabs_button").assertTextContains("2")

        composeRule.onNodeWithTag("browser_tabs_button").performClick()
        composeRule.onNodeWithTag("browser_close_all_tabs_button").performClick()
        composeRule.onNodeWithTag("browser_undo_close_all_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_undo_close_all_button").performClick()
        composeRule.onNodeWithTag("browser_tabs_button").assertTextContains("2")
    }

    @Test
    fun terminalPaneOffersOpenInBrowserForDetectedLocalServer() {
        var openedUrl: String? = null
        val tab = TerminalTabState(
            id = "term_1",
            title = "bash",
            isRunning = true,
            renderedLines = listOf(
                AnnotatedString("npm run dev"),
                AnnotatedString("- Local: http://localhost:3000"),
            ),
        )
        composeRule.setContent {
            InfinityCodeTheme {
                TerminalPane(
                    state = TerminalUiState(tabs = listOf(tab), activeTabId = tab.id),
                    onEnsureTab = {},
                    onNewTab = {},
                    onSelectTab = {},
                    onCloseTab = {},
                    onSendInput = { _, _ -> },
                    onSendRawBytes = {},
                    onSendCtrlC = {},
                    onToggleCtrl = {},
                    onToggleAlt = {},
                    onResize = { _, _ -> },
                    onClear = {},
                    onKill = {},
                    onRestart = {},
                    onCopyText = { "" },
                    onOpenLocalServerInBrowser = { openedUrl = it },
                )
            }
        }

        composeRule.onNodeWithTag("terminal_open_in_browser_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_open_in_browser_button").performClick()
        assertEquals("http://localhost:3000", openedUrl)
    }

    @Test
    fun browserIsLocatedInSettingsNotHomeTabsAndHasBackNavigation() {
        assertFalse(WorkspaceTab.entries.any { it.name == "BROWSER" || it.tag == "nav_tab_browser" })
        assertEquals(
            listOf("nav_tab_home", "nav_tab_projects", "nav_tab_terminal", "nav_tab_settings"),
            WorkspaceTab.entries.map { it.tag },
        )

        var openedBrowser = false
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                    onOpenBrowser = { openedBrowser = true },
                )
            }
        }

        composeRule.onNodeWithTag("settings_browser_button").performScrollTo().performClick()
        assertTrue(openedBrowser)
    }

    @Test
    fun settingsSearchFiltersCardsByKeyword() {
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                    onOpenBrowser = {},
                )
            }
        }

        composeRule.onNodeWithTag("settings_search_input").performTextReplacement("haptics")
        // Appearance card (haptics toggle) stays; unrelated cards are filtered out.
        composeRule.onNodeWithTag("settings_haptics_switch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Runtime & AI Management").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_search_no_results").assertDoesNotExist()

        composeRule.onNodeWithTag("settings_search_input").performTextReplacement("zzzz-no-match")
        composeRule.onNodeWithTag("settings_search_no_results").assertIsDisplayed()
    }

    @Test
    fun browserScreenShowsExitBackButtonWhenOpenedFromSettings() {
        val vm = BrowserViewModel(appContext)
        var exited = false
        composeRule.setContent {
            val state = vm.uiState.collectAsStateWithLifecycle().value
            InfinityCodeTheme {
                BrowserScreen(
                    uiState = state,
                    onAddressInputChange = vm::updateAddressInput,
                    onNavigate = { url -> vm.navigateTo(url) },
                    onBack = vm::requestBack,
                    onForward = vm::requestForward,
                    onReload = vm::requestReload,
                    onStop = vm::requestStop,
                    onNewTab = { vm.openNewTab() },
                    onSelectTab = vm::selectTab,
                    onCloseTab = vm::closeTab,
                    onCloseAllTabs = vm::closeAllTabs,
                    onUndoCloseAllTabs = vm::undoCloseAllTabs,
                    onDismissUndoCloseAll = vm::dismissUndoCloseAll,
                    onToggleBookmark = vm::toggleBookmarkForActiveTab,
                    onAddBookmark = vm::addBookmark,
                    onRemoveBookmark = vm::removeBookmark,
                    onClearHistory = vm::clearHistory,
                    onClearConsole = vm::clearConsoleForActiveTab,
                    onWebPageStarted = vm::recordWebPageStarted,
                    onWebProgress = vm::recordWebProgress,
                    onWebPageFinished = vm::recordWebPageFinished,
                    onWebError = vm::recordWebError,
                    onConsoleMessage = vm::recordConsoleMessage,
                    onJsDialog = vm::onJsDialog,
                    onAnswerJsDialog = vm::answerJsDialog,
                    onUnlockAgent = vm::unlockAgentControl,
                    onConsumeUploadPath = vm::consumePendingUploadPath,
                    enableLiveWebView = false,
                    onExitBrowser = { exited = true },
                )
            }
        }

        composeRule.onNodeWithTag("browser_exit_button").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_exit_button").performClick()
        assertTrue(exited)
    }
}
