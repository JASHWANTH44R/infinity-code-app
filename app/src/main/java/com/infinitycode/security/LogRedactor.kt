package com.infinitycode.security

import java.util.concurrent.CopyOnWriteArraySet

/**
 * Redacts API keys, tokens, Basic/Bearer auth headers, JSON secret fields, passwords,
 * runtime-registered secrets (such as the loopback OpenCode server password), and caller-supplied
 * secrets from logs, raw HTTP captures, and exported diagnostics so secrets never leak.
 */
object LogRedactor {

    private val runtimeSecrets = CopyOnWriteArraySet<String>()

    private val directTokenPatterns = listOf(
        // OpenAI / OpenRouter / DeepSeek / Anthropic keys
        Regex("""sk-(?:ant-|or-v1-|proj-)?[A-Za-z0-9_\-]{12,}"""),
        // Google / Gemini API keys
        Regex("""AIza[0-9A-Za-z_\-]{20,}"""),
        // GitHub personal access tokens
        Regex("""(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"""),
        Regex("""github_pat_[A-Za-z0-9_]{20,}"""),
        // GitLab tokens
        Regex("""glpat-[A-Za-z0-9_\-]{16,}"""),
    )

    private val authHeaderPattern =
        Regex("""(?i)(Authorization\s*[:=]\s*(?:Bearer|Basic)\s+)[^\s"']+""")

    private val keyAssignmentPattern =
        Regex("""(?i)((?:OPENCODE_SERVER_PASSWORD|OPENCODE_PASSWORD|API_KEY|SECRET|TOKEN|PASSWORD)\s*[:=]\s*["']?)[^\s"',;\}]+""")

    private val jsonSecretFieldPattern =
        Regex("""(?i)("(?:apiKey|api_key|password|serverPassword|secret|token|access_token|refresh_token|authorization|key)"\s*:\s*")([^"\\]{6,})(")""")

    private val urlCredentialsPattern =
        Regex("""(https?://[^/\s:@]+:)[^/\s@]+(@)""")

    /**
     * Registers an in-memory runtime secret (e.g., the decrypted OpenCode server password) so
     * every log line and diagnostic capture automatically scrubs it without storing it in logs.
     */
    fun registerRuntimeSecret(secret: String) {
        val trimmed = secret.trim()
        if (trimmed.length >= 6) {
            runtimeSecrets.add(trimmed)
        }
    }

    fun clearRuntimeSecrets() {
        runtimeSecrets.clear()
    }

    fun redact(text: String, knownSecrets: Collection<String> = emptyList()): String {
        if (text.isEmpty()) return text
        var out = text

        for (secret in runtimeSecrets) {
            if (secret.length >= 6) {
                out = out.replace(secret, "[REDACTED]")
            }
        }
        for (secret in knownSecrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= 6) {
                out = out.replace(trimmed, "[REDACTED]")
            }
        }

        for (pattern in directTokenPatterns) {
            out = pattern.replace(out, "[REDACTED]")
        }
        out = authHeaderPattern.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = jsonSecretFieldPattern.replace(out) { m -> "${m.groupValues[1]}[REDACTED]${m.groupValues[3]}" }
        out = keyAssignmentPattern.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = urlCredentialsPattern.replace(out) { m -> "${m.groupValues[1]}[REDACTED]${m.groupValues[2]}" }

        return out
    }
}
