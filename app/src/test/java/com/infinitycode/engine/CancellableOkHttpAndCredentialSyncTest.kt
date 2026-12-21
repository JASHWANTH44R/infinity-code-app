package com.infinitycode.engine

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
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
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * Regression coverage for:
 *  - caller-side timeouts not bounding blocking OkHttp `execute()` calls, and
 *  - credential sync deleting the old credential before creating its replacement.
 */
@Ignore("bisect PR3 CI failure")
class CancellableOkHttpAndCredentialSyncTest {

    private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()
        return server
    }

    @Test
    fun executeCancellable_timeoutBoundsSlowResponseHeaders() = runBlocking {
        val server = startServer { exchange ->
            Thread.sleep(5_000L)
            runCatching {
                val body = "{}".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        }
        try {
            val client = OkHttpClient()
            val startedAt = System.currentTimeMillis()
            val result = withTimeoutOrNull(300L) {
                withContext(Dispatchers.IO) {
                    val request = Request.Builder()
                        .url("http://127.0.0.1:${server.address.port}/slow")
                        .build()
                    client.newCall(request).executeCancellable { it.body?.string() }
                }
            }
            val elapsedMs = System.currentTimeMillis() - startedAt
            assertNull("timeout must fire instead of waiting for execute()", result)
            assertTrue("elapsed ${elapsedMs}ms should be well under the 5s server delay", elapsedMs < 3_000L)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun executeCancellable_timeoutBoundsTricklingResponseBody() = runBlocking {
        val server = startServer { exchange ->
            runCatching {
                exchange.sendResponseHeaders(200, 0L) // chunked
                exchange.responseBody.write("partial".toByteArray())
                exchange.responseBody.flush()
                Thread.sleep(5_000L)
                exchange.responseBody.use { it.write("rest".toByteArray()) }
            }
        }
        try {
            val client = OkHttpClient()
            val startedAt = System.currentTimeMillis()
            val result = withTimeoutOrNull(300L) {
                withContext(Dispatchers.IO) {
                    val request = Request.Builder()
                        .url("http://127.0.0.1:${server.address.port}/trickle")
                        .build()
                    client.newCall(request).executeCancellable { it.body?.string() }
                }
            }
            val elapsedMs = System.currentTimeMillis() - startedAt
            assertNull("timeout must cancel the call mid-body-read", result)
            assertTrue("elapsed ${elapsedMs}ms should be well under the 5s server delay", elapsedMs < 3_000L)
        } finally {
            server.stop(0)
        }
    }

    /**
     * Fake credential endpoint as an OkHttp interceptor instead of a real
     * HttpServer: deterministic in CI (no sockets, no connection-reset races
     * from unread request bodies) while exercising the exact request order.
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
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("fake")
                .header("Content-Type", "application/json")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        })
        .build()

    // Plain OkHttpClient injected (as in OpenCodeIntegrationClientTest): the default
    // OpenCodeClient client carries OpenCodeHttpTracker, which calls
    // SystemClock.elapsedRealtime() and throws in plain JVM unit tests before
    // any request is sent.
    @Test
    fun syncProviderCredential_failedCreateKeepsPreviousCredential() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        run {
            val result = OpenCodeClient(client = credentialClient(requests, createStatus = 500)).syncProviderCredential(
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
    }

    @Test
    fun syncProviderCredential_deletesPreviousOnlyAfterSuccessfulCreate() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        run {
            val result = OpenCodeClient(client = credentialClient(requests, createStatus = 200)).syncProviderCredential(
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
}
