package com.infinitycode.viewmodel

import com.infinitycode.engine.OpenCodeAttachment
import com.infinitycode.model.CustomAgentConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectChatPayloadTest {

    @Test
    fun textAttachmentIsReadableAndIncludedInPromptSuffix() {
        val context = DirectChatPayload.buildAttachmentContext(
            listOf(
                OpenCodeAttachment(
                    name = "notes.md",
                    mimeType = "text/markdown",
                    bytes = "# Task\nFix the build".toByteArray(),
                ),
            ),
        )
        assertTrue(context.images.isEmpty())
        assertTrue(context.promptSuffix.contains("--- File: notes.md (text/markdown) ---"))
        assertTrue(context.promptSuffix.contains("Fix the build"))
        val merged = DirectChatPayload.mergePrompt("Please review", context.promptSuffix)
        assertTrue(merged.startsWith("Please review\n\n[Attachments for this turn"))
    }

    @Test
    fun imageAttachmentIsBase64EncodedAndRespectsSizeLimit() {
        val image = byteArrayOf(1, 2, 3, 4)
        val context = DirectChatPayload.buildAttachmentContext(
            listOf(OpenCodeAttachment("photo.png", "image/png", image)),
        )
        assertEquals(1, context.images.size)
        assertEquals("image/png", context.images[0].mimeType)
        assertEquals("AQIDBA==", context.images[0].base64)
        assertTrue(context.promptSuffix.contains("[Image attached: photo.png"))

        val skipped = DirectChatPayload.buildAttachmentContext(
            listOf(OpenCodeAttachment("big.jpg", "image/jpeg", ByteArray(10))),
            maxTotalImageBytes = 4,
        )
        assertTrue(skipped.images.isEmpty())
        assertTrue(skipped.promptSuffix.contains("[Image skipped: big.jpg"))
    }

    @Test
    fun binaryAttachmentIsReportedAsNotReadable() {
        val context = DirectChatPayload.buildAttachmentContext(
            listOf(OpenCodeAttachment("archive.zip", "application/zip", byteArrayOf(0x50, 0x4B, 0x00))),
        )
        assertTrue(context.images.isEmpty())
        assertTrue(context.promptSuffix.contains("[Attached file not readable as text: archive.zip"))
    }

    @Test
    fun textAttachmentTruncatesAtLimit() {
        val context = DirectChatPayload.buildAttachmentContext(
            listOf(OpenCodeAttachment("long.txt", "text/plain", "abcdefghij".toByteArray())),
            maxTextFileChars = 4,
        )
        assertTrue(context.promptSuffix.contains("abcd\n[... truncated]"))
        assertFalse(context.promptSuffix.contains("abcde"))
    }

    @Test
    fun systemPromptCarriesModeCustomAgentAndPermissionPolicy() {
        val plan = DirectChatPayload.buildSystemPrompt(ChatAgentMode.PLAN, null)
        assertTrue(plan.contains("Mode: Plan"))
        assertTrue(plan.contains("32-bit ARM"))

        val ask = DirectChatPayload.buildSystemPrompt(ChatAgentMode.ASK, null)
        assertTrue(ask.contains("Mode: Chat"))

        val agent = CustomAgentConfig(
            name = "Reviewer",
            systemPrompt = "Review code for race conditions.",
            description = "Finds concurrency bugs",
        )
        val custom = DirectChatPayload.buildSystemPrompt(ChatAgentMode.AGENT, agent)
        assertTrue(custom.contains("custom agent \"Reviewer\""))
        assertTrue(custom.contains("Finds concurrency bugs"))
        assertTrue(custom.contains("Review code for race conditions."))

        val readOnly = DirectChatPayload.buildSystemPrompt(
            ChatAgentMode.AGENT,
            null,
            ChatPermissionPolicy.READ_ONLY,
        )
        assertTrue(readOnly.contains("Permission preference: Read-only"))
    }

    @Test
    fun ambiguousEmptyTextFileIsReported() {
        val context = DirectChatPayload.buildAttachmentContext(
            listOf(OpenCodeAttachment("empty.txt", "text/plain", ByteArray(0))),
        )
        assertTrue(context.promptSuffix.contains("is empty"))
    }
}
