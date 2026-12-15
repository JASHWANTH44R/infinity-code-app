package com.infinitycode.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.MessageRole
import com.infinitycode.data.db.ProviderType
import com.infinitycode.security.KeystoreSecretStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatAndProviderRoomTest {

    private lateinit var db: InfinityDatabase
    private lateinit var chatRepo: ChatRepository
    private lateinit var providerRepo: ProviderRepository
    private lateinit var secretStore: KeystoreSecretStore

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            InfinityDatabase::class.java,
        ).allowMainThreadQueries().build()
        secretStore = KeystoreSecretStore(keyAlias = "test_key_alias")
        chatRepo = ChatRepository(db.chatDao())
        providerRepo = ProviderRepository(db.providerDao(), secretStore)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun providerKey_isEncryptedAtRest_andNeverExposedInEntityString() = runTest {
        val rawSecret = "sk-live-super-secret-987654321"
        val saved = providerRepo.saveProvider(
            ProviderInput(
                name = "Work OpenAI",
                type = ProviderType.OPENAI,
                apiKey = rawSecret,
                baseUrl = "",
                modelId = "gpt-4.1",
                isDefault = true,
            )
        )

        assertNotEquals(rawSecret, saved.encryptedApiKey)
        assertFalse(saved.encryptedApiKey.contains(rawSecret))
        assertFalse(saved.toString().contains(rawSecret))
        assertEquals(rawSecret, providerRepo.decryptApiKey(saved))
        assertTrue(saved.maskedKeyHint.startsWith("sk-l"))
        assertTrue(saved.maskedKeyHint.endsWith("4321"))
    }

    @Test
    fun chatAutoTitle_ftsSearchAcrossTitleAndBody_filtersAndDelete() = runTest {
        val c1 = chatRepo.createSession(
            openCodeSessionId = "ses_101",
            title = "New chat",
            projectName = "backend-api",
            nowMs = 10_000L,
        )
        chatRepo.appendMessage(
            chatLocalId = c1.localId,
            role = MessageRole.USER,
            content = "Fix Kotlin coroutine cancellation leak in WebSocket client",
            nowMs = 11_000L,
        )
        chatRepo.appendMessage(
            chatLocalId = c1.localId,
            role = MessageRole.ASSISTANT,
            content = "Use structured concurrency with supervisorScope and cancel the OkHttp Call.",
            nowMs = 12_000L,
        )

        val loaded = chatRepo.getSession(c1.localId)
        assertNotNull(loaded)
        assertTrue(loaded!!.title.contains("Fix Kotlin coroutine"))
        assertFalse(loaded.isCustomTitle)

        val c2 = chatRepo.createSession(
            openCodeSessionId = "ses_102",
            title = "Docker build cache",
            isCustomTitle = true,
            projectName = null,
            nowMs = 15_000L,
        )
        chatRepo.appendMessage(
            chatLocalId = c2.localId,
            role = MessageRole.USER,
            content = "How do I speed up multi-stage Alpine images?",
            nowMs = 16_000L,
        )

        // FTS search matching message body (not in title!)
        val bodyHits = chatRepo.observeHistory(ChatHistoryFilter.ALL, "supervisorScope").first()
        assertEquals(1, bodyHits.size)
        assertEquals(c1.localId, bodyHits.first().localId)
        assertTrue(bodyHits.first().matchedSnippet.orEmpty().contains("supervisorScope"))

        // FTS search matching title with punctuation safely sanitized
        val titleHits = chatRepo.observeHistory(ChatHistoryFilter.ALL, "Docker \"build\"!").first()
        assertEquals(1, titleHits.size)
        assertEquals(c2.localId, titleHits.first().localId)

        // Projects filter
        val projectHits = chatRepo.observeHistory(ChatHistoryFilter.PROJECTS, "").first()
        assertEquals(1, projectHits.size)
        assertEquals("backend-api", projectHits.first().projectName)

        // Rename preserves custom title
        chatRepo.renameSession(c1.localId, "WebSocket Leak Investigation")
        val renamedHits = chatRepo.observeHistory(ChatHistoryFilter.ALL, "Investigation").first()
        assertEquals(1, renamedHits.size)
        assertEquals("WebSocket Leak Investigation", renamedHits.first().title)

        // Archive & restore
        chatRepo.setArchived(c1.localId, archived = true)
        assertEquals(1, chatRepo.observeHistory(ChatHistoryFilter.ALL, "").first().size)
        assertEquals(1, chatRepo.observeHistory(ChatHistoryFilter.ARCHIVED, "").first().size)
        chatRepo.setArchived(c1.localId, archived = false)
        assertEquals(2, chatRepo.observeHistory(ChatHistoryFilter.ALL, "").first().size)

        // Delete removes session, messages, and FTS rows
        chatRepo.deleteSession(c1.localId)
        assertTrue(chatRepo.getMessages(c1.localId).isEmpty())
        assertTrue(chatRepo.observeHistory(ChatHistoryFilter.ALL, "supervisorScope").first().isEmpty())
    }

    @Test
    fun sixtyPlusChats_loadAndSearchCleanlyInRoom() = runTest {
        val baseTime = 1_700_000_000_000L
        for (i in 1..65) {
            val s = chatRepo.createSession(
                openCodeSessionId = "ses_bulk_$i",
                title = "Session number $i",
                isCustomTitle = true,
                projectName = if (i % 3 == 0) "mobile-app" else null,
                nowMs = baseTime + i * 1000L,
            )
            chatRepo.appendMessage(
                chatLocalId = s.localId,
                role = MessageRole.USER,
                content = if (i == 42) "Unique needle token quantum_compiler_42" else "Routine question $i",
                nowMs = baseTime + i * 1000L + 10L,
            )
        }

        val all = chatRepo.observeHistory(ChatHistoryFilter.ALL, "").first()
        assertEquals(65, all.size)
        assertEquals("Session number 65", all.first().title)

        val search = chatRepo.observeHistory(ChatHistoryFilter.ALL, "quantum_compiler_42").first()
        assertEquals(1, search.size)
        assertEquals("Session number 42", search.first().title)
    }
}
