package com.infinitycode

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.floatingchat.FloatingChatBridge
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.floatingchat.FloatingChatBubbleOverlay
import com.infinitycode.floatingchat.FloatingChatCommandHandler
import com.infinitycode.floatingchat.FloatingChatSnapshot
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.SettingsUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatingChatBubbleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application

    private class FakeOverlayHost : FloatingChatBubbleController.OverlayHostContract {
        var showCalls = 0
        var updateCalls = 0
        var hideCalls = 0
        var isShown = false
        var lastExpanded = false
        var lastSnapshot = FloatingChatSnapshot()
        var lastX = 0
        var lastY = 0

        override fun showBubble(
            posX: Int,
            posY: Int,
            expanded: Boolean,
            snapshot: FloatingChatSnapshot,
        ): Boolean {
            showCalls++
            isShown = true
            lastExpanded = expanded
            lastSnapshot = snapshot
            lastX = posX
            lastY = posY
            return true
        }

        override fun update(
            expanded: Boolean,
            snapshot: FloatingChatSnapshot,
            posX: Int,
            posY: Int,
        ) {
            updateCalls++
            lastExpanded = expanded
            lastSnapshot = snapshot
            lastX = posX
            lastY = posY
        }

        override fun hide() {
            hideCalls++
            isShown = false
        }
    }

    private fun sampleMessage(text: String, role: MessageRole = MessageRole.USER): ChatMessageEntity {
        return ChatMessageEntity(
            id = "msg_${text.hashCode()}",
            chatLocalId = "chat_1",
            role = role.value,
            content = text,
            createdAtMs = 1_000L,
        )
    }

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        FloatingChatBubbleController.resetForTest()
        FloatingChatBridge.resetForTest()
    }

    @After
    fun tearDown() {
        FloatingChatBubbleController.resetForTest()
        FloatingChatBridge.resetForTest()
    }

    @Test
    fun bubbleShowsOnlyWhenEnabledAndBackgroundedDuringActiveChat() {
        val fakeHost = FakeOverlayHost()
        FloatingChatBubbleController.permissionCheckOverride = { true }
        FloatingChatBubbleController.overlayHostFactoryOverride = { fakeHost }

        assertTrue(FloatingChatBubbleController.enable(appContext))
        shadowOf(Looper.getMainLooper()).idle()

        // 1. Backgrounded without any active chat -> must stay hidden
        FloatingChatBridge.setAppInForeground(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertEquals(0, fakeHost.showCalls)

        // 2. Active chat arrives while still foregrounded -> must stay hidden
        FloatingChatBridge.setAppInForeground(true)
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_1",
                title = "Refactor API",
                messages = listOf(sampleMessage("Hello OpenCode")),
                isServerAlive = true,
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)

        // 3. Backgrounded during active chat -> bubble appears
        FloatingChatBridge.setAppInForeground(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertTrue(fakeHost.isShown)

        // 4. Returning to foreground -> bubble hides
        FloatingChatBridge.setAppInForeground(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertFalse(fakeHost.isShown)
    }

    @Test
    fun bubbleHidesWhenChatEndsOrAppIsForceStopped() {
        val fakeHost = FakeOverlayHost()
        FloatingChatBubbleController.permissionCheckOverride = { true }
        FloatingChatBubbleController.overlayHostFactoryOverride = { fakeHost }

        FloatingChatBubbleController.enable(appContext)
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_1",
                title = "Active Chat",
                messages = listOf(sampleMessage("Hi")),
                isServerAlive = true,
            ),
        )
        FloatingChatBridge.setAppInForeground(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(FloatingChatBubbleController.uiState.value.isBubbleVisible)

        // Chat ends / cleared -> bubble disappears immediately
        FloatingChatBridge.publishSnapshot(FloatingChatSnapshot())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertFalse(fakeHost.isShown)

        // Re-activate chat -> bubble returns, then force-stop / task removal clears state permanently
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_2",
                title = "Second Chat",
                messages = listOf(sampleMessage("Working")),
                isStreaming = true,
                isServerAlive = true,
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(FloatingChatBubbleController.uiState.value.isBubbleVisible)

        FloatingChatBubbleController.onForceStoppedOrTaskRemoved()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isEnabled)
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertFalse(fakeHost.isShown)
    }

    @Test
    fun compactWindowForwardsComposerAndExpandToFullAppStartsMainActivity() {
        val fakeHost = FakeOverlayHost()
        FloatingChatBubbleController.permissionCheckOverride = { true }
        FloatingChatBubbleController.overlayHostFactoryOverride = { fakeHost }

        var sentPrompt: String? = null
        var stopped = false
        FloatingChatBridge.registerCommandHandler(
            object : FloatingChatCommandHandler {
                override fun sendFromFloatingBubble(prompt: String) {
                    sentPrompt = prompt
                }

                override fun stopFromFloatingBubble() {
                    stopped = true
                }
            },
        )

        FloatingChatBubbleController.enable(appContext)
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_1",
                title = "Debug Session",
                messages = listOf(sampleMessage("Fix test")),
                isServerAlive = true,
            ),
        )
        FloatingChatBridge.setAppInForeground(false)
        shadowOf(Looper.getMainLooper()).idle()

        // Tap bubble -> opens compact chat window
        FloatingChatBubbleController.setExpanded(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(FloatingChatBubbleController.uiState.value.isExpanded)
        assertTrue(fakeHost.lastExpanded)

        // Live streaming snapshot propagates into compact window
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_1",
                title = "Debug Session",
                messages = listOf(sampleMessage("Fix test")),
                isStreaming = true,
                streamingText = "Checking build logs…",
                isServerAlive = true,
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Checking build logs…", fakeHost.lastSnapshot.streamingText)

        assertTrue(FloatingChatBridge.stopStreaming())
        assertTrue(stopped)
        assertTrue(FloatingChatBridge.sendMessage("Add unit test"))
        assertEquals("Add unit test", sentPrompt)

        // Expand to full app -> hides bubble and starts MainActivity with EXTRA_EXPAND_FROM_BUBBLE
        FloatingChatBubbleController.expandToFullApp(appContext)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        val startedIntent = shadowOf(appContext).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(MainActivity::class.java.name, startedIntent.component?.className)
        assertTrue(startedIntent.getBooleanExtra(FloatingChatBubbleController.EXTRA_EXPAND_FROM_BUBBLE, false))
    }

    @Test
    fun draggingToScreenEdgeOrRemoveTargetDismissesBubble() {
        val fakeHost = FakeOverlayHost()
        FloatingChatBubbleController.permissionCheckOverride = { true }
        FloatingChatBubbleController.overlayHostFactoryOverride = { fakeHost }

        FloatingChatBubbleController.enable(appContext)
        FloatingChatBridge.publishSnapshot(
            FloatingChatSnapshot(
                chatLocalId = "chat_1",
                title = "Chat",
                messages = listOf(sampleMessage("Hi")),
                isServerAlive = true,
            ),
        )
        FloatingChatBridge.setAppInForeground(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(FloatingChatBubbleController.uiState.value.isBubbleVisible)

        val density = 2f
        val sizePx = (FloatingChatBubbleOverlay.BUBBLE_SIZE_DP * density).toInt() // 112px
        val screenW = 1080
        val screenH = 2400

        // Center of screen is NOT a dismiss
        assertFalse(
            FloatingChatBubbleOverlay.isEdgeOrRemoveDismiss(
                bubbleX = 480,
                bubbleY = 800,
                bubbleSizePx = sizePx,
                rawTouchX = 536f,
                screenWidth = screenW,
                screenHeight = screenH,
                density = density,
            ),
        )

        // Dragged to left edge -> dismisses
        assertTrue(
            FloatingChatBubbleOverlay.isEdgeOrRemoveDismiss(
                bubbleX = -25,
                bubbleY = 700,
                bubbleSizePx = sizePx,
                rawTouchX = 10f,
                screenWidth = screenW,
                screenHeight = screenH,
                density = density,
            ),
        )

        // Dragged to bottom-center Remove target -> dismisses
        assertTrue(
            FloatingChatBubbleOverlay.isEdgeOrRemoveDismiss(
                bubbleX = (screenW - sizePx) / 2,
                bubbleY = (screenH - 82f * density - sizePx / 2f).toInt(),
                bubbleSizePx = sizePx,
                rawTouchX = screenW / 2f,
                screenWidth = screenW,
                screenHeight = screenH,
                density = density,
            ),
        )

        FloatingChatBubbleController.dismissBubble()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FloatingChatBubbleController.uiState.value.isBubbleVisible)
        assertTrue(FloatingChatBubbleController.uiState.value.dismissedByUser)
    }

    @Test
    fun settingsToggleExplainsPermissionAndDeniedHidesToggleWithoutCrashing() {
        var permissionGranted = false
        FloatingChatBubbleController.permissionCheckOverride = { permissionGranted }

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
                )
            }
        }

        // Toggle visible and OFF initially
        composeRule.onNodeWithTag("floating_chat_bubble_toggle")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOff()

        // Tapping ON without permission shows plain-language explanation dialog
        composeRule.onNodeWithTag("floating_chat_bubble_toggle").performClick()
        composeRule.onNodeWithTag("floating_chat_bubble_rationale_dialog").assertIsDisplayed()

        // Denying hides the toggle with explanation instead of crashing
        composeRule.onNodeWithTag("floating_chat_bubble_cancel_button").performClick()
        composeRule.onNodeWithTag("floating_chat_bubble_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("floating_chat_bubble_denied_explanation")
            .performScrollTo()
            .assertIsDisplayed()

        // Once user grants permission later and refreshes, toggle reappears and can turn ON
        permissionGranted = true
        FloatingChatBubbleController.refreshPermissionState(appContext)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("floating_chat_bubble_toggle")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("floating_chat_bubble_toggle").assertIsOn()
        assertTrue(FloatingChatBubbleController.uiState.value.isEnabled)
    }

    @Test
    fun realOverlayViewAttachesUpdatesToCompactWindowAndDetachesCleanly() {
        var expandedFlag = false
        var dismissedFlag = false
        var fullAppExpanded = false
        val overlay = FloatingChatBubbleOverlay(
            context = appContext,
            onBubblePositionChanged = { _, _ -> },
            onToggleExpanded = { expandedFlag = it },
            onExpandToFullApp = { fullAppExpanded = true },
            onDismissBubble = { dismissedFlag = true },
            onSendMessage = { true },
            onStopStreaming = { true },
        )
        val snapshot = FloatingChatSnapshot(
            chatLocalId = "chat_real",
            title = "Overlay Check",
            messages = listOf(
                sampleMessage("Hello", MessageRole.USER),
                sampleMessage("Working on it", MessageRole.ASSISTANT),
            ),
            isStreaming = true,
            streamingText = "Streaming delta",
            activeModelLabel = "opencode/big-pickle",
            isServerAlive = true,
        )

        assertTrue(overlay.showBubble(posX = 24, posY = 200, expanded = false, snapshot = snapshot))
        overlay.update(expanded = true, snapshot = snapshot, posX = 24, posY = 200)
        overlay.update(expanded = false, snapshot = snapshot, posX = 48, posY = 260)
        overlay.hide()
        assertFalse(expandedFlag)
        assertFalse(dismissedFlag)
        assertFalse(fullAppExpanded)
    }
}
