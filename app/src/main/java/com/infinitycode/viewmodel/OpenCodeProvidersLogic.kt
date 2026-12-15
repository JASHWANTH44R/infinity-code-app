package com.infinitycode.viewmodel

/**
 * Plain-Kotlin decisions for the OpenCode Custom providers page: key masking, hidden
 * providers/models filtering, and the sign-in state machine. No Android imports.
 */

data class ProviderAccount(
    val id: String,
    val providerName: String,
    val label: String,
    /** True when this account is the active one for its provider. */
    val active: Boolean,
    val maskedKey: String,
)

sealed interface SignInState {
    data object Idle : SignInState
    data object Starting : SignInState
    data class WaitingForCode(
        val code: String,
        val attemptId: String,
        val expiresInSeconds: Long,
        val url: String = "",
        val instructions: String = "",
        val paste: Boolean = false,
        val mode: String = "auto",
        val returnsToLoopback: Boolean = false,
        val expiresAtMs: Long = 0L,
    ) : SignInState
    data class WaitingForBrowser(
        val attemptId: String,
        val url: String = "",
        val instructions: String = "",
        val paste: Boolean = false,
        val mode: String = "auto",
        val returnsToLoopback: Boolean = false,
        val expiresAtMs: Long = 0L,
    ) : SignInState
    data class Connected(val label: String) : SignInState
    data class Failed(val message: String) : SignInState

    val isBusy: Boolean get() = this is Starting || this is WaitingForCode || this is WaitingForBrowser
}

object OpenCodeProvidersLogic {

    /** Shows only the last 4 characters of a key (or `****` when it is short). */
    fun maskKey(key: String): String {
        val clean = key.trim()
        if (clean.isEmpty()) return ""
        return if (clean.length <= 4) "…****" else "…" + clean.takeLast(4)
    }

    /** Never include the key itself in an error; only safe metadata. */
    fun safeErrorMessage(httpCode: Int?, detail: String?): String {
        val code = httpCode?.let { "HTTP $it" } ?: "Network error"
        val clean = detail
            ?.replace(Regex("(?i)(key|token|secret|authorization)\\s*[:=]\\s*\\S+"), "$1: ***")
            ?.take(160)
        return if (clean.isNullOrBlank()) code else "$code: $clean"
    }

    /** True when the server does not offer the integration API (so OAuth tiles are hidden). */
    fun integrationApiUnsupported(httpCode: Int?): Boolean = httpCode == 404 || httpCode == 405

    fun filterModels(
        modelIds: List<String>,
        hiddenProviders: Set<String>,
        hiddenModels: Set<String>,
        providerIdOf: (String) -> String,
    ): List<String> = modelIds.filter { id ->
        providerIdOf(id) !in hiddenProviders && id !in hiddenModels
    }

    fun toggle(set: Set<String>, value: String): Set<String> {
        val next = set.toMutableSet()
        if (!next.add(value)) next.remove(value)
        return next
    }

    private val USER_CODE = Regex("""code[:\s]+([A-Z0-9]{3,}(?:-[A-Z0-9]{3,})*)""", RegexOption.IGNORE_CASE)

    /** The code to type on the provider's page: from the attempt instructions or the URL query. */
    fun userCode(instructions: String, url: String): String? {
        val fromText = USER_CODE.find(instructions)?.groupValues?.get(1)
            ?.takeIf { it.any(Char::isDigit) || it.contains('-') }
        return fromText ?: queryParam(url, "user_code")
    }

    /** True when a browser sign-in comes back to 127.0.0.1/localhost on the OpenCode host. */
    fun isLoopback(url: String): Boolean = runCatching {
        val host = java.net.URI(url).host?.lowercase()
        host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
    }.getOrDefault(false)

    fun returnsToLoopback(url: String): Boolean = isLoopback(queryParam(url, "redirect_uri").orEmpty())

    fun queryParam(url: String, name: String): String? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return null
        return query.split('&').mapNotNull { part ->
            val key = part.substringBefore('=')
            if (key != name) null else java.net.URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
        }.firstOrNull()
    }

    fun start(): SignInState = SignInState.Starting

    fun waitingForCode(
        code: String,
        attemptId: String,
        expiresInSeconds: Long,
        url: String = "",
        instructions: String = "",
        paste: Boolean = false,
        mode: String = "auto",
        returnsToLoopback: Boolean = false,
        expiresAtMs: Long = 0L,
    ): SignInState = if (code.isBlank()) {
        SignInState.WaitingForBrowser(attemptId, url, instructions, paste, mode, returnsToLoopback, expiresAtMs)
    } else {
        SignInState.WaitingForCode(
            code,
            attemptId,
            expiresInSeconds,
            url,
            instructions,
            paste,
            mode,
            returnsToLoopback,
            expiresAtMs,
        )
    }

    fun onTimeout(): SignInState = SignInState.Failed("The sign-in expired. Start it again.")

    fun onSuccess(label: String): SignInState = SignInState.Connected(label)

    fun onFailure(message: String): SignInState = SignInState.Failed(message)

    /** A retry from Failed goes back to Starting; anything else is ignored. */
    fun retry(current: SignInState): SignInState =
        if (current is SignInState.Failed) SignInState.Starting else current
}