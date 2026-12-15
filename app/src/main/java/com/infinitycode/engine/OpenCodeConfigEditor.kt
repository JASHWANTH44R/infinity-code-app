package com.infinitycode.engine

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Reads and rewrites OpenCode's config as an ordered JSON tree without touching keys it does not own.
 *
 * Writes are refused when the existing file cannot be parsed, and successful writes use a temp file
 * in the same directory followed by a rename.
 */
internal object OpenCodeConfigEditor {

    @OptIn(ExperimentalSerializationApi::class)
    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /** Parses the full config tree; a missing file is an empty object and a corrupt file is a failure. */
    fun read(configFile: File): Result<JsonObject> = runCatching {
        if (!configFile.exists()) {
            JsonObject(emptyMap())
        } else {
            val parsed = try {
                Json.parseToJsonElement(configFile.readText())
            } catch (_: Exception) {
                throw ConfigReadException()
            }
            parsed as? JsonObject ?: throw ConfigReadException()
        }
    }

    /**
     * Applies [edit] to the parsed root object and atomically writes it back as two-space JSON.
     * Leaves the file untouched when the rendered content is unchanged.
     */
    fun update(configFile: File, edit: (MutableMap<String, JsonElement>) -> Unit): Result<Unit> = runCatching {
        val root = read(configFile).getOrThrow()
        val updated = LinkedHashMap(root)
        edit(updated)

        val rendered = prettyJson.encodeToString(JsonElement.serializer(), JsonObject(updated)) + "\n"
        val existing = if (configFile.exists()) configFile.readText() else null
        if (existing != rendered) {
            writeAtomically(configFile, rendered)
        }
    }

    private fun writeAtomically(file: File, text: String) {
        val parent = file.parentFile ?: throw IOException("missing parent directory for ${file.path}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("could not create ${parent.path}")
        }
        val tmp = File(parent, file.name + ".tmp")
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

    private class ConfigReadException : IOException("config file could not be read")
}
