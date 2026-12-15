package com.infinitycode.floatingchat

import com.infinitycode.data.db.ChatMessageEntity
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class FloatingChatSnapshot(
    val chatLocalId: String? = null,
    val title: String = "Infinity Code",
    val messages: List<ChatMessageEntity> = emptyList(),
    val isStreaming: Boolean = false,
    val streamingText: String = "",
    val streamingStatus: String = "",
    val activeModelLabel: String = "",
    val errorMessage: String? = null,
    val isServerAlive: Boolean = false,
) {
    /** Bubble appears only during an actual active conversation (never on empty/idle Home). */
    val hasActiveChat: Boolean
        get() = !chatLocalId.isNullOrBlank() && (messages.isNotEmpty() || isStreaming)
}

interface FloatingChatCommandHandler {
    fun sendFromFloatingBubble(prompt: String)
    fun stopFromFloatingBubble()
}

/**
 * Purely event-driven bridge connecting [com.infinitycode.viewmodel.ChatViewModel] and
 * [com.infinitycode.InfinityApplication] foreground/background callbacks to
 * [FloatingChatBubbleController] with zero idle polling.
 */
object FloatingChatBridge {

    private val _isAppInForeground = MutableStateFlow(true)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _snapshot = MutableStateFlow(FloatingChatSnapshot())
    val snapshot: StateFlow<FloatingChatSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var handlerRef: WeakReference<FloatingChatCommandHandler>? = null

    fun setAppInForeground(inForeground: Boolean) {
        if (_isAppInForeground.value != inForeground) {
            _isAppInForeground.value = inForeground
        }
    }

    fun registerCommandHandler(handler: FloatingChatCommandHandler) {
        handlerRef = WeakReference(handler)
    }

    fun publishSnapshot(next: FloatingChatSnapshot) {
        if (_snapshot.value != next) {
            _snapshot.value = next
        }
    }

    fun sendMessage(prompt: String): Boolean {
        val cleaned = prompt.trim()
        if (cleaned.isEmpty()) return false
        val handler = handlerRef?.get() ?: return false
        handler.sendFromFloatingBubble(cleaned)
        return true
    }

    fun stopStreaming(): Boolean {
        val handler = handlerRef?.get() ?: return false
        handler.stopFromFloatingBubble()
        return true
    }

    fun resetForTest() {
        _isAppInForeground.value = true
        _snapshot.value = FloatingChatSnapshot()
        handlerRef = null
    }
}
