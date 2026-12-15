package com.infinitycode.diagnostics

import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Interceptor
import okhttp3.Response

data class TrackedHttpCall(
    val id: Long,
    val method: String,
    val path: String,
    val startedAtElapsedMs: Long,
    val durationMs: Long? = null,
    val statusCode: Int? = null,
    val errorKind: String? = null,
    val isInFlight: Boolean = true,
) {
    fun liveDurationMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        return durationMs ?: (nowElapsedMs - startedAtElapsedMs).coerceAtLeast(0L)
    }
}

data class HttpTrackerSnapshot(
    val inFlight: List<TrackedHttpCall> = emptyList(),
    val recent: List<TrackedHttpCall> = emptyList(),
)

/**
 * Tracks active and recent loopback HTTP calls to the local OpenCode server for the
 * Floating Diagnostics Overlay.
 *
 * Privacy & security invariant:
 * - Records ONLY HTTP method, sanitized path (query parameters stripped), status code, and timing.
 * - NEVER reads, stores, or logs request/response bodies, Authorization headers, cookies, or tokens.
 */
object OpenCodeHttpTracker {

    private const val MAX_RECENT_CALLS = 8
    private const val MAX_IN_FLIGHT_CALLS = 12
    private val nextId = AtomicLong(1L)

    private val _state = MutableStateFlow(HttpTrackerSnapshot())
    val state: StateFlow<HttpTrackerSnapshot> = _state.asStateFlow()

    val interceptor: Interceptor = createInterceptor(onlyLoopback = true)

    fun createInterceptor(
        onlyLoopback: Boolean = true,
        elapsedNowMs: () -> Long = { SystemClock.elapsedRealtime() },
    ): Interceptor = Interceptor { chain ->
        val request = chain.request()
        val host = request.url.host.lowercase()
        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        if (onlyLoopback && !isLoopback) {
            return@Interceptor chain.proceed(request)
        }

        val id = nextId.getAndIncrement()
        val method = request.method.uppercase()
        val safePath = sanitizePath(request.url.encodedPath)
        val startedMs = elapsedNowMs()

        recordStart(
            TrackedHttpCall(
                id = id,
                method = method,
                path = safePath,
                startedAtElapsedMs = startedMs,
                isInFlight = true,
            )
        )

        try {
            val response: Response = chain.proceed(request)
            val duration = (elapsedNowMs() - startedMs).coerceAtLeast(0L)
            recordFinish(
                id = id,
                method = method,
                path = safePath,
                startedAtElapsedMs = startedMs,
                durationMs = duration,
                statusCode = response.code,
                errorKind = null,
            )
            response
        } catch (e: IOException) {
            val duration = (elapsedNowMs() - startedMs).coerceAtLeast(0L)
            recordFinish(
                id = id,
                method = method,
                path = safePath,
                startedAtElapsedMs = startedMs,
                durationMs = duration,
                statusCode = null,
                errorKind = e.javaClass.simpleName.ifBlank { "IOError" },
            )
            throw e
        } catch (t: Throwable) {
            val duration = (elapsedNowMs() - startedMs).coerceAtLeast(0L)
            recordFinish(
                id = id,
                method = method,
                path = safePath,
                startedAtElapsedMs = startedMs,
                durationMs = duration,
                statusCode = null,
                errorKind = t.javaClass.simpleName.ifBlank { "Error" },
            )
            throw t
        }
    }

    /**
     * Strips any query string or fragment and collapses long opaque tokens in path segments so
     * only structural endpoint paths appear in diagnostics.
     */
    fun sanitizePath(rawPath: String): String {
        val noQuery = rawPath.substringBefore('?').substringBefore('#').trim()
        if (noQuery.isEmpty()) return "/"
        val segments = noQuery.split('/').map { seg ->
            when {
                seg.length > 24 && seg.all { it.isLetterOrDigit() || it == '-' || it == '_' } ->
                    seg.take(8) + "…"
                else -> seg
            }
        }
        val joined = segments.joinToString("/")
        return if (joined.startsWith("/")) joined else "/$joined"
    }

    private fun recordStart(call: TrackedHttpCall) {
        _state.update { snap ->
            val updatedInFlight = (listOf(call) + snap.inFlight).take(MAX_IN_FLIGHT_CALLS)
            snap.copy(inFlight = updatedInFlight)
        }
    }

    private fun recordFinish(
        id: Long,
        method: String,
        path: String,
        startedAtElapsedMs: Long,
        durationMs: Long,
        statusCode: Int?,
        errorKind: String?,
    ) {
        val finished = TrackedHttpCall(
            id = id,
            method = method,
            path = path,
            startedAtElapsedMs = startedAtElapsedMs,
            durationMs = durationMs,
            statusCode = statusCode,
            errorKind = errorKind,
            isInFlight = false,
        )
        _state.update { snap ->
            val remainingInFlight = snap.inFlight.filterNot { it.id == id }
            val updatedRecent = (listOf(finished) + snap.recent).take(MAX_RECENT_CALLS)
            snap.copy(
                inFlight = remainingInFlight,
                recent = updatedRecent,
            )
        }
    }

    fun reset() {
        _state.value = HttpTrackerSnapshot()
    }
}
