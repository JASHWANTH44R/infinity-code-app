package com.infinitycode.editor.ide

/**
 * Pure tab/buffer state for the IDE editor, independent of Android and Sora.
 *
 * Dirty tracking compares the live buffer with the last saved-on-disk text. External changes are
 * recorded on the tab so the UI can warn before overwriting. Closing a dirty tab always returns
 * [CloseDecision.PROMPT_UNSAVED]; the caller decides whether to save, discard or cancel.
 */
data class EditorBuffer(
    val id: String,
    val path: String,
    val content: String,
    val savedContent: String,
    val isReadOnly: Boolean = false,
    val externalChangeDetected: Boolean = false,
    val languageId: String = "plaintext",
) {
    val isDirty: Boolean get() = !isReadOnly && content != savedContent
}

data class EditorTabsState(
    val buffers: List<EditorBuffer> = emptyList(),
    val activeId: String? = null,
) {
    val active: EditorBuffer? get() = buffers.firstOrNull { it.id == activeId } ?: buffers.firstOrNull()
    val dirtyCount: Int get() = buffers.count { it.isDirty }
    val openPaths: List<String> get() = buffers.map { it.path }
    fun hasPath(path: String): Boolean = buffers.any { it.path == path }
}

enum class TabRejection { UNKNOWN_TAB, EMPTY_PATH, DUPLICATE_PATH, NOT_EDITABLE, TOO_MANY_TABS }
enum class CloseDecision { CLOSE, PROMPT_UNSAVED }

sealed class TabsResult {
    data class Changed(val state: EditorTabsState) : TabsResult()
    data class Rejected(val reason: TabRejection) : TabsResult()
}

class EditorTabRegistry(private val maxTabs: Int = 16) {

    fun emptyState(): EditorTabsState = EditorTabsState()

    /** Opens a file or selects the tab that already holds it (no duplicate buffers for one path). */
    fun open(
        state: EditorTabsState,
        id: String,
        path: String,
        content: String,
        languageId: String,
        isReadOnly: Boolean = false,
    ): TabsResult {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return TabsResult.Rejected(TabRejection.EMPTY_PATH)
        state.buffers.firstOrNull { it.path == cleanPath }?.let {
            if (!it.isReadOnly && isReadOnly) return TabsResult.Rejected(TabRejection.NOT_EDITABLE)
            return TabsResult.Changed(state.copy(activeId = it.id))
        }
        if (state.buffers.size >= maxTabs) return TabsResult.Rejected(TabRejection.TOO_MANY_TABS)
        val buffer = EditorBuffer(
            id = id,
            path = cleanPath,
            content = content,
            savedContent = content,
            isReadOnly = isReadOnly,
            languageId = languageId,
        )
        return TabsResult.Changed(state.copy(buffers = state.buffers + buffer, activeId = id))
    }

    fun select(state: EditorTabsState, id: String): TabsResult {
        if (state.buffers.none { it.id == id }) return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        return TabsResult.Changed(state.copy(activeId = id))
    }

    fun edit(state: EditorTabsState, id: String, content: String): TabsResult {
        val buffer = state.buffers.firstOrNull { it.id == id } ?: return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        if (buffer.isReadOnly) return TabsResult.Rejected(TabRejection.NOT_EDITABLE)
        return TabsResult.Changed(
            state.copy(buffers = state.buffers.map { if (it.id == id) it.copy(content = content) else it }),
        )
    }

    /** Marks the tab as saved after an atomic write; clears the external-change flag. */
    fun markSaved(state: EditorTabsState, id: String): TabsResult {
        if (state.buffers.none { it.id == id }) return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        return TabsResult.Changed(
            state.copy(
                buffers = state.buffers.map {
                    if (it.id == id) it.copy(savedContent = it.content, externalChangeDetected = false) else it
                },
            ),
        )
    }

    fun markExternalChange(state: EditorTabsState, id: String, changed: Boolean): TabsResult {
        if (state.buffers.none { it.id == id }) return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        return TabsResult.Changed(
            state.copy(buffers = state.buffers.map { if (it.id == id) it.copy(externalChangeDetected = changed) else it }),
        )
    }

    /** Reloads a clean tab from disk; refuses to clobber unsaved edits. */
    fun reloadFromDisk(state: EditorTabsState, id: String, diskContent: String): TabsResult {
        val buffer = state.buffers.firstOrNull { it.id == id } ?: return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        if (buffer.isDirty) return TabsResult.Rejected(TabRejection.NOT_EDITABLE)
        return TabsResult.Changed(
            state.copy(
                buffers = state.buffers.map {
                    if (it.id == id) it.copy(content = diskContent, savedContent = diskContent, externalChangeDetected = false)
                    else it
                },
            ),
        )
    }

    fun closeRequest(state: EditorTabsState, id: String): CloseDecision {
        val buffer = state.buffers.firstOrNull { it.id == id }
        return if (buffer?.isDirty == true) CloseDecision.PROMPT_UNSAVED else CloseDecision.CLOSE
    }

    fun close(state: EditorTabsState, id: String, force: Boolean = false): TabsResult {
        val index = state.buffers.indexOfFirst { it.id == id }
        if (index < 0) return TabsResult.Rejected(TabRejection.UNKNOWN_TAB)
        if (!force && state.buffers[index].isDirty) return TabsResult.Rejected(TabRejection.NOT_EDITABLE)
        val remaining = state.buffers.filterNot { it.id == id }
        val nextActive = when {
            state.activeId != id -> state.activeId
            remaining.isEmpty() -> null
            else -> remaining[(index - 1).coerceAtLeast(0)].id
        }
        return TabsResult.Changed(state.copy(buffers = remaining, activeId = nextActive))
    }

    fun closeAll(state: EditorTabsState, force: Boolean = false): TabsResult {
        if (!force && state.buffers.any { it.isDirty }) return TabsResult.Rejected(TabRejection.NOT_EDITABLE)
        return TabsResult.Changed(state.copy(buffers = emptyList(), activeId = null))
    }
}
