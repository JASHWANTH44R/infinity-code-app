package com.infinitycode

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.model.DeviceArch
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Regression coverage for the "Connecting to OpenCode…" no-reply bug: on a fresh launch
 * the first shown chat had no active chat id and no draft token. sendMessage() set
 * isStreaming=true, then launchTurn() hit a null turn key and returned without ever
 * starting/erroring the turn, leaving the UI stuck forever.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatTurnStartRegressionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking(Dispatchers.IO) {
            InstallPreferencesRepository(app).setActiveChatLocalId("")
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            Thread.sleep(20L)
        }
        ShadowLooper.idleMainLooper()
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    private fun prepareConnectivityAndServerHealth() {
        // Make dispatchPrompt's connectivity check pass under Robolectric.
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)

        // On OpenCode-capable arches dispatch also gates on server health. Point it at an
        // unreachable loopback port so any real attempt fails fast instead of touching a server.
        if (DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported) {
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    isServiceRunning = true,
                    isServerAlive = true,
                    lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    port = 1,
                )
            }
        }
    }

    @Test
    fun freshChatViewModelHasDraftTokenAndFirstSendNeverStrandsConnecting() {
        val chatVm = ChatViewModel(app)
        ShadowLooper.idleMainLooper()

        val initial = chatVm.chatUiState.value
        assertNull(initial.activeChatId)
        assertNotNull("Fresh chat must have a draft turn identity", initial.pendingDraftToken)

        prepareConnectivityAndServerHealth()

        chatVm.updateComposerText("hello")
        chatVm.sendMessage()

        waitUntil(timeoutMs = 5_000L) { !chatVm.chatUiState.value.isStreaming }
        val state = chatVm.chatUiState.value
        assertFalse("Turn must not remain stuck streaming/connecting", state.isStreaming)
        assertTrue("Connecting status must be cleared after setup failure", state.streamingStatus.isBlank())
        assertNotNull("User must see an actionable error instead of an endless spinner", state.errorMessage)
    }

    @Test
    fun dispatchPromptSelfHealsStateThatLostItsDraftIdentity() {
        val chatVm = ChatViewModel(app)
        ShadowLooper.idleMainLooper()

        // Simulate a legacy/restored UI state with neither activeChatId nor pendingDraftToken.
        val field = ChatViewModel::class.java.getDeclaredField("_chatUiState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = field.get(chatVm) as MutableStateFlow<ChatScreenUiState>
        stateFlow.value = ChatScreenUiState()
        assertNull(stateFlow.value.pendingDraftToken)

        prepareConnectivityAndServerHealth()
        chatVm.updateComposerText("hello after restore")
        chatVm.sendMessage()

        waitUntil(timeoutMs = 5_000L) { !chatVm.chatUiState.value.isStreaming }
        val state = chatVm.chatUiState.value
        assertNotNull("dispatchPrompt must self-heal a missing draft identity", state.pendingDraftToken)
        assertFalse("Healed turn must not remain stuck streaming/connecting", state.isStreaming)
        assertTrue("Connecting status must be cleared after setup failure", state.streamingStatus.isBlank())
        assertNotNull("User must see an actionable error instead of an endless spinner", state.errorMessage)
    }
}
