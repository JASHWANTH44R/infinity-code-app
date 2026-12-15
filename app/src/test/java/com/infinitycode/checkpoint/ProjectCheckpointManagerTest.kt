package com.infinitycode.checkpoint

import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.checkpoint.CheckpointMeta
import com.infinitycode.data.checkpoint.ProjectCheckpointManager
import com.infinitycode.data.checkpoint.parseCheckpointDiff
import com.infinitycode.data.checkpoint.parseCheckpointMeta
import com.infinitycode.data.checkpoint.serializeCheckpointMeta
import com.infinitycode.engine.ProotRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectCheckpointManagerTest {

    private lateinit var manager: ProjectCheckpointManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.filesDir.resolve("checkpoints").deleteRecursively()
        manager = ProjectCheckpointManager(context, ProotRunner(context))
    }

    private fun meta(id: String, createdAtMs: Long, isPreRestore: Boolean = false) = CheckpointMeta(
        id = id,
        chatLocalId = "chat_1",
        projectGuestPath = "/root/workspace/demo",
        guestSnapshotPath = "/root/.infinity-checkpoints/chat_1/$id",
        createdAtMs = createdAtMs,
        promptPreview = "fix the bug",
        userMessageId = "msg_user_1",
        isPreRestore = isPreRestore,
    )

    @Test
    fun metaJsonRoundTrips() {
        val original = meta("cp_1", 1_700_000_000_000L, isPreRestore = true)
        val parsed = parseCheckpointMeta(serializeCheckpointMeta(original))
        assertEquals(original, parsed)
    }

    @Test
    fun metaListIsNewestFirstAndDeleteRemoves() = runBlocking {
        manager.writeMeta(meta("cp_old", 1_000L))
        manager.writeMeta(meta("cp_new", 3_000L))
        manager.writeMeta(meta("cp_mid", 2_000L))

        val listed = manager.list("chat_1")
        assertEquals(listOf("cp_new", "cp_mid", "cp_old"), listed.map { it.id })

        manager.writeMeta(meta("cp_other", 9_999L).copy(chatLocalId = "chat_2"))
        assertEquals(1, manager.list("chat_2").size)
        assertEquals(3, manager.list("chat_1").size)

        val mid = listed.first { it.id == "cp_mid" }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        java.io.File(context.filesDir, "checkpoints/chat_1/cp_mid.json").delete()
        val after = manager.list("chat_1")
        assertEquals(listOf("cp_new", "cp_old"), after.map { it.id })
        assertFalse(after.any { it.id == mid.id })
    }

    @Test
    fun diffLinesClassifyModifiedDeletedAndRecreated() {
        val preview = parseCheckpointDiff(
            checkpointId = "cp_1",
            lines = listOf(
                "Files /root/.infinity-checkpoints/chat_1/cp_1/src/Main.kt and /root/workspace/demo/src/Main.kt differ",
                "Only in /root/.infinity-checkpoints/chat_1/cp_1/docs: old.md",
                "Only in /root/workspace/demo: newfile.txt",
                "Only in /root/workspace/demo/src: Generated.kt",
                "Binary files /root/.infinity-checkpoints/chat_1/cp_1/a.bin and /root/workspace/demo/a.bin differ",
            ),
            snapshotPath = "/root/.infinity-checkpoints/chat_1/cp_1",
            projectPath = "/root/workspace/demo",
        )
        assertEquals(listOf("src/Main.kt", "a.bin").sorted(), preview.modified.sorted())
        assertEquals(listOf("docs/old.md"), preview.deleted)
        assertEquals(listOf("newfile.txt", "src/Generated.kt").sorted(), preview.recreated.sorted())
        assertTrue(preview.warnings.isEmpty())
    }
}
