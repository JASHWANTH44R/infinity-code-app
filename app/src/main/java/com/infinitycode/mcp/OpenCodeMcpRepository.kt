package com.infinitycode.mcp

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.putJsonArray

/**
 * Reads and edits the MCP servers in OpenCode's config file without touching any other setting.
 *
 * Targets OpenCode V2's `mcp.servers.<name>` layout and its `disabled` flag, while also reading
 * legacy flat `mcp.<name>` entries. All operations are blocking, synchronized and return [Result].
 */
class OpenCodeMcpRepository(
    configFile: File,
    private val onChanged: () -> Unit = {},
) {

    private val configFile: File = configFile.absoluteFile
    private val configDir: File = requireNotNull(this.configFile.parentFile)
    private val sidecarFile: File = File(configDir, SIDECAR_NAME)
    private val backupFile: File = File(configDir, this.configFile.name + ".infinity-backup")
    private val lock = Any()
    private var backupAttempted = false

    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /** Lists saved and user-owned servers, optionally merged with live OpenCode status/error. */
    fun listServers(live: Map<String, Pair<String?, String?>> = emptyMap()): Result<List<McpServer>> =
        resultOf { synchronized(lock) { listServersLocked(live) } }

    /** Adds or replaces a managed server; refuses to edit user-owned servers. */
    fun upsert(draft: McpDraft): Result<Unit> = resultOf {
        synchronized(lock) {
            if (!McpLogic.isValidDraft(draft)) throw IllegalArgumentException("invalid server")
            val state = readState()
            val name = draft.name.trim()
            val managed = readManaged()
            val exists = state.canonical.containsKey(name) || state.legacy.containsKey(name)
            if (exists && name !in managed) throw IllegalStateException("not managed")

            val canonicalEntry = state.canonical[name] as? JsonObject
            val legacyEntry = state.legacy[name] as? JsonObject
            val wasDisabled = when {
                canonicalEntry != null -> canonicalEntry.isDisabled()
                legacyEntry != null -> legacyEntry.isEnabled() == false
                else -> false
            }

            val entryMap = LinkedHashMap<String, JsonElement>()
            McpLogic.toConfigJson(draft).forEach { (key, value) -> entryMap[key] = value }
            if (wasDisabled) entryMap["disabled"] = JsonPrimitive(true)

            val canonical = LinkedHashMap(state.canonical)
            canonical[name] = JsonObject(entryMap)
            val legacy = LinkedHashMap(state.legacy)
            legacy.remove(name)

            writeSidecar(managed + name)
            writeConfig(buildRoot(state, canonical, legacy))
            onChanged()
        }
    }

    /**
     * Adds [draft] only when no server with that name exists yet and reports whether it was added.
     * Existing app-managed or user-owned entries are never modified, which makes preset injection
     * idempotent and unable to re-enable or overwrite a server the user touched.
     */
    fun upsertMissing(draft: McpDraft): Result<Boolean> = resultOf {
        synchronized(lock) {
            if (!McpLogic.isValidDraft(draft)) throw IllegalArgumentException("invalid server")
            val state = readState()
            val name = draft.name.trim()
            if (state.canonical.containsKey(name) || state.legacy.containsKey(name)) {
                return@synchronized false
            }

            val managed = readManaged()
            val entryMap = LinkedHashMap<String, JsonElement>()
            McpLogic.toConfigJson(draft).forEach { (key, value) -> entryMap[key] = value }
            val canonical = LinkedHashMap(state.canonical)
            canonical[name] = JsonObject(entryMap)

            writeSidecar(managed + name)
            writeConfig(buildRoot(state, canonical, state.legacy))
            onChanged()
            true
        }
    }

    /** Enables or disables a managed or user-owned server by writing OpenCode V2's `disabled` flag. */
    fun setEnabled(name: String, enabled: Boolean): Result<Unit> = resultOf {
        synchronized(lock) {
            val state = readState()
            val canonicalEntry = state.canonical[name] as? JsonObject
            val legacyEntry = state.legacy[name] as? JsonObject
            val source = canonicalEntry ?: legacyEntry ?: throw NoSuchElementException(name)

            val entryMap = LinkedHashMap<String, JsonElement>()
            source.forEach { (key, value) ->
                if (key != "enabled" && key != "disabled") entryMap[key] = value
            }
            entryMap["disabled"] = JsonPrimitive(!enabled)

            val canonical = LinkedHashMap(state.canonical)
            canonical[name] = JsonObject(entryMap)
            val legacy = LinkedHashMap(state.legacy)
            legacy.remove(name)

            writeConfig(buildRoot(state, canonical, legacy))
            onChanged()
        }
    }

    /** Deletes a managed server; user-owned servers must be removed by the user. */
    fun remove(name: String): Result<Unit> = resultOf {
        synchronized(lock) {
            val state = readState()
            val exists = state.canonical.containsKey(name) || state.legacy.containsKey(name)
            if (!exists) throw NoSuchElementException(name)
            val managed = readManaged()
            if (name !in managed) throw IllegalStateException("not managed")

            val canonical = LinkedHashMap(state.canonical)
            canonical.remove(name)
            val legacy = LinkedHashMap(state.legacy)
            legacy.remove(name)

            writeConfig(buildRoot(state, canonical, legacy))
            writeSidecar(managed - name)
            onChanged()
        }
    }

    /** Returns the names added from this app; a missing or corrupt sidecar means an empty set. */
    fun managedNames(): Result<Set<String>> = resultOf {
        synchronized(lock) { readManaged().toSet() }
    }

    private fun listServersLocked(live: Map<String, Pair<String?, String?>>): List<McpServer> {
        val state = readState()
        val managed = readManaged()

        val entries = LinkedHashMap<String, JsonObject>()
        state.legacy.forEach { (name, value) -> (value as? JsonObject)?.let { entries[name] = it } }
        state.canonical.forEach { (name, value) -> (value as? JsonObject)?.let { entries[name] = it } }

        val saved = LinkedHashMap<String, JsonObject>()
        entries.forEach { (name, entry) -> if (name in managed) saved[name] = entry }

        val off = LinkedHashSet<String>()
        entries.keys.forEach { name ->
            val canonicalEntry = state.canonical[name] as? JsonObject
            val legacyEntry = state.legacy[name] as? JsonObject
            val disabled = when {
                canonicalEntry != null -> canonicalEntry.isDisabled()
                legacyEntry != null -> legacyEntry.isEnabled() == false
                else -> false
            }
            if (disabled) off += name
        }

        val augmentedLive = LinkedHashMap<String, Pair<String?, String?>>(live)
        entries.keys.forEach { name ->
            if (name !in managed && name !in augmentedLive) {
                augmentedLive[name] = null to null
            }
        }

        return McpLogic.mergeServers(saved, augmentedLive, off)
    }

    private fun readState(): State {
        val root = readRoot()
        val mcpElement = root["mcp"]
        val mcp = when {
            mcpElement == null -> JsonObject(emptyMap())
            mcpElement is JsonObject -> mcpElement
            else -> throw ConfigReadException()
        }

        val serversElement = mcp["servers"]
        val canonical = when {
            serversElement == null -> LinkedHashMap()
            serversElement is JsonObject -> LinkedHashMap(serversElement)
            else -> throw ConfigReadException()
        }

        val legacy = LinkedHashMap<String, JsonElement>()
        mcp.forEach { (name, value) ->
            if (name != "servers" && name != "timeout" && value is JsonObject) {
                legacy[name] = value
            }
        }

        return State(root, mcp, canonical, legacy)
    }

    private fun readRoot(): JsonObject {
        if (!configFile.exists()) return JsonObject(emptyMap())
        val text = try {
            configFile.readText()
        } catch (_: Exception) {
            throw ConfigReadException()
        }
        val parsed = try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            throw ConfigReadException()
        }
        return parsed as? JsonObject ?: throw ConfigReadException()
    }

    private fun buildRoot(
        state: State,
        canonical: Map<String, JsonElement>,
        legacy: Map<String, JsonElement>,
    ): JsonObject {
        val mcpMap = LinkedHashMap(state.mcp)

        state.legacy.keys.forEach { name ->
            if (name !in legacy) mcpMap.remove(name)
        }
        legacy.forEach { (name, value) -> mcpMap[name] = value }

        if (canonical.isNotEmpty()) {
            mcpMap["servers"] = JsonObject(LinkedHashMap(canonical))
        } else {
            mcpMap.remove("servers")
        }

        val rootMap = LinkedHashMap(state.root)
        rootMap["mcp"] = JsonObject(mcpMap)
        return JsonObject(rootMap)
    }

    private fun readManaged(): LinkedHashSet<String> {
        if (!sidecarFile.exists()) return LinkedHashSet()
        return try {
            val parsed = Json.parseToJsonElement(sidecarFile.readText()) as? JsonObject
                ?: return LinkedHashSet()
            val array = parsed["managed"] as? JsonArray ?: return LinkedHashSet()
            LinkedHashSet(
                array.mapNotNull { element -> (element as? JsonPrimitive)?.contentOrNull }
                    .filter { it.isNotBlank() },
            )
        } catch (_: Exception) {
            LinkedHashSet()
        }
    }

    private fun writeSidecar(names: Set<String>) {
        val sidecar = buildJsonObject {
            putJsonArray("managed") { names.forEach { name -> add(JsonPrimitive(name)) } }
        }
        writeAtomically(sidecarFile, sidecar.toString() + "\n")
    }

    private fun writeConfig(root: JsonObject) {
        backupIfNeeded()
        val rendered = prettyJson.encodeToString(JsonElement.serializer(), root) + "\n"
        writeAtomically(configFile, rendered)
    }

    private fun backupIfNeeded() {
        if (backupAttempted) return
        if (configFile.exists() && !backupFile.exists()) {
            configFile.copyTo(backupFile, overwrite = false)
        }
        backupAttempted = true
    }

    private fun writeAtomically(file: File, text: String) {
        val parent = file.parentFile ?: throw IOException("missing parent directory for ${file.path}")
        if (com.infinitycode.engine.WorkspacePathGuard.isSymlink(parent)) {
            throw IOException("refusing to write through symlink directory ${parent.path}")
        }
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("could not create ${parent.path}")
        }
        if (com.infinitycode.engine.WorkspacePathGuard.isSymlink(file)) {
            throw IOException("refusing to overwrite symlink ${file.path}")
        }
        val tmp = File.createTempFile(file.name + ".", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                throw IOException("could not write ${file.path}")
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun <T> resultOf(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: Exception) {
            Result.failure(e)
        }

    private fun JsonObject.isDisabled(): Boolean =
        (this["disabled"] as? JsonPrimitive)?.booleanOrNull == true

    private fun JsonObject.isEnabled(): Boolean? =
        (this["enabled"] as? JsonPrimitive)?.booleanOrNull

    private class ConfigReadException : IOException("config file could not be read")

    private data class State(
        val root: JsonObject,
        val mcp: JsonObject,
        val canonical: LinkedHashMap<String, JsonElement>,
        val legacy: LinkedHashMap<String, JsonElement>,
    )

    private companion object {
        const val SIDECAR_NAME = "infinity-mcp.json"
    }
}

/**
 * Default locations for OpenCode's global config inside an Infinity Code Linux rootfs.
 */
object OpenCodeConfigPaths {
    /** Returns rootfsDir/home/.config/opencode/opencode.json; the home dir defaults to "root". */
    fun defaultConfig(rootfsDir: File, home: String = "root"): File =
        File(File(File(rootfsDir, home), ".config/opencode"), "opencode.json")
}
