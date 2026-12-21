package com.infinitycode.engine

import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for:
 *  - caller-side timeouts not bounding blocking OkHttp `execute()` calls, and
 *  - credential sync deleting the old credential before creating its replacement.
 *
 * All fakes are OkHttp interceptors (no real sockets): deterministic in CI and
 * still exercising the exact cancellation/request-order behavior.
 */
class CancellableOkHttpAndCredentialSyncTest {

    private fun fakeResponse(request: Request, status: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("fake")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun executeCancellable_timeoutBoundsSlowResponseHeaders() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                // Headers arrive only after 5s; the caller timeout must win.
                Thread.sleep(5_000L)
                fakeResponse(chain.request(), 200, "{}")
            })
            .build()
        val startedAt = System.currentTimeMillis()
        val result = withTimeoutOrNull(300L) {
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url("http://127.0.0.1/slow").build()
                client.newCall(request).executeCancellable { it.body?.string() }
            }
        }
        val elapsedMs = System.currentTimeMillis() - startedAt
        assertNull("timeout must fire instead of waiting for execute()", result)
        assertTrue("elapsed ${elapsedMs}ms should be well under the 5s delay", elapsedMs < 3_000L)
    }

    @Test
    fun executeCancellable_timeoutBoundsTricklingResponseBody() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val call = chain.call()
                // Body trickles: first bytes immediately, then blocks like a
                // socket read until the call is cancelled (socket close).
                val source = object : Source {
                    private var sentPartial = false
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!sentPartial) {
                            sentPartial = true
                            val bytes = "partial".toByteArray()
                            sink.write(bytes)
                            return bytes.size.toLong()
                        }
                        val deadline = System.currentTimeMillis() + 5_000L
                        while (System.currentTimeMillis() < deadline) {
                            if (call.isCanceled()) throw IOException("Canceled")
                            Thread.sleep(25L)
                        }
                        val bytes = "rest".toByteArray()
                        sink.write(bytes)
                        return bytes.size.toLong()
                    }
                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() {}
                }
                val body = object : ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength(): Long = -1L
                    override fun source(): BufferedSource = source.buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("fake")
                    .body(body)
                    .build()
            })
            .build()
        val startedAt = System.currentTimeMillis()
        val result = withTimeoutOrNull(300L) {
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url("http://127.0.0.1/trickle").build()
                client.newCall(request).executeCancellable { it.body?.string() }
            }
        }
        val elapsedMs = System.currentTimeMillis() - startedAt
        assertNull("timeout must cancel the call mid-body-read", result)
        assertTrue("elapsed ${elapsedMs}ms should be well under the 5s delay", elapsedMs < 3_000L)
    }

    /**
     * Fake credential endpoint as an OkHttp interceptor: deterministic in CI
     * (no sockets) while exercising the exact request order.
     */
    private fun credentialClient(
        requests: MutableList<String>,
        createStatus: Int,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            synchronized(requests) { requests.add("${request.method} ${request.url.encodedPath}") }
            val (status, body) = when {
                request.method == "GET" ->
                    200 to """{"data":[{"id":"old1","integrationID":"prov"}]}"""
                request.method == "POST" ->
                    createStatus to if (createStatus in 200..299) {
                        """{"data":{"id":"new1","integrationID":"prov"}}"""
                    } else {
                        """{"error":"boom"}"""
                    }
                else -> 200 to "{}"
            }
            fakeResponse(request, status, body)
        })
        .build()

    // Plain OkHttpClient injected (as in OpenCodeIntegrationClientTest): the default
    // OpenCodeClient client carries OpenCodeHttpTracker, which calls
    // SystemClock.elapsedRealtime() and throws in plain JVM unit tests before
    // any request is sent.
    @Test
    fun syncProviderCredential_failedCreateKeepsPreviousCredential() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val result = OpenCodeClient(client = credentialClient(requests, createStatus = 500))
            .syncProviderCredential(
                openCodeProviderId = "prov",
                label = "prov",
                apiKey = "test-key",
                port = 4096,
                password = "",
            )
        assertTrue("expected failure, got $result", result.isFailure)
        assertEquals(
            listOf("GET /api/credential", "POST /api/credential"),
            synchronized(requests) { requests.toList() },
        )
    }

    @Test
    fun syncProviderCredential_deletesPreviousOnlyAfterSuccessfulCreate() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val result = OpenCodeClient(client = credentialClient(requests, createStatus = 200))
            .syncProviderCredential(
                openCodeProviderId = "prov",
                label = "prov",
                apiKey = "test-key",
                port = 4096,
                password = "",
            )
        assertTrue("expected success, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(
            listOf(
                "GET /api/credential",
                "POST /api/credential",
                "DELETE /api/credential/old1",
            ),
            synchronized(requests) { requests.toList() },
        )
    }
}
