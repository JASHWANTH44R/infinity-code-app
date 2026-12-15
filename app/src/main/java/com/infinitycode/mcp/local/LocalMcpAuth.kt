package com.infinitycode.mcp.local

import android.content.Context
import java.security.SecureRandom

/**
 * Persistent loopback key for the app's own local MCP tool servers.
 *
 * The value is generated once per install and stored in private SharedPreferences. It never leaves
 * the device, is only accepted over `127.0.0.1`, and is what the preset drafts put in the
 * `X-Device-Id` header (the same shape AntiGem uses for its local bridge).
 */
object LocalMcpAuth {

    private const val PREFS_NAME = "local_mcp_auth"
    private const val KEY_DEVICE_ID = "device_id"

    @Volatile
    private var cached: String? = null

    fun deviceKey(context: Context): String {
        cached?.let { if (it.isNotBlank()) return it }
        synchronized(this) {
            cached?.let { if (it.isNotBlank()) return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_DEVICE_ID, null)?.trim().orEmpty()
            if (existing.isNotBlank()) {
                cached = existing
                return existing
            }
            val fresh = generateKey()
            prefs.edit().putString(KEY_DEVICE_ID, fresh).apply()
            cached = fresh
            return fresh
        }
    }

    private fun generateKey(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}