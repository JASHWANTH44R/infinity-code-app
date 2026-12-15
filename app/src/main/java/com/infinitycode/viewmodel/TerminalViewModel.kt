package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.LinuxDistro
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.terminal.GuestEnvironmentDetector
import com.infinitycode.terminal.PtyTerminalSession
import com.infinitycode.terminal.TerminalTabState
import com.infinitycode.terminal.emulator.CommandOutcome
import com.infinitycode.terminal.emulator.TerminalCommandRunner
import com.infinitycode.terminal.emulator.TerminalSessionIo
import com.infinitycode.terminal.emulator.TermuxEmulatorBridge
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TerminalUiState(
    val tabs: List<TerminalTabState> = emptyList(),
    val activeTabId: String? = null,
    val activeDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val activeWorkingDir: String = "/root/workspace",
    val ctrlSticky: Boolean = false,
    val altSticky: Boolean = false,
) {
    val activeTab: TerminalTabState?
        get() = tabs.firstOrNull { it.id == activeTabId }
}

class TerminalViewModel(application: Application) : AndroidViewModel(application) {

    private val prootRunner = ProotRunner(application)
    private val prefsRepo = InstallPreferencesRepository(application)

    private val sessions = LinkedHashMap<String, PtyTerminalSession>()
    private val collectors = LinkedHashMap<String, Job>()

    /**
     * One Termux emulator per session. Kept in the ViewModel (not the View) so background sessions
     * keep accumulating scrollback while the app is away and are reattached instantly on return.
     */
    private val emulators = LinkedHashMap<String, TermuxEmulatorBridge>()

    private val _uiState = MutableStateFlow(TerminalUiState())
    val uiState: StateFlow<TerminalUiState> = _uiState.asStateFlow()

    private var customEnvVars: Map<String, String> = emptyMap()

    init {
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { prefs ->
                if (prefs.isLoaded) {
                    customEnvVars = prefs.customEnvVars
                    _uiState.update { it.copy(activeDistro = prefs.selectedDistro) }
                }
            }
        }
        // Feed the foreground-service notification with the live terminal tab count.
        viewModelScope.launch {
            _uiState.collect { EnvironmentCoordinator.updateTerminalSessionCount(it.tabs.size) }
        }
        // "Exit" from the notification: close every terminal session.
        viewModelScope.launch {
            EnvironmentCoordinator.exitRequests.collect {
                sessions.keys.toList().forEach { closeTab(it) }
            }
        }
    }

    fun bindProject(project: ProjectEntity?) {
        val targetDir = project?.linuxGuestPath?.ifBlank { "/root/workspace" } ?: "/root/workspace"
        _uiState.update { it.copy(activeWorkingDir = targetDir) }
    }

    fun ensureAtLeastOneTab(workingDirOverride: String? = null) {
        if (sessions.isEmpty()) {
            createTab(workingDirOverride = workingDirOverride)
        }
    }

    fun createTab(
        distroOverride: LinuxDistro? = null,
        workingDirOverride: String? = null,
    ): String {
        val distro = distroOverride ?: _uiState.value.activeDistro
        val cwd = workingDirOverride?.ifBlank { null } ?: _uiState.value.activeWorkingDir
        val rootfs = prootRunner.rootfsDir(distro)
        val guestEnv = GuestEnvironmentDetector.detect(rootfs, distro)
        val session = PtyTerminalSession(
            distro = distro,
            workingDir = cwd,
            guestEnv = guestEnv,
            extraEnv = customEnvVars,
            processFactory = PtyTerminalSession.defaultProotProcessFactory(prootRunner),
        )
        sessions[session.id] = session
        val bridge = TermuxEmulatorBridge(
            columns = 80,
            rows = 24,
            cellWidthPixels = 8,
            cellHeightPixels = 18,
            onWrite = { bytes, offset, count -> session.sendBytes(bytes.copyOfRange(offset, offset + count)) },
            onTitle = { title -> if (title.isNotBlank()) session.rename(title) },
        )
        emulators[session.id] = bridge
        session.rawSink = { bytes, count -> bridge.feed(bytes, count) }
        val job = viewModelScope.launch {
            session.state.collect { tabSnapshot ->
                _uiState.update { state ->
                    val exists = state.tabs.any { it.id == tabSnapshot.id }
                    val updated = if (exists) {
                        state.tabs.map { if (it.id == tabSnapshot.id) tabSnapshot else it }
                    } else {
                        state.tabs + tabSnapshot
                    }
                    state.copy(tabs = updated)
                }
            }
        }
        collectors[session.id] = job
        _uiState.update { it.copy(activeTabId = session.id) }
        session.start()
        return session.id
    }

    fun selectTab(tabId: String) {
        if (sessions.containsKey(tabId)) {
            _uiState.update { it.copy(activeTabId = tabId) }
        }
    }

    fun closeTab(tabId: String) {
        collectors.remove(tabId)?.cancel()
        sessions.remove(tabId)?.dispose()
        emulators.remove(tabId)
        _uiState.update { state ->
            val remaining = state.tabs.filterNot { it.id == tabId }
            val nextActive = if (state.activeTabId == tabId) remaining.lastOrNull()?.id else state.activeTabId
            state.copy(tabs = remaining, activeTabId = nextActive)
        }
    }

    fun sendInputText(rawText: String, appendNewline: Boolean = false) {
        val session = activeSession() ?: return
        val ctrl = _uiState.value.ctrlSticky
        val alt = _uiState.value.altSticky

        if (ctrl && rawText.length == 1) {
            val ch = rawText[0].uppercaseChar()
            if (ch in '@'..'_' || ch in 'A'..'Z') {
                val ctrlByte = (ch.code and 0x1F).toByte()
                session.sendBytes(if (alt) byteArrayOf(0x1B, ctrlByte) else byteArrayOf(ctrlByte))
                _uiState.update { it.copy(ctrlSticky = false, altSticky = false) }
                return
            }
        }

        val payload = buildString {
            if (alt) append('\u001b')
            append(rawText)
            if (appendNewline) append('\r')
        }
        session.sendText(payload)
        if (ctrl || alt) {
            _uiState.update { it.copy(ctrlSticky = false, altSticky = false) }
        }
    }

    fun sendSpecialSequence(bytes: ByteArray) {
        val session = activeSession() ?: return
        val alt = _uiState.value.altSticky
        val payload = if (alt && (bytes.isEmpty() || bytes[0] != 0x1B.toByte())) {
            byteArrayOf(0x1B) + bytes
        } else {
            bytes
        }
        session.sendBytes(payload)
        if (_uiState.value.ctrlSticky || alt) {
            _uiState.update { it.copy(ctrlSticky = false, altSticky = false) }
        }
    }

    fun sendCtrlC() {
        activeSession()?.sendCtrlC()
        if (_uiState.value.ctrlSticky || _uiState.value.altSticky) {
            _uiState.update { it.copy(ctrlSticky = false, altSticky = false) }
        }
    }

    fun toggleCtrlSticky() {
        _uiState.update { it.copy(ctrlSticky = !it.ctrlSticky) }
    }

    fun toggleAltSticky() {
        _uiState.update { it.copy(altSticky = !it.altSticky) }
    }

    fun resizeActiveTab(cols: Int, rows: Int) {
        activeSession()?.resize(cols, rows)
    }

    fun clearActiveTab() {
        val session = activeSession() ?: return
        session.clear()
        emulators[session.id]?.clearTranscript()
    }

    fun killActiveProcess() {
        activeSession()?.killProcess()
    }

    fun restartActiveTab() {
        activeSession()?.start()
    }

    fun getActiveCopyText(): String {
        val session = activeSession() ?: return ""
        val transcript = emulators[session.id]?.transcriptText().orEmpty()
        return transcript.ifEmpty { session.getCopyableText() }
    }

    fun emulatorFor(tabId: String?): TermuxEmulatorBridge? = tabId?.let { emulators[it] }

    fun renameTab(tabId: String, title: String) {
        sessions[tabId]?.rename(title)
    }

    /**
     * "Run this command" API for installers, REA and agents, driven through the live session with
     * output capture. ProotRunner callers are unaffected; this is an additional path.
     */
    suspend fun runCommandInActive(command: String, timeoutMs: Long = 120_000): CommandOutcome? {
        val id = _uiState.value.activeTabId ?: return null
        val session = sessions[id] ?: return null
        val bridge = emulators[id] ?: return null
        val io = object : TerminalSessionIo {
            override fun sendCommand(command: String) = session.sendText(command + "\r")
            override fun transcript(): String = bridge.transcriptText()
            override fun isAlive(): Boolean = session.state.value.isRunning
        }
        return TerminalCommandRunner(io).run(command, timeoutMs)
    }

    private fun activeSession(): PtyTerminalSession? =
        _uiState.value.activeTabId?.let { sessions[it] }

    override fun onCleared() {
        collectors.values.forEach { it.cancel() }
        collectors.clear()
        sessions.values.forEach { it.dispose() }
        sessions.clear()
        emulators.clear()
        EnvironmentCoordinator.updateTerminalSessionCount(0)
        super.onCleared()
    }
}
