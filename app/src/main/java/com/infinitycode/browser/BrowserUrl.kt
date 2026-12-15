package com.infinitycode.browser

import java.net.URLEncoder

/**
 * Formats raw user/agent input into a navigable URL or a search query, following
 * AntiGem's browser URL handling: schemes pass through, bare hosts and local dev
 * addresses get `http://`, everything else becomes a web search.
 */
object BrowserUrl {

    fun normalize(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return ""
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("about:") || lower.startsWith("data:")
        ) {
            return trimmed
        }
        if (lower.startsWith("localhost") || trimmed.startsWith("127.0.0.1") ||
            trimmed.startsWith("192.168.") || trimmed.startsWith("10.0.") ||
            trimmed.matches(DOMAIN_OR_PATH) ||
            (trimmed.contains(":") && trimmed.substringBefore(":").all { it.isLetterOrDigit() || it == '.' })
        ) {
            return "http://$trimmed"
        }
        val encoded = runCatching { URLEncoder.encode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        return "https://www.google.com/search?q=$encoded"
    }

    private val DOMAIN_OR_PATH = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(/.*)?$")
}
