package com.infinitycode.viewmodel

import com.infinitycode.engine.DirectChatImage
import com.infinitycode.engine.OpenCodeAttachment
import com.infinitycode.model.CustomAgentConfig
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Prompt text plus image parts prepared for a single direct-chat turn. */
internal data class DirectChatAttachmentContext(
    val promptSuffix: String = "",
    val images: List<DirectChatImage> = emptyList(),
)

/**
 * Pure helpers that turn composer attachments and agent settings into direct-chat request data.
 * Kept free of Android APIs so the logic is covered by plain JVM unit tests.
 */
internal object DirectChatPayload {
    /** Raw image bytes per request; base64 expands this to ~1.33 MB, under the chat-proxy 2 MB cap. */
    const val MAX_TOTAL_IMAGE_BYTES: Int = 1_000_000
    const val MAX_TEXT_FILE_CHARS: Int = 40_000
    const val MAX_TOTAL_TEXT_CHARS: Int = 120_000

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "jsonl", "xml", "yaml", "yml", "csv", "tsv", "log",
        "ini", "conf", "cfg", "toml", "properties", "env", "gitignore", "gradle", "kts",
        "kt", "java", "py", "js", "jsx", "ts", "tsx", "html", "htm", "css", "scss", "less",
        "sh", "bash", "zsh", "c", "h", "cpp", "hpp", "cs", "go", "rs", "rb", "php", "swift",
        "dart", "sql", "lua", "pl", "r", "vue", "svelte",
    )

    private val TEXT_MIME_TYPES = setOf(
        "application/json",
        "application/xml",
        "application/javascript",
        "application/x-javascript",
        "application/x-yaml",
        "application/yaml",
        "application/toml",
        "application/x-toml",
        "application/sql",
        "application/x-sh",
        "application/x-httpd-php",
        "application/x-python-code",
        "application/graphql",
    )

    fun buildAttachmentContext(
        attachments: List<OpenCodeAttachment>,
        maxTotalImageBytes: Int = MAX_TOTAL_IMAGE_BYTES,
        maxTextFileChars: Int = MAX_TEXT_FILE_CHARS,
        maxTotalTextChars: Int = MAX_TOTAL_TEXT_CHARS,
    ): DirectChatAttachmentContext {
        if (attachments.isEmpty()) return DirectChatAttachmentContext()
        val notes = mutableListOf<String>()
        val images = mutableListOf<DirectChatImage>()
        var imageBytesUsed = 0
        var textCharsUsed = 0

        for (attachment in attachments) {
            val mime = attachment.mimeType.trim().ifBlank { "application/octet-stream" }
            val lowerMime = mime.lowercase()
            val bytes = attachment.bytes
            val readableText = isReadableTextFile(attachment.name, mime)
            if (readableText) {
                val decoded = bytes.toString(Charsets.UTF_8)
                if (decoded.indexOf('\u0000') >= 0) {
                    notes += "[Attached file not readable as text: ${attachment.name} ($mime, ${bytes.size} bytes)]"
                    continue
                }
                val clean = decoded.trimEnd()
                if (clean.isEmpty()) {
                    notes += "[Attached file: ${attachment.name} ($mime) is empty]"
                    continue
                }
                val remainingTotal = (maxTotalTextChars - textCharsUsed).coerceAtLeast(0)
                val limit = minOf(maxTextFileChars, remainingTotal)
                if (limit <= 0) {
                    notes += "[Attached file skipped: ${attachment.name} ($mime) — text attachment limit reached]"
                    continue
                }
                val truncated = clean.length > limit
                val content = if (truncated) clean.take(limit) else clean
                textCharsUsed += content.length
                notes += buildString {
                    append("--- File: ").append(attachment.name).append(" (").append(mime).append(") ---\n")
                    append(content)
                    if (truncated) append("\n[... truncated]")
                    append("\n--- End of ").append(attachment.name).append(" ---")
                }
            } else if (lowerMime.startsWith("image/")) {
                if (imageBytesUsed + bytes.size <= maxTotalImageBytes) {
                    imageBytesUsed += bytes.size
                    images += DirectChatImage(mimeType = mime, base64 = encodeBase64(bytes))
                    notes += "[Image attached: ${attachment.name} ($mime, ${bytes.size} bytes)]"
                } else {
                    notes += "[Image skipped: ${attachment.name} ($mime, ${bytes.size} bytes) — image size limit for one direct chat request reached]"
                }
            } else {
                notes += "[Attached file not readable as text: ${attachment.name} ($mime, ${bytes.size} bytes)]"
            }
        }
        if (notes.isEmpty()) return DirectChatAttachmentContext()
        val suffix = buildString {
            append("[Attachments for this turn — use their contents when answering]\n\n")
            append(notes.joinToString("\n\n"))
        }
        return DirectChatAttachmentContext(promptSuffix = suffix, images = images)
    }

    fun mergePrompt(prompt: String, attachmentSuffix: String): String = when {
        attachmentSuffix.isBlank() -> prompt
        prompt.isBlank() -> attachmentSuffix
        else -> "$prompt\n\n$attachmentSuffix"
    }

    fun buildSystemPrompt(
        mode: ChatAgentMode,
        customAgent: CustomAgentConfig?,
        policy: ChatPermissionPolicy = ChatPermissionPolicy.APPROVE_FOR_ME,
    ): String {
        val parts = mutableListOf<String>()
        parts += "You are Infinity Code's AI assistant in direct chat mode on a 32-bit ARM Android device. " +
            "You do not have direct access to the device's files, shell, or local tools in this mode; " +
            "rely on the conversation and any attached file or image contents provided."
        if (customAgent != null) {
            parts += "You are acting as the custom agent \"${customAgent.name}\" (${customAgent.scopeMode.displayName})."
            if (customAgent.description.isNotBlank()) {
                parts += "Agent description: ${customAgent.description.trim()}"
            }
            if (customAgent.systemPrompt.isNotBlank()) {
                parts += customAgent.systemPrompt.trim()
            }
        } else {
            when (mode) {
                ChatAgentMode.AGENT ->
                    parts += "Mode: Build — give practical implementation guidance and complete, ready-to-use code."
                ChatAgentMode.PLAN ->
                    parts += "Mode: Plan — provide a clear step-by-step plan and explain trade-offs; do not claim to have edited files."
                ChatAgentMode.ASK ->
                    parts += "Mode: Chat — answer and explain clearly and concisely."
            }
        }
        when (policy) {
            ChatPermissionPolicy.AUTO_APPROVE ->
                parts += "Permission preference: Auto-approve — assume the user wants direct, actionable code and commands without confirmation prompts."
            ChatPermissionPolicy.READ_ONLY ->
                parts += "Permission preference: Read-only — focus on explanation, review, or suggested diffs without instructing destructive actions."
            ChatPermissionPolicy.APPROVE_FOR_ME, ChatPermissionPolicy.OPENCODE_RULES -> Unit
        }
        return parts.joinToString("\n\n")
    }

    internal fun isReadableTextFile(name: String, mimeType: String): Boolean {
        val mime = mimeType.trim().lowercase()
        if (mime.startsWith("text/")) return true
        if (mime in TEXT_MIME_TYPES) return true
        if (mime.endsWith("+json") || mime.endsWith("+xml")) return true
        if (mime == "image/svg+xml") return true
        val ext = name.substringAfterLast('.', missingDelimiterValue = "").trim().lowercase()
        return ext.isNotEmpty() && ext in TEXT_EXTENSIONS
    }

    @OptIn(ExperimentalEncodingApi::class)
    internal fun encodeBase64(bytes: ByteArray): String = Base64.Default.encode(bytes)
}
