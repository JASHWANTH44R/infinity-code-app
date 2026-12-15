package com.infinitycode.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Enforces the cleartext HTTP policy:
 * - `https://` is allowed for any valid host (cloud, LAN, or local).
 * - `http://127.0.0.1` / `http://localhost` is allowed for local servers.
 * - Non-loopback `http://` (LAN or remote) is allowed ONLY as an explicit insecure
 *   opt-in: the UI must surface a clear warning and require user consent before saving.
 *   This exists because users run self-hosted OpenAI-compatible gateways (e.g. `http://192.168.x.x:10087/v1`)
 *   whose chat traffic is actually proxied by the in-app OpenCode server inside the Linux
 *   environment, where Android's cleartext network policy does not apply.
 */
object ProviderUrlValidator {

    private val ALLOWED_CLEARTEXT_HOSTS = setOf("127.0.0.1", "localhost")

    data class ValidationResult(
        val isValid: Boolean,
        val normalizedUrl: String? = null,
        val errorMessage: String? = null,
        /** True when the URL is valid but uses insecure cleartext HTTP to a non-loopback host. */
        val isInsecure: Boolean = false,
        /** Human-readable warning shown when [isInsecure] is true. */
        val insecureWarning: String? = null,
    )

    fun validateBaseUrl(rawUrl: String): ValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult(
                isValid = false,
                errorMessage = "Enter a valid Base URL starting with https:// (or http://127.0.0.1 / http://localhost for local servers).",
            )
        }

        val parsed = trimmed.toHttpUrlOrNull()
            ?: return ValidationResult(
                isValid = false,
                errorMessage = "Invalid Base URL format. Use https://<host>/v1 (or http://127.0.0.1:<port>/v1 for local servers).",
            )

        val scheme = parsed.scheme.lowercase()
        val host = parsed.host.lowercase()

        if (scheme != "https" && scheme != "http") {
            return ValidationResult(
                isValid = false,
                errorMessage = "Unsupported URL scheme '$scheme'. Use https:// (or http://127.0.0.1 / http://localhost).",
            )
        }

        if (scheme == "http" && host !in ALLOWED_CLEARTEXT_HOSTS) {
            // Valid but insecure: require explicit consent in the UI before saving.
            return ValidationResult(
                isValid = true,
                normalizedUrl = trimmed.trimEnd('/'),
                isInsecure = true,
                insecureWarning = "Cleartext http:// is only allowed for loopback hosts (127.0.0.1 or localhost) " +
                    "to protect API keys and code in transit. This URL will send requests unencrypted to '$host'. " +
                    "Android also blocks direct cleartext probes from the app UI, but chat traffic is proxied by the " +
                    "in-app OpenCode server (inside Linux) and works. Only continue if you trust this host and network.",
            )
        }

        return ValidationResult(
            isValid = true,
            normalizedUrl = trimmed.trimEnd('/'),
            errorMessage = null,
        )
    }

    fun isLoopbackCleartextAllowed(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("http", ignoreCase = true) &&
            parsed.host.lowercase() in ALLOWED_CLEARTEXT_HOSTS
    }

    fun isInsecureCleartext(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("http", ignoreCase = true) &&
            parsed.host.lowercase() !in ALLOWED_CLEARTEXT_HOSTS
    }
}