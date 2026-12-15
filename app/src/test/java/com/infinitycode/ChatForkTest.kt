package com.infinitycode

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ChatHistoryFilter
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.ChatSearchHit
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.MessageRole
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.ChatHistoryScreen
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.HistoryScreenUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatForkTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: InfinityDatabase
    private lateinit var repo: ChatRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = ChatRepository(db.chatDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun forkMidConversationCopiesOnlyUpToForkPointAndNeverReusesOpenCodeSessionId() = runBlocking {
        val orig = repo.createSession(
            openCodeSessionId = "oc_orig_123",
            title = "API Design",
            isCustomTitle = true,
            projectName = "backend",
            projectPath = "/root/workspace/backend",
            providerId = "prov_1",
            modelId = "gpt-5",
            nowMs = 1_000L,
        )
        val m1 = repo.appendMessage(orig.localId, MessageRole.USER, "Design a REST API", openCodeMessageId = "rm1", nowMs = 1_001L)
        val m2 = repo.appendMessage(orig.localId, MessageRole.ASSISTANT, "Use /v1/users with pagination", openCodeMessageId = "rm2", nowMs = 1_002L)
        val m3 = repo.appendMessage(orig.localId, MessageRole.USER, "Actually switch to GraphQL", openCodeMessageId = "rm3", nowMs = 1_003L)
        val m4 = repo.appendMessage(orig.localId, MessageRole.ASSISTANT, "Here is a GraphQL schema", openCodeMessageId = "rm4", nowMs = 1_004L)

        // Fork mid-conversation at m2 (first assistant reply)
        val forked = repo.forkSession(
            sourceLocalId = orig.localId,
            upToMessageId = m2.id,
            customTitle = null,
            newOpenCodeSessionId = "oc_fork_456",
            nowMs = 2_000L,
        )
        assertNotNull(forked)
        forked!!

        assertNotEquals(orig.localId, forked.localId)
        assertEquals("API Design (fork)", forked.title)
        assertTrue(forked.isCustomTitle)
        assertEquals("oc_fork_456", forked.openCodeSessionId)
        assertNotEquals(orig.openCodeSessionId, forked.openCodeSessionId)
        assertEquals("backend", forked.projectName)
        assertEquals("/root/workspace/backend", forked.projectPath)
        assertFalse(forked.isArchived)

        val forkedMsgs = repo.getMessages(forked.localId)
        assertEquals(2, forkedMsgs.size)
        assertEquals(listOf("Design a REST API", "Use /v1/users with pagination"), forkedMsgs.map { it.content })
        assertEquals(listOf(MessageRole.USER.value, MessageRole.ASSISTANT.value), forkedMsgs.map { it.role })
        assertTrue("Copied messages must have brand-new IDs", forkedMsgs.none { it.id == m1.id || it.id == m2.id })
        assertTrue("Copied messages must not carry old remote OpenCode message IDs", forkedMsgs.all { it.openCodeMessageId == null })

        // Original chat is completely untouched
        val origReloaded = repo.getSession(orig.localId)!!
        assertEquals("API Design", origReloaded.title)
        assertEquals("oc_orig_123", origReloaded.openCodeSessionId)
        val origMsgs = repo.getMessages(orig.localId)
        assertEquals(4, origMsgs.size)
        assertEquals(listOf(m1.id, m2.id, m3.id, m4.id), origMsgs.map { it.id })

        // Safety invariant: even if caller accidentally passes source.openCodeSessionId, it is NEVER reused
        val forkedSameSessionAttempt = repo.forkSession(
            sourceLocalId = orig.localId,
            upToMessageId = m2.id,
            newOpenCodeSessionId = orig.openCodeSessionId,
            nowMs = 3_000L,
        )!!
        assertNull("Fork must NEVER reuse the original OpenCode session ID", forkedSameSessionAttempt.openCodeSessionId)
    }

    @Test
    fun forkAndOriginalChatsAreCompletelyIndependent() = runBlocking {
        val orig = repo.createSession(openCodeSessionId = "oc_1", title = "Refactor", isCustomTitle = true, nowMs = 1_000L)
        repo.appendMessage(orig.localId, MessageRole.USER, "Step 1", nowMs = 1_001L)
        val mid = repo.appendMessage(orig.localId, MessageRole.ASSISTANT, "Step 1 answer", nowMs = 1_002L)
        repo.appendMessage(orig.localId, MessageRole.USER, "Original branch step 2", nowMs = 1_003L)

        val forked = repo.forkSession(
            sourceLocalId = orig.localId,
            upToMessageId = mid.id,
            customTitle = "Refactor — alternative",
            newOpenCodeSessionId = "oc_2",
            nowMs = 2_000L,
        )!!

        // Append divergent messages to BOTH chats
        repo.appendMessage(forked.localId, MessageRole.USER, "Fork-only follow up", nowMs = 2_010L)
        repo.appendMessage(orig.localId, MessageRole.ASSISTANT, "Original-only follow up", nowMs = 2_020L)

        val origContents = repo.getMessages(orig.localId).map { it.content }
        val forkContents = repo.getMessages(forked.localId).map { it.content }

        assertTrue("Original should contain its own new message", "Original-only follow up" in origContents)
        assertFalse("Original must NOT contain fork's new message", "Fork-only follow up" in origContents)
        assertTrue("Fork should contain its own new message", "Fork-only follow up" in forkContents)
        assertFalse("Fork must NOT contain original's later messages", "Original branch step 2" in forkContents)
        assertFalse("Fork must NOT contain original's new message", "Original-only follow up" in forkContents)
    }

    @Test
    fun forkSurvivesAppRestartWithFileBackedRoomDatabase() = runBlocking {
        val dbName = "fork_restart_test_${System.nanoTime()}.db"
        context.deleteDatabase(dbName)
        try {
            val db1 = Room.databaseBuilder(context, InfinityDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo1 = ChatRepository(db1.chatDao())
            val orig = repo1.createSession(openCodeSessionId = "oc_persist_1", title = "Deploy Plan", isCustomTitle = true, nowMs = 1_000L)
            repo1.appendMessage(orig.localId, MessageRole.USER, "Draft deploy checklist", nowMs = 1_001L)
            val reply = repo1.appendMessage(orig.localId, MessageRole.ASSISTANT, "1. Build APK 2. Run tests", nowMs = 1_002L)

            val forked = repo1.forkSession(
                sourceLocalId = orig.localId,
                upToMessageId = reply.id,
                customTitle = "Deploy Plan (canary)",
                newOpenCodeSessionId = "oc_persist_2",
                nowMs = 2_000L,
            )!!
            db1.close()

            // Simulate full app restart by reopening a brand-new Room instance on the same SQLite DB
            val db2 = Room.databaseBuilder(context, InfinityDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            try {
                val repo2 = ChatRepository(db2.chatDao())
                val persistedFork = repo2.getSession(forked.localId)
                assertNotNull("Forked session must survive restart", persistedFork)
                assertEquals("Deploy Plan (canary)", persistedFork!!.title)
                assertEquals("oc_persist_2", persistedFork.openCodeSessionId)

                val persistedMessages = repo2.getMessages(forked.localId)
                assertEquals(2, persistedMessages.size)
                assertEquals("1. Build APK 2. Run tests", persistedMessages.last().content)

                // FTS search also finds the forked chat after restart
                val hits = repo2.observeHistory(ChatHistoryFilter.ALL, "canary").first()
                assertTrue("FTS index must include forked chat after restart", hits.any { it.localId == forked.localId })
            } finally {
                db2.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun forkOfArchivedChatCreatesActiveUnarchivedForkLeavingOriginalArchived() = runBlocking {
        val orig = repo.createSession(openCodeSessionId = "oc_arch_1", title = "Legacy Migration", isCustomTitle = true, nowMs = 1_000L)
        repo.appendMessage(orig.localId, MessageRole.USER, "Migrate SQLite v4 to v5", nowMs = 1_001L)
        repo.appendMessage(orig.localId, MessageRole.ASSISTANT, "Done — migration verified", nowMs = 1_002L)
        repo.setArchived(orig.localId, archived = true, nowMs = 1_500L)

        // Fork from latest message of the archived chat
        val forked = repo.forkSession(
            sourceLocalId = orig.localId,
            upToMessageId = null,
            customTitle = null,
            newOpenCodeSessionId = "oc_arch_fork_2",
            nowMs = 2_000L,
        )!!

        assertEquals("Legacy Migration (fork)", forked.title)
        assertFalse("Fork of an archived chat must open as active (unarchived)", forked.isArchived)
        assertEquals("oc_arch_fork_2", forked.openCodeSessionId)
        assertEquals(2, repo.getMessages(forked.localId).size)

        val origAfter = repo.getSession(orig.localId)!!
        assertTrue("Original archived chat must remain archived", origAfter.isArchived)
        assertEquals("oc_arch_1", origAfter.openCodeSessionId)

        val activeList = repo.observeHistory(ChatHistoryFilter.ALL, "").first()
        val archivedList = repo.observeHistory(ChatHistoryFilter.ARCHIVED, "").first()
        assertTrue("Forked chat appears in active All list", activeList.any { it.localId == forked.localId })
        assertTrue("Original stays in Archived list", archivedList.any { it.localId == orig.localId })
        assertFalse("Forked chat must not appear in Archived list", archivedList.any { it.localId == forked.localId })
    }

    @Test
    fun chatHistoryOverflowMenuOffersForkFromHereWithEditableDefaultTitle() {
        var capturedSourceId: String? = null
        var capturedTitle: String? = null
        val archivedHit = ChatSearchHit(
            localId = "chat_archived_1",
            openCodeSessionId = "oc_old",
            title = "Backend Refactor",
            isCustomTitle = true,
            projectName = "api",
            projectPath = "/root/workspace/api",
            providerId = null,
            modelId = null,
            isArchived = true,
            lastPreview = "Done refactoring auth",
            createdAtMs = 1_000L,
            updatedAtMs = System.currentTimeMillis(),
            matchedSnippet = null,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                ChatHistoryScreen(
                    historyState = HistoryScreenUiState(
                        isLoading = false,
                        filter = ChatHistoryFilter.ARCHIVED,
                        items = listOf(archivedHit),
                    ),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    hasConfiguredProvider = true,
                    onBack = {},
                    onNewChat = {},
                    onOpenChat = {},
                    onSearchChange = {},
                    onFilterChange = {},
                    onProjectFilterChange = {},
                    onRenameChat = { _, _ -> },
                    onArchiveChat = { _, _ -> },
                    onDeleteChat = {},
                    onRetryLoad = {},
                    onStartOpenCodeServer = {},
                    onOpenProviderSetup = {},
                    onForkChat = { id, title ->
                        capturedSourceId = id
                        capturedTitle = title
                    },
                )
            }
        }

        composeRule.onNodeWithTag("history_chat_menu_chat_archived_1").performClick()
        composeRule.onNodeWithTag("history_action_fork_chat_archived_1").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("fork_chat_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("fork_chat_title_input")
            .assertTextContains("Backend Refactor (fork)", substring = true)

        // Edit the fork title and confirm
        composeRule.onNodeWithTag("fork_chat_title_input").performTextClearance()
        composeRule.onNodeWithTag("fork_chat_title_input").performTextInput("Backend Refactor — Experiment")
        composeRule.onNodeWithTag("confirm_fork_chat_button").performClick()

        assertEquals("chat_archived_1", capturedSourceId)
        assertEquals("Backend Refactor — Experiment", capturedTitle)
    }

    @Test
    fun homeChatPerMessageMenuForksFromSpecificMidConversationMessage() {
        var forkedMsgId: String? = null
        var forkedTitle: String? = null

        val session = ChatSessionEntity(
            localId = "chat_live_1",
            openCodeSessionId = "oc_live_1",
            title = "Debug Session",
            isCustomTitle = true,
            createdAtMs = 1_000L,
            updatedAtMs = 2_000L,
        )
        val messages = listOf(
            ChatMessageEntity(
                id = "msg_u1",
                chatLocalId = session.localId,
                role = MessageRole.USER.value,
                content = "Check crash log",
                createdAtMs = 1_001L,
            ),
            ChatMessageEntity(
                id = "msg_a1",
                chatLocalId = session.localId,
                role = MessageRole.ASSISTANT.value,
                content = "Found NPE in MainActivity",
                createdAtMs = 1_002L,
            ),
            ChatMessageEntity(
                id = "msg_u2",
                chatLocalId = session.localId,
                role = MessageRole.USER.value,
                content = "Try patch A",
                createdAtMs = 1_003L,
            ),
            ChatMessageEntity(
                id = "msg_a2",
                chatLocalId = session.localId,
                role = MessageRole.ASSISTANT.value,
                content = "Patch A applied",
                createdAtMs = 1_004L,
            ),
        )

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(isLoaded = true),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    chatState = ChatScreenUiState(
                        activeChatId = session.localId,
                        activeSession = session,
                        messages = messages,
                        isOnline = true,
                    ),
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                    onForkFromMessage = { msgId, title ->
                        forkedMsgId = msgId
                        forkedTitle = title
                    },
                )
            }
        }

        // Open per-message overflow menu on the FIRST assistant message (mid-conversation)
        composeRule.onAllNodesWithTag("more_response_button")[0].performClick()
        composeRule.onNodeWithTag("more_action_fork_from_message").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("fork_chat_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("fork_chat_title_input")
            .assertTextContains("Debug Session (fork)", substring = true)
        composeRule.onNodeWithTag("confirm_fork_chat_button").performClick()

        assertEquals("msg_a1", forkedMsgId)
        assertEquals("Debug Session (fork)", forkedTitle)
    }
}
