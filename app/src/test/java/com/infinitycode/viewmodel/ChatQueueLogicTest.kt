package com.infinitycode.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the stranded "Queued: ..." prompt bug: a prompt typed in a new
 * chat while another chat's turn was still running (or the server was briefly down) must
 * dispatch exactly when its own chat is active, no turn is streaming, and the server is
 * alive — and must stay queued (never dropped, never sent into the wrong chat) otherwise.
 */
class ChatQueueLogicTest {

    @Test
    fun drainsWhenOwnChatActiveIdleAndServerAlive() {
        assertTrue(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = "chat-2",
                activeChatId = "chat-2",
                isStreaming = false,
                isServerAlive = true,
            ),
        )
    }

    @Test
    fun nullChatIdFromBrandNewChatDrainsIntoActiveChat() {
        // Typed before the new chat's local session existed (chatLocalId was null).
        assertTrue(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = null,
                activeChatId = "chat-2",
                isStreaming = false,
                isServerAlive = true,
            ),
        )
        assertTrue(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = null,
                activeChatId = null,
                isStreaming = false,
                isServerAlive = true,
            ),
        )
    }

    @Test
    fun staysQueuedWhileAnotherTurnIsStreaming() {
        assertFalse(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = "chat-2",
                activeChatId = "chat-2",
                isStreaming = true,
                isServerAlive = true,
            ),
        )
    }

    @Test
    fun staysQueuedWhileServerIsDown() {
        assertFalse(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = "chat-2",
                activeChatId = "chat-2",
                isStreaming = false,
                isServerAlive = false,
            ),
        )
    }

    @Test
    fun staysQueuedWhenUserIsInAnotherChat() {
        assertFalse(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = "chat-2",
                activeChatId = "chat-1",
                isStreaming = false,
                isServerAlive = true,
            ),
        )
    }

    @Test
    fun draftQueueOnlyDrainsIntoItsMatchingNewChat() {
        assertTrue(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = null,
                activeChatId = null,
                isStreaming = false,
                isServerAlive = true,
                queuedDraftToken = "draft-a",
                activeDraftToken = "draft-a",
            ),
        )
        assertFalse(
            shouldDrainQueuedPrompt(
                queuedChatLocalId = null,
                activeChatId = null,
                isStreaming = false,
                isServerAlive = true,
                queuedDraftToken = "draft-a",
                activeDraftToken = "draft-b",
            ),
        )
    }

    @Test
    fun bindingDraftMovesItsQueueToTheNewRoomChatOnly() {
        val draftPrompt = QueuedPrompt(text = "first", pendingDraftToken = "draft-a")
        val otherDraftPrompt = QueuedPrompt(text = "other", pendingDraftToken = "draft-b")
        val bound = listOf(draftPrompt, otherDraftPrompt).bindDraftPromptsToChat("draft-a", "chat-1")

        assertEquals("chat-1", bound[0].chatLocalId)
        assertEquals(null, bound[0].pendingDraftToken)
        assertTrue(bound[0].belongsToActiveChat("chat-1", null))
        assertFalse(bound[0].belongsToActiveChat("chat-2", null))
        assertEquals("draft-b", bound[1].pendingDraftToken)
        assertEquals(null, bound[1].chatLocalId)
    }

    @Test
    fun draftQueuedPromptDoesNotLeakIntoAnotherChat() {
        val prompt = QueuedPrompt(text = "hello", pendingDraftToken = "draft-a")
        assertTrue(prompt.belongsToActiveChat(activeChatId = null, activeDraftToken = "draft-a"))
        assertFalse(prompt.belongsToActiveChat(activeChatId = "chat-1", activeDraftToken = null))
        assertFalse(prompt.belongsToActiveChat(activeChatId = null, activeDraftToken = "draft-b"))
    }
}
