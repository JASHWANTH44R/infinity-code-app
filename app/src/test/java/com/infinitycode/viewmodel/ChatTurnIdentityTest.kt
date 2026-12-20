package com.infinitycode.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Unit coverage for the fresh-chat turn identity that keeps launchTurn from silently bailing. */
class ChatTurnIdentityTest {

    @Test
    fun healsStateWithNeitherActiveChatNorDraftToken() {
        val bare = ChatScreenUiState()
        val healed = ensureChatTurnIdentity(bare) { "draft-healed" }

        assertEquals("draft-healed", healed.pendingDraftToken)
        assertEquals(null, healed.activeChatId)
    }

    @Test
    fun keepsExistingDraftToken() {
        val existing = ChatScreenUiState(pendingDraftToken = "draft-existing")
        val result = ensureChatTurnIdentity(existing) { "draft-new" }

        assertSame(existing, result)
        assertEquals("draft-existing", result.pendingDraftToken)
    }

    @Test
    fun keepsActiveChatIdentityEvenWithoutDraftToken() {
        val active = ChatScreenUiState(activeChatId = "chat-1", pendingDraftToken = null)
        val result = ensureChatTurnIdentity(active) { "draft-new" }

        assertSame(active, result)
        assertEquals("chat-1", result.activeChatId)
        assertEquals(null, result.pendingDraftToken)
    }

    @Test
    fun generatedDraftTokenIsUsableTurnIdentity() {
        val healed = ensureChatTurnIdentity(ChatScreenUiState())
        assertNotNull(healed.pendingDraftToken)
    }
}
