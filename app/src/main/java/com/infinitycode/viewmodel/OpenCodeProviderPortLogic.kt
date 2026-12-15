package com.infinitycode.viewmodel

import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderType
import org.json.JSONObject

/**
 * Plain-Kotlin port of AntiGem's OpenCodeAuth/OpenCodeProvidersPage: auth fields and answers,
 * account state, model counts and the migration mapping between the old provider rows and the
 * four new cards. No Android imports; tested on plain JVM.
 */

data class AuthOption(
    val value: String,
    val label: String,
    val description: String? = null,
)

data class AuthCondition(
    val key: String,
    val op: String,
    val value: String,
)

data class AuthField(
    val key: String,
    val title: String,
    val type: String,
    val required: Boolean,
    val hidden: Boolean,
    val description: String?,
    val placeholder: String?,
    val defaultValue: String?,
    val options: List<AuthOption>,
    val custom: Boolean = false,
    val conditions: List<AuthCondition> = emptyList(),
    val pattern: String? = null,
)

data class AuthMethod(
    val id: String,
    val label: String,
    val type: String,
    val fields: List<AuthField>,
    val envNames: List<String> = emptyList(),
) {
    val isKey: Boolean get() = type == "key"
    val isOAuth: Boolean get() = type == "oauth"
    val isExternal: Boolean get() = type == "external"

    /** The method shows a code to enter on the provider's site (works from any device). */
    val looksLikeDeviceCode: Boolean
        get() = isOAuth && (
            id == "device" ||
                id.contains("headless", ignoreCase = true) ||
                label.contains("device", ignoreCase = true)
            )
}

data class AuthConnection(
    val id: String,
    val label: String,
    val method: String?,
)

data class AuthIntegration(
    val id: String,
    val name: String,
    val methods: List<AuthMethod>,
    val connections: List<AuthConnection>,
    /** Older OpenCode versions returned only a boolean; kept as a fallback. */
    val connectedFlag: Boolean = false,
) {
    val signInMethods: List<AuthMethod>
        get() = methods.filter { it.isKey || it.isOAuth || it.isExternal }
            // Subscription sign-in first: device codes, then browser; server logins next; keys last.
            .sortedBy { method ->
                when {
                    method.looksLikeDeviceCode -> 0
                    method.isOAuth -> 1
                    method.isExternal -> 2
                    else -> 3
                }
            }
    val connected: Boolean get() = connections.isNotEmpty() || connectedFlag
}

data class AuthCredential(
    val id: String,
    val integrationId: String,
    val label: String,
    val active: Boolean,
    val type: String?,
)

data class AccountState(
    val name: String,
    val label: String,
    val active: Boolean,
    /** True when this account is the active one and several exist. */
    val inUse: Boolean,
)

data class AccountRow(
    val connection: AuthConnection,
    val credential: AuthCredential?,
    val active: Boolean,
    val inUse: Boolean,
    val canActivate: Boolean,
    val canDisconnect: Boolean,
)

enum class ProviderSection { YOUR_PROVIDERS, MANUAL }

object OpenCodeProviderPortLogic {

    fun parseMethod(obj: JSONObject): AuthMethod {
        val type = obj.optString("type").ifBlank { "key" }
        val id = obj.optString("id").ifBlank { type }
        val fields = obj.optJSONArray("form")?.let { arr ->
            List(arr.length()) { i -> arr.optJSONObject(i) ?: JSONObject() }.mapNotNull { parseField(it) }
        }.orEmpty()
        val envNames = obj.optJSONArray("names")?.let { arr ->
            List(arr.length()) { i -> arr.optString(i).trim() }.filter { it.isNotEmpty() }
        }.orEmpty()
        return AuthMethod(
            id = id,
            label = obj.optString("label").ifBlank { id },
            type = type,
            fields = fields,
            envNames = envNames,
        )
    }

    private fun parseField(obj: JSONObject): AuthField? {
        val key = obj.optString("key").ifBlank { return null }
        val options = obj.optJSONArray("options")?.let { arr ->
            List(arr.length()) { i -> arr.optJSONObject(i) ?: JSONObject() }.mapNotNull { op ->
                val value = op.optString("value").ifBlank { return@mapNotNull null }
                AuthOption(
                    value = value,
                    label = op.optString("label").ifBlank { value },
                    description = op.optString("description").ifBlank { null },
                )
            }
        }.orEmpty()
        val conditions = obj.optJSONArray("when")?.let { arr ->
            List(arr.length()) { i -> arr.optJSONObject(i) ?: JSONObject() }.mapNotNull { w ->
                val key = w.optString("key").ifBlank { return@mapNotNull null }
                AuthCondition(
                    key = key,
                    op = w.optString("op").ifBlank { "eq" },
                    value = w.optString("value"),
                )
            }
        }.orEmpty()
        return AuthField(
            key = key,
            title = obj.optString("title").ifBlank { key },
            type = obj.optString("type").ifBlank { "string" },
            required = obj.optBoolean("required", false),
            hidden = obj.optBoolean("hidden", false),
            description = obj.optString("description").ifBlank { null },
            placeholder = obj.optString("placeholder").ifBlank { null },
            defaultValue = obj.optString("default").ifBlank { null },
            options = options,
            custom = obj.optBoolean("custom", false),
            conditions = conditions,
            pattern = obj.optString("pattern").ifBlank { null },
        )
    }

    fun parseIntegration(obj: JSONObject): AuthIntegration? {
        val id = obj.optString("id").ifBlank { return null }
        val methods = obj.optJSONArray("methods")?.let { arr ->
            List(arr.length()) { i -> arr.optJSONObject(i) ?: JSONObject() }.map(::parseMethod)
        }.orEmpty()
        val connections = obj.optJSONArray("connections")?.let { arr ->
            List(arr.length()) { i -> arr.optJSONObject(i) ?: JSONObject() }.mapNotNull { c ->
                val cid = c.optString("id").ifBlank { return@mapNotNull null }
                AuthConnection(
                    id = cid,
                    label = c.optString("label").ifBlank {
                        c.optString("method").ifBlank { c.optString("type").ifBlank { cid } }
                    },
                    method = c.optString("method").ifBlank { c.optString("type").ifBlank { null } },
                )
            }
        }.orEmpty()
        return AuthIntegration(
            id = id,
            name = obj.optString("name").ifBlank { id },
            methods = methods,
            connections = connections,
            connectedFlag = obj.optBoolean("connected", obj.optBoolean("active", false)),
        )
    }

    fun parseCredential(obj: JSONObject): AuthCredential? {
        val id = obj.optString("id").ifBlank { return null }
        return AuthCredential(
            id = id,
            integrationId = obj.optString("integrationID").ifBlank { obj.optString("provider") },
            label = obj.optString("label").ifBlank { id },
            active = obj.optBoolean("active", false),
            type = obj.optString("type").ifBlank { null },
        )
    }

    /** Fields the user can see, honouring `hidden` and `when` conditions. */
    fun visibleFields(fields: List<AuthField>, answers: Map<String, String>): List<AuthField> =
        fields.filter { field ->
            !field.hidden && field.conditions.all { condition ->
                val current = answers[condition.key]
                    ?: fields.firstOrNull { it.key == condition.key }?.defaultValue.orEmpty()
                if (condition.op == "neq") current != condition.value else current == condition.value
            }
        }

    /**
     * Answers to POST to the connect endpoint: visible values (or defaults) plus the defaults of
     * hidden fields. Unmet fields are left out; numbers and booleans keep their JSON type.
     */
    fun answerValues(fields: List<AuthField>, answers: Map<String, String>): Map<String, Any> {
        val shown = visibleFields(fields, answers).map { it.key }.toSet()
        val result = LinkedHashMap<String, Any>()
        for (field in fields) {
            val value = when {
                field.key in shown -> answers[field.key]?.trim()?.takeIf { it.isNotEmpty() } ?: field.defaultValue
                field.hidden -> field.defaultValue
                else -> null
            } ?: continue
            result[field.key] = when (field.type) {
                "number" -> value.toDoubleOrNull() ?: value
                "integer" -> value.toLongOrNull() ?: value
                "boolean" -> value == "true"
                else -> value
            }
        }
        return result
    }

    /** String view of [answerValues] (kept for tests and simple callers). */
    fun answer(fields: List<AuthField>, answers: Map<String, String>): Map<String, String> =
        answerValues(fields, answers).mapValues { (_, value) -> value.toString() }

    /** First required/invalid visible field, as a user-facing hint, or null. */
    fun missing(fields: List<AuthField>, answers: Map<String, String>): String? =
        visibleFields(fields, answers).firstOrNull { field ->
            val value = answers[field.key]?.trim().orEmpty().ifEmpty { field.defaultValue.orEmpty() }
            (field.required && value.isEmpty()) ||
                (
                    value.isNotEmpty() && field.pattern != null &&
                        runCatching { !Regex(field.pattern).containsMatchIn(value) }.getOrDefault(false)
                    )
        }?.title

    /** Account rows: active credential wins; "In use" only when several accounts exist. */
    fun accountRows(integration: AuthIntegration, credentials: List<AuthCredential>): List<AccountRow> {
        val integrationCredentials = credentials.filter { it.integrationId == integration.id }
        // Newer OpenCode versions list accounts under connections; fall back to the credential list
        // for versions that only return a connected flag.
        val connections = integration.connections.ifEmpty {
            integrationCredentials.map { AuthConnection(it.id, it.label, it.type) }
        }
        val rows = connections.map { connection ->
            val credential = integrationCredentials.firstOrNull { it.id == connection.id }
            AccountRow(
                connection = connection,
                credential = credential,
                active = credential?.active ?: (connections.size == 1),
                inUse = false,
                canActivate = credential != null && !credential.active,
                canDisconnect = credential != null,
            )
        }
        return rows.map { row ->
            if (row.active && connections.size > 1) row.copy(inUse = true) else row
        }
    }

    /** Account rows from plain labels (kept for existing callers/tests). */
    fun accounts(connections: List<Pair<String, String?>>, activeCredentialLabels: List<String>): List<AccountState> {
        val activeLabels = activeCredentialLabels.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val rows = connections.map { (label, method) ->
            AccountState(
                name = label,
                label = if (method == "key") "API key" else "Signed in",
                active = label in activeLabels,
                inUse = false,
            )
        }
        val activeCount = rows.count { it.active }
        return rows.map { row ->
            if (row.active && (rows.size > 1 || activeCount > 1)) row.copy(inUse = true) else row
        }
    }

    /** "on of total" for one provider, respecting hidden providers/models. */
    fun modelCounts(
        models: List<CachedCatalogModelEntity>,
        providerId: String,
        hiddenProviders: Set<String>,
        hiddenModels: Set<String>,
    ): Pair<Int, Int> {
        val providerModels = models.filter { it.providerId.equals(providerId, ignoreCase = true) }
        if (providerId in hiddenProviders) return 0 to providerModels.size
        val on = providerModels.count { it.modelId !in hiddenModels }
        return on to providerModels.size
    }

    /** Existing Room providers stay in their natural section. */
    fun sectionFor(type: ProviderType): ProviderSection = when (type) {
        ProviderType.CUSTOM_OPENAI_COMPATIBLE,
        ProviderType.OLLAMA_LOCAL,
        ProviderType.OPENAI_RESPONSES,
        ProviderType.ANTHROPIC_COMPATIBLE,
        -> ProviderSection.MANUAL

        else -> ProviderSection.YOUR_PROVIDERS
    }

    /** Provider ids that are connected through OpenCode (integrations with connections + active credentials). */
    fun connectedProviderIds(integrationIds: List<String>, activeCredentialIntegrationIds: List<String>): Set<String> =
        (integrationIds + activeCredentialIntegrationIds).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}
