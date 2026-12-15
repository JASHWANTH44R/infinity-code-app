package com.infinitycode.data

import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderDao
import com.infinitycode.data.db.ProviderType
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.SecretStore
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

data class ProviderInput(
    val id: String? = null,
    val name: String,
    val type: ProviderType,
    val apiKey: String,
    val baseUrl: String,
    val modelId: String,
    val isDefault: Boolean,
)

data class ProviderSyncRetryOutcome(
    val succeeded: Boolean,
    val attemptsUsed: Int,
    val lastError: String? = null,
)

class ProviderRepository(
    private val providerDao: ProviderDao,
    private val secretStore: SecretStore = KeystoreSecretStore(),
) {
    val providersFlow: Flow<List<ProviderConfigEntity>> = providerDao.observeAll()

    suspend fun getAll(): List<ProviderConfigEntity> = providerDao.getAll()

    suspend fun getById(id: String): ProviderConfigEntity? = providerDao.getById(id)

    suspend fun getDefaultOrFirst(): ProviderConfigEntity? =
        providerDao.getDefault() ?: providerDao.getAll().firstOrNull()

    suspend fun getPendingSyncProviders(): List<ProviderConfigEntity> =
        providerDao.getPendingSyncProviders()

    /**
     * Saves or updates a provider without creating duplicates:
     * - If `input.id` matches an existing row, updates that row.
     * - For built-in provider types (OpenAI, Anthropic, Gemini, OpenRouter, DeepSeek, Ollama),
     *   saving the same provider type updates the existing entry in place (even when `input.id == null`).
     * - For Custom OpenAI-Compatible providers, saving with the same normalized name, normalized
     *   base URL, or derived `openCodeProviderId` updates the existing entry in place.
     * - Any extra duplicate rows matching the same provider identity are cleaned up atomically.
     */
    suspend fun saveProvider(input: ProviderInput): ProviderConfigEntity {
        val now = System.currentTimeMillis()
        val cleanName = input.name.trim().ifBlank { input.type.displayName }
        val cleanBaseUrl = input.baseUrl.trim().ifBlank { input.type.defaultBaseUrl }.trimEnd('/')
        val cleanModelId = input.modelId.trim().ifBlank { input.type.defaultModelId }

        val openCodeId = if (input.type == ProviderType.CUSTOM_OPENAI_COMPATIBLE) {
            val slug = cleanName.lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifBlank { "custom-openai" }
            "custom-$slug"
        } else {
            input.type.openCodeProviderId
        }

        val allExisting = providerDao.getAll()
        val explicitMatch = input.id?.let { targetId -> allExisting.firstOrNull { it.id == targetId } }
        val matchingDuplicates = findMatchingProviders(
            allExisting = allExisting,
            type = input.type,
            cleanName = cleanName,
            cleanBaseUrl = cleanBaseUrl,
            openCodeId = openCodeId,
        )

        val primaryExisting = explicitMatch ?: matchingDuplicates.maxByOrNull { it.updatedAtMs }
        val allMatchedRows = buildList {
            if (primaryExisting != null) add(primaryExisting)
            matchingDuplicates.forEach { row -> if (none { it.id == row.id }) add(row) }
        }
        val duplicateIdsToRemove = allMatchedRows.map { it.id }.filter { it != primaryExisting?.id }

        val id = primaryExisting?.id ?: ("prov_" + UUID.randomUUID().toString())

        val newestExistingKeyRow = allMatchedRows
            .sortedByDescending { it.updatedAtMs }
            .firstOrNull { it.encryptedApiKey.isNotBlank() }

        val encryptedKey: String
        val maskedHint: String
        if (input.apiKey.isNotBlank()) {
            encryptedKey = secretStore.encrypt(input.apiKey.trim())
            maskedHint = secretStore.maskForDisplay(input.apiKey.trim())
        } else if (newestExistingKeyRow != null) {
            encryptedKey = newestExistingKeyRow.encryptedApiKey
            maskedHint = newestExistingKeyRow.maskedKeyHint
        } else {
            encryptedKey = ""
            maskedHint = ""
        }

        val remainingUnrelated = allExisting.filter { row -> allMatchedRows.none { it.id == row.id } }
        val preservedDefault = allMatchedRows.any { it.isDefault }
        val shouldBeDefault = input.isDefault || remainingUnrelated.isEmpty() || (preservedDefault && remainingUnrelated.none { it.isDefault })

        val entity = ProviderConfigEntity(
            id = id,
            name = cleanName,
            providerTypeId = input.type.id,
            openCodeProviderId = openCodeId,
            encryptedApiKey = encryptedKey,
            maskedKeyHint = maskedHint,
            baseUrl = cleanBaseUrl,
            modelId = cleanModelId,
            isDefault = shouldBeDefault,
            lastTestSummary = primaryExisting?.lastTestSummary.orEmpty(),
            lastTestedAtMs = primaryExisting?.lastTestedAtMs ?: 0L,
            syncPending = primaryExisting?.syncPending ?: false,
            lastSyncError = primaryExisting?.lastSyncError.orEmpty(),
            lastSyncedAtMs = primaryExisting?.lastSyncedAtMs ?: 0L,
            createdAtMs = primaryExisting?.createdAtMs ?: now,
            updatedAtMs = now,
        )
        providerDao.saveAndOptionallySetDefault(entity, duplicateIdsToRemove)
        return entity
    }

    suspend fun markSyncPending(providerId: String, rawError: String) {
        val redactedError = LogRedactor.redact(rawError).take(320)
        val existing = providerDao.getById(providerId) ?: return
        providerDao.updateSyncState(
            id = providerId,
            syncPending = true,
            lastSyncError = redactedError,
            lastSyncedAtMs = existing.lastSyncedAtMs,
        )
    }

    suspend fun markSynced(providerId: String) {
        providerDao.updateSyncState(
            id = providerId,
            syncPending = false,
            lastSyncError = "",
            lastSyncedAtMs = System.currentTimeMillis(),
        )
    }

    suspend fun recordTestResult(providerId: String, summary: String) {
        val existing = providerDao.getById(providerId) ?: return
        providerDao.upsert(
            existing.copy(
                lastTestSummary = summary,
                lastTestedAtMs = System.currentTimeMillis(),
                updatedAtMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun setDefault(providerId: String) {
        val existing = providerDao.getById(providerId) ?: return
        providerDao.saveAndOptionallySetDefault(
            existing.copy(isDefault = true, updatedAtMs = System.currentTimeMillis())
        )
    }

    suspend fun deleteProvider(providerId: String) {
        providerDao.deleteById(providerId)
        val remaining = providerDao.getAll()
        if (remaining.isNotEmpty() && remaining.none { it.isDefault }) {
            providerDao.saveAndOptionallySetDefault(remaining.first().copy(isDefault = true))
        }
    }

    /**
     * Decrypts a provider's API key on demand. Callers must NEVER log the returned value.
     */
    fun decryptApiKey(provider: ProviderConfigEntity): String {
        if (provider.encryptedApiKey.isBlank()) return ""
        return secretStore.decrypt(provider.encryptedApiKey)
    }

    companion object {
        val DEFAULT_SYNC_RETRY_BACKOFF_MS: List<Long> = listOf(0L, 1_000L, 2_000L, 4_000L)

        private fun normalizeUrl(url: String): String = url.trim().trimEnd('/').lowercase()
        private fun normalizeName(name: String): String = name.trim().lowercase()

        internal fun findMatchingProviders(
            allExisting: List<ProviderConfigEntity>,
            type: ProviderType,
            cleanName: String,
            cleanBaseUrl: String,
            openCodeId: String,
        ): List<ProviderConfigEntity> {
            val normName = normalizeName(cleanName)
            val normUrl = normalizeUrl(cleanBaseUrl)
            return allExisting.filter { row ->
                if (type != ProviderType.CUSTOM_OPENAI_COMPATIBLE) {
                    row.providerTypeId.equals(type.id, ignoreCase = true)
                } else {
                    row.providerTypeId.equals(ProviderType.CUSTOM_OPENAI_COMPATIBLE.id, ignoreCase = true) && (
                        (normName.isNotEmpty() && normalizeName(row.name) == normName) ||
                            (normUrl.isNotEmpty() && normalizeUrl(row.baseUrl) == normUrl) ||
                            (openCodeId.isNotBlank() && row.openCodeProviderId.equals(openCodeId, ignoreCase = true))
                        )
                }
            }
        }

        /**
         * Retries syncing a pending provider to OpenCode with deterministic exponential backoff.
         * Injectable [delayFn] enables fast, deterministic unit testing.
         */
        suspend fun runSyncWithBackoff(
            backoffDelaysMs: List<Long> = DEFAULT_SYNC_RETRY_BACKOFF_MS,
            delayFn: suspend (Long) -> Unit = { if (it > 0L) delay(it) },
            attemptSync: suspend (attempt: Int) -> Result<Unit>,
        ): ProviderSyncRetryOutcome {
            var lastError: String? = null
            for ((index, waitMs) in backoffDelaysMs.withIndex()) {
                val attempt = index + 1
                if (waitMs > 0L) delayFn(waitMs)
                val res = attemptSync(attempt)
                if (res.isSuccess) {
                    return ProviderSyncRetryOutcome(
                        succeeded = true,
                        attemptsUsed = attempt,
                        lastError = null,
                    )
                }
                lastError = LogRedactor.redact(
                    res.exceptionOrNull()?.message ?: "Provider sync failed on attempt $attempt"
                )
            }
            return ProviderSyncRetryOutcome(
                succeeded = false,
                attemptsUsed = backoffDelaysMs.size,
                lastError = lastError ?: "Provider sync failed after ${backoffDelaysMs.size} attempts.",
            )
        }
    }
}
