package com.infinitycode.mcp

import com.infinitycode.viewmodel.McpServersViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

@OptIn(ExperimentalCoroutinesApi::class)
class McpServersViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class FakeStore(
        var servers: MutableList<McpServer> = mutableListOf(),
        var listResult: Result<List<McpServer>>? = null,
        var upsertResult: Result<Unit> = Result.success(Unit),
        var toggleResult: Result<Unit> = Result.success(Unit),
        var removeResult: Result<Unit> = Result.success(Unit),
        var toggleGate: CompletableDeferred<Unit>? = null,
    ) : McpServerStore {
        var listCalls = 0
        val upserts = mutableListOf<McpDraft>()
        val toggles = mutableListOf<Pair<String, Boolean>>()
        val removes = mutableListOf<String>()

        override suspend fun list(): Result<List<McpServer>> {
            listCalls++
            return listResult ?: Result.success(servers.toList())
        }

        override suspend fun upsert(draft: McpDraft): Result<Unit> {
            upserts += draft
            return upsertResult
        }

        override suspend fun setEnabled(name: String, enabled: Boolean): Result<Unit> {
            toggles += name to enabled
            toggleGate?.await()
            return toggleResult
        }

        override suspend fun remove(name: String): Result<Unit> {
            removes += name
            return removeResult
        }
    }

    private fun server(name: String, saved: Boolean = true) =
        McpServer(name = name, saved = saved, config = null, statusRaw = null, error = null)

    private fun viewModel(
        store: McpServerStore,
        dbNames: suspend () -> Set<String> = { emptySet() },
        localEndpoint: () -> Pair<Int, String> = { 0 to "" },
        reaSnapshot: suspend () -> ReaPresetSnapshot = { ReaPresetSnapshot() },
    ) = McpServersViewModel(
        store = store,
        dbServerNamesProvider = dbNames,
        savedState = null,
        ioDispatcher = UnconfinedTestDispatcher(mainDispatcherRule.dispatcher.scheduler),
        localEndpointProvider = localEndpoint,
        reaSnapshotProvider = reaSnapshot,
    )

    // 4. ViewModel: load, save, toggle, delete

    @Test
    fun loadSuccessFillsStateAndCount() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha"), server("beta")))
        val vm = viewModel(store)
        advanceUntilIdle()

        assertEquals(listOf("alpha", "beta"), vm.state.value.servers.map { it.name })
        assertEquals(2, vm.state.value.serverCount)
        assertEquals(2, vm.state.value.hubCount)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.loadError)
    }

    @Test
    fun loadFailureSetsErrorAndKeepsListEmpty() = runTest {
        val store = FakeStore(listResult = Result.failure(IllegalStateException("bad config")))
        val vm = viewModel(store)
        advanceUntilIdle()

        assertEquals("bad config", vm.state.value.loadError)
        assertTrue(vm.state.value.servers.isEmpty())
        assertEquals(0, vm.state.value.hubCount)
    }

    @Test
    fun dbNameReadFailureIsTreatedAsEmpty() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha")))
        val vm = viewModel(store, dbNames = { error("db down") })
        advanceUntilIdle()

        assertTrue(vm.state.value.dbServerNames.isEmpty())
        assertEquals(listOf("alpha"), vm.state.value.servers.map { it.name })
    }

    @Test
    fun dbOwnedServerIsLockedInState() = runTest {
        val store = FakeStore(servers = mutableListOf(server("infinity_automation_mcp")))
        val vm = viewModel(store, dbNames = { setOf("infinity_automation_mcp") })
        advanceUntilIdle()

        val row = vm.state.value.rows.single()
        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertTrue(row.dbManaged)
    }

    @Test
    fun reaServerIsLockedAndTheSnapshotFeedsTheTiles() = runTest {
        val config = kotlinx.serialization.json.buildJsonObject {
            put("type", "local")
            putJsonArray("command") {
                add(kotlinx.serialization.json.JsonPrimitive("rea"))
                add(kotlinx.serialization.json.JsonPrimitive("mcp"))
            }
        }
        val print = com.infinitycode.rea.ReaMcpReconciler.fingerprint(listOf("rea", "mcp"), emptyMap())
        val store = FakeStore(
            servers = mutableListOf(
                McpServer("rea", saved = true, config = config, statusRaw = null, error = null),
            ),
        )
        val vm = viewModel(
            store,
            reaSnapshot = {
                ReaPresetSnapshot(setOf("rea"), mapOf("rea" to print))
            },
        )
        advanceUntilIdle()

        val row = vm.state.value.rows.single()
        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertTrue(row.reaManaged)
        assertEquals(setOf("rea"), vm.state.value.reaInstalled)
        assertEquals(ReaPresetTileState.ENABLED, vm.state.value.presets.first { it.spec.id == "rea_engine" }.reaState)
    }

    @Test
    fun deletingAReaManagedServerIsRefusedBeforeTheDialogOpens() = runTest {
        val store = FakeStore(servers = mutableListOf(server("craft-anything")))
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.requestRemove("craft-anything")
        advanceUntilIdle()

        assertNull(vm.state.value.pendingRemoveName)
        assertTrue(store.removes.isEmpty())
    }

    @Test
    fun saveSuccessClosesDialogAndReloads() = runTest {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()
        val loadsBefore = store.listCalls

        vm.openAdd()
        vm.updateDraft(McpDraft(name = "weather", remote = true, url = "https://example.com/mcp"))
        vm.save()
        advanceUntilIdle()

        assertNull(vm.state.value.dialog)
        assertEquals("weather", store.upserts.single().name)
        assertTrue(store.listCalls > loadsBefore)
        assertTrue(vm.messages.first() is McpScreenMessage.Saved)
    }

    @Test
    fun saveFailureKeepsDialogOpenWithMessage() = runTest {
        val store = FakeStore(upsertResult = Result.failure(IllegalStateException("boom")))
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.openAdd()
        vm.updateDraft(McpDraft(name = "weather", remote = true, url = "https://example.com/mcp"))
        vm.save()
        advanceUntilIdle()

        val dialog = vm.state.value.dialog
        assertNotNull(dialog)
        assertFalse(dialog!!.saving)
        assertEquals("boom", dialog.errorDetail)
        assertTrue(vm.messages.first() is McpScreenMessage.SaveFailed)
    }

    @Test
    fun invalidDraftIsNeverSaved() = runTest {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.openAdd()
        vm.updateDraft(McpDraft(name = "bad name!", remote = true, url = "https://example.com/mcp"))
        vm.save()
        advanceUntilIdle()

        assertTrue(store.upserts.isEmpty())
        assertNotNull(vm.state.value.dialog)
    }

    @Test
    fun toggleFailureReloadsSoTheSwitchSnapsBack() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha")))
        store.toggleResult = Result.failure(IllegalStateException("nope"))
        val vm = viewModel(store)
        advanceUntilIdle()
        val loadsBefore = store.listCalls

        vm.setEnabled("alpha", true)
        advanceUntilIdle()

        assertNull(vm.state.value.busyToggleName)
        assertTrue(store.listCalls > loadsBefore)
        val message = vm.messages.first()
        assertTrue(message is McpScreenMessage.ToggleFailed)
        assertEquals("alpha", (message as McpScreenMessage.ToggleFailed).name)
    }

    @Test
    fun toggleOffEmitsDisabledMessage() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha")))
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.setEnabled("alpha", false)
        advanceUntilIdle()

        assertTrue(vm.messages.first() is McpScreenMessage.Disabled)
    }

    @Test
    fun deleteAsksForConfirmationThenRemoves() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha")))
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.requestRemove("alpha")
        assertEquals("alpha", vm.state.value.pendingRemoveName)
        assertTrue(store.removes.isEmpty())

        vm.confirmRemove()
        advanceUntilIdle()

        assertEquals(listOf("alpha"), store.removes)
        assertNull(vm.state.value.pendingRemoveName)
        assertTrue(vm.messages.first() is McpScreenMessage.Removed)
    }

    @Test
    fun removeFailureShowsMessage() = runTest {
        val store = FakeStore(servers = mutableListOf(server("alpha")))
        store.removeResult = Result.failure(IllegalStateException("nope"))
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.requestRemove("alpha")
        vm.confirmRemove()
        advanceUntilIdle()

        assertTrue(vm.messages.first() is McpScreenMessage.RemoveFailed)
    }

    // 5. Busy handling

    @Test
    fun oneToggleAtATimeIsEnforcedAndBusyNameIsExposed() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeStore(servers = mutableListOf(server("alpha"), server("beta")))
        store.toggleGate = gate
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.setEnabled("alpha", true)
        assertEquals("alpha", vm.state.value.busyToggleName)

        vm.setEnabled("beta", true)
        assertEquals("alpha", vm.state.value.busyToggleName)
        assertEquals(1, store.toggles.size)

        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.busyToggleName)
    }

    // 6. Secrets never leak through an error message

    @Test
    fun saveFailureMessageNeverContainsDraftHeaderOrEnvValues() = runTest {
        val store = FakeStore(
            upsertResult = Result.failure(
                IllegalStateException("write failed for secret-token and env-secret"),
            ),
        )
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.openAdd()
        vm.updateDraft(
            McpDraft(
                name = "weather",
                remote = true,
                url = "https://example.com/mcp",
                headers = "Authorization: secret-token",
                env = "API_KEY=env-secret",
            ),
        )
        vm.save()
        advanceUntilIdle()

        val detail = vm.state.value.dialog!!.errorDetail.orEmpty()
        assertFalse(detail.contains("secret-token"))
        assertFalse(detail.contains("env-secret"))
        val message = vm.messages.first()
        assertTrue(message is McpScreenMessage.SaveFailed)
        assertFalse((message as McpScreenMessage.SaveFailed).detail.contains("secret-token"))
    }

    @Test
    fun presetAlreadyAddedDoesNotOpenADialog() = runTest {
        val store = FakeStore(servers = mutableListOf(server("stitch")))
        val vm = viewModel(store)
        advanceUntilIdle()
        val stitch = vm.state.value.presets.first { it.spec.id == "stitch" }

        assertTrue(stitch.added)
        vm.openPreset(stitch.spec)

        assertNull(vm.state.value.dialog)
    }

    @Test
    fun openPresetPrefillsDialog() = runTest {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()
        val stitch = vm.state.value.presets.first { it.spec.id == "stitch" }

        vm.openPreset(stitch.spec)

        assertEquals("stitch", vm.state.value.dialog!!.draft.name)
        assertEquals("https://stitch.googleapis.com/mcp", vm.state.value.dialog!!.draft.url)
    }

    @Test
    fun openLoopbackPresetUsesTheLocalPortAndDeviceKey() = runTest {
        val store = FakeStore()
        val vm = viewModel(store, localEndpoint = { 5099 to "key-1" })
        advanceUntilIdle()
        val browser = vm.state.value.presets.first { it.spec.id == "browser" }

        vm.openPreset(browser.spec)

        assertEquals("http://127.0.0.1:5099/browser", vm.state.value.dialog!!.draft.url)
        assertEquals("X-Device-Id: key-1", vm.state.value.dialog!!.draft.headers)
    }
}
