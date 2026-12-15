package com.infinitycode.engine

import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenCodeClientTest {

    @Test
    fun checkHealth_succeedsOnOpenCodeV2ApiInfoEndpoint() = runTest {
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                assertEquals("/api/info", req.url.encodedPath)
                assertTrue(req.header("Authorization")?.startsWith("Basic ") == true)
                val body = """{"version":"2.4.5","pid":42,"urls":["http://127.0.0.1:4096"],"paths":{"tmp":"/tmp"}}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val result = OpenCodeClient(fakeClient).checkHealth(password = "secret123")
        assertTrue(result.healthy)
        assertEquals("2.4.5", result.version)
        assertEquals("/api/info", result.endpoint)
    }

    @Test
    fun checkHealth_fallsBackToV1GlobalHealthWhenV2ReturnsHtml() = runTest {
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath == "/api/info") {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "text/html")
                        .body("<!doctype html><html><title>OpenCode</title></html>".toResponseBody("text/html".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/json")
                        .body("""{"healthy":true,"version":"1.2.0"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            })
            .build()

        val result = OpenCodeClient(fakeClient).checkHealth(password = "secret123")
        assertTrue(result.healthy)
        assertEquals("1.2.0", result.version)
        assertEquals("/global/health", result.endpoint)
    }

    @Test
    fun checkHealth_rejectsHtmlResponsesWithConciseError() = runTest {
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/html")
                    .body("<!doctype html><html><body>SPA</body></html>".toResponseBody("text/html".toMediaType()))
                    .build()
            })
            .build()

        val result = OpenCodeClient(fakeClient).checkHealth(password = "secret123")
        assertFalse(result.healthy)
        assertTrue(result.error?.contains("HTML instead of JSON") == true)
    }
}
