package com.infinitycode.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide state used by the foreground-service **Exit app** action to avoid silently
 * discarding user work. Editors/chat publish their live state here; the service reads the same
 * snapshot before deciding whether to exit immediately or ask [MainActivity] for confirmation.
 */
data class ExitSafetySnapshot(
    val unsavedEditorTabs: Int = 0,
    val activeChatStreams: Int = 0,
    val installOrMaintenanceInProgress: Boolean = false,
) {
    val hasUnsavedEditorChanges: Boolean get() = unsavedEditorTabs > 0

    val hasRiskyWork: Boolean
        get() = unsavedEditorTabs > 0 || activeChatStreams > 0 || installOrMaintenanceInProgress

    /** Short, user-facing lines shown in the Exit confirmation dialog. */
    fun riskReasons(): List<String> = buildList {
        if (unsavedEditorTabs > 0) {
            add(
                if (unsavedEditorTabs == 1) {
                    "You have 1 unsaved editor file. Those changes will be lost."
                } else {
                    "You have $unsavedEditorTabs unsaved editor files. Those changes will be lost."
                },
            )
        }
        if (activeChatStreams > 0) {
            add("An AI response is still streaming. It will be stopped.")
        }
        if (installOrMaintenanceInProgress) {
            add("A Linux/OpenCode install or maintenance task is running. It will be cancelled.")
        }
    }
}

object ExitSafetyRegistry {
    private val _state = MutableStateFlow(ExitSafetySnapshot())
    val state: StateFlow<ExitSafetySnapshot> = _state.asStateFlow()

    fun setUnsavedEditorTabs(count: Int) {
        _state.update { it.copy(unsavedEditorTabs = count.coerceAtLeast(0)) }
    }

    fun setActiveChatStreams(count: Int) {
        _state.update { it.copy(activeChatStreams = count.coerceAtLeast(0)) }
    }

    fun setInstallOrMaintenanceInProgress(inProgress: Boolean) {
        _state.update { it.copy(installOrMaintenanceInProgress = inProgress) }
    }

    fun snapshot(): ExitSafetySnapshot = _state.value

    fun hasRiskyWork(): Boolean = snapshot().hasRiskyWork

    fun riskReasons(): List<String> = snapshot().riskReasons()

    internal fun resetForTesting() {
        _state.value = ExitSafetySnapshot()
    }
}