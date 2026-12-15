package com.infinitycode.terminal

data class DetectedLocalServer(
    val url: String,
    val port: Int,
    val sourceLine: String,
)

/**
 * Parses recent terminal output for common local dev server startup messages
 * (Vite, Next.js, CRA, Webpack, Python `http.server`, Uvicorn, Flask, Express, etc.)
 * and normalizes loopback hosts (`0.0.0.0` -> `127.0.0.1`) so Android WebView can preview them.
 */
object LocalDevServerDetector {

    private val explicitUrlRegex = Regex(
        """https?://(localhost|127\.0\.0\.1|0\.0\.0\.0)(?::(\d{2,5}))?(/[^\s\)\],;"'<>]*)?""",
        RegexOption.IGNORE_CASE,
    )

    private val listeningPortRegex = Regex(
        """(?:listening|running|serving|started)\s+(?:on|at)\s+(?:port\s+)?(\d{2,5})\b""",
        RegexOption.IGNORE_CASE,
    )

    fun detectLatestLocalUrl(lines: List<String>, maxRecentLines: Int = 35): DetectedLocalServer? {
        if (lines.isEmpty()) return null
        val tail = lines.takeLast(maxRecentLines)
        for (i in tail.indices.reversed()) {
            val line = tail[i].trim()
            if (line.isEmpty()) continue

            val urlMatch = explicitUrlRegex.find(line)
            if (urlMatch != null) {
                val rawScheme = if (urlMatch.value.startsWith("https://", ignoreCase = true)) "https" else "http"
                val rawHost = urlMatch.groupValues[1].lowercase()
                val host = if (rawHost == "0.0.0.0") "127.0.0.1" else rawHost
                val portStr = urlMatch.groupValues[2]
                val port = portStr.toIntOrNull() ?: if (rawScheme == "https") 443 else 80
                if (port !in 1..65535) continue
                val path = urlMatch.groupValues[3]
                val cleanUrl = buildString {
                    append(rawScheme).append("://").append(host)
                    if (portStr.isNotEmpty()) append(":").append(port)
                    if (path.isNotEmpty() && path != "/") append(path)
                }
                return DetectedLocalServer(
                    url = cleanUrl,
                    port = port,
                    sourceLine = line,
                )
            }

            val portMatch = listeningPortRegex.find(line)
            if (portMatch != null) {
                val port = portMatch.groupValues[1].toIntOrNull()
                if (port != null && port in 1024..65535) {
                    return DetectedLocalServer(
                        url = "http://127.0.0.1:$port",
                        port = port,
                        sourceLine = line,
                    )
                }
            }
        }
        return null
    }
}
