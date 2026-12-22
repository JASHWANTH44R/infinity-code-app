package com.infinitycode.engine

import android.system.Os
import android.util.Base64
import com.infinitycode.BuildConfig
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.diagnostics.OpenCodeHttpTracker
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import com.infinitycode.included.INCLUDED_PROVIDER_ID
import com.infinitycode.included.IncludedModel
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsManager
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.ReasoningVariantLabels
import com.infinitycode.mcp.McpStatusParser
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.ProviderUrlValidator
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.viewmodel.AuthCredential
import com.infinitycode.viewmodel.AuthIntegration
import com.infinitycode.viewmodel.OpenCodeProviderPortLogic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.json.JSONArray
import org.json.JSONObject

/** One selectable option of a form field (`Form.Option`). */
data class OpenCodeFormOption(val value: String, val label: String)

/** One answerable field of a [OpenCodeStreamEvent.FormCreated] form. */
data class OpenCodeFormField(
    val key: String,
    val title: String,
    val description: String = "",
    val type: String = "string",
    val required: Boolean = false,
    val placeholder: String = "",
    val defaultText: String = "",
    val options: List<OpenCodeFormOption> = emptyList(),
    val custom: Boolean = false,
)

/** One message as stored server-side for a session (`GET /api/session/{id}/message`). */
data class ServerSessionMessage(
    val id: String,
    val role: String,
    val text: String = "",
    val reasoning: String = "",
)

/** One still-unanswered permission request on a session (`GET /api/session/{id}/permission`). */
data class OpenCodePendingPermission(
    val requestId: String,
    val sessionId: String,
    val action: String,
    val resources: List<String> = emptyList(),
    val message: String = "",
)

data class OpenCodePermissionRule(
    val action: String,
    val resource: String = "*",
    val effect: String,
)

data class OpenCodeProviderApiProbe(
    val path: String,
    val outcome: String,
    val httpCode: Int? = null,
    val contentType: String = "",
)

data class OpenCodeHealthResponse(
    val reachable: Boolean,
    val httpCode: Int?,
    val healthy: Boolean,
    val version: String?,
    val endpoint: String = "/api/info",
    val rawBody: String,
    val error: String? = null,
)

data class OpenCodeAttachment(
    val name: String,
    val mimeType: String,
    val bytes: ByteArray,
)

data class OpenCodeSessionResult(
    val success: Boolean,
    val sessionId: String? = null,
    val title: String? = null,
    val httpCode: Int? = null,
    val error: String? = null,
)

sealed class OpenCodeSessionLookup {
    data class Found(val sessionId: String, val title: String?, val archived: Boolean) : OpenCodeSessionLookup()
    data class Missing(val sessionId: String) : OpenCodeSessionLookup()
    data class Unreachable(val error: String) : OpenCodeSessionLookup()
}

data class ProviderTestResult(
    val success: Boolean,
    val httpCode: Int?,
    val summary: String,
    val detail: String,
)

data class OpenCodeCatalogModel(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val modelName: String,
    val isFree: Boolean,
    val isConnected: Boolean,
    val usableNow: Boolean = isConnected || (isFree && providerId.equals("opencode", ignoreCase = true)),
    val isDefaultForProvider: Boolean = false,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
    val costInputPerMillion: Double? = null,
    val costOutputPerMillion: Double? = null,
    val supportsReasoning: Boolean? = null,
    val supportsTools: Boolean? = null,
    val supportsVision: Boolean? = null,
    val status: String? = null,
    val variants: List<String> = emptyList(),
) {
    val compositeKey: String get() = "$providerId/$modelId"
    val isRetiredOrDeprecated: Boolean
        get() = status.equals("deprecated", ignoreCase = true) ||
            status.equals("retired", ignoreCase = true) ||
            status.equals("sunset", ignoreCase = true)
}

data class OpenCodeCommand(
    val name: String,
    val description: String = "",
    val template: String? = null,
)

data class OpenCodeUsage(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val costUsd: Double? = null,
) {
    val hasAnyData: Boolean
        get() = (inputTokens != null && inputTokens > 0L) ||
            (outputTokens != null && outputTokens > 0L) ||
            (reasoningTokens != null && reasoningTokens > 0L) ||
            (cacheReadTokens != null && cacheReadTokens > 0L) ||
            (costUsd != null && costUsd > 0.0)
}

data class CatalogEndpointDiagnostic(
    val endpoint: String,
    val httpCode: Int?,
    val contentType: String = "",
    val topLevelKeys: List<String> = emptyList(),
    val modelsParsed: Int = 0,
    val rawSnippetRedacted: String = "",
    val error: String? = null,
)

data class OpenCodeCatalogResult(
    val success: Boolean,
    val endpoint: String,
    val models: List<OpenCodeCatalogModel>,
    val defaultProviderId: String? = null,
    val defaultModelId: String? = null,
    val httpCode: Int? = null,
    val error: String? = null,
    val diagnostics: List<CatalogEndpointDiagnostic> = emptyList(),
    val rawCaptureSummary: String = "",
)

data class ConfigReloadResult(
    val reloaded: Boolean,
    val endpoint: String? = null,
    val httpCode: Int? = null,
    val detail: String,
)

sealed class ModelValidationResult {
    data class Valid(val detail: String, val catalogModel: OpenCodeCatalogModel? = null) : ModelValidationResult()
    data class RetiredOrDeprecated(val detail: String) : ModelValidationResult()
    data class Unauthorized(val detail: String, val httpCode: Int? = null) : ModelValidationResult()
    data class NotFound(val detail: String, val httpCode: Int? = null) : ModelValidationResult()
    data class NetworkError(val detail: String) : ModelValidationResult()
}

sealed class OpenCodeStreamEvent {
    data class Connected(val streamId: String?) : OpenCodeStreamEvent()
    data class TextDelta(val delta: String, val messageId: String, val ordinal: Int) : OpenCodeStreamEvent()
    data class TextEnded(val text: String, val messageId: String, val ordinal: Int) : OpenCodeStreamEvent()
    data class ReasoningStarted(val messageId: String, val ordinal: Int) : OpenCodeStreamEvent()
    data class ReasoningDelta(val delta: String, val messageId: String, val ordinal: Int) : OpenCodeStreamEvent()
    data class ReasoningEnded(val text: String, val durationMs: Long?, val messageId: String, val ordinal: Int) : OpenCodeStreamEvent()
    data class UsageUpdated(val usage: OpenCodeUsage, val messageId: String = "") : OpenCodeStreamEvent()
    data class Status(val label: String) : OpenCodeStreamEvent()

    /**
     * The agent is paused waiting for a permission decision (`permission.asked`).
     * Nothing resumes until [OpenCodeClient.replyPermission] is called, so the UI must
     * surface this instead of leaving the turn spinning on "Running …" forever.
     */
    data class PermissionAsked(
        val requestId: String,
        val sessionId: String,
        val action: String,
        val resources: List<String>,
        val message: String = "",
        val toolCallId: String = "",
    ) : OpenCodeStreamEvent()

    /** A tool call started streaming its input (`session.tool.input.started`); [name] is known now. */
    data class ToolStarted(val toolCallId: String, val messageId: String, val name: String) : OpenCodeStreamEvent()

    /** The tool was invoked (`session.tool.called`) with its [inputJson] payload. */
    data class ToolCalled(val toolCallId: String, val messageId: String, val inputJson: String) : OpenCodeStreamEvent()

    /** The tool finished (`session.tool.success` / `session.tool.failed`). */
    data class ToolFinished(val toolCallId: String, val success: Boolean, val detail: String = "") : OpenCodeStreamEvent()

    /** A pending permission was settled (possibly by another client); [requestId] is no longer actionable. */
    data class PermissionReplied(val requestId: String) : OpenCodeStreamEvent()

    /**
     * The agent opened a form (usually the question tool) and is paused until it is
     * answered or cancelled (`form.created`, payload under `data.form`). Callers that
     * cannot show the form must cancel it ([cancelForm]) or the turn hangs forever.
     */
    data class FormCreated(
        val formId: String,
        val sessionId: String,
        val title: String = "",
        val fields: List<OpenCodeFormField> = emptyList(),
    ) : OpenCodeStreamEvent()
    data object Completed : OpenCodeStreamEvent()
    data object Interrupted : OpenCodeStreamEvent()
    data class Failed(val message: String, val httpStatus: Int? = null, val sessionNotFound: Boolean = false) : OpenCodeStreamEvent()
}

/**
 * Loopback-only HTTP + SSE client for OpenCode v2 (`127.0.0.1:4096`) following the official
 * `anomalyco/opencode` v2.4.5 protocol (`packages/protocol/src/groups/{session,credential,provider,event}.ts`).
 *
 * Security notes:
 * - All OpenCode server calls target `127.0.0.1` only with HTTP Basic Auth.
 * - Provider API keys are NEVER logged or included in error messages.
 */
class OpenCodeClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(OpenCodeHttpTracker.interceptor)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build(),
    private val streamingClient: OkHttpClient = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        // OpenCode heartbeats the SSE stream ~every 15s, so 60s of silence means the
        // connection is dead and streamPrompt should reconnect (AntiGem's bridge does the same).
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 4096
        const val DEFAULT_USERNAME = "opencode"
        const val V2_INFO_PATH = "/api/info"
        const val V1_HEALTH_PATH = "/global/health"
        const val DEFAULT_MODELS_DEV_URL = "https://models.dev/api.json"
        val PERMISSION_DECISIONS: Set<String> = setOf("once", "always", "reject")
        /** Reconnect attempts for a dropped SSE stream within one turn (backoff 1s→15s). */
        const val MAX_SSE_RECONNECTS = 10
        /** Total wall-clock budget for SSE connection/reconnect before failing the turn. */
        const val SSE_RECONNECT_TOTAL_MS = 20_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private fun baseUrl(port: Int): String = "http://$LOOPBACK_HOST:$port"

    private fun Request.Builder.withOpenCodeAuth(username: String, password: String): Request.Builder {
        header("Accept", "application/json")
        if (password.isNotEmpty()) {
            header("Authorization", Credentials.basic(username, password))
        }
        return this
    }

    suspend fun checkHealth(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): OpenCodeHealthResponse = withContext(Dispatchers.IO) {
        // 1. Try OpenCode v2 official readiness & version endpoint: GET /api/info
        val v2Result = probeEndpoint(
            path = V2_INFO_PATH,
            port = port,
            username = username,
            password = password,
            parser = ::parseV2InfoJson,
        )
        if (v2Result.healthy) return@withContext v2Result
        if (!v2Result.reachable || v2Result.httpCode == 401 || v2Result.httpCode == 403) {
            return@withContext v2Result
        }

        // 2. Fallback to OpenCode v1 official health endpoint: GET /global/health
        val v1Result = probeEndpoint(
            path = V1_HEALTH_PATH,
            port = port,
            username = username,
            password = password,
            parser = ::parseV1HealthJson,
        )
        if (v1Result.healthy) v1Result else v2Result
    }

    /**
     * Reads OpenCode's live MCP server states from `GET /api/mcp`.
     *
     * Returns an empty failure (rather than throwing) when the endpoint is unavailable; callers
     * deliberately fall back to showing "Connects with the next chat".
     */
    suspend fun listMcpStatuses(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Map<String, Pair<String?, String?>>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/mcp")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            client.newCall(req).executeCancellable { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException(
                        "HTTP ${response.code}: ${extractErrorMessage(body).ifBlank { response.message }}",
                    )
                }
                McpStatusParser.parse(body)
            }
        }
    }

    private suspend fun probeEndpoint(
        path: String,
        port: Int,
        username: String,
        password: String,
        parser: (String) -> Pair<Boolean, String?>,
    ): OpenCodeHealthResponse {
        val req = Request.Builder()
            .url("${baseUrl(port)}$path")
            .withOpenCodeAuth(username, password)
            .get()
            .build()

        return try {
            client.newCall(req).executeCancellable { response ->
                val contentType = response.header("Content-Type").orEmpty()
                val body = response.body?.string().orEmpty()
                val looksLikeHtml = contentType.contains("text/html", ignoreCase = true) ||
                    body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                    body.trimStart().startsWith("<html", ignoreCase = true)

                if (looksLikeHtml) {
                    return OpenCodeHealthResponse(
                        reachable = true,
                        httpCode = response.code,
                        healthy = false,
                        version = null,
                        endpoint = path,
                        rawBody = body.take(240),
                        error = "Endpoint $path returned HTML instead of JSON (HTTP ${response.code})",
                    )
                }

                val (healthy, version) = parser(body)
                val isOk = response.isSuccessful && healthy
                OpenCodeHealthResponse(
                    reachable = true,
                    httpCode = response.code,
                    healthy = isOk,
                    version = version,
                    endpoint = path,
                    rawBody = body.take(400),
                    error = if (isOk) {
                        null
                    } else {
                        "HTTP ${response.code} on $path: ${body.take(180).ifBlank { response.message }}"
                    },
                )
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            OpenCodeHealthResponse(
                reachable = false,
                httpCode = null,
                healthy = false,
                version = null,
                endpoint = path,
                rawBody = "",
                error = t.message ?: t.javaClass.simpleName,
            )
        }
    }

    // -------------------------------------------------------------------------
    // Official OpenCode v2 Provider Configuration & Credential Sync
    // -------------------------------------------------------------------------

    /**
     * Writes the config keys Infinity Code owns (schema, model, providers, plugins, agents).
     *
     * The full tree is parsed and rewritten in place, so every other key — including the whole
     * `mcp` block — is preserved. A config that does not parse is never overwritten.
     * Security:
     * - Plaintext API keys are NEVER written into `opencode.json` (credentials are synced via `/api/credential`).
     * - Restrictive permissions: `chmod 700` on `/root/.config/opencode` and `chmod 600` on `opencode.json`.
     */
    fun writeOpenCodeConfig(
        rootfsDir: File,
        providers: List<ProviderConfigEntity>,
        defaultModelOverride: String? = null,
        enabledPluginSpecs: List<String>? = null,
        enabledPluginOptions: Map<String, String> = emptyMap(),
        customAgents: List<CustomAgentConfig>? = null,
        includedModels: List<IncludedModel>? = null,
    ): Result<File> = runCatching {
        val configDir = File(rootfsDir, "root/.config/opencode")
        if (!configDir.exists()) {
            configDir.mkdirs()
            runCatching { Os.chmod(configDir.absolutePath, 0b111_000_000) } // chmod 700
        }
        val configFile = File(configDir, "opencode.json")

        // Deduplicate providers by normalized openCodeProviderId so opencode.json strictly
        // contains at most one entry per provider (keeping the most recently updated entry).
        val deduplicatedProviders = providers
            .groupBy { it.openCodeProviderId.trim().lowercase() }
            .values
            .map { group ->
                group.sortedWith(
                    compareByDescending<ProviderConfigEntity> { it.updatedAtMs }
                        .thenByDescending { it.isDefault }
                ).first()
            }

        val defaultProvider = deduplicatedProviders.firstOrNull { it.isDefault } ?: deduplicatedProviders.firstOrNull()
        val effectiveModel = when {
            !defaultModelOverride.isNullOrBlank() -> defaultModelOverride
            defaultProvider != null && defaultProvider.modelId.isNotBlank() ->
                "${defaultProvider.openCodeProviderId}/${defaultProvider.modelId}"
            else -> null
        }

        val providersObj = buildJsonObject {
            for (provider in deduplicatedProviders) {
                val isCustomEndpoint = provider.providerType == ProviderType.CUSTOM_OPENAI_COMPATIBLE ||
                    provider.providerType == ProviderType.OLLAMA_LOCAL ||
                    provider.providerType == ProviderType.OPENAI_RESPONSES ||
                    provider.providerType == ProviderType.ANTHROPIC_COMPATIBLE
                val hasCustomBaseUrl = provider.baseUrl.isNotBlank() &&
                    provider.baseUrl != provider.providerType.defaultBaseUrl

                if (isCustomEndpoint || hasCustomBaseUrl) {
                    putJsonObject(provider.openCodeProviderId) {
                        put("name", provider.name)
                        when (provider.providerType) {
                            ProviderType.ANTHROPIC_COMPATIBLE -> put("npm", "@ai-sdk/anthropic")
                            ProviderType.OPENAI_RESPONSES -> put("npm", "@ai-sdk/openai")
                            ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                            ProviderType.OLLAMA_LOCAL,
                            -> put("npm", "@ai-sdk/openai-compatible")
                            else -> Unit
                        }
                        if (provider.baseUrl.isNotBlank()) {
                            putJsonObject("options") {
                                put("baseURL", provider.baseUrl)
                            }
                        }
                        if (provider.modelId.isNotBlank()) {
                            putJsonObject("models") {
                                putJsonObject(provider.modelId) {
                                    put("name", provider.modelId)
                                }
                            }
                        }
                    }
                }
            }
            // Admin-provided models: one hidden OpenAI-compatible provider pointed at the
            // Supabase chat-completions proxy. The bearer credential comes from OpenCode's
            // credential store (Supabase session token); no real provider key is here.
            val activeIncluded = (includedModels ?: IncludedModelsManager.currentEnabledModels())
                .filter { it.enabled }
            val includedBaseUrl = IncludedModels.chatProxyBaseUrl()
            if (activeIncluded.isNotEmpty() && includedBaseUrl.isNotBlank()) {
                putJsonObject(INCLUDED_PROVIDER_ID) {
                    put("name", INCLUDED_PROVIDER_DISPLAY_NAME)
                    put("npm", "@ai-sdk/openai-compatible")
                    putJsonObject("options") {
                        put("baseURL", includedBaseUrl)
                    }
                    putJsonObject("models") {
                        for (model in activeIncluded) {
                            putJsonObject(model.id) {
                                put("name", model.displayName)
                                if (model.contextWindow != null || model.maxOutputTokens != null) {
                                    putJsonObject("limit") {
                                        model.contextWindow?.takeIf { it > 0L }?.let { put("context", it) }
                                        model.maxOutputTokens?.takeIf { it > 0L }?.let { put("output", it) }
                                    }
                                }
                                model.supportsTools?.let { put("tool_call", it) }
                                model.supportsReasoning?.let { put("reasoning", it) }
                                model.supportsVision?.let { put("attachment", it) }
                                if (BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank()) {
                                    putJsonObject("headers") {
                                        put("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        OpenCodeConfigEditor.update(configFile) { root ->
            root["\$schema"] = JsonPrimitive("https://opencode.ai/config.json")
            if (!effectiveModel.isNullOrBlank()) {
                root["model"] = JsonPrimitive(effectiveModel)
            }

            // Clean legacy key and write canonical "provider" object
            root.remove("providers")
            if (providersObj.isNotEmpty()) {
                root["provider"] = providersObj
            } else {
                root.remove("provider")
            }

            if (enabledPluginSpecs != null) {
                if (enabledPluginSpecs.isNotEmpty()) {
                    root["plugin"] = buildJsonArray {
                        enabledPluginSpecs.forEach { spec ->
                            val options = enabledPluginOptions[spec]
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() && it != "{}" }
                                ?.let { raw ->
                                    runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                                }
                            if (options != null && options.isNotEmpty()) {
                                add(
                                    buildJsonArray {
                                        add(JsonPrimitive(spec))
                                        add(options)
                                    },
                                )
                            } else {
                                add(JsonPrimitive(spec))
                            }
                        }
                    }
                } else {
                    root.remove("plugin")
                }
            }

            if (customAgents != null) {
                if (customAgents.isNotEmpty()) {
                    root["agents"] = buildJsonObject {
                        customAgents.forEach { agent ->
                            putJsonObject(agent.slug) {
                                put("description", agent.description.ifBlank { "Custom agent: ${agent.name}" })
                                put("mode", agent.scopeMode.id)
                                if (agent.modelOverride.isNotBlank()) {
                                    put("model", agent.modelOverride.trim())
                                }
                                put("system", agent.systemPrompt.trim())
                            }
                        }
                    }
                } else {
                    root.remove("agents")
                }
            }
        }.getOrThrow()

        if (customAgents != null) {
            syncCustomAgentMarkdownFiles(configDir, customAgents)
        }
        runCatching { Os.chmod(configFile.absolutePath, 0b110_000_000) } // chmod 600
        configFile
    }

    /**
     * Syncs user-defined custom agents to `/root/.config/opencode/agents/<slug>.md`.
     * Uses `.infinity_managed` inside `agents/` so only files managed by Infinity Code are pruned
     * when agents are renamed or deleted. Skips unchanged files for fast startup.
     */
    fun syncCustomAgentMarkdownFiles(configDir: File, customAgents: List<CustomAgentConfig>) {
        val agentsDir = File(configDir, "agents")
        if (customAgents.isEmpty()) {
            val manifestFile = File(agentsDir, ".infinity_managed")
            if (manifestFile.exists()) {
                manifestFile.readLines()
                    .map { it.trim() }
                    .filter { it.endsWith(".md") && !it.contains('/') && !it.contains("..") }
                    .forEach { File(agentsDir, it).delete() }
                manifestFile.delete()
            }
            return
        }
        if (!agentsDir.exists()) {
            agentsDir.mkdirs()
            runCatching { Os.chmod(agentsDir.absolutePath, 0b111_000_000) }
        }

        val manifestFile = File(agentsDir, ".infinity_managed")
        val existingManifestText = if (manifestFile.exists()) {
            runCatching { manifestFile.readText() }.getOrNull()
        } else {
            null
        }
        val previouslyManaged = if (existingManifestText != null) {
            existingManifestText.lineSequence().map { it.trim() }.filter { it.endsWith(".md") }.toSet()
        } else {
            emptySet()
        }

        val currentFiles = LinkedHashSet<String>()
        customAgents.forEach { agent ->
            val fileName = "${agent.slug}.md"
            currentFiles.add(fileName)
            val mdFile = File(agentsDir, fileName)
            val renderedMd = agent.toOpenCodeMarkdown()
            val existingMd = if (mdFile.exists()) runCatching { mdFile.readText() }.getOrNull() else null
            if (existingMd != renderedMd) {
                mdFile.writeText(renderedMd)
                runCatching { Os.chmod(mdFile.absolutePath, 0b110_000_000) }
            }
        }

        (previouslyManaged - currentFiles).forEach { staleName ->
            if (!staleName.contains('/') && !staleName.contains("..")) {
                File(agentsDir, staleName).delete()
            }
        }
        val renderedManifest = currentFiles.joinToString("\n") + "\n"
        if (existingManifestText != renderedManifest) {
            manifestFile.writeText(renderedManifest)
        }
    }

    fun clearManagedCustomAgents(rootfsDir: File) {
        val configDir = File(rootfsDir, "root/.config/opencode")
        if (!configDir.exists()) return
        syncCustomAgentMarkdownFiles(configDir, emptyList())
        val configFile = File(configDir, "opencode.json")
        if (configFile.exists()) {
            runCatching {
                OpenCodeConfigEditor.update(configFile) { root -> root.remove("agents") }.getOrThrow()
                runCatching { Os.chmod(configFile.absolutePath, 0b110_000_000) }
            }
        }
    }

    /**
     * Registers or replaces a provider API key in OpenCode v2's official credential store:
     * `POST /api/credential` (`Credential.CreateInput` with `value: { type: "key", key }`).
     */
    suspend fun syncProviderCredential(
        openCodeProviderId: String,
        label: String,
        apiKey: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.success(Unit)
        runCatching {
            // Create-before-delete: record the previous credentials for this
            // integrationID, create + activate the replacement first, and only then
            // remove the old ones. Deleting first meant a failed create (server error,
            // timeout, cancellation) left the provider with no credential at all.
            val previousCredIds = mutableListOf<String>()
            val listReq = Request.Builder()
                .url("${baseUrl(port)}/api/credential")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            try {
                client.newCall(listReq).executeCancellable { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val entry = arr.optJSONObject(i) ?: continue
                                if (entry.optString("integrationID") == openCodeProviderId) {
                                    val credId = entry.optString("id")
                                    if (credId.isNotBlank()) previousCredIds.add(credId)
                                }
                            }
                        }
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (_: Throwable) {
                // Listing is best-effort: still create the new credential below. Any
                // stale entries we could not enumerate are left for the next sync.
            }

            val payload = JSONObject().apply {
                put("integrationID", openCodeProviderId)
                put("label", label.ifBlank { openCodeProviderId })
                put("activate", true)
                put(
                    "value",
                    JSONObject().apply {
                        put("type", "key")
                        put("key", apiKey)
                    },
                )
            }
            val createReq = Request.Builder()
                .url("${baseUrl(port)}/api/credential")
                .withOpenCodeAuth(username, password)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            var newCredId: String? = null
            client.newCall(createReq).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("OpenCode credential sync failed (HTTP ${resp.code}): ${body.take(200).ifBlank { resp.message }}")
                }
                // The create response may echo the new credential; never delete it below
                // even if the server happened to reuse a previous id.
                newCredId = runCatching {
                    val obj = JSONObject(body)
                    obj.optJSONObject("data")?.optString("id")?.takeIf { it.isNotBlank() }
                        ?: obj.optString("id").takeIf { it.isNotBlank() }
                }.getOrNull()
            }

            // Replacement is live and active; now remove the superseded credentials so
            // activation stays deterministic. Best-effort: a failed delete leaves a stale
            // inactive entry, which the next sync cleans up.
            for (credId in previousCredIds) {
                if (credId == newCredId) continue
                try {
                    val delReq = Request.Builder()
                        .url("${baseUrl(port)}/api/credential/$credId")
                        .withOpenCodeAuth(username, password)
                        .delete()
                        .build()
                    client.newCall(delReq).executeCancellable { }
                } catch (t: kotlinx.coroutines.CancellationException) {
                    throw t
                } catch (_: Throwable) {
                    // Best-effort cleanup, see above.
                }
            }
        }
    }

    /**
     * Revokes all stored credentials in OpenCode's credential store for [openCodeProviderId].
     */
    suspend fun revokeProviderCredential(
        openCodeProviderId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val listReq = Request.Builder()
                .url("${baseUrl(port)}/api/credential")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            var removed = 0
            client.newCall(listReq).executeCancellable { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Failed listing OpenCode credentials (HTTP ${resp.code})")
                }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        if (entry.optString("integrationID") == openCodeProviderId) {
                            val credId = entry.optString("id")
                            if (credId.isNotBlank()) {
                                val delReq = Request.Builder()
                                    .url("${baseUrl(port)}/api/credential/$credId")
                                    .withOpenCodeAuth(username, password)
                                    .delete()
                                    .build()
                                client.newCall(delReq).executeCancellable { delResp ->
                                    if (delResp.isSuccessful || delResp.code == 404) {
                                        removed++
                                    }
                                }
                            }
                        }
                    }
                }
            }
            removed
        }
    }

    /**
     * Attempts to reload OpenCode's configuration from `opencode.json` using OpenCode's documented
     * config reload / instance dispose endpoints (`POST /api/config/reload`, `POST /config/reload`,
     * `POST /global/dispose`, `POST /instance/dispose`).
     *
     * If none of these endpoints returns HTTP 2xx non-HTML on the running OpenCode version, returns
     * `reloaded = false` so the caller can perform a clean, duplicate-free restart via
     * [com.infinitycode.service.LinuxEnvironmentService.ACTION_RESTART_SERVER].
     */
    suspend fun reloadConfig(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): ConfigReloadResult = withContext(Dispatchers.IO) {
        val reloadPaths = listOf(
            "/api/config/reload",
            "/config/reload",
            "/global/dispose",
            "/instance/dispose",
        )
        val attempts = mutableListOf<String>()
        for (path in reloadPaths) {
            val req = Request.Builder()
                .url("${baseUrl(port)}$path")
                .withOpenCodeAuth(username, password)
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
            try {
                client.newCall(req).executeCancellable { resp ->
                    val contentType = resp.header("Content-Type").orEmpty()
                    val body = resp.body?.string().orEmpty()
                    val looksLikeHtml = contentType.contains("text/html", ignoreCase = true) ||
                        body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                        body.trimStart().startsWith("<html", ignoreCase = true)
                    if (resp.isSuccessful && !looksLikeHtml) {
                        return@withContext ConfigReloadResult(
                            reloaded = true,
                            endpoint = path,
                            httpCode = resp.code,
                            detail = "OpenCode reloaded configuration via POST $path (HTTP ${resp.code}).",
                        )
                    }
                    attempts.add("$path -> HTTP ${resp.code}${if (looksLikeHtml) " (HTML)" else ""}")
                }
            } catch (t: Throwable) {
                attempts.add("$path -> ${t.message ?: t.javaClass.simpleName}")
                return@withContext ConfigReloadResult(
                    reloaded = false,
                    endpoint = path,
                    httpCode = null,
                    detail = "Reload probe failed (${attempts.joinToString("; ")})",
                )
            }
        }
        ConfigReloadResult(
            reloaded = false,
            endpoint = null,
            httpCode = null,
            detail = "No live config reload endpoint supported (${attempts.joinToString("; ")}); restart required.",
        )
    }

    // -------------------------------------------------------------------------
    // Official OpenCode Provider & Model Catalog API (Never Hardcoded!)
    // -------------------------------------------------------------------------

    /**
     * Queries OpenCode's live model/provider endpoints (`/api/model`, `/api/provider`, `/provider`,
     * `/config/providers`) to discover ALL real models—including OpenCode's built-in keyless
     * free providers (e.g. `opencode` / OpenCode Zen)—strictly from OpenCode's own JSON response.
     *
     * Rules:
     * - An endpoint returning 0 parsed models counts as a FAILURE for that endpoint so we continue
     *   trying the remaining candidate endpoints instead of stopping early with "0 models".
     * - Captures HTTP status, Content-Type, top-level JSON keys, and the first 2 KB (redacted) for
     *   every probed endpoint so users can inspect or copy the real response in OpenCode Manager.
     * - Never fabricates models, context sizes, prices, or capability flags.
     */
    suspend fun fetchModelCatalog(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): OpenCodeCatalogResult = withContext(Dispatchers.IO) {
        val candidateEndpoints = listOf("/api/model", "/api/provider", "/provider", "/config/providers")
        val diagnostics = mutableListOf<CatalogEndpointDiagnostic>()
        var lastHttpCode: Int? = null
        var lastEndpoint = candidateEndpoints.first()
        val knownSecrets = if (password.isNotBlank()) listOf(password) else emptyList()

        for (endpoint in candidateEndpoints) {
            lastEndpoint = endpoint
            val req = Request.Builder()
                .url("${baseUrl(port)}$endpoint")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            try {
                client.newCall(req).executeCancellable { resp ->
                    lastHttpCode = resp.code
                    val contentType = resp.header("Content-Type").orEmpty()
                    val body = resp.body?.string().orEmpty()
                    val redactedSnippet = LogRedactor.redact(body.take(2048), knownSecrets)
                    val topKeys = extractTopLevelJsonKeys(body)
                    val looksLikeHtml = contentType.contains("text/html", ignoreCase = true) ||
                        body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                        body.trimStart().startsWith("<html", ignoreCase = true)

                    if (resp.code == 401 || resp.code == 403) {
                        val diag = CatalogEndpointDiagnostic(
                            endpoint = endpoint,
                            httpCode = resp.code,
                            contentType = contentType,
                            topLevelKeys = topKeys,
                            modelsParsed = 0,
                            rawSnippetRedacted = redactedSnippet,
                            error = "HTTP ${resp.code} Unauthorized",
                        )
                        diagnostics.add(diag)
                        val summary = formatCatalogDiagnosticsCapture(diagnostics)
                        EnvironmentCoordinator.updateCatalogCapture(summary)
                        return@withContext OpenCodeCatalogResult(
                            success = false,
                            endpoint = endpoint,
                            models = emptyList(),
                            httpCode = resp.code,
                            error = "OpenCode rejected authentication (HTTP ${resp.code}) on $endpoint.",
                            diagnostics = diagnostics.toList(),
                            rawCaptureSummary = summary,
                        )
                    }
                    if (!resp.isSuccessful || looksLikeHtml || body.isBlank()) {
                        val err = when {
                            looksLikeHtml -> "HTML response instead of JSON (HTTP ${resp.code})"
                            body.isBlank() -> "Empty response body (HTTP ${resp.code})"
                            else -> "HTTP ${resp.code}: ${LogRedactor.redact(extractErrorMessage(body).ifBlank { resp.message }, knownSecrets)}"
                        }
                        diagnostics.add(
                            CatalogEndpointDiagnostic(
                                endpoint = endpoint,
                                httpCode = resp.code,
                                contentType = contentType,
                                topLevelKeys = topKeys,
                                modelsParsed = 0,
                                rawSnippetRedacted = redactedSnippet,
                                error = err,
                            )
                        )
                        return@executeCancellable
                    }

                    val parsed = parseProviderCatalogJson(body, endpoint, resp.code)
                    diagnostics.add(
                        CatalogEndpointDiagnostic(
                            endpoint = endpoint,
                            httpCode = resp.code,
                            contentType = contentType,
                            topLevelKeys = topKeys,
                            modelsParsed = parsed.models.size,
                            rawSnippetRedacted = redactedSnippet,
                            error = if (parsed.success) null else parsed.error,
                        )
                    )
                    if (parsed.success && parsed.models.isNotEmpty()) {
                        val summary = formatCatalogDiagnosticsCapture(diagnostics)
                        EnvironmentCoordinator.updateCatalogCapture(summary)
                        return@withContext parsed.copy(
                            diagnostics = diagnostics.toList(),
                            rawCaptureSummary = summary,
                        )
                    }
                }
            } catch (t: Throwable) {
                val err = LogRedactor.redact(t.message ?: t.javaClass.simpleName, knownSecrets)
                diagnostics.add(
                    CatalogEndpointDiagnostic(
                        endpoint = endpoint,
                        httpCode = null,
                        error = "Unreachable: $err",
                    )
                )
                val summary = formatCatalogDiagnosticsCapture(diagnostics)
                EnvironmentCoordinator.updateCatalogCapture(summary)
                // If connection refused / unreachable, no point probing other paths on same dead port
                return@withContext OpenCodeCatalogResult(
                    success = false,
                    endpoint = endpoint,
                    models = emptyList(),
                    httpCode = null,
                    error = "OpenCode server unreachable on 127.0.0.1:$port: $err",
                    diagnostics = diagnostics.toList(),
                    rawCaptureSummary = summary,
                )
            }
        }

        // If OpenCode v2 responded HTTP 200 with a location-scoped wrapper ({location, data}) that was empty,
        // probe location/directory-qualified endpoints as a fallback.
        val sawLocationScoped200 = diagnostics.any { d ->
            d.httpCode == 200 && d.topLevelKeys.any { it.equals("location", ignoreCase = true) }
        }
        if (sawLocationScoped200) {
            for (fallbackEndpoint in listOf("/api/model?directory=%2Froot", "/api/provider?directory=%2Froot")) {
                lastEndpoint = fallbackEndpoint
                val req = Request.Builder()
                    .url("${baseUrl(port)}$fallbackEndpoint")
                    .withOpenCodeAuth(username, password)
                    .get()
                    .build()
                try {
                    client.newCall(req).executeCancellable { resp ->
                        lastHttpCode = resp.code
                        val contentType = resp.header("Content-Type").orEmpty()
                        val body = resp.body?.string().orEmpty()
                        val redactedSnippet = LogRedactor.redact(body.take(2048), knownSecrets)
                        val topKeys = extractTopLevelJsonKeys(body)
                        val looksLikeHtml = contentType.contains("text/html", ignoreCase = true) ||
                            body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                            body.trimStart().startsWith("<html", ignoreCase = true)
                        if (resp.isSuccessful && !looksLikeHtml && body.isNotBlank()) {
                            val parsed = parseProviderCatalogJson(body, fallbackEndpoint, resp.code)
                            diagnostics.add(
                                CatalogEndpointDiagnostic(
                                    endpoint = fallbackEndpoint,
                                    httpCode = resp.code,
                                    contentType = contentType,
                                    topLevelKeys = topKeys,
                                    modelsParsed = parsed.models.size,
                                    rawSnippetRedacted = redactedSnippet,
                                    error = if (parsed.success) null else parsed.error,
                                )
                            )
                            if (parsed.success && parsed.models.isNotEmpty()) {
                                val summary = formatCatalogDiagnosticsCapture(diagnostics)
                                EnvironmentCoordinator.updateCatalogCapture(summary)
                                return@withContext parsed.copy(
                                    diagnostics = diagnostics.toList(),
                                    rawCaptureSummary = summary,
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Best-effort fallback; keep primary diagnostics intact.
                }
            }
        }

        val summary = formatCatalogDiagnosticsCapture(diagnostics)
        EnvironmentCoordinator.updateCatalogCapture(summary)
        val endpointBreakdown = diagnostics.joinToString("; ") { d ->
            val statusStr = d.httpCode?.let { "HTTP $it" } ?: "no response"
            val keysStr = if (d.topLevelKeys.isEmpty()) "keys: none" else "keys: [${d.topLevelKeys.joinToString(", ")}]"
            val dataShape = describeCatalogDataShape(d.rawSnippetRedacted)
            val shapeSuffix = if (dataShape != null) ", $dataShape" else ""
            "${d.endpoint} ($statusStr, ${d.modelsParsed} models, $keysStr$shapeSuffix)"
        }
        OpenCodeCatalogResult(
            success = false,
            endpoint = lastEndpoint,
            models = emptyList(),
            httpCode = lastHttpCode,
            error = "OpenCode returned 0 models across all catalog endpoints: $endpointBreakdown",
            diagnostics = diagnostics.toList(),
            rawCaptureSummary = summary,
        )
    }

    /**
     * Fallback catalog lookup when OpenCode's loopback HTTP endpoints return HTTP 200 with empty
     * `data: []` (for instance right after fresh install before OpenCode's provider cache populates).
     *
     * Checks in order:
     * 1. OpenCode's real on-disk cache inside Linux rootfs (`root/.cache/opencode/models.json` or
     *    `root/.local/share/opencode/models.json`).
     * 2. OpenCode's upstream model metadata feed (`https://models.dev/api.json`).
     */
    suspend fun fetchFallbackModelCatalog(
        rootfsDir: File? = null,
        modelsDevUrl: String = DEFAULT_MODELS_DEV_URL,
    ): OpenCodeCatalogResult = withContext(Dispatchers.IO) {
        if (rootfsDir != null && rootfsDir.exists()) {
            val cacheCandidates = listOf(
                File(rootfsDir, "root/.cache/opencode/models.json"),
                File(rootfsDir, "root/.local/share/opencode/models.json"),
            )
            for (cacheFile in cacheCandidates) {
                if (cacheFile.exists() && cacheFile.isFile && cacheFile.canRead() && cacheFile.length() > 2L) {
                    val parsed = runCatching {
                        parseProviderCatalogJson(
                            rawJson = cacheFile.readText(),
                            endpoint = "rootfs:/${cacheFile.relativeTo(rootfsDir).invariantSeparatorsPath}",
                            httpCode = 200,
                        )
                    }.getOrNull()
                    if (parsed != null && parsed.success && parsed.models.isNotEmpty()) {
                        return@withContext parsed
                    }
                }
            }
        }

        if (modelsDevUrl.isNotBlank()) {
            val req = Request.Builder()
                .url(modelsDevUrl)
                .header("Accept", "application/json")
                .header("User-Agent", "InfinityCode/1.0")
                .get()
                .build()
            val remoteClient = client.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            try {
                remoteClient.newCall(req).executeCancellable { resp ->
                    val contentType = resp.header("Content-Type").orEmpty()
                    val body = resp.body?.string().orEmpty()
                    val looksLikeHtml = contentType.contains("text/html", ignoreCase = true) ||
                        body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                        body.trimStart().startsWith("<html", ignoreCase = true)
                    if (resp.isSuccessful && !looksLikeHtml && body.isNotBlank()) {
                        val parsed = parseProviderCatalogJson(body, modelsDevUrl, resp.code)
                        if (parsed.success && parsed.models.isNotEmpty()) {
                            return@withContext parsed
                        }
                    }
                }
            } catch (_: Throwable) {
                // Best-effort network fallback; preserve primary OpenCode diagnostic error.
            }
        }

        OpenCodeCatalogResult(
            success = false,
            endpoint = modelsDevUrl.ifBlank { "fallback" },
            models = emptyList(),
            httpCode = null,
            error = "Fallback catalog unavailable.",
        )
    }

    /**
     * Parses OpenCode's `/api/model`, `/api/provider`, `/provider`, and `/config/providers` JSON
     * shapes cleanly.
     *
     * Supports:
     * - OpenCode v2 flat model arrays (`GET /api/model`):
     *   `{ "data": [ { "id", "providerID"|"providerId"|"provider", "name", "cost"|"pricing", "limit"|"context_window", ... } ] }`
     *   or `{ "models": [ ... ] }` or top-level `[ ... ]`
     * - OpenCode v2/v1 provider objects/arrays (`GET /api/provider`, `GET /provider`, `GET /config/providers`):
     *   `{ "all": [ { id, name, models: { ... } | [ ... ] } ], "connected": [...], "default": { providerId: modelId } }`
     *   `{ "providers": [...] | { ... }, "default": { ... } }`
     *   `{ "data": [ { id, name, models: ... } ] }` or provider-keyed object `{ "opencode": { id, models } }`
     *
     * IMPORTANT: Returns `success = false` whenever 0 models are parsed, including HTTP status and
     * top-level JSON keys in [OpenCodeCatalogResult.error], so callers fall through to the next endpoint.
     */
    internal fun parseProviderCatalogJson(
        rawJson: String,
        endpoint: String = "/api/provider",
        httpCode: Int = 200,
    ): OpenCodeCatalogResult {
        val topKeys = extractTopLevelJsonKeys(rawJson)
        return try {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) {
                return OpenCodeCatalogResult(
                    success = false,
                    endpoint = endpoint,
                    models = emptyList(),
                    httpCode = httpCode,
                    error = "$endpoint returned empty body (HTTP $httpCode).",
                )
            }

            val connectedSet = mutableSetOf<String>()
            val defaultByProvider = mutableMapOf<String, String>()
            val providerEntries = mutableListOf<JSONObject>()
            val flatModelEntries = mutableListOf<JSONObject>()

            fun classifyArray(arr: JSONArray) {
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    when (item) {
                        is JSONObject -> {
                            val unwrappedModel = item.optJSONObject("model")
                            val unwrappedProvider = item.optJSONObject("provider")
                            if (unwrappedModel != null && unwrappedProvider != null && !item.has("models")) {
                                val merged = JSONObject(unwrappedModel.toString()).apply {
                                    if (!has("providerID") && unwrappedProvider.has("id")) {
                                        put("providerID", unwrappedProvider.optString("id"))
                                    }
                                    if (!has("providerName") && unwrappedProvider.has("name")) {
                                        put("providerName", unwrappedProvider.optString("name"))
                                    }
                                }
                                flatModelEntries.add(merged)
                            } else if (looksLikeFlatModelEntry(item)) {
                                flatModelEntries.add(item)
                            } else if (item.has("models")) {
                                providerEntries.add(item)
                            } else if (item.has("id") && item.optString("id").contains("/")) {
                                flatModelEntries.add(item)
                            } else {
                                providerEntries.add(item)
                            }
                        }
                        is String -> {
                            val s = item.trim()
                            if (s.contains("/")) {
                                flatModelEntries.add(JSONObject().put("id", s))
                            }
                        }
                    }
                }
            }

            fun ingestKeyedProviderOrModelObject(obj: JSONObject, skipMetaKeys: Boolean) {
                val keys = obj.keys()
                val ignoredMetaKeys = setOf(
                    "connected", "default", "all", "providers", "data", "models",
                    "items", "list", "records", "results", "entries", "catalog",
                    "meta", "pagination", "location", "error", "status",
                )
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (skipMetaKeys && k in ignoredMetaKeys) continue
                    val entry = obj.optJSONObject(k) ?: continue
                    when {
                        entry.has("models") -> {
                            if (!entry.has("id")) entry.put("id", k)
                            providerEntries.add(entry)
                        }
                        looksLikeFlatModelEntry(entry) -> {
                            if (!entry.has("id")) entry.put("id", k)
                            if (k.contains("/") &&
                                !entry.has("providerID") && !entry.has("providerId") &&
                                !entry.has("provider_id") && !entry.has("integrationID") && !entry.has("provider")
                            ) {
                                entry.put("providerID", k.substringBefore("/"))
                            }
                            flatModelEntries.add(entry)
                        }
                        k.contains("/") -> {
                            val clone = JSONObject(entry.toString())
                            if (!clone.has("id")) clone.put("id", k.substringAfter("/"))
                            if (!clone.has("providerID")) clone.put("providerID", k.substringBefore("/"))
                            flatModelEntries.add(clone)
                        }
                        entry.has("id") && entry.optString("id").contains("/") -> {
                            flatModelEntries.add(entry)
                        }
                        else -> {
                            // Inspect children: could be a nested map of `{ "<modelId>": { id, name, ... } }`
                            var foundNestedModels = false
                            val nestedKeys = entry.keys()
                            val nestedModelsMap = JSONObject()
                            while (nestedKeys.hasNext()) {
                                val mk = nestedKeys.next()
                                val mCandidate = entry.optJSONObject(mk) ?: continue
                                if (mCandidate.has("id") || mCandidate.has("name") ||
                                    mCandidate.has("cost") || mCandidate.has("pricing") ||
                                    mCandidate.has("limit") || mCandidate.has("context_window")
                                ) {
                                    nestedModelsMap.put(mk, mCandidate)
                                    foundNestedModels = true
                                }
                            }
                            if (foundNestedModels) {
                                val provWrapper = JSONObject().apply {
                                    put("id", entry.optString("id", "").ifBlank { k })
                                    put("name", entry.optString("name", "").ifBlank { k })
                                    put("models", nestedModelsMap)
                                }
                                providerEntries.add(provWrapper)
                            } else if (entry.has("id")) {
                                providerEntries.add(entry)
                            }
                        }
                    }
                }
            }

            fun ingestContainerObject(container: JSONObject) {
                container.optJSONArray("connected")?.let { connArr ->
                    for (i in 0 until connArr.length()) {
                        val id = connArr.optString(i, "").trim()
                        if (id.isNotEmpty()) connectedSet.add(id)
                    }
                }
                container.optJSONObject("default")?.let { defObj ->
                    val keys = defObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = defObj.optString(k, "").trim()
                        if (v.isNotEmpty()) defaultByProvider[k] = v
                    }
                }

                // Ingest every non-empty array or object bucket (handles payloads that provide BOTH
                // `providers` metadata AND `models` list/map, or `{ location, data }` wrappers).
                container.optJSONArray("all")?.let { classifyArray(it) }
                container.optJSONObject("all")?.let { ingestKeyedProviderOrModelObject(it, skipMetaKeys = false) }

                container.optJSONArray("providers")?.let { classifyArray(it) }
                container.optJSONObject("providers")?.let { ingestKeyedProviderOrModelObject(it, skipMetaKeys = false) }

                container.optJSONArray("models")?.let { classifyArray(it) }
                container.optJSONObject("models")?.let { ingestKeyedProviderOrModelObject(it, skipMetaKeys = false) }

                for (altKey in listOf("items", "list", "records", "results", "entries", "catalog")) {
                    container.optJSONArray(altKey)?.let { classifyArray(it) }
                    container.optJSONObject(altKey)?.let { ingestKeyedProviderOrModelObject(it, skipMetaKeys = false) }
                }

                // Check nested `data` array or object as well (handles `{ location, data: ... }` and double-wrapped payloads)
                container.optJSONArray("data")?.let { classifyArray(it) }
                container.optJSONObject("data")?.let { inner ->
                    ingestContainerObject(inner)
                }

                // If nothing structured matched yet, scan top-level keys of container as provider/model map
                if (providerEntries.isEmpty() && flatModelEntries.isEmpty()) {
                    ingestKeyedProviderOrModelObject(container, skipMetaKeys = true)
                }
            }

            if (trimmed.startsWith("[")) {
                classifyArray(JSONArray(trimmed))
            } else {
                val root = JSONObject(trimmed)
                // Collect root-level connected/default first in case `data` omits them, then unwrap `data` if present
                root.optJSONArray("connected")?.let { connArr ->
                    for (i in 0 until connArr.length()) {
                        val id = connArr.optString(i, "").trim()
                        if (id.isNotEmpty()) connectedSet.add(id)
                    }
                }
                root.optJSONObject("default")?.let { defObj ->
                    val keys = defObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = defObj.optString(k, "").trim()
                        if (v.isNotEmpty()) defaultByProvider[k] = v
                    }
                }
                ingestContainerObject(root)
            }

            val models = mutableListOf<OpenCodeCatalogModel>()
            val seenCompositeKeys = HashSet<String>()

            // 1. Parse provider-nested models
            for (prov in providerEntries) {
                val providerId = prov.optString("id", "").trim()
                if (providerId.isEmpty()) continue
                val providerName = prov.optString("name", "").trim().ifBlank { providerId }
                val explicitlyConnected = prov.optBoolean("connected", false) ||
                    providerId in connectedSet ||
                    prov.optBoolean("enabled", false) ||
                    prov.optBoolean("configured", false)
                val providerDefaultModel = defaultByProvider[providerId]

                val modelsObj = prov.optJSONObject("models")
                val modelsArr = prov.optJSONArray("models")
                val rawModelPairs = mutableListOf<Pair<String, JSONObject>>()

                if (modelsObj != null) {
                    val mKeys = modelsObj.keys()
                    while (mKeys.hasNext()) {
                        val mk = mKeys.next()
                        modelsObj.optJSONObject(mk)?.let { rawModelPairs.add(mk to it) }
                    }
                } else if (modelsArr != null) {
                    for (i in 0 until modelsArr.length()) {
                        val mObj = modelsArr.optJSONObject(i) ?: continue
                        val mid = mObj.optString("id", "").trim()
                        if (mid.isNotEmpty()) rawModelPairs.add(mid to mObj)
                    }
                }

                for ((fallbackId, mObj) in rawModelPairs) {
                    val parsedModel = parseSingleModelObject(
                        mObj = mObj,
                        fallbackModelId = fallbackId,
                        providerId = providerId,
                        providerName = providerName,
                        providerConnected = explicitlyConnected,
                        providerDefaultModel = providerDefaultModel,
                    ) ?: continue
                    if (seenCompositeKeys.add(parsedModel.compositeKey.lowercase())) {
                        models.add(parsedModel)
                    }
                }
            }

            // 2. Parse flat model entries (OpenCode v2 GET /api/model)
            for (mObj in flatModelEntries) {
                val providerObj = mObj.optJSONObject("provider")
                val rawProvId = mObj.optString("providerID", "")
                    .ifBlank { mObj.optString("providerId", "") }
                    .ifBlank { mObj.optString("provider_id", "") }
                    .ifBlank { mObj.optString("integrationID", "") }
                    .ifBlank { mObj.optString("integrationId", "") }
                    .ifBlank { mObj.optString("owned_by", "") }
                    .ifBlank { mObj.optString("vendor", "") }
                    .ifBlank { providerObj?.optString("id", "").orEmpty() }
                    .ifBlank { if (providerObj == null) mObj.optString("provider", "") else "" }
                    .trim()
                val rawModelId = mObj.optString("id", "")
                    .ifBlank { mObj.optString("modelID", "") }
                    .ifBlank { mObj.optString("modelId", "") }
                    .trim()
                if (rawModelId.isEmpty()) continue

                val (providerId, cleanModelId) = if (rawProvId.isNotEmpty()) {
                    val prefix = "$rawProvId/"
                    val stripped = if (rawModelId.startsWith(prefix, ignoreCase = true)) {
                        rawModelId.substring(prefix.length)
                    } else {
                        rawModelId
                    }
                    rawProvId to stripped
                } else if (rawModelId.contains("/")) {
                    rawModelId.substringBefore("/") to rawModelId.substringAfter("/")
                } else {
                    continue
                }
                val providerName = mObj.optString("providerName", "")
                    .ifBlank { providerObj?.optString("name", "").orEmpty() }
                    .trim()
                    .ifBlank { providerId }
                val explicitlyConnected = mObj.optBoolean("connected", false) ||
                    mObj.optBoolean("available", false) ||
                    providerId in connectedSet
                val parsedModel = parseSingleModelObject(
                    mObj = mObj,
                    fallbackModelId = cleanModelId,
                    providerId = providerId,
                    providerName = providerName,
                    providerConnected = explicitlyConnected,
                    providerDefaultModel = defaultByProvider[providerId],
                ) ?: continue
                if (seenCompositeKeys.add(parsedModel.compositeKey.lowercase())) {
                    models.add(parsedModel)
                }
            }

            // CRITICAL (Fix Pack 1 #2): 0 parsed models is a FAILURE for this endpoint so callers
            // continue trying fallback endpoints instead of halting with an empty catalog.
            if (models.isEmpty()) {
                val keysDesc = if (topKeys.isEmpty()) "none" else topKeys.joinToString(", ")
                val dataShape = describeCatalogDataShape(trimmed)
                val shapeNote = if (dataShape != null) ", $dataShape" else ""
                return OpenCodeCatalogResult(
                    success = false,
                    endpoint = endpoint,
                    models = emptyList(),
                    httpCode = httpCode,
                    error = "$endpoint returned HTTP $httpCode with 0 models (top-level keys: [$keysDesc]$shapeNote)",
                )
            }

            val firstDefault = defaultByProvider.entries.firstOrNull()
            OpenCodeCatalogResult(
                success = true,
                endpoint = endpoint,
                models = models,
                defaultProviderId = firstDefault?.key,
                defaultModelId = firstDefault?.value,
                httpCode = httpCode,
                error = null,
            )
        } catch (t: Throwable) {
            val keysDesc = if (topKeys.isEmpty()) "none" else topKeys.joinToString(", ")
            OpenCodeCatalogResult(
                success = false,
                endpoint = endpoint,
                models = emptyList(),
                httpCode = httpCode,
                error = "Failed parsing $endpoint JSON (HTTP $httpCode, keys: [$keysDesc]): ${t.message ?: t.javaClass.simpleName}",
            )
        }
    }

    private fun describeCatalogDataShape(rawJson: String): String? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            if (!obj.has("data")) return@runCatching null
            when (val dataVal = obj.opt("data")) {
                is JSONArray -> "data:array(${dataVal.length()})"
                is JSONObject -> {
                    val keys = mutableListOf<String>()
                    val it = dataVal.keys()
                    while (it.hasNext() && keys.size < 6) keys.add(it.next())
                    "data:obj([${keys.joinToString(", ")}])"
                }
                null, JSONObject.NULL -> "data:null"
                else -> "data:${dataVal.javaClass.simpleName}"
            }
        }.getOrNull()
    }

    private fun looksLikeFlatModelEntry(obj: JSONObject): Boolean {
        if (obj.has("models")) return false
        return obj.has("providerID") ||
            obj.has("providerId") ||
            obj.has("provider_id") ||
            obj.has("integrationID") ||
            obj.has("integrationId") ||
            obj.has("owned_by") ||
            obj.has("vendor") ||
            obj.has("provider") ||
            (obj.has("id") && (
                obj.has("cost") || obj.has("pricing") || obj.has("limit") || obj.has("limits") ||
                    obj.has("context_window") || obj.has("contextWindow") || obj.has("capabilities") ||
                    obj.has("free") || obj.has("reasoning") || obj.has("tool_call") ||
                    obj.optString("id", "").contains("/")
                ))
    }

    private fun parseSingleModelObject(
        mObj: JSONObject,
        fallbackModelId: String,
        providerId: String,
        providerName: String,
        providerConnected: Boolean,
        providerDefaultModel: String?,
    ): OpenCodeCatalogModel? {
        val rawId = mObj.optString("id", "").trim().ifBlank { fallbackModelId }
        val prefix = "$providerId/"
        val modelId = if (rawId.startsWith(prefix, ignoreCase = true)) {
            rawId.substring(prefix.length)
        } else {
            rawId
        }.ifBlank { fallbackModelId }
        if (modelId.isEmpty()) return null
        val modelName = mObj.optString("name", "").trim().ifBlank { modelId }

        // OpenCode v2 returns pricing as an array of tiers:
        // "cost":[{"input":0,"output":0,"cache":{...}}]; older/other endpoints use an object.
        val costObj = mObj.optJSONObject("cost") ?: mObj.optJSONObject("pricing")
        val costTier = costObj
            ?: mObj.optJSONArray("cost")?.optJSONObject(0)
            ?: mObj.optJSONArray("pricing")?.optJSONObject(0)
        val textCostObj = costTier?.optJSONObject("text")
        val costIn = if (costTier != null) {
            readNullableDouble(costTier, "input")
                ?: readNullableDouble(costTier, "prompt")
                ?: costTier.optJSONObject("input")?.let { readNullableDouble(it, "price") }
                ?: textCostObj?.let { t ->
                    readNullableDouble(t, "input")
                        ?: t.optJSONObject("input")?.let { readNullableDouble(it, "price") }
                }
        } else null
        val costOut = if (costTier != null) {
            readNullableDouble(costTier, "output")
                ?: readNullableDouble(costTier, "completion")
                ?: costTier.optJSONObject("output")?.let { readNullableDouble(it, "price") }
                ?: textCostObj?.let { t ->
                    readNullableDouble(t, "output")
                        ?: t.optJSONObject("output")?.let { readNullableDouble(it, "price") }
                }
        } else null

        // Mark "Free" STRICTLY from OpenCode's own metadata — never guessed from model names.
        val explicitFreeFlag = mObj.has("free") && !mObj.isNull("free") && mObj.optBoolean("free", false)
        val zeroCostFromMetadata = costIn != null && costOut != null && costIn == 0.0 && costOut == 0.0
        val isFree = explicitFreeFlag || zeroCostFromMetadata

        val limitObj = mObj.optJSONObject("limit") ?: mObj.optJSONObject("limits")
        val contextWindow = limitObj?.let { readNullablePositiveInt(it, "context") ?: readNullablePositiveInt(it, "context_window") }
            ?: readNullablePositiveInt(mObj, "context_window")
            ?: readNullablePositiveInt(mObj, "contextWindow")
        val maxOutputTokens = limitObj?.let { readNullablePositiveInt(it, "output") ?: readNullablePositiveInt(it, "max_output") }
            ?: readNullablePositiveInt(mObj, "max_output_tokens")
            ?: readNullablePositiveInt(mObj, "maxOutputTokens")

        val capsObj = mObj.optJSONObject("capabilities")
        val supportsReasoning = readNullableBoolean(mObj, "reasoning")
            ?: capsObj?.let { readNullableBoolean(it, "reasoning") }
        val supportsTools = readNullableBoolean(mObj, "tool_call")
            ?: capsObj?.let { readNullableBoolean(it, "toolcall") ?: readNullableBoolean(it, "tool_call") ?: readNullableBoolean(it, "tools") }
        val supportsVision = capsObj?.optJSONObject("input")?.let { readNullableBoolean(it, "image") }
            ?: capsObj?.let { readNullableBoolean(it, "vision") }
            ?: readNullableBoolean(mObj, "attachment")

        val status = mObj.optString("status", "").trim().ifBlank { null }
        val variants = extractModelVariants(mObj)
        val isBuiltInOpenCode = providerId.equals("opencode", ignoreCase = true)
        val isConnected = providerConnected ||
            mObj.optBoolean("connected", false) ||
            (isFree && isBuiltInOpenCode)
        val usableNow = isConnected

        return OpenCodeCatalogModel(
            providerId = providerId,
            providerName = providerName,
            modelId = modelId,
            modelName = modelName,
            isFree = isFree,
            isConnected = isConnected,
            usableNow = usableNow,
            isDefaultForProvider = providerDefaultModel == modelId,
            contextWindow = contextWindow,
            maxOutputTokens = maxOutputTokens,
            costInputPerMillion = costIn,
            costOutputPerMillion = costOut,
            supportsReasoning = supportsReasoning,
            supportsTools = supportsTools,
            supportsVision = supportsVision,
            status = status,
            variants = variants,
        )
    }

    private fun extractModelVariants(mObj: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        // OpenCode v2 models may expose `variants` as a map `{ "low": {...}, "medium": {...}, "high": {...} }`
        // or as an array `["low", "medium", "high"]`. Only parse explicit real entries; never invent defaults.
        mObj.optJSONObject("variants")?.let { vObj ->
            val it = vObj.keys()
            while (it.hasNext()) {
                ReasoningVariantLabels.sanitize(it.next())?.let { key -> out.add(key) }
            }
        }
        mObj.optJSONArray("variants")?.let { vArr ->
            for (i in 0 until vArr.length()) {
                when (val entry = vArr.opt(i)) {
                    is String -> ReasoningVariantLabels.sanitize(entry)?.let { out.add(it) }
                    is JSONObject -> ReasoningVariantLabels.sanitize(
                        entry.optString("id", "").ifBlank { entry.optString("name", "") },
                    )?.let { out.add(it) }
                }
            }
        }
        for (altKey in listOf("reasoningEfforts", "reasoning_efforts")) {
            mObj.optJSONArray(altKey)?.let { arr ->
                for (i in 0 until arr.length()) {
                    ReasoningVariantLabels.sanitize(arr.optString(i, ""))?.let { out.add(it) }
                }
            }
        }
        return out.toList()
    }

    private fun readNullableDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val d = obj.optDouble(key, Double.NaN)
        return d.takeIf { !it.isNaN() }
    }

    private fun readNullablePositiveInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val n = obj.optInt(key, -1)
        return n.takeIf { it > 0 }
    }

    internal fun extractTopLevelJsonKeys(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            when {
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    val out = mutableListOf<String>()
                    val it = obj.keys()
                    while (it.hasNext()) out.add(it.next())
                    out
                }
                trimmed.startsWith("[") -> listOf("<array[${JSONArray(trimmed).length()}]>")
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun formatCatalogDiagnosticsCapture(diagnostics: List<CatalogEndpointDiagnostic>): String {
        if (diagnostics.isEmpty()) return ""
        return buildString {
            diagnostics.forEachIndexed { idx, d ->
                if (idx > 0) appendLine("\n---")
                appendLine("Endpoint: GET ${d.endpoint}")
                appendLine("Status: ${d.httpCode?.toString() ?: "UNREACHABLE"} | Content-Type: ${d.contentType.ifBlank { "(none)" }}")
                appendLine("Top-level keys: ${if (d.topLevelKeys.isEmpty()) "(none)" else d.topLevelKeys.joinToString(", ")} | Models parsed: ${d.modelsParsed}")
                if (!d.error.isNullOrBlank()) {
                    appendLine("Result: ${d.error}")
                }
                if (d.rawSnippetRedacted.isNotBlank()) {
                    appendLine("First 2 KB (redacted):")
                    appendLine(d.rawSnippetRedacted)
                }
            }
        }.trim()
    }

    /**
     * Validates a model ID before saving it as default or override:
     * 1. Checks OpenCode's live catalog (catches deprecated/retired models).
     * 2. If a provider endpoint & key are available, verifies the model ID against the provider's
     *    real `/models` endpoint (handling HTTP 401/403 Unauthorized, 404 NotFound, etc.).
     */
    suspend fun validateModel(
        providerType: ProviderType?,
        openCodeProviderId: String,
        modelId: String,
        apiKey: String = "",
        baseUrl: String = "",
        catalogModels: List<OpenCodeCatalogModel> = emptyList(),
    ): ModelValidationResult = withContext(Dispatchers.IO) {
        val cleanModel = modelId.trim()
        val cleanProvider = openCodeProviderId.trim()
        if (cleanModel.isEmpty() || cleanProvider.isEmpty()) {
            return@withContext ModelValidationResult.NotFound("Provider ID and Model ID are required.")
        }

        val catalogMatch = catalogModels.firstOrNull {
            it.providerId.equals(cleanProvider, ignoreCase = true) &&
                it.modelId.equals(cleanModel, ignoreCase = true)
        }
        if (catalogMatch != null) {
            if (catalogMatch.isRetiredOrDeprecated) {
                return@withContext ModelValidationResult.RetiredOrDeprecated(
                    "Model '${catalogMatch.modelId}' is marked '${catalogMatch.status}' by OpenCode and cannot be selected."
                )
            }
            if (!catalogMatch.isConnected && !catalogMatch.isFree && apiKey.isBlank() &&
                providerType?.requiresApiKey != false
            ) {
                return@withContext ModelValidationResult.Unauthorized(
                    "Provider '${catalogMatch.providerName}' requires authentication before using '${catalogMatch.modelId}'."
                )
            }
            return@withContext ModelValidationResult.Valid(
                detail = "Verified in OpenCode catalog (${catalogMatch.providerName} / ${catalogMatch.modelName}).",
                catalogModel = catalogMatch,
            )
        }

        // If not in OpenCode's catalog, probe the provider's real models endpoint when possible.
        if (providerType == null) {
            return@withContext ModelValidationResult.NotFound(
                "Model '$cleanProvider/$cleanModel' was not found in OpenCode's live model catalog."
            )
        }
        val effectiveBase = baseUrl.trim().ifBlank { providerType.defaultBaseUrl }.trimEnd('/')
        val urlCheck = ProviderUrlValidator.validateBaseUrl(effectiveBase)
        if (!urlCheck.isValid) {
            return@withContext ModelValidationResult.NetworkError(
                urlCheck.errorMessage ?: "Invalid provider Base URL."
            )
        }
        if (providerType.requiresApiKey && apiKey.isBlank()) {
            return@withContext ModelValidationResult.Unauthorized("API key is required to validate models for ${providerType.displayName}.")
        }

        val probeUrl = when (providerType) {
            ProviderType.OLLAMA_LOCAL -> "$effectiveBase/models"
            else -> "$effectiveBase/models"
        }
        val reqBuilder = Request.Builder()
            .url(probeUrl)
            .header("Accept", "application/json")
            .get()
        applyProviderAuthHeaders(reqBuilder, providerType, apiKey)

        try {
            client.newCall(reqBuilder.build()).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.code == 401 || resp.code == 403 -> ModelValidationResult.Unauthorized(
                        detail = "Provider rejected credentials (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}",
                        httpCode = resp.code,
                    )
                    resp.code == 404 -> ModelValidationResult.NotFound(
                        detail = "Provider models endpoint not found (HTTP 404).",
                        httpCode = 404,
                    )
                    !resp.isSuccessful -> ModelValidationResult.NetworkError(
                        detail = "Provider returned HTTP ${resp.code}: ${extractErrorMessage(body).ifBlank { resp.message }}",
                    )
                    else -> {
                        val ids = extractModelIdsFromProviderResponse(body)
                        if (ids.isEmpty()) {
                            ModelValidationResult.Valid(
                                detail = "Provider responded HTTP ${resp.code}; endpoint did not enumerate individual model IDs.",
                            )
                        } else if (ids.any { it.equals(cleanModel, ignoreCase = true) || it.endsWith("/$cleanModel", ignoreCase = true) }) {
                            ModelValidationResult.Valid(
                                detail = "Model '$cleanModel' verified against ${providerType.displayName} (${ids.size} models listed).",
                            )
                        } else {
                            ModelValidationResult.NotFound(
                                detail = "Model '$cleanModel' is not listed by ${providerType.displayName} (${ids.size} models available). Check spelling or retirements.",
                                httpCode = resp.code,
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            ModelValidationResult.NetworkError("Validation failed: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun applyProviderAuthHeaders(
        reqBuilder: Request.Builder,
        type: ProviderType,
        apiKey: String,
    ) {
        when (type) {
            ProviderType.ANTHROPIC,
            ProviderType.ANTHROPIC_COMPATIBLE -> {
                reqBuilder.header("x-api-key", apiKey.trim())
                reqBuilder.header("anthropic-version", "2023-06-01")
            }
            ProviderType.GEMINI -> {
                reqBuilder.header("x-goog-api-key", apiKey.trim())
            }
            ProviderType.OPENAI,
            ProviderType.OPENAI_RESPONSES,
            ProviderType.OPENROUTER,
            ProviderType.DEEPSEEK,
            ProviderType.OLLAMA_LOCAL,
            ProviderType.CUSTOM_OPENAI_COMPATIBLE,
            -> {
                if (apiKey.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
                }
            }
        }
    }

    /**
     * Lists the model IDs a provider endpoint advertises at `{base}/models`.
     * Ported from AntiGem's "Fetch models" (its endpoint model listing).
     */
    suspend fun fetchProviderModels(
        type: ProviderType,
        baseUrl: String,
        apiKey: String,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val effectiveBase = baseUrl.trim().ifBlank { type.defaultBaseUrl }.trimEnd('/')
            val urlCheck = ProviderUrlValidator.validateBaseUrl(effectiveBase)
            if (!urlCheck.isValid) {
                throw IllegalArgumentException(urlCheck.errorMessage ?: "Invalid Base URL.")
            }
            if (type.requiresApiKey && apiKey.isBlank()) {
                throw IllegalArgumentException("API key is required to fetch models for ${type.displayName}.")
            }
            val reqBuilder = Request.Builder()
                .url("$effectiveBase/models")
                .header("Accept", "application/json")
                .get()
            applyProviderAuthHeaders(reqBuilder, type, apiKey)
            client.newCall(reqBuilder.build()).executeCancellable { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(
                        "HTTP ${response.code}: ${extractErrorMessage(body).ifBlank { response.message }}",
                    )
                }
                extractModelIdsFromProviderResponse(body).sorted()
            }
        }
    }

    // -------------------------------------------------------------------------
    // OpenCode integration / credential API (sign-in). Guarded: callers must treat
    // an UnsupportedIntegrationApiException as "OAuth unavailable" and fall back to API keys.
    // -------------------------------------------------------------------------

    class UnsupportedIntegrationApiException : IOException("This OpenCode version has no integration API")

    private suspend fun integrationApi(
        method: String,
        path: String,
        body: JSONObject?,
        port: Int,
        username: String,
        password: String,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("${baseUrl(port)}$path").withOpenCodeAuth(username, password)
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body ?: JSONObject()).toString().toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        client.newCall(builder.build()).executeCancellable { resp ->
            resp.code to resp.body?.string().orEmpty()
        }
    }

    private fun requireOk(code: Int, body: String) {
        if (code == 404 || code == 405) throw UnsupportedIntegrationApiException()
        if (code !in 200..299) throw IOException("HTTP $code: ${extractErrorMessage(body).take(160)}")
    }

    suspend fun listIntegrations(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<List<AuthIntegration>> = runCatching {
        val (code, body) = integrationApi("GET", "/api/integration", null, port, username, password)
        requireOk(code, body)
        val data = JSONObject(body).optJSONArray("data") ?: JSONObject(body).optJSONArray("integrations") ?: JSONArray()
        List(data.length()) { i -> data.optJSONObject(i) ?: JSONObject() }
            .mapNotNull { obj -> OpenCodeProviderPortLogic.parseIntegration(obj) }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun listCredentials(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<List<AuthCredential>> = runCatching {
        val (code, body) = integrationApi("GET", "/api/credential", null, port, username, password)
        requireOk(code, body)
        val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
        List(data.length()) { i -> data.optJSONObject(i) ?: JSONObject() }
            .mapNotNull { obj -> OpenCodeProviderPortLogic.parseCredential(obj) }
    }

    suspend fun connectIntegrationWithKey(
        integrationId: String,
        key: String,
        answers: Map<String, Any> = emptyMap(),
        label: String = "Added from Infinity Code",
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val payload = JSONObject().put("key", key).put("label", label)
        if (answers.isNotEmpty()) payload.put("answer", JSONObject(answers))
        val (code, body) = integrationApi("POST", "/api/integration/$integrationId/connect/key", payload, port, username, password)
        requireOk(code, body)
    }

    suspend fun connectIntegrationExternal(
        integrationId: String,
        methodId: String,
        answers: Map<String, Any> = emptyMap(),
        label: String = "Added from Infinity Code",
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val payload = JSONObject().put("methodID", methodId).put("label", label)
        if (answers.isNotEmpty()) payload.put("answer", JSONObject(answers))
        val (code, body) = integrationApi("POST", "/api/integration/$integrationId/connect/external", payload, port, username, password)
        requireOk(code, body)
    }

    data class OpenCodeOAuthAttempt(
        val attemptId: String,
        val url: String,
        val instructions: String,
        val mode: String,
        val paste: Boolean,
        val expiresAtMs: Long?,
    )

    sealed interface OpenCodeOAuthStatus {
        data object Pending : OpenCodeOAuthStatus
        data object Complete : OpenCodeOAuthStatus
        data class Failed(val message: String) : OpenCodeOAuthStatus
    }

    suspend fun startOAuth(
        integrationId: String,
        methodId: String,
        answers: Map<String, Any> = emptyMap(),
        label: String = "Added from Infinity Code",
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<OpenCodeOAuthAttempt> = runCatching {
        val payload = JSONObject().put("methodID", methodId).put("label", label)
        if (answers.isNotEmpty()) payload.put("answer", JSONObject(answers))
        val (code, body) = integrationApi("POST", "/api/integration/$integrationId/connect/oauth", payload, port, username, password)
        requireOk(code, body)
        val obj = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
        val data = obj.optJSONObject("data") ?: obj
        val rawExpiry = data.optJSONObject("time")?.optLong("expires")
            ?.takeIf { it > 0L }
            ?: data.optLong("expiresAt", data.optLong("expires_at", 0L)).takeIf { it > 0L }
        OpenCodeOAuthAttempt(
            attemptId = data.optString("attemptID").ifBlank { data.optString("id") },
            url = data.optString("url"),
            instructions = data.optString("instructions"),
            mode = data.optString("mode").ifBlank { "auto" },
            paste = data.optBoolean("paste", false),
            expiresAtMs = rawExpiry?.let { if (it < 10_000_000_000L) it * 1000L else it },
        )
    }

    suspend fun oauthStatus(
        integrationId: String,
        attemptId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<OpenCodeOAuthStatus> = runCatching {
        val (code, body) = integrationApi("GET", "/api/integration/$integrationId/connect/oauth/$attemptId", null, port, username, password)
        requireOk(code, body)
        val obj = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
        val data = obj.optJSONObject("data") ?: obj
        when (data.optString("status").lowercase()) {
            "complete", "completed", "success" -> OpenCodeOAuthStatus.Complete
            "failed", "error" -> OpenCodeOAuthStatus.Failed(
                data.optString("message").ifBlank { data.optString("error").ifBlank { "Sign-in failed." } },
            )
            else -> OpenCodeOAuthStatus.Pending
        }
    }

    suspend fun completeOAuth(
        integrationId: String,
        attemptId: String,
        code: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val payload = JSONObject().put("code", code)
        val (httpCode, body) = integrationApi("POST", "/api/integration/$integrationId/connect/oauth/$attemptId/complete", payload, port, username, password)
        requireOk(httpCode, body)
    }

    suspend fun cancelOAuth(
        integrationId: String,
        attemptId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val (code, body) = integrationApi("DELETE", "/api/integration/$integrationId/connect/oauth/$attemptId", null, port, username, password)
        requireOk(code, body)
    }

    suspend fun removeCredential(
        credentialId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val (code, body) = integrationApi("DELETE", "/api/credential/$credentialId", null, port, username, password)
        requireOk(code, body)
    }

    suspend fun activateCredential(
        credentialId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = runCatching {
        val (code, body) = integrationApi("POST", "/api/credential/$credentialId/activate", null, port, username, password)
        requireOk(code, body)
    }

    /**
     * Probes the provider-related endpoints on the running server. Returns only paths, outcomes and
     * status codes — never bodies, headers or credentials — so the result can be copied safely.
     */
    suspend fun probeProviderApi(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): List<OpenCodeProviderApiProbe> = withContext(Dispatchers.IO) {
        listOf("/api/info", "/api/integration", "/api/credential", "/doc", "/openapi.json").map { path ->
            try {
                val req = Request.Builder()
                    .url("${baseUrl(port)}$path")
                    .withOpenCodeAuth(username, password)
                    .get()
                    .build()
                client.newCall(req).executeCancellable { resp ->
                    val outcome = when {
                        resp.isSuccessful -> "OK"
                        resp.code == 404 -> "HTTP 404 (missing)"
                        resp.code == 401 || resp.code == 403 -> "HTTP ${resp.code} (auth)"
                        else -> "HTTP ${resp.code}"
                    }
                    OpenCodeProviderApiProbe(
                        path = path,
                        outcome = outcome,
                        httpCode = resp.code,
                        contentType = resp.header("Content-Type").orEmpty(),
                    )
                }
            } catch (e: java.net.SocketTimeoutException) {
                OpenCodeProviderApiProbe(path, "Timeout")
            } catch (e: java.net.ConnectException) {
                OpenCodeProviderApiProbe(path, "Refused")
            } catch (e: Throwable) {
                OpenCodeProviderApiProbe(path, "Error (${e.javaClass.simpleName})")
            }
        }
    }

    /**
     * Real connection test against the provider's official lightweight models/auth endpoint
     * AND verifies local OpenCode server reachability. Never fabricates results or logs keys.
     */
    suspend fun testProviderConnection(
        type: ProviderType,
        apiKey: String,
        baseUrl: String,
        modelId: String,
        openCodePort: Int = DEFAULT_PORT,
        openCodeUsername: String = DEFAULT_USERNAME,
        openCodePassword: String = "",
        includeOpenCodeStatus: Boolean = true,
    ): ProviderTestResult = withContext(Dispatchers.IO) {
        val effectiveBase = baseUrl.trim().ifBlank { type.defaultBaseUrl }.trimEnd('/')
        val urlCheck = ProviderUrlValidator.validateBaseUrl(effectiveBase)
        if (!urlCheck.isValid) {
            return@withContext ProviderTestResult(
                success = false,
                httpCode = null,
                summary = "Invalid Base URL",
                detail = urlCheck.errorMessage ?: "Base URL must use https:// (or http://127.0.0.1 / http://localhost).",
            )
        }
        if (urlCheck.isInsecure) {
            // Android's network security policy blocks direct cleartext probes from the app UI,
            // but actual chat traffic is proxied by the in-app OpenCode server (inside Linux),
            // which is not subject to that policy. Surface this honestly instead of a hard block.
            return@withContext ProviderTestResult(
                success = false,
                httpCode = null,
                summary = "Direct probe blocked (cleartext)",
                detail = "This provider uses insecure http:// to a remote host. Android blocks direct cleartext probes from the app UI, " +
                    "but chat traffic is proxied by the in-app OpenCode server (inside Linux) which can reach it. " +
                    "Save the provider, then send a message to confirm it works. Model: ${modelId.ifBlank { "none" }}",
            )
        }
        if (apiKey.isBlank() && type.requiresApiKey) {
            return@withContext ProviderTestResult(
                success = false,
                httpCode = null,
                summary = "Missing API Key",
                detail = "Enter an API key for ${type.displayName} before testing.",
            )
        }

        val modelsUrl = "$effectiveBase/models"
        val reqBuilder = Request.Builder()
            .url(modelsUrl)
            .header("Accept", "application/json")
            .get()
        applyProviderAuthHeaders(reqBuilder, type, apiKey)

        var providerProbe = executeModelsProbe(reqBuilder.build())

        // Ollama fallback: if /v1/models fails with 404, try Ollama's native /api/tags endpoint.
        if (!providerProbe.first && type == ProviderType.OLLAMA_LOCAL && providerProbe.second == 404) {
            val ollamaRoot = effectiveBase.removeSuffix("/v1")
            val tagsReq = Request.Builder()
                .url("$ollamaRoot/api/tags")
                .header("Accept", "application/json")
                .get()
                .build()
            providerProbe = executeModelsProbe(tagsReq)
        }

        val modelNote = if (modelId.isNotBlank()) "Model: $modelId" else "No model ID entered"
        val detail = if (includeOpenCodeStatus) {
            val openCodeHealth = checkHealth(openCodePort, openCodeUsername, openCodePassword)
            val openCodeStatus = if (openCodeHealth.healthy) {
                "OpenCode v${openCodeHealth.version ?: "?"} ready on 127.0.0.1:$openCodePort"
            } else {
                "OpenCode server is not ready yet on 127.0.0.1:$openCodePort"
            }
            "${providerProbe.third}\n$modelNote\n$openCodeStatus"
        } else {
            "${providerProbe.third}\n$modelNote\nDirect chat ready on this device"
        }
        ProviderTestResult(
            success = providerProbe.first,
            httpCode = providerProbe.second,
            summary = if (providerProbe.first) "Connection succeeded" else "Connection failed",
            detail = detail,
        )
    }

    private suspend fun executeModelsProbe(request: Request): Triple<Boolean, Int?, String> {
        return try {
            client.newCall(request).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val count = countModelsInResponse(body)
                    val countNote = if (count != null) " ($count models listed)" else ""
                    Triple(true, resp.code, "Provider verified (HTTP ${resp.code})$countNote")
                } else {
                    val cleanErr = extractErrorMessage(body).ifBlank { resp.message }
                    Triple(false, resp.code, "HTTP ${resp.code}: ${cleanErr.take(180)}")
                }
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            Triple(false, null, "Network error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // -------------------------------------------------------------------------
    // Official OpenCode v2 Session Lifecycle Endpoints
    // -------------------------------------------------------------------------

    suspend fun createSession(
        title: String? = null,
        openCodeProviderId: String? = null,
        modelId: String? = null,
        directory: String? = null,
        permissions: List<OpenCodePermissionRule>? = null,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): OpenCodeSessionResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            if (!title.isNullOrBlank()) put("title", title)
            if (!openCodeProviderId.isNullOrBlank() && !modelId.isNullOrBlank()) {
                put(
                    "model",
                    JSONObject().apply {
                        put("providerID", openCodeProviderId)
                        put("id", modelId)
                    },
                )
            }
            if (!directory.isNullOrBlank()) {
                put(
                    "location",
                    JSONObject().apply {
                        put("type", "local")
                        put("directory", directory)
                    },
                )
            }
            if (permissions != null) put("permissions", rulesToJson(permissions))
        }

        val req = Request.Builder()
            .url("${baseUrl(port)}/api/session")
            .withOpenCodeAuth(username, password)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            client.newCall(req).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext OpenCodeSessionResult(
                        success = false,
                        httpCode = resp.code,
                        error = "Create session failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}",
                    )
                }
                val data = JSONObject(body).optJSONObject("data") ?: JSONObject(body)
                val id = data.optString("id", "").ifBlank { null }
                val returnedTitle = data.optString("title", "").ifBlank { null }
                if (id == null) {
                    OpenCodeSessionResult(
                        success = false,
                        httpCode = resp.code,
                        error = "OpenCode returned session response without id: ${body.take(180)}",
                    )
                } else {
                    OpenCodeSessionResult(
                        success = true,
                        sessionId = id,
                        title = returnedTitle,
                        httpCode = resp.code,
                    )
                }
            }
        } catch (t: Throwable) {
            OpenCodeSessionResult(
                success = false,
                error = t.message ?: t.javaClass.simpleName,
            )
        }
    }

    private fun rulesToJson(rules: List<OpenCodePermissionRule>): JSONArray {
        val array = JSONArray()
        rules.forEach { rule ->
            array.put(
                JSONObject()
                    .put("action", rule.action)
                    .put("resource", rule.resource)
                    .put("effect", rule.effect),
            )
        }
        return array
    }

    /**
     * Replaces the session's permission rules (`PATCH /api/session/{id}` with `permissions`).
     * Passing null clears them (OpenCode's own rules apply again). `POST /api/session` carries the
     * initial list on [createSession].
     */
    suspend fun updateSessionPermissions(
        sessionId: String,
        permissions: List<OpenCodePermissionRule>?,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("permissions", if (permissions == null) JSONArray() else rulesToJson(permissions))
            }
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId")
                .withOpenCodeAuth(username, password)
                .patch(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException(
                        "HTTP ${resp.code}: ${extractErrorMessage(body).ifBlank { resp.message }}",
                    )
                }
            }
        }
    }

    suspend fun getSession(
        sessionId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): OpenCodeSessionLookup = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl(port)}/api/session/$sessionId")
            .withOpenCodeAuth(username, password)
            .get()
            .build()

        try {
            client.newCall(req).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.code == 404 -> OpenCodeSessionLookup.Missing(sessionId)
                    resp.isSuccessful -> {
                        val data = JSONObject(body).optJSONObject("data") ?: JSONObject(body)
                        val title = data.optString("title", "").ifBlank { null }
                        val time = data.optJSONObject("time")
                        val archived = time != null && time.has("archived") && !time.isNull("archived")
                        OpenCodeSessionLookup.Found(
                            sessionId = data.optString("id", sessionId),
                            title = title,
                            archived = archived,
                        )
                    }
                    else -> OpenCodeSessionLookup.Unreachable(
                        "HTTP ${resp.code}: ${extractErrorMessage(body).ifBlank { resp.message }}"
                    )
                }
            }
        } catch (t: Throwable) {
            OpenCodeSessionLookup.Unreachable(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun updateSession(
        sessionId: String,
        title: String? = null,
        archived: Boolean? = null,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                if (title != null) put("title", title)
                if (archived != null) put("archived", archived)
            }
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId")
                .withOpenCodeAuth(username, password)
                .patch(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("HTTP ${resp.code}: ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    suspend fun switchSessionModel(
        sessionId: String,
        openCodeProviderId: String,
        modelId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().put(
                "model",
                JSONObject().apply {
                    put("providerID", openCodeProviderId)
                    put("id", modelId)
                },
            )
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/model")
                .withOpenCodeAuth(username, password)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("Switch model failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    suspend fun deleteSession(
        sessionId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId")
                .withOpenCodeAuth(username, password)
                .delete()
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("Delete session failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    suspend fun interruptSession(
        sessionId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/interrupt")
                .withOpenCodeAuth(username, password)
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Interrupt failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
                runCatching { JSONObject(body).optBoolean("interrupted", true) }.getOrDefault(true)
            }
        }
    }

    /**
     * Answers a pending `permission.asked` request so a paused turn can continue.
     * [decision] must be one of `"once"`, `"always"`, `"reject"` (`Permission.Reply`).
     * HTTP 404 (request already settled/expired) counts as success: the turn is unblocked either way.
     */
    suspend fun replyPermission(
        sessionId: String,
        requestId: String,
        decision: String,
        message: String? = null,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(decision in PERMISSION_DECISIONS) { "Unknown permission decision: $decision" }
            val payload = JSONObject().put("decision", decision)
            if (!message.isNullOrBlank()) payload.put("message", message)
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/permission/$requestId/reply")
                .withOpenCodeAuth(username, password)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("Permission reply failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    /**
     * Cancels a pending form (`form.created`) so a turn paused on a question this UI
     * cannot show resumes instead of waiting forever. HTTP 404 (already settled) is success.
     */
    suspend fun cancelForm(
        sessionId: String,
        formId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/form/$formId")
                .withOpenCodeAuth(username, password)
                .delete()
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("Form cancel failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    /**
     * Submits [answer] (a `Form.Answer` object) for a pending form. HTTP 404/409
     * (already settled) counts as success: the turn is unblocked either way.
     */
    suspend fun submitForm(
        sessionId: String,
        formId: String,
        answer: JSONObject,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().put("answer", answer)
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/form/$formId/reply")
                .withOpenCodeAuth(username, password)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).executeCancellable { resp ->
                if (!resp.isSuccessful && resp.code != 404 && resp.code != 409) {
                    val body = resp.body?.string().orEmpty()
                    throw IOException("Form reply failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
            }
        }
    }

    /**
     * Lists permissions still waiting for an answer on [sessionId]. Used to recover a
     * pending approval the live stream missed (app restart, navigation, missed SSE frame)
     * so the paused turn can be answered instead of hanging. Failure returns an empty list
     * via [Result] failure; callers should treat that as "unknown", not "none".
     */
    suspend fun fetchPendingPermissions(
        sessionId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<List<OpenCodePendingPermission>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/permission")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            client.newCall(req).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("List permissions failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
                parsePendingPermissionsJson(body, sessionId)
            }
        }
    }

    /**
     * Fetches the server-stored messages of a session (latest first), used to reconcile
     * replies that finished while the app/process was away or the stream was dropped.
     */
    suspend fun fetchSessionMessages(
        sessionId: String,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
        limit: Int = 200,
    ): Result<List<ServerSessionMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/message?order=desc&limit=$limit")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            client.newCall(req).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("List session messages failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}")
                }
                parseSessionMessagesJson(body).reversed()
            }
        }
    }

    internal fun parseSessionMessagesJson(body: String): List<ServerSessionMessage> {
        val arr = try {
            val trimmed = body.trim()
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("data")
                else -> null
            }
        } catch (_: Throwable) {
            null
        } ?: return emptyList()

        fun partsText(parts: JSONArray?, type: String): String {
            if (parts == null) return ""
            val out = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optString("type", "") != type) continue
                val text = part.optString("text", "")
                if (text.isNotBlank()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append(text)
                }
            }
            return out.toString()
        }

        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id", "")
            if (id.isBlank()) return@mapNotNull null
            val role = item.optString("role", "").ifBlank { item.optString("type", "") }
            val content = item.optJSONArray("content")
            val legacyParts = item.optJSONArray("parts")
            val text = partsText(content, "text").ifBlank { partsText(legacyParts, "text") }
            val reasoning = partsText(content, "reasoning").ifBlank { partsText(legacyParts, "reasoning") }
            ServerSessionMessage(id = id, role = role, text = text, reasoning = reasoning)
        }
    }

    internal fun parsePendingPermissionsJson(body: String, targetSessionId: String): List<OpenCodePendingPermission> {
        val arr = try {
            val trimmed = body.trim()
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("data")
                else -> null
            }
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        val out = mutableListOf<OpenCodePendingPermission>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val itemSessionId = item.optString("sessionID", "")
            if (itemSessionId.isNotEmpty() && itemSessionId != targetSessionId) continue
            val requestId = item.optString("id", "")
            if (requestId.isBlank()) continue
            val resources = mutableListOf<String>()
            val resArr = item.optJSONArray("resources")
            if (resArr != null) {
                for (j in 0 until resArr.length()) {
                    resArr.optString(j).takeIf { it.isNotBlank() }?.let { resources += it }
                }
            }
            out += OpenCodePendingPermission(
                requestId = requestId,
                sessionId = itemSessionId.ifBlank { targetSessionId },
                action = item.optString("action", "tool"),
                resources = resources,
                message = item.optString("message", ""),
            )
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Official OpenCode v2 Real-Time Prompt + SSE Streaming
    // -------------------------------------------------------------------------

    suspend fun fetchCommands(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<List<OpenCodeCommand>> = withContext(Dispatchers.IO) {
        runCatching {
            val paths = listOf("/api/command", "/command")
            var lastError: String? = null
            for (path in paths) {
                val req = Request.Builder()
                    .url("${baseUrl(port)}$path")
                    .withOpenCodeAuth(username, password)
                    .get()
                    .build()
                client.newCall(req).executeCancellable { resp ->
                    val ct = resp.header("Content-Type").orEmpty()
                    val body = resp.body?.string().orEmpty()
                    val isHtml = ct.contains("text/html", ignoreCase = true) ||
                        body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                        body.trimStart().startsWith("<html", ignoreCase = true)
                    if (resp.isSuccessful && !isHtml && body.isNotBlank()) {
                        return@runCatching parseCommandsJson(body)
                    }
                    lastError = "HTTP ${resp.code} on $path"
                }
            }
            emptyList<OpenCodeCommand>().also {
                if (lastError != null && !lastError.contains("HTTP 404")) {
                    throw IOException("Failed loading OpenCode commands ($lastError)")
                }
            }
        }
    }

    internal fun parseCommandsJson(rawJson: String): List<OpenCodeCommand> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                obj.optJSONArray("data") ?: obj.optJSONArray("commands") ?: return emptyList()
            }
            else -> return emptyList()
        }
        val out = mutableListOf<OpenCodeCommand>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val name = item.optString("name", "").trim().removePrefix("/")
            if (name.isEmpty() || !seen.add(name.lowercase())) continue
            val desc = item.optString("description", "").trim()
            val template = item.optString("template", "").trim().ifBlank { null }
            out.add(OpenCodeCommand(name = name, description = desc, template = template))
        }
        return out
    }

    suspend fun runSessionCommand(
        sessionId: String,
        commandName: String,
        arguments: String = "",
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanName = commandName.trim().removePrefix("/")
            val payload = JSONObject().apply {
                put("command", cleanName)
                put("name", cleanName)
                if (arguments.isNotBlank()) {
                    put("arguments", arguments.trim())
                    put("text", arguments.trim())
                }
            }
            val paths = listOf("/api/session/$sessionId/command", "/session/$sessionId/command")
            var lastErr = "OpenCode command endpoint unavailable."
            for (path in paths) {
                val req = Request.Builder()
                    .url("${baseUrl(port)}$path")
                    .withOpenCodeAuth(username, password)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                client.newCall(req).executeCancellable { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        return@runCatching body
                    }
                    lastErr = "Command /$cleanName failed (HTTP ${resp.code}): ${extractErrorMessage(body).ifBlank { resp.message }}"
                    if (resp.code != 404) {
                        throw IOException(lastErr)
                    }
                }
            }
            throw IOException(lastErr)
        }
    }

    /**
     * Checks OpenCode's live tool IDs (`/api/tool/ids` or `/experimental/tool/ids`) for a real
     * web-search tool. Returns `false` if unavailable or no web-search tool is exposed.
     */
    suspend fun probeWebSearchTool(
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        val paths = listOf("/api/tool/ids", "/experimental/tool/ids")
        for (path in paths) {
            val req = Request.Builder()
                .url("${baseUrl(port)}$path")
                .withOpenCodeAuth(username, password)
                .get()
                .build()
            val found = runCatching {
                client.newCall(req).executeCancellable { resp ->
                    if (!resp.isSuccessful) return@executeCancellable null
                    val body = resp.body?.string().orEmpty().trim()
                    if (body.isEmpty() || body.startsWith("<")) return@executeCancellable null
                    val ids = when {
                        body.startsWith("[") -> JSONArray(body)
                        body.startsWith("{") -> JSONObject(body).optJSONArray("data")
                            ?: JSONObject(body).optJSONArray("tools")
                        else -> null
                    } ?: return@executeCancellable false
                    for (i in 0 until ids.length()) {
                        val id = ids.optString(i, "").lowercase()
                        if (id == "websearch" || id == "web_search" || id.contains("websearch") || id.contains("web_search")) {
                            return@executeCancellable true
                        }
                    }
                    false
                }
            }.getOrNull()
            if (found != null) return@withContext found
        }
        false
    }

    /**
     * Subscribes to OpenCode's official `GET /api/event` SSE stream FIRST so no tokens are missed,
     * then dispatches `POST /api/session/:sessionID/prompt` and emits live [OpenCodeStreamEvent]s
     * until `session.execution.succeeded`, `session.execution.interrupted`, or `session.execution.failed`.
     */
    fun streamPrompt(
        sessionId: String,
        promptText: String,
        attachments: List<OpenCodeAttachment> = emptyList(),
        variant: String? = null,
        port: Int = DEFAULT_PORT,
        username: String = DEFAULT_USERNAME,
        password: String = "",
    ): Flow<OpenCodeStreamEvent> = callbackFlow {
        val sseConnected = CompletableDeferred<Boolean>()
        // AtomicReference: written on IO threads, read/cancelled from awaitClose.
        val sseCall = AtomicReference<Call?>(null)
        val promptCall = AtomicReference<Call?>(null)

        val sseJob = launch(Dispatchers.IO) {
            // Reconnecting subscription (pattern follows AntiGem's OpenCode bridge client):
            // a dropped stream is re-subscribed with exponential backoff (1s→15s) instead of
            // ending the turn, so a mid-turn disconnect no longer loses the terminal event.
            var attempt = 0
            var backoffMs = 1_000L
            var terminalSeen = false
            var lastFailure = "OpenCode event stream disconnected."
            // Deadline starts at first disconnect (set below), not at subscription:
            // a long healthy turn must not consume the reconnect budget.
            var reconnectDeadlineMs = Long.MAX_VALUE
            while (!terminalSeen && !isClosedForSend && attempt < MAX_SSE_RECONNECTS &&
                System.currentTimeMillis() < reconnectDeadlineMs
            ) {
                attempt++
                try {
                    val sseReqBuilder = Request.Builder()
                        .url("${baseUrl(port)}/api/event")
                        .header("Accept", "text/event-stream")
                        .header("Cache-Control", "no-cache")
                        .get()
                    if (password.isNotEmpty()) {
                        sseReqBuilder.header("Authorization", Credentials.basic(username, password))
                    }
                    val call = streamingClient.newCall(sseReqBuilder.build())
                    sseCall.set(call)
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            val errBody = response.body?.string().orEmpty()
                            lastFailure = "OpenCode SSE /api/event failed (HTTP ${response.code}): ${extractErrorMessage(errBody).ifBlank { response.message }}"
                            return@use
                        }
                        val bodyStream = response.body?.byteStream()
                        if (bodyStream == null) {
                            lastFailure = "OpenCode SSE /api/event returned an empty stream."
                            return@use
                        }
                        backoffMs = 1_000L
                        reconnectDeadlineMs = Long.MAX_VALUE
                        BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                            val dataBuffer = StringBuilder()
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                val current = line ?: continue
                                if (current.isEmpty()) {
                                    if (dataBuffer.isNotEmpty()) {
                                        val rawJson = dataBuffer.toString().trim()
                                        dataBuffer.setLength(0)
                                        val parsed = parseSseEventJson(rawJson, sessionId)
                                        if (parsed != null) {
                                            if (parsed is OpenCodeStreamEvent.Connected) {
                                                sseConnected.complete(true)
                                            }
                                            trySend(parsed)
                                            if (parsed is OpenCodeStreamEvent.Completed ||
                                                parsed is OpenCodeStreamEvent.Interrupted ||
                                                parsed is OpenCodeStreamEvent.Failed
                                            ) {
                                                terminalSeen = true
                                                break
                                            }
                                        }
                                    }
                                } else if (current.startsWith("data:")) {
                                    val chunk = current.removePrefix("data:").trimStart()
                                    if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                    dataBuffer.append(chunk)
                                }
                            }
                            // EOF: flush a final event that arrived without a trailing
                            // blank line, otherwise a terminal event is lost.
                            if (!terminalSeen && dataBuffer.isNotEmpty()) {
                                val parsed = parseSseEventJson(dataBuffer.toString().trim(), sessionId)
                                dataBuffer.setLength(0)
                                if (parsed != null) {
                                    if (parsed is OpenCodeStreamEvent.Connected) {
                                        sseConnected.complete(true)
                                    }
                                    trySend(parsed)
                                    if (parsed is OpenCodeStreamEvent.Completed ||
                                        parsed is OpenCodeStreamEvent.Interrupted ||
                                        parsed is OpenCodeStreamEvent.Failed
                                    ) {
                                        terminalSeen = true
                                    }
                                }
                            }
                        }
                        if (!terminalSeen) {
                            lastFailure = "OpenCode event stream ended before the turn finished."
                        }
                    }
                } catch (t: Throwable) {
                    if (!isActive) break
                    lastFailure = "OpenCode event stream disconnected: ${t.message ?: t.javaClass.simpleName}"
                }
                if (terminalSeen || isClosedForSend) break
                if (attempt >= MAX_SSE_RECONNECTS) break
                if (reconnectDeadlineMs == Long.MAX_VALUE) {
                    reconnectDeadlineMs = System.currentTimeMillis() + SSE_RECONNECT_TOTAL_MS
                }
                val remaining = reconnectDeadlineMs - System.currentTimeMillis()
                if (remaining <= 0L) break
                delay(backoffMs.coerceAtMost(remaining))
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            }
            sseConnected.complete(false)
            if (!terminalSeen && !isClosedForSend) {
                if (System.currentTimeMillis() >= reconnectDeadlineMs) {
                    lastFailure = "OpenCode event stream did not respond on ${baseUrl(port)}. " +
                        "Restart or repair OpenCode in OpenCode Manager, then retry."
                }
                trySend(OpenCodeStreamEvent.Failed(lastFailure))
            }
            close()
        }

        val promptJob = launch(Dispatchers.IO) {
            // Wait briefly for SSE `server.connected` before posting the prompt so initial deltas aren't missed.
            val connected = withTimeoutOrNull(3_000L) { sseConnected.await() } ?: true
            if (!connected) return@launch

            val payload = JSONObject().apply {
                put("text", promptText)
                if (!variant.isNullOrBlank()) {
                    put("variant", variant.trim())
                }
                if (attachments.isNotEmpty()) {
                    val filesArray = JSONArray()
                    for (att in attachments) {
                        val cleanMime = att.mimeType.trim().ifBlank { "application/octet-stream" }
                        val b64 = Base64.encodeToString(att.bytes, Base64.NO_WRAP)
                        filesArray.put(
                            JSONObject().apply {
                                put("uri", "data:$cleanMime;base64,$b64")
                                if (att.name.isNotBlank()) {
                                    put("name", att.name)
                                }
                            }
                        )
                    }
                    put("files", filesArray)
                }
            }

            val promptReq = Request.Builder()
                .url("${baseUrl(port)}/api/session/$sessionId/prompt")
                .withOpenCodeAuth(username, password)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val call = client.newCall(promptReq)
            promptCall.set(call)
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string().orEmpty()
                        val msg = extractErrorMessage(errBody).ifBlank { resp.message }
                        trySend(
                            OpenCodeStreamEvent.Failed(
                                message = "OpenCode prompt rejected (HTTP ${resp.code}): $msg",
                                httpStatus = resp.code,
                                sessionNotFound = resp.code == 404,
                            )
                        )
                        sseCall.get()?.cancel()
                        close()
                    }
                }
            } catch (t: Throwable) {
                if (!isClosedForSend) {
                    trySend(
                        OpenCodeStreamEvent.Failed(
                            message = "Failed to send prompt to OpenCode: ${t.message ?: t.javaClass.simpleName}"
                        )
                    )
                    sseCall.get()?.cancel()
                    close()
                }
            }
        }

        awaitClose {
            promptCall.get()?.cancel()
            sseCall.get()?.cancel()
            promptJob.cancel()
            sseJob.cancel()
        }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

    // -------------------------------------------------------------------------
    // JSON Parsers (internal for unit testing)
    // -------------------------------------------------------------------------

    internal fun parseSseEventJson(rawJson: String, targetSessionId: String): OpenCodeStreamEvent? {
        if (rawJson.isBlank()) return null
        return try {
            val root = JSONObject(rawJson)
            val type = root.optString("type", "")
            val data = root.optJSONObject("data") ?: JSONObject()

            if (type == "server.connected") {
                return OpenCodeStreamEvent.Connected(data.optString("stream", "").ifBlank { null })
            }

            val eventSessionId = data.optString("sessionID", "")
            if (eventSessionId.isNotEmpty() && eventSessionId != targetSessionId) {
                return null
            }

            when (type) {
                "session.text.delta" -> {
                    val delta = data.optString("delta", "")
                    val messageId = data.optString("assistantMessageID", "")
                    val ordinal = data.optInt("ordinal", 0)
                    if (delta.isNotEmpty()) {
                        OpenCodeStreamEvent.TextDelta(delta, messageId, ordinal)
                    } else {
                        null
                    }
                }
                "session.text.ended" -> {
                    val text = data.optString("text", "")
                    val messageId = data.optString("assistantMessageID", "")
                    val ordinal = data.optInt("ordinal", 0)
                    // Blank ended-text must not wipe text accumulated from deltas.
                    if (text.isEmpty()) null
                    else OpenCodeStreamEvent.TextEnded(text, messageId, ordinal)
                }
                "session.reasoning.started" -> {
                    val messageId = data.optString("assistantMessageID", "")
                    val ordinal = data.optInt("ordinal", 0)
                    OpenCodeStreamEvent.ReasoningStarted(messageId, ordinal)
                }
                "session.reasoning.delta" -> {
                    val delta = data.optString("delta", "").ifEmpty { data.optString("text", "") }
                    val messageId = data.optString("assistantMessageID", "")
                    val ordinal = data.optInt("ordinal", 0)
                    if (delta.isNotEmpty()) {
                        OpenCodeStreamEvent.ReasoningDelta(delta, messageId, ordinal)
                    } else {
                        OpenCodeStreamEvent.Status("Thinking…")
                    }
                }
                "session.reasoning.ended" -> {
                    val text = data.optString("text", "")
                    val messageId = data.optString("assistantMessageID", "")
                    val ordinal = data.optInt("ordinal", 0)
                    val durationMs = extractDurationMs(data)
                    OpenCodeStreamEvent.ReasoningEnded(text, durationMs, messageId, ordinal)
                }
                "session.usage", "session.step.succeeded", "session.message.updated", "message.updated" -> {
                    val usage = parseUsageFromJson(data) ?: parseUsageFromJson(root.optJSONObject("properties"))
                    if (usage != null && usage.hasAnyData) {
                        val messageId = data.optString("assistantMessageID", "")
                            .ifBlank { data.optJSONObject("info")?.optString("id", "").orEmpty() }
                        OpenCodeStreamEvent.UsageUpdated(usage, messageId)
                    } else {
                        null
                    }
                }
                "message.part.updated" -> {
                    val props = root.optJSONObject("properties") ?: data
                    val part = props.optJSONObject("part") ?: return null
                    val partSessionId = part.optString("sessionID", "")
                    if (partSessionId.isNotEmpty() && partSessionId != targetSessionId) return null
                    val partType = part.optString("type", "")
                    val msgId = part.optString("messageID", "")
                    val delta = props.optString("delta", "")
                    when (partType) {
                        "reasoning" -> {
                            val fullText = part.optString("text", "")
                            val duration = extractDurationMs(part)
                            when {
                                delta.isNotEmpty() -> OpenCodeStreamEvent.ReasoningDelta(delta, msgId, 0)
                                fullText.isNotEmpty() -> OpenCodeStreamEvent.ReasoningEnded(fullText, duration, msgId, 0)
                                else -> OpenCodeStreamEvent.ReasoningStarted(msgId, 0)
                            }
                        }
                        "text" -> {
                            val fullText = part.optString("text", "")
                            when {
                                delta.isNotEmpty() -> OpenCodeStreamEvent.TextDelta(delta, msgId, 0)
                                fullText.isNotEmpty() -> OpenCodeStreamEvent.TextEnded(fullText, msgId, 0)
                                else -> null
                            }
                        }
                        else -> null
                    }
                }
                "session.tool.input.started" -> {
                    val toolCallId = data.optString("id", "")
                    if (toolCallId.isBlank()) {
                        null
                    } else {
                        OpenCodeStreamEvent.ToolStarted(
                            toolCallId = toolCallId,
                            messageId = data.optString("assistantMessageID", ""),
                            name = data.optString("name", "tool"),
                        )
                    }
                }
                "session.tool.called" -> {
                    val toolCallId = data.optString("id", "")
                    if (toolCallId.isBlank()) {
                        null
                    } else {
                        OpenCodeStreamEvent.ToolCalled(
                            toolCallId = toolCallId,
                            messageId = data.optString("assistantMessageID", ""),
                            inputJson = data.optJSONObject("input")?.toString().orEmpty(),
                        )
                    }
                }
                "session.tool.success" -> {
                    val toolCallId = data.optString("id", "")
                    if (toolCallId.isBlank()) {
                        null
                    } else {
                        val parts = mutableListOf<String>()
                        val content = data.optJSONArray("content")
                        if (content != null) {
                            for (i in 0 until content.length()) {
                                content.optJSONObject(i)?.optString("text", "")
                                    ?.takeIf { it.isNotBlank() }?.let { parts += it }
                            }
                        }
                        OpenCodeStreamEvent.ToolFinished(
                            toolCallId = toolCallId,
                            success = true,
                            detail = parts.joinToString("\n").take(800),
                        )
                    }
                }
                "session.tool.failed" -> {
                    val toolCallId = data.optString("id", "")
                    if (toolCallId.isBlank()) {
                        null
                    } else {
                        val err = data.optJSONObject("error")
                        val detail = err?.optString("message", "").orEmpty()
                            .ifBlank { err?.optString("type", "").orEmpty() }
                        OpenCodeStreamEvent.ToolFinished(
                            toolCallId = toolCallId,
                            success = false,
                            detail = detail.take(800),
                        )
                    }
                }
                "session.retry.scheduled" -> {
                    val err = data.optJSONObject("error")?.optString("message", "").orEmpty()
                    OpenCodeStreamEvent.Status(
                        if (err.isNotBlank()) "Retrying: ${err.take(80)}" else "Provider asked to retry…"
                    )
                }
                "permission.asked" -> {
                    val requestId = data.optString("id", "")
                    if (requestId.isBlank()) {
                        null
                    } else {
                        val resources = mutableListOf<String>()
                        val arr = data.optJSONArray("resources")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                arr.optString(i).takeIf { it.isNotBlank() }?.let { resources += it }
                            }
                        }
                        OpenCodeStreamEvent.PermissionAsked(
                            requestId = requestId,
                            sessionId = eventSessionId,
                            action = data.optString("action", "tool"),
                            resources = resources,
                            message = data.optString("message", ""),
                            toolCallId = data.optJSONObject("source")?.optString("id", "").orEmpty(),
                        )
                    }
                }
                "permission.replied" -> {
                    val requestId = data.optString("requestID", "")
                    if (requestId.isBlank()) null else OpenCodeStreamEvent.PermissionReplied(requestId)
                }
                "form.created" -> {
                    val form = data.optJSONObject("form")
                    val formId = form?.optString("id", "").orEmpty()
                    val formSessionId = form?.optString("sessionID", "").orEmpty()
                    if (formId.isBlank() || (formSessionId.isNotEmpty() && formSessionId != targetSessionId)) {
                        null
                    } else {
                        val fields = mutableListOf<OpenCodeFormField>()
                        val fieldsArr = form?.optJSONArray("fields")
                        if (fieldsArr != null) {
                            for (i in 0 until fieldsArr.length()) {
                                val f = fieldsArr.optJSONObject(i) ?: continue
                                if (f.optBoolean("hidden", false)) continue
                                val key = f.optString("key", "")
                                if (key.isBlank()) continue
                                val options = mutableListOf<OpenCodeFormOption>()
                                val optArr = f.optJSONArray("options")
                                if (optArr != null) {
                                    for (j in 0 until optArr.length()) {
                                        val o = optArr.optJSONObject(j) ?: continue
                                        val value = o.optString("value", "")
                                        if (value.isBlank()) continue
                                        options += OpenCodeFormOption(
                                            value = value,
                                            label = o.optString("label", value),
                                        )
                                    }
                                }
                                val defaultText = when {
                                    !f.isNull("default") -> f.optString("default", "")
                                    else -> ""
                                }
                                fields += OpenCodeFormField(
                                    key = key,
                                    title = f.optString("title", key),
                                    description = f.optString("description", ""),
                                    type = f.optString("type", "string"),
                                    required = f.optBoolean("required", false),
                                    placeholder = f.optString("placeholder", ""),
                                    defaultText = defaultText,
                                    options = options,
                                    custom = f.optBoolean("custom", false),
                                )
                            }
                        }
                        OpenCodeStreamEvent.FormCreated(
                            formId = formId,
                            sessionId = formSessionId,
                            title = form?.optString("title", "").orEmpty(),
                            fields = fields,
                        )
                    }
                }
                "session.compaction.started" -> OpenCodeStreamEvent.Status("Compacting conversation…")
                "session.compaction.ended", "session.compaction.failed" ->
                    OpenCodeStreamEvent.Status("Waiting for model…")
                // Fallback terminal: `session.execution.*` is authoritative on v2, but older
                // servers signal completion with `session.idle` instead (the event AntiGem's
                // OpenCode backend also treats as turn end). NB `session.status` idle is NOT a
                // terminal: it is also reported between busy periods, so ending on it could
                // cut a turn short.
                "session.status" -> {
                    val statusObj = data.optJSONObject("status")
                    val statusType = statusObj?.optString("type", "").orEmpty()
                    val statusError = statusObj?.optJSONObject("error")
                        ?.optString("message", "")
                        ?.ifBlank { statusObj.optJSONObject("error")?.optString("type", "") }
                        .orEmpty()
                    val topError = data.optJSONObject("error")?.optString("message", "")
                        .orEmpty()
                        .ifBlank { data.optString("error", "") }
                    val detail = statusError.ifBlank { topError }
                    when (statusType) {
                        "retry" -> OpenCodeStreamEvent.Status(
                            if (detail.isNotBlank()) "Retrying: ${detail.take(120)}" else "Retrying…",
                        )
                        "failed", "error" -> {
                            val statusCode = statusObj?.optJSONObject("error")
                                ?.optInt("status", 0)
                                ?.takeIf { it > 0 }
                                ?: statusObj?.optInt("status", 0)?.takeIf { it > 0 }
                                ?: data.optInt("status", 0).takeIf { it > 0 }
                            OpenCodeStreamEvent.Failed(
                                message = detail.ifBlank { "OpenCode reported a provider failure." },
                                httpStatus = statusCode,
                            )
                        }
                        else -> null
                    }
                }
                "session.execution.succeeded" -> OpenCodeStreamEvent.Completed
                "session.execution.interrupted" -> OpenCodeStreamEvent.Interrupted
                "session.error", "session.execution.failed", "session.step.failed", "message.failed" -> {
                    val errObj = data.optJSONObject("error")
                        ?: root.optJSONObject("error")
                    val msg = errObj?.optString("message", "").orEmpty()
                        .ifBlank { errObj?.optString("type", "").orEmpty() }
                        .ifBlank { data.optString("message", "").trim() }
                        .ifBlank { root.optString("message", "").trim() }
                        .ifBlank { "OpenCode execution failed." }
                    val status = if (errObj != null && errObj.has("status") && !errObj.isNull("status")) {
                        errObj.optInt("status")
                    } else {
                        data.optInt("status", 0).takeIf { it > 0 }
                            ?: root.optInt("status", 0).takeIf { it > 0 }
                    }
                    OpenCodeStreamEvent.Failed(message = msg, httpStatus = status)
                }
                "session.idle" -> OpenCodeStreamEvent.Completed
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractDurationMs(obj: JSONObject): Long? {
        if (obj.has("durationMs") && !obj.isNull("durationMs")) {
            return obj.optLong("durationMs", -1L).takeIf { it > 0L }
        }
        val time = obj.optJSONObject("time") ?: return null
        val start = time.optLong("start", -1L)
        val end = time.optLong("end", -1L)
        return if (start > 0L && end >= start) (end - start).takeIf { it > 0L } else null
    }

    internal fun parseUsageFromJson(container: JSONObject?): OpenCodeUsage? {
        if (container == null) return null
        val infoObj = container.optJSONObject("info") ?: container
        val tokensObj = infoObj.optJSONObject("tokens")
            ?: infoObj.optJSONObject("usage")
            ?: container.optJSONObject("tokens")
            ?: container.optJSONObject("usage")

        val input = tokensObj?.let { t ->
            readNullableNonNegLong(t, "input")
                ?: readNullableNonNegLong(t, "inputTokens")
                ?: readNullableNonNegLong(t, "prompt_tokens")
        }
        val output = tokensObj?.let { t ->
            readNullableNonNegLong(t, "output")
                ?: readNullableNonNegLong(t, "outputTokens")
                ?: readNullableNonNegLong(t, "completion_tokens")
        }
        val reasoning = tokensObj?.let { t ->
            readNullableNonNegLong(t, "reasoning")
                ?: readNullableNonNegLong(t, "reasoningTokens")
        }
        val cacheRead = tokensObj?.optJSONObject("cache")?.let { readNullableNonNegLong(it, "read") }
            ?: tokensObj?.let { readNullableNonNegLong(it, "cacheRead") ?: readNullableNonNegLong(it, "cached_tokens") }

        val cost = readNullableDouble(infoObj, "cost")
            ?: readNullableDouble(container, "cost")
            ?: tokensObj?.let { readNullableDouble(it, "cost") }

        val usage = OpenCodeUsage(
            inputTokens = input,
            outputTokens = output,
            reasoningTokens = reasoning,
            cacheReadTokens = cacheRead,
            costUsd = cost?.takeIf { it >= 0.0 },
        )
        return if (usage.hasAnyData) usage else null
    }

    private fun readNullableNonNegLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.optLong(key, -1L)
        return v.takeIf { it >= 0L }
    }

    internal fun parseV2InfoJson(raw: String): Pair<Boolean, String?> {
        if (raw.isBlank()) return false to null
        return try {
            val obj = JSONObject(raw)
            val version = obj.optString("version", "").ifBlank { null }
            val hasServerFields = version != null && (obj.has("pid") || obj.has("urls") || obj.has("paths"))
            hasServerFields to version
        } catch (_: Throwable) {
            false to null
        }
    }

    internal fun parseV1HealthJson(raw: String): Pair<Boolean, String?> {
        if (raw.isBlank()) return false to null
        return try {
            val obj = JSONObject(raw)
            val healthy = obj.optBoolean("healthy", false)
            val version = obj.optString("version", "").ifBlank { null }
            healthy to version
        } catch (_: Throwable) {
            false to null
        }
    }

    private fun readNullableBoolean(obj: JSONObject, key: String): Boolean? {
        return if (obj.has(key) && !obj.isNull(key)) obj.optBoolean(key) else null
    }

    private fun extractModelIdsFromProviderResponse(body: String): List<String> {
        return try {
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("data") ?: obj.optJSONArray("models") ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "").ifBlank { item.optString("name", "") }.trim()
                if (id.isNotEmpty()) out.add(id.removePrefix("models/"))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun countModelsInResponse(body: String): Int? {
        return try {
            val obj = JSONObject(body)
            when {
                obj.has("data") && obj.optJSONArray("data") != null -> obj.getJSONArray("data").length()
                obj.has("models") && obj.optJSONArray("models") != null -> obj.getJSONArray("models").length()
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractErrorMessage(body: String): String {
        if (body.isBlank()) return ""
        return try {
            val obj = JSONObject(body)
            val errObj = obj.optJSONObject("error")
            when {
                errObj != null && errObj.optString("message").isNotBlank() -> errObj.optString("message")
                obj.optString("message").isNotBlank() -> obj.optString("message")
                obj.optString("error").isNotBlank() -> obj.optString("error")
                else -> body.take(180)
            }
        } catch (_: Throwable) {
            body.take(180)
        }
    }
}
