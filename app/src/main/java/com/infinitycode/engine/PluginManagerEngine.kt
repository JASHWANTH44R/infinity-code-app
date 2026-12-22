package com.infinitycode.engine

import com.infinitycode.data.db.InstalledPluginEntity
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class PluginManifest(
    val id: String,
    val name: String,
    val publisher: String,
    val version: String,
    val description: String,
    val compatibility: String,
    val requestedPermissions: List<String>,
    val downloadUrl: String,
    val sha256: String,
    val entryPoint: String = "index.js",
)

sealed class ManifestValidationResult {
    data class Valid(val manifest: PluginManifest) : ManifestValidationResult()
    data class Invalid(val reason: String) : ManifestValidationResult()
}

data class PluginInstallOutcome(
    val entity: InstalledPluginEntity,
    val verifiedSha256: String,
    val payloadFile: File,
)

/**
 * Pure & real OpenCode Plugin Manager engine.
 *
 * Strictly NO fake marketplace entries:
 * - Plugins are discovered ONLY from a user-provided catalog JSON URL, a direct manifest URL,
 *   or a local manifest file.
 * - Validates every manifest strictly (ID format, version, publisher, download URL, SHA-256).
 * - Downloads payload and verifies SHA-256 digest before installing or updating.
 * - Requires explicit permission approval before installing.
 * - Clearly documents the trust boundary: installed plugins run inside the PRoot Linux userspace
 *   with access to `/root/workspace` and whatever permissions they request.
 */
class PluginManagerEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build(),
    private val allowLoopbackHttp: Boolean = false,
) {

    companion object {
        private val PLUGIN_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
        private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

        const val TRUST_BOUNDARY_DISCLOSURE =
            "Trust Boundary: Installed plugins execute inside your unprivileged PRoot Linux userspace. " +
                "They cannot access Android system internals or Android Keystore secrets directly, but they CAN read/write files inside /root/workspace and invoke tools permitted by OpenCode. Only install manifests from publishers you trust."

        fun validateManifestJson(
            rawJson: String,
            allowLoopbackHttp: Boolean = false,
        ): ManifestValidationResult {
            return try {
                val obj = JSONObject(rawJson)
                validateManifestObject(obj, allowLoopbackHttp)
            } catch (t: Throwable) {
                ManifestValidationResult.Invalid("Malformed JSON manifest: ${t.message ?: t.javaClass.simpleName}")
            }
        }

        fun validateManifestObject(
            obj: JSONObject,
            allowLoopbackHttp: Boolean = false,
        ): ManifestValidationResult {
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            val publisher = obj.optString("publisher", "").trim()
            val version = obj.optString("version", "").trim()
            val description = obj.optString("description", "").trim()
            val compatibility = obj.optString("compatibility", "").trim().ifBlank { "opencode >=2.0" }
            val downloadUrl = obj.optString("downloadUrl", "").trim().ifBlank { obj.optString("url", "").trim() }
            val sha256 = obj.optString("sha256", "").trim().lowercase()
            val entryPoint = obj.optString("entryPoint", "index.js").trim().ifBlank { "index.js" }

            if (!PLUGIN_ID_REGEX.matches(id)) {
                return ManifestValidationResult.Invalid("Invalid plugin id '$id' (use lowercase letters, digits, '.', '_', '-').")
            }
            if (name.isEmpty()) return ManifestValidationResult.Invalid("Manifest is missing required field 'name'.")
            if (publisher.isEmpty()) return ManifestValidationResult.Invalid("Manifest is missing required field 'publisher'.")
            if (version.isEmpty()) return ManifestValidationResult.Invalid("Manifest is missing required field 'version'.")
            val isAllowedLoopbackHttp = allowLoopbackHttp && (
                downloadUrl.startsWith("http://127.0.0.1:") ||
                    downloadUrl.startsWith("http://localhost:")
                )
            if (!downloadUrl.startsWith("https://") && !isAllowedLoopbackHttp) {
                return ManifestValidationResult.Invalid("Manifest 'downloadUrl' must use https://.")
            }
            if (!SHA256_REGEX.matches(sha256)) {
                return ManifestValidationResult.Invalid("Manifest is missing a valid 64-character hex 'sha256' checksum.")
            }
            if (entryPoint.contains("..") || entryPoint.startsWith("/")) {
                return ManifestValidationResult.Invalid("Unsafe entryPoint '$entryPoint' rejected.")
            }

            val perms = mutableListOf<String>()
            obj.optJSONArray("permissions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val p = arr.optString(i, "").trim()
                    if (p.isNotEmpty()) perms.add(p)
                }
            }

            return ManifestValidationResult.Valid(
                PluginManifest(
                    id = id,
                    name = name,
                    publisher = publisher,
                    version = version,
                    description = description,
                    compatibility = compatibility,
                    requestedPermissions = perms,
                    downloadUrl = downloadUrl,
                    sha256 = sha256,
                    entryPoint = entryPoint,
                )
            )
        }

        fun parseCatalogJson(rawJson: String): Pair<List<PluginManifest>, List<String>> {
            val valid = mutableListOf<PluginManifest>()
            val errors = mutableListOf<String>()
            val trimmed = rawJson.trim()
            val items: JSONArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("plugins") ?: JSONArray().put(obj)
                }
                else -> throw IOException("Catalog response is not valid JSON.")
            }
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                when (val v = validateManifestObject(item)) {
                    is ManifestValidationResult.Valid -> valid.add(v.manifest)
                    is ManifestValidationResult.Invalid -> errors.add("Entry #$i: ${v.reason}")
                }
            }
            return valid to errors
        }

        fun computeSha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun encodeStringList(items: List<String>): String {
            val arr = JSONArray()
            items.forEach { arr.put(it) }
            return arr.toString()
        }

        fun parseStringList(json: String): List<String> = runCatching {
            val arr = JSONArray(json)
            List(arr.length()) { arr.optString(it, "") }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    private fun validatePublicHttpsUrl(rawUrl: String): String {
        val cleanUrl = rawUrl.trim()
        if (allowLoopbackHttp && (cleanUrl.startsWith("http://127.0.0.1:") || cleanUrl.startsWith("http://localhost:"))) {
            return cleanUrl
        }
        if (!cleanUrl.startsWith("https://")) {
            throw IOException("URL must start with https://.")
        }
        val uri = java.net.URI(cleanUrl)
        val host = uri.host?.lowercase()?.trim('[', ']')
            ?: throw IOException("URL is missing a host.")
        val blockedHost = host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal") ||
            host == "::" || host == "::1" ||
            host.startsWith("127.") ||
            host.startsWith("10.") ||
            host.startsWith("192.168.") ||
            host.startsWith("169.254.") ||
            host.startsWith("0.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\.").containsMatchIn(host) ||
            host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:") ||
            host.startsWith("::ffff:")
        if (blockedHost) {
            throw IOException("Private or loopback plugin URLs are not allowed.")
        }
        return cleanUrl
    }

    private fun readBytesCapped(body: okhttp3.ResponseBody?, maxBytes: Int, label: String): ByteArray {
        val stream = body?.byteStream() ?: return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        stream.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("$label exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB).")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    /**
     * Fetches and validates a real catalog or single plugin manifest from a user-supplied URL.
     */
    suspend fun fetchCatalogOrManifest(url: String): Pair<List<PluginManifest>, List<String>> =
        withContext(Dispatchers.IO) {
            val cleanUrl = validatePublicHttpsUrl(url)
            val req = Request.Builder()
                .url(cleanUrl)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = String(readBytesCapped(resp.body, 2 * 1024 * 1024, "Catalog response"), Charsets.UTF_8)
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} fetching $cleanUrl: ${body.take(160).ifBlank { resp.message }}")
                }
                parseCatalogJson(body)
            }
        }

    /**
     * Downloads the plugin payload, verifies SHA-256 checksum strictly, enforces explicit user
     * permission approval, and writes it inside the rootfs plugin directory safely.
     */
    suspend fun installOrUpdatePlugin(
        manifest: PluginManifest,
        permissionsApprovedByUser: Boolean,
        sourceUrl: String,
        pluginsRootDir: File,
        existingConfigJson: String = "{}",
    ): PluginInstallOutcome = withContext(Dispatchers.IO) {
        if (!permissionsApprovedByUser) {
            throw SecurityException("Installation cancelled: user did not approve requested permissions for '${manifest.name}'.")
        }

        val safeDownloadUrl = validatePublicHttpsUrl(manifest.downloadUrl)
        val req = Request.Builder().url(safeDownloadUrl).get().build()
        val payloadBytes: ByteArray = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Failed downloading plugin payload (HTTP ${resp.code}).")
            }
            val bytes = readBytesCapped(resp.body, 10 * 1024 * 1024, "Plugin payload")
            if (bytes.isEmpty()) throw IOException("Empty plugin payload received.")
            bytes
        }

        val actualSha256 = computeSha256Hex(payloadBytes)
        if (!actualSha256.equals(manifest.sha256, ignoreCase = true)) {
            throw SecurityException(
                "SHA-256 checksum mismatch for '${manifest.name}': expected ${manifest.sha256.take(16)}…, got ${actualSha256.take(16)}…. Installation aborted."
            )
        }

        pluginsRootDir.mkdirs()
        val pluginDir = File(pluginsRootDir, manifest.id).apply { mkdirs() }
        val payloadFile = File(pluginDir, manifest.entryPoint)
        // Guard against any path escape inside pluginDir
        val canonRoot = pluginDir.canonicalFile
        val canonTarget = payloadFile.canonicalFile
        if (!canonTarget.path.startsWith(canonRoot.path + File.separator)) {
            throw SecurityException("Blocked path traversal in plugin entryPoint '${manifest.entryPoint}'.")
        }
        payloadFile.parentFile?.mkdirs()
        payloadFile.writeBytes(payloadBytes)

        val now = System.currentTimeMillis()
        val permsEncoded = encodeStringList(manifest.requestedPermissions)
        val entity = InstalledPluginEntity(
            id = manifest.id,
            name = manifest.name,
            publisher = manifest.publisher,
            version = manifest.version,
            compatibility = manifest.compatibility,
            sourceUrl = sourceUrl,
            manifestSha256 = manifest.sha256,
            packageSha256 = actualSha256,
            requestedPermissionsJson = permsEncoded,
            approvedPermissionsJson = permsEncoded,
            configJson = existingConfigJson.ifBlank { "{}" },
            enabled = true,
            installPath = payloadFile.absolutePath,
            installedAtMs = now,
            updatedAtMs = now,
        )
        PluginInstallOutcome(entity = entity, verifiedSha256 = actualSha256, payloadFile = payloadFile)
    }

    fun uninstallPluginFiles(pluginsRootDir: File, pluginId: String) {
        if (!PLUGIN_ID_REGEX.matches(pluginId)) return
        File(pluginsRootDir, pluginId).deleteRecursively()
    }
}
