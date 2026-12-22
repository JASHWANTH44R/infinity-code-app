package com.infinitycode.engine

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

    @Test
    fun stream_openAiRequestSendsSystemPromptAndImageContentParts() = runBlocking {
        val capturedBody = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n"
        server.createContext("/v1/chat/completions") { exchange ->
            capturedBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            val bytes = sse.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val events = DirectChatClient().stream(
                DirectChatEndpoint.OpenAiCompatible(
                    modelId = "vision-model",
                    chatCompletionsUrl = "http://127.0.0.1:$port/v1/chat/completions",
                    apiKey = "sk-test",
                ),
                listOf(
                    DirectChatMessage("system", "Be concise"),
                    DirectChatMessage("user", "What is this?", images = listOf(DirectChatImage("image/png", "AQIDBA=="))),
                ),
            ).toList()
            assertTrue(events.any { it is DirectChatEvent.TextDelta })
            assertTrue(events.any { it is DirectChatEvent.Completed })

            val body = JSONObject(capturedBody.get())
            val messages = body.getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals("Be concise", messages.getJSONObject(0).getString("content"))
            val parts = messages.getJSONObject(1).getJSONArray("content")
            assertEquals("text", parts.getJSONObject(0).getString("type"))
            assertEquals("What is this?", parts.getJSONObject(0).getString("text"))
            assertEquals("image_url", parts.getJSONObject(1).getString("type"))
            assertEquals(
                "data:image/png;base64,AQIDBA==",
                parts.getJSONObject(1).getJSONObject("image_url").getString("url"),
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stream_anthropicRequestSendsSystemBlocksAndParsesSse() = runBlocking {
        val capturedBody = AtomicReference<String>()
        val capturedKey = AtomicReference<String>()
        val capturedVersion = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val sse = buildString {
            append("event: message_start\n")
            append("data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":7}}}\n\n")
            append("event: content_block_delta\n")
            append("data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Hi\"}}\n\n")
            append("event: message_delta\n")
            append("data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":3}}\n\n")
            append("event: message_stop\n")
            append("data: {\"type\":\"message_stop\"}\n\n")
        }
        server.createContext("/v1/messages") { exchange ->
            capturedBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
            capturedKey.set(exchange.requestHeaders.getFirst("x-api-key"))
            capturedVersion.set(exchange.requestHeaders.getFirst("anthropic-version"))
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            val bytes = sse.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val events = DirectChatClient().stream(
                DirectChatEndpoint.Anthropic(
                    modelId = "claude-test",
                    messagesUrl = "http://127.0.0.1:$port/v1/messages",
                    apiKey = "sk-ant-test",
                ),
                listOf(
                    DirectChatMessage("system", "System rules"),
                    DirectChatMessage("user", "Describe", images = listOf(DirectChatImage("image/jpeg", "AQIDBA=="))),
                ),
            ).toList()
            assertEquals(DirectChatEvent.TextDelta("Hi"), events.filterIsInstance<DirectChatEvent.TextDelta>().first())
            val completed = events.filterIsInstance<DirectChatEvent.Completed>().single()
            assertEquals(7L, completed.inputTokens)
            assertEquals(3L, completed.outputTokens)

            assertEquals("sk-ant-test", capturedKey.get())
            assertEquals("2023-06-01", capturedVersion.get())
            val body = JSONObject(capturedBody.get())
            assertEquals("claude-test", body.getString("model"))
            assertEquals("System rules", body.getString("system"))
            val userContent = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            assertEquals("text", userContent.getJSONObject(0).getString("type"))
            assertEquals("image", userContent.getJSONObject(1).getString("type"))
            val source = userContent.getJSONObject(1).getJSONObject("source")
            assertEquals("base64", source.getString("type"))
            assertEquals("image/jpeg", source.getString("media_type"))
            assertEquals("AQIDBA==", source.getString("data"))
        } finally {
            server.stop(0)
        }
    }
}
