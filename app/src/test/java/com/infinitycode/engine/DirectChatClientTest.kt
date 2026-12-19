package com.infinitycode.engine

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectChatClientTest {

    @Test
    fun extractErrorMessage_readsOpenAiAndProxyErrorShapes() {
        assertEquals(
            "Daily limit reached for this model",
            DirectChatClient.extractErrorMessage("""{"error":{"message":"Daily limit reached for this model"}}"""),
        )
        assertEquals(
            "Incorrect API key",
            DirectChatClient.extractErrorMessage("""{"error":"Incorrect API key"}"""),
        )
        assertEquals(
            "Server error",
            DirectChatClient.extractErrorMessage("""{"message":"Server error"}"""),
        )
        assertEquals(null, DirectChatClient.extractErrorMessage("not json"))
    }

    @Test
    fun stream_parsesOpenAiCompatibleSseDeltasReasoningAndUsage() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val sse = buildString {
            append("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"thinking\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\" world\"}}]}\n\n")
            append("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":5}}\n\n")
            append("data: [DONE]\n\n")
        }
        server.createContext("/v1/chat/completions") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, sse.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(sse.toByteArray()) }
        }
        server.start()
        try {
            val port = server.address.port
            val events = DirectChatClient().stream(
                DirectChatEndpoint.OpenAiCompatible(
                    modelId = "gpt-test",
                    chatCompletionsUrl = "http://127.0.0.1:$port/v1/chat/completions",
                    apiKey = "sk-test",
                ),
                listOf(DirectChatMessage("user", "hi")),
            ).toList()
            assertEquals(DirectChatEvent.ReasoningDelta("thinking"), events[0])
            assertEquals(DirectChatEvent.TextDelta("Hello"), events[1])
            assertEquals(DirectChatEvent.TextDelta(" world"), events[2])
            val completed = events.filterIsInstance<DirectChatEvent.Completed>().single()
            assertEquals(12L, completed.inputTokens)
            assertEquals(5L, completed.outputTokens)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stream_reportsHttpErrorAsFailed() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val body = """{"error":{"message":"model_disabled"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(403, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val events = DirectChatClient().stream(
                DirectChatEndpoint.OpenAiCompatible(
                    modelId = "m",
                    chatCompletionsUrl = "http://127.0.0.1:$port/v1/chat/completions",
                    apiKey = "k",
                ),
                listOf(DirectChatMessage("user", "hi")),
            ).toList()
            val failed = events.filterIsInstance<DirectChatEvent.Failed>().single()
            assertEquals(403, failed.httpCode)
            assertEquals("model_disabled", failed.message)
            assertTrue(events.none { it is DirectChatEvent.TextDelta })
        } finally {
            server.stop(0)
        }
    }
}
