package com.infinitycode.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.ApprovedAndroidFolder
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.installDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "infinity_code_install_state"
)

class InstallPreferencesRepository(
    private val context: Context,
    private val secretStore: SecretStore = KeystoreSecretStore(),
) {
    // Serializes ensureServerPassword() so concurrent first calls cannot
    // generate different passwords (last-write-wins auth failures).
    private val serverPasswordMutex = Mutex()

    private object Keys {
        val SETUP_COMPLETE = booleanPreferencesKey("setup_complete")
        val SELECTED_DISTRO = stringPreferencesKey("selected_distro")
        val LINUX_INSTALLED = booleanPreferencesKey("linux_installed")
        val LINUX_PRETTY_NAME = stringPreferencesKey("linux_pretty_name")
        val LINUX_ARCH = stringPreferencesKey("linux_arch")
        val OPENCODE_INSTALLED = booleanPreferencesKey("opencode_installed")
        val OPENCODE_VERSION = stringPreferencesKey("opencode_version")
        val WORKSPACE_URI = stringPreferencesKey("workspace_uri")
        val WORKSPACE_LABEL = stringPreferencesKey("workspace_label")
        val BACKGROUND_GUIDANCE_SEEN = booleanPreferencesKey("background_guidance_seen")
        /** Legacy plaintext key retained ONLY for one-time migration to [SERVER_PASSWORD_ENCRYPTED]. */
        val SERVER_PASSWORD_LEGACY_PLAINTEXT = stringPreferencesKey("server_password")
        /** Android Keystore AES-256-GCM encrypted OpenCode server password (never stored in plaintext). */
        val SERVER_PASSWORD_ENCRYPTED = stringPreferencesKey("server_password_encrypted")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACTIVE_CHAT_LOCAL_ID = stringPreferencesKey("active_chat_local_id")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val APPROVED_ANDROID_FOLDERS = stringPreferencesKey("approved_android_folders_json")
        val RUNTIME_DESIRED_RUNNING = booleanPreferencesKey("runtime_desired_running")
        /** Legacy plaintext key retained ONLY for one-time migration to [CUSTOM_ENV_VARS_ENCRYPTED]. */
        val CUSTOM_ENV_VARS_LEGACY_PLAINTEXT = stringPreferencesKey("custom_env_vars_json")
        /** Android Keystore AES-256-GCM encrypted custom env vars JSON (values are often API keys). */
        val CUSTOM_ENV_VARS_ENCRYPTED = stringPreferencesKey("custom_env_vars_encrypted")
        val DEFAULT_CATALOG_PROVIDER_ID = stringPreferencesKey("default_catalog_provider_id")
        val DEFAULT_CATALOG_MODEL_ID = stringPreferencesKey("default_catalog_model_id")
        val EDITOR_FONT_SIZE_SP = intPreferencesKey("editor_font_size_sp")
        val TERMINAL_FONT_SIZE_SP = intPreferencesKey("terminal_font_size_sp")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val ANNOUNCEMENT_BANNERS_ENABLED = booleanPreferencesKey("announcement_banners_enabled")
        val PUSH_ANNOUNCEMENTS_ENABLED = booleanPreferencesKey("push_announcements_enabled")
        val PUSH_PERMISSION_ASKED = booleanPreferencesKey("push_permission_asked")
        val DISMISSED_ANNOUNCEMENT_IDS_JSON = stringPreferencesKey("dismissed_announcement_ids_json")
        val CHAT_AGENT_MODE = stringPreferencesKey("chat_agent_mode")
        val CHAT_PERMISSION_POLICY = stringPreferencesKey("chat_permission_policy")
        val CUSTOM_AGENTS_JSON = stringPreferencesKey("custom_agents_json")
        val CHAT_CUSTOM_AGENT_ID = stringPreferencesKey("chat_custom_agent_id")
        val BUNDLED_CODE_PRO_SEEDED = booleanPreferencesKey("bundled_code_pro_seeded")
        val HIDDEN_PROVIDERS_JSON = stringPreferencesKey("opencode_hidden_providers_json")
        val HIDDEN_MODELS_JSON = stringPreferencesKey("opencode_hidden_models_json")
        val MODEL_PICKER_PROVIDER = stringPreferencesKey("model_picker_provider")
        val REA_COMPONENTS_INSTALLED = stringPreferencesKey("rea_components_installed")
        val REA_SELECTION = stringPreferencesKey("rea_selection")
        val REA_CRAFT_TOOLSETS = stringPreferencesKey("rea_craft_toolsets")
        val REA_MCP_FINGERPRINTS = stringPreferencesKey("rea_mcp_fingerprints")
        val DISMISSED_SUSPICIOUS_STATE_SIGNATURE = stringPreferencesKey("dismissed_suspicious_state_signature")
        val ANALYSIS_TOOLS_INSTALLED = booleanPreferencesKey("analysis_tools_installed")
        val ANALYSIS_INSTALL_SUMMARY = stringPreferencesKey("analysis_install_summary")
        val ANALYSIS_ACKNOWLEDGED = booleanPreferencesKey("analysis_acknowledged")
        val RESPONSE_TIMEOUT_SEC = intPreferencesKey("response_timeout_sec")
        val BETA_UPDATES_ENABLED = booleanPreferencesKey("beta_updates_enabled")
        val LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
        val LAST_NOTIFIED_UPDATE_VERSION_CODE = intPreferencesKey("last_notified_update_version_code")
    }

    val stateFlow: Flow<PersistedInstallState> = context.installDataStore.data.map { prefs ->
        val rawFolders = prefs[Keys.APPROVED_ANDROID_FOLDERS].orEmpty()
        val folders = parseFoldersJson(rawFolders).toMutableList()
        val legacyUri = prefs[Keys.WORKSPACE_URI].orEmpty()
        val legacyLabel = prefs[Keys.WORKSPACE_LABEL].orEmpty()
        if (legacyUri.isNotBlank() && folders.none { it.uri == legacyUri }) {
            folders.add(0, ApprovedAndroidFolder(uri = legacyUri, label = legacyLabel.ifBlank { legacyUri }))
        }
        val resolvedServerPassword = resolveDecryptedServerPassword(prefs)
        if (resolvedServerPassword.isNotBlank()) {
            LogRedactor.registerRuntimeSecret(resolvedServerPassword)
        }
        PersistedInstallState(
            isLoaded = true,
            setupComplete = prefs[Keys.SETUP_COMPLETE] ?: false,
            selectedDistro = LinuxDistro.fromId(prefs[Keys.SELECTED_DISTRO]),
            linuxInstalled = prefs[Keys.LINUX_INSTALLED] ?: false,
            linuxPrettyName = prefs[Keys.LINUX_PRETTY_NAME].orEmpty(),
            linuxArch = prefs[Keys.LINUX_ARCH].orEmpty(),
            openCodeInstalled = prefs[Keys.OPENCODE_INSTALLED] ?: false,
            openCodeVersion = prefs[Keys.OPENCODE_VERSION].orEmpty(),
            workspaceFolderUri = legacyUri,
            workspaceFolderLabel = legacyLabel,
            backgroundGuidanceSeen = prefs[Keys.BACKGROUND_GUIDANCE_SEEN] ?: false,
            serverPassword = resolvedServerPassword,
            themeMode = AppThemeMode.fromId(prefs[Keys.THEME_MODE]),
            activeChatLocalId = prefs[Keys.ACTIVE_CHAT_LOCAL_ID].orEmpty(),
            activeProjectId = prefs[Keys.ACTIVE_PROJECT_ID].orEmpty(),
            approvedAndroidFolders = folders,
            runtimeDesiredRunning = prefs[Keys.RUNTIME_DESIRED_RUNNING] ?: false,
            customEnvVars = resolveCustomEnvVars(prefs),
            defaultCatalogProviderId = prefs[Keys.DEFAULT_CATALOG_PROVIDER_ID].orEmpty(),
            defaultCatalogModelId = prefs[Keys.DEFAULT_CATALOG_MODEL_ID].orEmpty(),
            editorFontSizeSp = (prefs[Keys.EDITOR_FONT_SIZE_SP] ?: 14).coerceIn(10, 24),
            terminalFontSizeSp = (prefs[Keys.TERMINAL_FONT_SIZE_SP] ?: 12).coerceIn(9, 20),
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            announcementBannersEnabled = prefs[Keys.ANNOUNCEMENT_BANNERS_ENABLED] ?: true,
            pushAnnouncementsEnabled = prefs[Keys.PUSH_ANNOUNCEMENTS_ENABLED] ?: false,
            pushPermissionAsked = prefs[Keys.PUSH_PERMISSION_ASKED] ?: false,
            dismissedAnnouncementIds = parseStringSetJson(prefs[Keys.DISMISSED_ANNOUNCEMENT_IDS_JSON].orEmpty()),
            chatAgentModeId = prefs[Keys.CHAT_AGENT_MODE].orEmpty().ifBlank { "agent" },
            chatPermissionPolicyId = prefs[Keys.CHAT_PERMISSION_POLICY].orEmpty().ifBlank { "approve_for_me" },
            customAgents = CustomAgentConfig.decodeListFromJson(prefs[Keys.CUSTOM_AGENTS_JSON].orEmpty()),
            selectedCustomAgentId = prefs[Keys.CHAT_CUSTOM_AGENT_ID].orEmpty(),
            hiddenProviderIds = parseStringSetJson(prefs[Keys.HIDDEN_PROVIDERS_JSON].orEmpty()),
            hiddenModelIds = parseStringSetJson(prefs[Keys.HIDDEN_MODELS_JSON].orEmpty()),
            modelPickerProviderId = prefs[Keys.MODEL_PICKER_PROVIDER].orEmpty(),
            reaInstalledComponents = prefs[Keys.REA_COMPONENTS_INSTALLED].orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            reaSelection = prefs[Keys.REA_SELECTION].orEmpty(),
            reaCraftToolsets = prefs[Keys.REA_CRAFT_TOOLSETS].orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() },
            reaMcpFingerprints = parseStringMapJson(prefs[Keys.REA_MCP_FINGERPRINTS].orEmpty()),
            dismissedSuspiciousStateSignature = prefs[Keys.DISMISSED_SUSPICIOUS_STATE_SIGNATURE].orEmpty(),
            analysisToolsInstalled = prefs[Keys.ANALYSIS_TOOLS_INSTALLED] ?: false,
            analysisInstallSummary = prefs[Keys.ANALYSIS_INSTALL_SUMMARY].orEmpty(),
            analysisAcknowledged = prefs[Keys.ANALYSIS_ACKNOWLEDGED] ?: false,
            responseTimeoutSec = (prefs[Keys.RESPONSE_TIMEOUT_SEC] ?: 90).coerceAtLeast(0),
        )
    }

    suspend fun getSnapshot(): PersistedInstallState {
        // Non-fatal: if Keystore is momentarily unavailable the legacy values are still
        // readable for this snapshot and migration retries on the next one. Explicit
        // set/remove below fail closed instead of ever writing plaintext again.
        runCatching { migrateLegacyCustomEnvVarsIfNeeded() }
        return stateFlow.first()
    }

    /**
     * One-time migration of legacy plaintext custom env vars to Keystore-encrypted
     * storage, mirroring the server-password migration. Env values are frequently
     * provider API keys, so they must not sit in plaintext DataStore. Runs lazily on
     * the first snapshot read after upgrade; a no-op once migrated.
     */
    private suspend fun migrateLegacyCustomEnvVarsIfNeeded() {
        val rawPrefs = context.installDataStore.data.first()
        val legacyPlaintext = rawPrefs[Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT].orEmpty()
        if (legacyPlaintext.isBlank()) return
        val encryptedExisting = rawPrefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED].orEmpty()
        val encryptedUsable = encryptedExisting.isNotBlank() &&
            runCatching { secretStore.decrypt(encryptedExisting) }.isSuccess
        context.installDataStore.edit { prefs ->
            if (!encryptedUsable) {
                prefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED] =
                    secretStore.encrypt(encodeEnvVarsJson(parseEnvVarsJson(legacyPlaintext)))
            }
            prefs.remove(Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT)
        }
    }

    private fun resolveCustomEnvVars(prefs: Preferences): Map<String, String> {
        val encrypted = prefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED].orEmpty()
        if (encrypted.isNotBlank()) {
            val decrypted = runCatching { secretStore.decrypt(encrypted) }.getOrNull()
            if (decrypted != null) return parseEnvVarsJson(decrypted)
        }
        return parseEnvVarsJson(prefs[Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT].orEmpty())
    }

    /** Test & verification helper: inspects raw stored custom-env-var fields. */
    internal suspend fun readRawStoredCustomEnvVarFields(): Pair<String?, String?> {
        val prefs = context.installDataStore.data.first()
        return prefs[Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT] to prefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED]
    }

    /** Test helper: seeds legacy plaintext custom env vars to verify upgrade migration. */
    internal suspend fun seedLegacyPlaintextCustomEnvVarsForTest(json: String) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT] = json
            prefs.remove(Keys.CUSTOM_ENV_VARS_ENCRYPTED)
        }
    }

    /**
     * Returns the OpenCode loopback server password, stored strictly encrypted via Android Keystore
     * ([Keys.SERVER_PASSWORD_ENCRYPTED]).
     *
     * Migration guarantee:
     * - If an older installation stored a plaintext `server_password` in DataStore, this method
     *   encrypts that exact value into `server_password_encrypted` and removes the plaintext key
     *   so an already-running OpenCode server continues authenticating seamlessly without restart.
     * - Registers the password with [LogRedactor] so it can never appear in logs or exports.
     */
    suspend fun ensureServerPassword(): String = serverPasswordMutex.withLock {
        val rawPrefs = context.installDataStore.data.first()
        val encryptedExisting = rawPrefs[Keys.SERVER_PASSWORD_ENCRYPTED].orEmpty()
        val legacyPlaintext = rawPrefs[Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT].orEmpty()

        if (encryptedExisting.isNotBlank()) {
            val decrypted = runCatching { secretStore.decrypt(encryptedExisting) }.getOrNull()
            if (!decrypted.isNullOrBlank()) {
                if (legacyPlaintext.isNotBlank()) {
                    context.installDataStore.edit { it.remove(Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT) }
                }
                LogRedactor.registerRuntimeSecret(decrypted)
                return decrypted
            }
        }

        if (legacyPlaintext.isNotBlank()) {
            val migratedCipher = secretStore.encrypt(legacyPlaintext)
            context.installDataStore.edit { prefs ->
                prefs[Keys.SERVER_PASSWORD_ENCRYPTED] = migratedCipher
                prefs.remove(Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT)
            }
            LogRedactor.registerRuntimeSecret(legacyPlaintext)
            return legacyPlaintext
        }

        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        val cipher = secretStore.encrypt(generated)
        context.installDataStore.edit { prefs ->
            prefs[Keys.SERVER_PASSWORD_ENCRYPTED] = cipher
            prefs.remove(Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT)
        }
        LogRedactor.registerRuntimeSecret(generated)
        return generated
    }

    /** Test & verification helper: inspects whether any legacy plaintext password remains in DataStore. */
    internal suspend fun readRawStoredPasswordFields(): Pair<String?, String?> {
        val prefs = context.installDataStore.data.first()
        return prefs[Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT] to prefs[Keys.SERVER_PASSWORD_ENCRYPTED]
    }

    /** Test helper: seeds a legacy plaintext password to verify upgrade migration. */
    internal suspend fun seedLegacyPlaintextPasswordForTest(plaintext: String) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT] = plaintext
            prefs.remove(Keys.SERVER_PASSWORD_ENCRYPTED)
        }
    }

    private fun resolveDecryptedServerPassword(prefs: Preferences): String {
        val encrypted = prefs[Keys.SERVER_PASSWORD_ENCRYPTED].orEmpty()
        if (encrypted.isNotBlank()) {
            val decrypted = runCatching { secretStore.decrypt(encrypted) }.getOrNull()
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        return prefs[Keys.SERVER_PASSWORD_LEGACY_PLAINTEXT].orEmpty()
    }

    suspend fun setSelectedDistro(distro: LinuxDistro) {
        context.installDataStore.edit { it[Keys.SELECTED_DISTRO] = distro.id }
    }

    suspend fun setWorkspaceFolder(uri: String, label: String) {
        context.installDataStore.edit {
            it[Keys.WORKSPACE_URI] = uri
            it[Keys.WORKSPACE_LABEL] = label
        }
    }

    suspend fun setBackgroundGuidanceSeen(seen: Boolean) {
        context.installDataStore.edit { it[Keys.BACKGROUND_GUIDANCE_SEEN] = seen }
    }

    suspend fun markLinuxInstalled(distro: LinuxDistro, prettyName: String, arch: String) {
        context.installDataStore.edit {
            it[Keys.SELECTED_DISTRO] = distro.id
            it[Keys.LINUX_INSTALLED] = true
            it[Keys.LINUX_PRETTY_NAME] = prettyName
            it[Keys.LINUX_ARCH] = arch
        }
    }

    /** Linux is the complete product on 32-bit ARM, where no OpenCode build exists. */
    suspend fun markLinuxOnlySetupComplete() {
        context.installDataStore.edit { it[Keys.SETUP_COMPLETE] = true }
    }

    suspend fun markOpenCodeInstalled(version: String) {
        context.installDataStore.edit {
            it[Keys.OPENCODE_INSTALLED] = true
            it[Keys.OPENCODE_VERSION] = version
            it[Keys.SETUP_COMPLETE] = true
        }
    }

    suspend fun clearOpenCodeOnly() {
        context.installDataStore.edit {
            it[Keys.OPENCODE_INSTALLED] = false
            it[Keys.OPENCODE_VERSION] = ""
            it[Keys.SETUP_COMPLETE] = false
        }
    }

    suspend fun clearLinuxAndOpenCode() {
        context.installDataStore.edit {
            it[Keys.LINUX_INSTALLED] = false
            it[Keys.LINUX_PRETTY_NAME] = ""
            it[Keys.LINUX_ARCH] = ""
            it[Keys.OPENCODE_INSTALLED] = false
            it[Keys.OPENCODE_VERSION] = ""
            it[Keys.SETUP_COMPLETE] = false
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.installDataStore.edit { it[Keys.THEME_MODE] = mode.id }
    }

    suspend fun setHiddenProviderIds(ids: Set<String>) {
        context.installDataStore.edit { it[Keys.HIDDEN_PROVIDERS_JSON] = encodeStringSetJson(ids) }
    }

    suspend fun setHiddenModelIds(ids: Set<String>) {
        context.installDataStore.edit { it[Keys.HIDDEN_MODELS_JSON] = encodeStringSetJson(ids) }
    }

    suspend fun setModelPickerProviderId(providerId: String) {
        context.installDataStore.edit { it[Keys.MODEL_PICKER_PROVIDER] = providerId }
    }

    suspend fun setReaInstalledComponents(ids: Set<String>) {
        context.installDataStore.edit { it[Keys.REA_COMPONENTS_INSTALLED] = ids.sorted().joinToString(",") }
    }

    suspend fun setReaSelection(value: String) {
        context.installDataStore.edit { it[Keys.REA_SELECTION] = value }
    }

    suspend fun setReaCraftToolsets(toolsets: List<String>) {
        context.installDataStore.edit { it[Keys.REA_CRAFT_TOOLSETS] = toolsets.joinToString(",") }
    }

    suspend fun setReaMcpFingerprints(fingerprints: Map<String, String>) {
        context.installDataStore.edit { it[Keys.REA_MCP_FINGERPRINTS] = encodeStringMapJson(fingerprints) }
    }

    suspend fun setActiveChatLocalId(chatLocalId: String) {
        context.installDataStore.edit { it[Keys.ACTIVE_CHAT_LOCAL_ID] = chatLocalId }
    }

    suspend fun setActiveProjectId(projectId: String) {
        context.installDataStore.edit { it[Keys.ACTIVE_PROJECT_ID] = projectId }
    }

    suspend fun addApprovedAndroidFolder(folder: ApprovedAndroidFolder) {
        context.installDataStore.edit { prefs ->
            val current = parseFoldersJson(prefs[Keys.APPROVED_ANDROID_FOLDERS].orEmpty()).toMutableList()
            current.removeAll { it.uri == folder.uri }
            current.add(0, folder)
            prefs[Keys.APPROVED_ANDROID_FOLDERS] = encodeFoldersJson(current)
            if (prefs[Keys.WORKSPACE_URI].isNullOrBlank()) {
                prefs[Keys.WORKSPACE_URI] = folder.uri
                prefs[Keys.WORKSPACE_LABEL] = folder.label
            }
        }
    }

    suspend fun removeApprovedAndroidFolder(uri: String) {
        context.installDataStore.edit { prefs ->
            val current = parseFoldersJson(prefs[Keys.APPROVED_ANDROID_FOLDERS].orEmpty())
                .filterNot { it.uri == uri }
            prefs[Keys.APPROVED_ANDROID_FOLDERS] = encodeFoldersJson(current)
            if (prefs[Keys.WORKSPACE_URI] == uri) {
                prefs[Keys.WORKSPACE_URI] = current.firstOrNull()?.uri.orEmpty()
                prefs[Keys.WORKSPACE_LABEL] = current.firstOrNull()?.label.orEmpty()
            }
        }
    }

    suspend fun setRuntimeDesiredRunning(desiredRunning: Boolean) {
        context.installDataStore.edit { it[Keys.RUNTIME_DESIRED_RUNNING] = desiredRunning }
    }

    suspend fun setCustomEnvVar(key: String, value: String) {
        context.installDataStore.edit { prefs ->
            val current = resolveCustomEnvVars(prefs).toMutableMap()
            current[key] = value
            prefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED] = secretStore.encrypt(encodeEnvVarsJson(current))
            prefs.remove(Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT)
        }
    }

    suspend fun removeCustomEnvVar(key: String) {
        context.installDataStore.edit { prefs ->
            val current = resolveCustomEnvVars(prefs).toMutableMap()
            current.remove(key)
            prefs[Keys.CUSTOM_ENV_VARS_ENCRYPTED] = secretStore.encrypt(encodeEnvVarsJson(current))
            prefs.remove(Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT)
        }
    }

    suspend fun setDefaultCatalogModel(providerId: String, modelId: String) {
        context.installDataStore.edit {
            it[Keys.DEFAULT_CATALOG_PROVIDER_ID] = providerId
            it[Keys.DEFAULT_CATALOG_MODEL_ID] = modelId
        }
    }

    suspend fun setEditorFontSizeSp(sizeSp: Int) {
        context.installDataStore.edit { it[Keys.EDITOR_FONT_SIZE_SP] = sizeSp.coerceIn(10, 24) }
    }

    suspend fun setTerminalFontSizeSp(sizeSp: Int) {
        context.installDataStore.edit { it[Keys.TERMINAL_FONT_SIZE_SP] = sizeSp.coerceIn(9, 20) }
    }

    suspend fun setResponseTimeoutSec(seconds: Int) {
        context.installDataStore.edit { it[Keys.RESPONSE_TIMEOUT_SEC] = seconds.coerceAtLeast(0) }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.installDataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.installDataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    suspend fun setAnnouncementBannersEnabled(enabled: Boolean) {
        context.installDataStore.edit { it[Keys.ANNOUNCEMENT_BANNERS_ENABLED] = enabled }
    }

    suspend fun setPushAnnouncementsEnabled(enabled: Boolean) {
        context.installDataStore.edit { it[Keys.PUSH_ANNOUNCEMENTS_ENABLED] = enabled }
    }

    suspend fun setPushPermissionAsked(asked: Boolean) {
        context.installDataStore.edit { it[Keys.PUSH_PERMISSION_ASKED] = asked }
    }

    suspend fun dismissAnnouncement(noticeId: String) {
        val cleaned = noticeId.trim()
        if (cleaned.isEmpty()) return
        context.installDataStore.edit { prefs ->
            val current = parseStringSetJson(prefs[Keys.DISMISSED_ANNOUNCEMENT_IDS_JSON].orEmpty()).toMutableSet()
            current.add(cleaned)
            prefs[Keys.DISMISSED_ANNOUNCEMENT_IDS_JSON] = encodeStringSetJson(current)
        }
    }

    suspend fun clearDismissedAnnouncements() {
        context.installDataStore.edit { prefs ->
            prefs[Keys.DISMISSED_ANNOUNCEMENT_IDS_JSON] = "[]"
        }
    }

    suspend fun setChatAgentModeId(modeId: String) {
        context.installDataStore.edit { it[Keys.CHAT_AGENT_MODE] = modeId }
    }

    suspend fun setChatPermissionPolicyId(policyId: String) {
        context.installDataStore.edit { it[Keys.CHAT_PERMISSION_POLICY] = policyId }
    }

    suspend fun setCustomAgents(agents: List<com.infinitycode.model.CustomAgentConfig>) {
        context.installDataStore.edit {
            it[Keys.CUSTOM_AGENTS_JSON] = com.infinitycode.model.CustomAgentConfig.encodeListToJson(agents)
        }
    }

    suspend fun setSelectedCustomAgentId(agentId: String) {
        context.installDataStore.edit { it[Keys.CHAT_CUSTOM_AGENT_ID] = agentId.trim() }
    }

    suspend fun saveCustomAgent(agent: CustomAgentConfig): List<CustomAgentConfig> {
        var updatedList: List<CustomAgentConfig> = emptyList()
        context.installDataStore.edit { prefs ->
            val current = CustomAgentConfig.decodeListFromJson(prefs[Keys.CUSTOM_AGENTS_JSON].orEmpty())
                .toMutableList()
            val usedSlugs = current.filter { it.id != agent.id }.map { it.slug }.toSet()
            var candidateSlug = CustomAgentConfig.slugify(agent.slug.ifBlank { agent.name })
            if (candidateSlug in usedSlugs) {
                var n = 2
                while ("$candidateSlug-$n" in usedSlugs) n++
                candidateSlug = "$candidateSlug-$n"
            }
            val normalized = agent.copy(
                name = agent.name.trim(),
                slug = candidateSlug,
                description = agent.description.trim(),
                systemPrompt = agent.systemPrompt.trim(),
                modelOverride = agent.modelOverride.trim(),
                updatedAtMs = System.currentTimeMillis(),
            )
            val existingIdx = current.indexOfFirst { it.id == normalized.id }
            if (existingIdx >= 0) {
                current[existingIdx] = normalized
            } else {
                current.add(normalized)
            }
            updatedList = current.toList()
            prefs[Keys.CUSTOM_AGENTS_JSON] = CustomAgentConfig.encodeListToJson(updatedList)
        }
        return updatedList
    }

    suspend fun deleteCustomAgent(agentId: String): List<CustomAgentConfig> {
        var updatedList: List<CustomAgentConfig> = emptyList()
        context.installDataStore.edit { prefs ->
            val current = CustomAgentConfig.decodeListFromJson(prefs[Keys.CUSTOM_AGENTS_JSON].orEmpty())
            updatedList = current.filterNot { it.id == agentId }
            prefs[Keys.CUSTOM_AGENTS_JSON] = CustomAgentConfig.encodeListToJson(updatedList)
            if (prefs[Keys.CHAT_CUSTOM_AGENT_ID] == agentId) {
                prefs[Keys.CHAT_CUSTOM_AGENT_ID] = ""
            }
        }
        return updatedList
    }

    suspend fun ensureBundledAgentsSeeded(): List<CustomAgentConfig> {
        val currentPrefs = context.installDataStore.data.first()
        val existingList = CustomAgentConfig.decodeListFromJson(currentPrefs[Keys.CUSTOM_AGENTS_JSON].orEmpty())
        if (currentPrefs[Keys.BUNDLED_CODE_PRO_SEEDED] == true) {
            return existingList
        }
        val codePro = BundledOpenCodeAgents.loadCodeProAgent(context) ?: return existingList
        var resultList = existingList
        context.installDataStore.edit { prefs ->
            if (prefs[Keys.BUNDLED_CODE_PRO_SEEDED] == true) {
                resultList = CustomAgentConfig.decodeListFromJson(prefs[Keys.CUSTOM_AGENTS_JSON].orEmpty())
                return@edit
            }
            val current = CustomAgentConfig.decodeListFromJson(prefs[Keys.CUSTOM_AGENTS_JSON].orEmpty())
                .toMutableList()
            val alreadyPresent = current.any {
                it.id == codePro.id || it.slug.equals(codePro.slug, ignoreCase = true)
            }
            if (!alreadyPresent) {
                current.add(0, codePro)
                prefs[Keys.CUSTOM_AGENTS_JSON] = CustomAgentConfig.encodeListToJson(current)
            }
            prefs[Keys.BUNDLED_CODE_PRO_SEEDED] = true
            resultList = current.toList()
        }
        return resultList
    }

    suspend fun setDismissedSuspiciousStateSignature(signature: String) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.DISMISSED_SUSPICIOUS_STATE_SIGNATURE] = signature.trim()
        }
    }

    suspend fun setAnalysisToolsInstalled(installed: Boolean, summary: String = "") {
        context.installDataStore.edit { prefs ->
            prefs[Keys.ANALYSIS_TOOLS_INSTALLED] = installed
            if (summary.isNotBlank()) prefs[Keys.ANALYSIS_INSTALL_SUMMARY] = summary.trim()
        }
    }

    suspend fun setAnalysisAcknowledged(acknowledged: Boolean) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.ANALYSIS_ACKNOWLEDGED] = acknowledged
        }
    }

    suspend fun getBetaUpdatesEnabled(): Boolean =
        context.installDataStore.data.first()[Keys.BETA_UPDATES_ENABLED] ?: false

    suspend fun setBetaUpdatesEnabled(enabled: Boolean) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.BETA_UPDATES_ENABLED] = enabled
        }
    }

    suspend fun getLastUpdateCheckMs(): Long =
        context.installDataStore.data.first()[Keys.LAST_UPDATE_CHECK_MS] ?: 0L

    suspend fun setLastUpdateCheckMs(timestampMs: Long) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.LAST_UPDATE_CHECK_MS] = timestampMs
        }
    }

    suspend fun getLastNotifiedUpdateVersionCode(): Int =
        context.installDataStore.data.first()[Keys.LAST_NOTIFIED_UPDATE_VERSION_CODE] ?: 0

    suspend fun setLastNotifiedUpdateVersionCode(versionCode: Int) {
        context.installDataStore.edit { prefs ->
            prefs[Keys.LAST_NOTIFIED_UPDATE_VERSION_CODE] = versionCode
        }
    }

    suspend fun clearUserAppPreferencesPreservingInstall() {
        context.installDataStore.edit {
            it[Keys.ACTIVE_CHAT_LOCAL_ID] = ""
            it[Keys.DEFAULT_CATALOG_PROVIDER_ID] = ""
            it[Keys.DEFAULT_CATALOG_MODEL_ID] = ""
            it.remove(Keys.CUSTOM_ENV_VARS_LEGACY_PLAINTEXT)
            it.remove(Keys.CUSTOM_ENV_VARS_ENCRYPTED)
            it[Keys.CHAT_AGENT_MODE] = "agent"
            it[Keys.CHAT_PERMISSION_POLICY] = "approve_for_me"
            it[Keys.CHAT_CUSTOM_AGENT_ID] = ""
            it[Keys.CUSTOM_AGENTS_JSON] = "[]"
            it[Keys.DISMISSED_ANNOUNCEMENT_IDS_JSON] = "[]"
        }
    }

    private fun parseStringSetJson(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun encodeStringSetJson(items: Set<String>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun parseStringMapJson(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key, "")
                if (key.isNotBlank() && value.isNotBlank()) result[key] = value
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun encodeStringMapJson(values: Map<String, String>): String {
        val obj = JSONObject()
        values.toSortedMap().forEach { (key, value) -> obj.put(key, value) }
        return obj.toString()
    }

    private fun parseEnvVarsJson(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                result[k] = obj.optString(k, "")
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun encodeEnvVarsJson(vars: Map<String, String>): String {
        val obj = JSONObject()
        vars.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun parseFoldersJson(raw: String): List<ApprovedAndroidFolder> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uri = obj.optString("uri", "")
                    val label = obj.optString("label", "")
                    if (uri.isNotBlank()) {
                        add(ApprovedAndroidFolder(uri = uri, label = label.ifBlank { uri }))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeFoldersJson(items: List<ApprovedAndroidFolder>): String {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("uri", it.uri).put("label", it.label))
        }
        return arr.toString()
    }
}
