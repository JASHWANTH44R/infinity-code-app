package com.infinitycode.engine

import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenCodeClientMilestone2Test {

    private val client = OpenCodeClient()

    @Test
    fun parseSseEventJson_handlesTextDeltasSessionFilteringAndTerminalEvents() {
        val target = "ses_abc"

        val connected = client.parseSseEventJson(
            """{"id":"evt_1","type":"server.connected","data":{"stream":"str_9"}}""",
            target,
        )
        assertTrue(connected is OpenCodeStreamEvent.Connected)

        val delta = client.parseSseEventJson(
            """{"id":"evt_2","type":"session.text.delta","data":{"sessionID":"ses_abc","assistantMessageID":"msg_1","ordinal":0,"delta":"Hello "}}""",
            target,
        ) as OpenCodeStreamEvent.TextDelta
        assertEquals("Hello ", delta.delta)
        assertEquals("msg_1", delta.messageId)

        // Events belonging to a different session must be ignored!
        val otherSession = client.parseSseEventJson(
            """{"id":"evt_3","type":"session.text.delta","data":{"sessionID":"ses_other","assistantMessageID":"msg_2","ordinal":0,"delta":"Noise"}}""",
            target,
        )
        assertNull(otherSession)

        val failed = client.parseSseEventJson(
            """{"id":"evt_4","type":"session.execution.failed","data":{"sessionID":"ses_abc","error":{"type":"auth","message":"Invalid API key","status":401}}}""",
            target,
        ) as OpenCodeStreamEvent.Failed
        assertEquals("Invalid API key", failed.message)
        assertEquals(401, failed.httpStatus)

        val interrupted = client.parseSseEventJson(
            """{"id":"evt_5","type":"session.execution.interrupted","data":{"sessionID":"ses_abc","reason":"user"}}""",
            target,
        )
        assertTrue(interrupted is OpenCodeStreamEvent.Interrupted)

        val succeeded = client.parseSseEventJson(
            """{"id":"evt_6","type":"session.execution.succeeded","data":{"sessionID":"ses_abc"}}""",
            target,
        )
        assertTrue(succeeded is OpenCodeStreamEvent.Completed)
    }

    @Test
    fun parseSseEventJson_handlesPermissionAskedRepliedAndIdleFallbackTerminals() {
        val target = "ses_abc"

        val asked = client.parseSseEventJson(
            """{"id":"evt_7","type":"permission.asked","data":{"id":"per_1","sessionID":"ses_abc","action":"shell","resources":["rm -rf /tmp/x","ls -la"],"message":"run?"}}""",
            target,
        ) as OpenCodeStreamEvent.PermissionAsked
        assertEquals("per_1", asked.requestId)
        assertEquals("ses_abc", asked.sessionId)
        assertEquals("shell", asked.action)
        assertEquals(listOf("rm -rf /tmp/x", "ls -la"), asked.resources)

        // A permission for another session must not surface (or unblock) this turn.
        val otherSessionAsked = client.parseSseEventJson(
            """{"id":"evt_8","type":"permission.asked","data":{"id":"per_2","sessionID":"ses_other","action":"edit","resources":["/tmp/a.kt"]}}""",
            target,
        )
        assertNull(otherSessionAsked)

        val replied = client.parseSseEventJson(
            """{"id":"evt_9","type":"permission.replied","data":{"sessionID":"ses_abc","requestID":"per_1","reply":"once"}}""",
            target,
        ) as OpenCodeStreamEvent.PermissionReplied
        assertEquals("per_1", replied.requestId)

        // Fallback terminals: a turn that never emits session.execution.* must still end.
        val idle = client.parseSseEventJson(
            """{"id":"evt_10","type":"session.idle","data":{"sessionID":"ses_abc"}}""",
            target,
        )
        assertTrue(idle is OpenCodeStreamEvent.Completed)

        // session.status idle is NOT a terminal (also reported between busy periods);
        // only execution.* / session.idle end a turn.
        val statusIdle = client.parseSseEventJson(
            """{"id":"evt_11","type":"session.status","data":{"sessionID":"ses_abc","status":{"type":"idle"}}}""",
            target,
        )
        assertNull(statusIdle)

        val statusRetry = client.parseSseEventJson(
            """{"id":"evt_12","type":"session.status","data":{"sessionID":"ses_abc","status":{"type":"retry","attempt":2}}}""",
            target,
        )
        assertTrue(statusRetry is OpenCodeStreamEvent.Status)

        val statusFailure = client.parseSseEventJson(
            """{"id":"evt_12b","type":"session.status","data":{"sessionID":"ses_abc","status":{"type":"failed","error":{"type":"provider","message":"Daily limit reached for this model","status":429}}}}""",
            target,
        ) as OpenCodeStreamEvent.Failed
        assertTrue(statusFailure.message.contains("Daily limit reached"))
        assertEquals(429, statusFailure.httpStatus)

        val directSessionError = client.parseSseEventJson(
            """{"id":"evt_12c","type":"session.error","data":{"sessionID":"ses_abc","error":{"type":"provider","message":"Provider returned no response","status":502}}}""",
            target,
        ) as OpenCodeStreamEvent.Failed
        assertEquals("Provider returned no response", directSessionError.message)
        assertEquals(502, directSessionError.httpStatus)

        val otherSessionIdle = client.parseSseEventJson(
            """{"id":"evt_13","type":"session.idle","data":{"sessionID":"ses_other"}}""",
            target,
        )
        assertNull(otherSessionIdle)

        val form = client.parseSseEventJson(
            """{"id":"evt_14","type":"form.created","data":{"form":{"id":"form_1","sessionID":"ses_abc","title":"Which file?"}}}""",
            target,
        ) as OpenCodeStreamEvent.FormCreated
        assertEquals("form_1", form.formId)
        assertEquals("ses_abc", form.sessionId)
        assertEquals("Which file?", form.title)

        val otherSessionForm = client.parseSseEventJson(
            """{"id":"evt_15","type":"form.created","data":{"form":{"id":"form_2","sessionID":"ses_other"}}}""",
            target,
        )
        assertNull(otherSessionForm)

        val compacting = client.parseSseEventJson(
            """{"id":"evt_16","type":"session.compaction.started","data":{"sessionID":"ses_abc"}}""",
            target,
        ) as OpenCodeStreamEvent.Status
        assertEquals("Compacting conversation…", compacting.label)
    }

    @Test
    fun stallWatchdogPolicy_noticeTimeoutAndRetryLabels() {
        // Silence while waiting on the model: notice at 20s, timeout at 90s.
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.NONE,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(19_999L, waitingOnModel = true),
        )
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.NOTICE,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(20_000L, waitingOnModel = true),
        )
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.TIMEOUT,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(90_000L, waitingOnModel = true),
        )
        // A running tool or a pending user decision never counts as a stall.
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.NONE,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(600_000L, waitingOnModel = false),
        )
        // Custom limit: 0 disables the watchdog; a larger limit moves both thresholds.
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.NONE,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(600_000L, waitingOnModel = true, limitMs = 0L),
        )
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.NOTICE,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(25_000L, waitingOnModel = true, limitMs = 180_000L),
        )
        assertEquals(
            com.infinitycode.viewmodel.StallWatchdogPolicy.Verdict.TIMEOUT,
            com.infinitycode.viewmodel.StallWatchdogPolicy.decide(180_000L, waitingOnModel = true, limitMs = 180_000L),
        )
        assertTrue(com.infinitycode.viewmodel.StallWatchdogPolicy.isRetryLabel("Retrying: overloaded"))
        assertTrue(com.infinitycode.viewmodel.StallWatchdogPolicy.isRetryLabel("Provider asked to retry…"))
        assertFalse(com.infinitycode.viewmodel.StallWatchdogPolicy.isRetryLabel("Running bash…"))
        assertFalse(
            com.infinitycode.viewmodel.StallWatchdogPolicy.initialConnectTimedOut(
                quietMs = 29_999L,
                receivedAnyEvent = false,
            )
        )
        assertTrue(
            com.infinitycode.viewmodel.StallWatchdogPolicy.initialConnectTimedOut(
                quietMs = 30_000L,
                receivedAnyEvent = false,
            )
        )
        assertFalse(
            com.infinitycode.viewmodel.StallWatchdogPolicy.initialConnectTimedOut(
                quietMs = 600_000L,
                receivedAnyEvent = true,
            )
        )
    }

    @Test
    fun cancelForm_sendsDeleteToSessionFormEndpoint() = runTest {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val capturedLine = java.util.concurrent.atomic.AtomicReference<String?>(null)

        val worker = thread(isDaemon = true) {
            server.accept().use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                capturedLine.set(reader.readLine().orEmpty())
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                }
                sock.getOutputStream().write(
                    "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray(),
                )
                sock.getOutputStream().flush()
            }
        }

        try {
            val result = client.cancelForm(
                sessionId = "ses_abc",
                formId = "form_1",
                port = port,
                password = "secret",
            )
            assertTrue(result.isSuccess)
        } finally {
            server.close()
            worker.join(2_000)
        }

        assertTrue(capturedLine.get().orEmpty().startsWith("DELETE /api/session/ses_abc/form/form_1"))
    }

    @Test
    fun parsePendingPermissionsJson_wrappedBareArrayAndFiltering() {
        val wrapped = client.parsePendingPermissionsJson(
            """{"data":[{"id":"per_1","sessionID":"ses_abc","action":"shell","resources":["ls"],"message":"run?"},{"id":"per_2","sessionID":"ses_other","action":"edit","resources":[]},{"sessionID":"ses_abc","action":"edit"}]}""",
            "ses_abc",
        )
        assertEquals(1, wrapped.size)
        assertEquals("per_1", wrapped[0].requestId)
        assertEquals("ses_abc", wrapped[0].sessionId)
        assertEquals("shell", wrapped[0].action)
        assertEquals(listOf("ls"), wrapped[0].resources)
        assertEquals("run?", wrapped[0].message)

        val bare = client.parsePendingPermissionsJson(
            """[{"id":"per_9","sessionID":"ses_abc","action":"edit","resources":["/tmp/a.kt"]}]""",
            "ses_abc",
        )
        assertEquals(1, bare.size)
        assertEquals("per_9", bare[0].requestId)

        assertTrue(client.parsePendingPermissionsJson("not json", "ses_abc").isEmpty())
        assertTrue(client.parsePendingPermissionsJson("""{"data":[]}""", "ses_abc").isEmpty())
    }

    @Test
    fun fetchPendingPermissions_getsSessionPermissionsEndpoint() = runTest {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val capturedLine = java.util.concurrent.atomic.AtomicReference<String?>(null)

        val worker = thread(isDaemon = true) {
            server.accept().use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                capturedLine.set(reader.readLine().orEmpty())
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                }
                val payload = """{"data":[{"id":"per_1","sessionID":"ses_abc","action":"shell","resources":["ls"]}]}"""
                val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.toByteArray().size}\r\n\r\n$payload"
                sock.getOutputStream().write(resp.toByteArray())
                sock.getOutputStream().flush()
            }
        }

        try {
            val result = client.fetchPendingPermissions(
                sessionId = "ses_abc",
                port = port,
                password = "secret",
            )
            assertTrue(result.isSuccess)
            val pending = result.getOrThrow()
            assertEquals(1, pending.size)
            assertEquals("per_1", pending[0].requestId)
            assertEquals(listOf("ls"), pending[0].resources)
        } finally {
            server.close()
            worker.join(2_000)
        }

        assertTrue(capturedLine.get().orEmpty().startsWith("GET /api/session/ses_abc/permission"))
    }

    @Test
    fun replyPermission_postsDecisionToSessionPermissionReplyEndpoint() = runTest {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val captured = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())

        val worker = thread(isDaemon = true) {
            // First reply: 204. Second reply: 404 (already settled) — both must succeed client-side.
            val statuses = listOf("204 No Content", "404 Not Found")
            for (status in statuses) {
                server.accept().use { sock ->
                    val input = sock.getInputStream()
                    val reader = BufferedReader(InputStreamReader(input))
                    val requestLine = reader.readLine().orEmpty()
                    var contentLength = 0
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    // Read the body through the same reader (it may already be buffered).
                    val bodyChars = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(bodyChars, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    captured += requestLine to String(bodyChars, 0, read)
                    val payload = if (status.startsWith("404")) """{"_tag":"PermissionNotFoundError","message":"gone"}""" else ""
                    val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${payload.toByteArray().size}\r\n\r\n$payload"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }

        try {
            val once = client.replyPermission(
                sessionId = "ses_abc",
                requestId = "per_1",
                decision = "once",
                port = port,
                password = "secret",
            )
            assertTrue(once.isSuccess)

            val rejected = client.replyPermission(
                sessionId = "ses_abc",
                requestId = "per_1",
                decision = "reject",
                message = "No thanks",
                port = port,
                password = "secret",
            )
            assertTrue(rejected.isSuccess)
        } finally {
            server.close()
            worker.join(2_000)
        }

        assertEquals(2, captured.size)
        assertTrue(captured[0].first.startsWith("POST /api/session/ses_abc/permission/per_1/reply"))
        assertTrue(JSONObject(captured[0].second).getString("decision") == "once")
        assertTrue(JSONObject(captured[1].second).getString("decision") == "reject")
        assertTrue(JSONObject(captured[1].second).getString("message") == "No thanks")
    }

    @Test
    fun parseSseEventJson_handlesToolLifecyclePermissionToolLinkAndFormFields() {
        val target = "ses_abc"

        val started = client.parseSseEventJson(
            """{"type":"session.tool.input.started","data":{"sessionID":"ses_abc","assistantMessageID":"msg_1","id":"call_1","name":"bash"}}""",
            target,
        ) as OpenCodeStreamEvent.ToolStarted
        assertEquals("call_1", started.toolCallId)
        assertEquals("bash", started.name)

        val called = client.parseSseEventJson(
            """{"type":"session.tool.called","data":{"sessionID":"ses_abc","assistantMessageID":"msg_1","id":"call_1","input":{"command":"ls"},"executed":true}}""",
            target,
        ) as OpenCodeStreamEvent.ToolCalled
        assertEquals("call_1", called.toolCallId)
        assertTrue(called.inputJson.contains("ls"))

        val succeeded = client.parseSseEventJson(
            """{"type":"session.tool.success","data":{"sessionID":"ses_abc","assistantMessageID":"msg_1","id":"call_1","content":[{"type":"text","text":"file.txt"}]}}""",
            target,
        ) as OpenCodeStreamEvent.ToolFinished
        assertTrue(succeeded.success)
        assertEquals("file.txt", succeeded.detail)

        val failed = client.parseSseEventJson(
            """{"type":"session.tool.failed","data":{"sessionID":"ses_abc","assistantMessageID":"msg_1","id":"call_2","error":{"type":"error","message":"boom"}}}""",
            target,
        ) as OpenCodeStreamEvent.ToolFinished
        assertFalse(failed.success)
        assertEquals("boom", failed.detail)

        val askedWithTool = client.parseSseEventJson(
            """{"type":"permission.asked","data":{"id":"per_9","sessionID":"ses_abc","action":"shell","resources":["ls"],"source":{"type":"tool","messageID":"msg_1","id":"call_1"}}}""",
            target,
        ) as OpenCodeStreamEvent.PermissionAsked
        assertEquals("call_1", askedWithTool.toolCallId)

        val form = client.parseSseEventJson(
            """{"type":"form.created","data":{"form":{"id":"form_9","sessionID":"ses_abc","title":"Pick","fields":[{"key":"color","title":"Color","type":"string","required":true,"options":[{"value":"red","label":"Red"},{"value":"blue","label":"Blue"}]},{"key":"confirm","title":"Confirm","type":"boolean"},{"key":"secret","title":"Hidden","type":"string","hidden":true}]}}}""",
            target,
        ) as OpenCodeStreamEvent.FormCreated
        assertEquals(2, form.fields.size)
        val color = form.fields.first()
        assertEquals("color", color.key)
        assertEquals("string", color.type)
        assertTrue(color.required)
        assertEquals(listOf("red", "blue"), color.options.map { it.value })
        assertEquals("boolean", form.fields[1].type)
    }

    @Test
    fun submitForm_postsAnswerObjectToFormReplyEndpoint() = runTest {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val captured = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())

        val worker = thread(isDaemon = true) {
            server.accept().use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                var contentLength = 0
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
                val bodyChars = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(bodyChars, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                captured += requestLine to String(bodyChars, 0, read)
                sock.getOutputStream().write(
                    "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".toByteArray(),
                )
                sock.getOutputStream().flush()
            }
        }

        try {
            val result = client.submitForm(
                sessionId = "ses_abc",
                formId = "form_9",
                answer = JSONObject().put("color", "red").put("confirm", true),
                port = port,
                password = "secret",
            )
            assertTrue(result.isSuccess)
        } finally {
            server.close()
            worker.join(2_000)
        }

        assertEquals(1, captured.size)
        assertTrue(captured[0].first.startsWith("POST /api/session/ses_abc/form/form_9/reply"))
        val answer = JSONObject(captured[0].second).getJSONObject("answer")
        assertEquals("red", answer.getString("color"))
        assertTrue(answer.getBoolean("confirm"))
    }

    @Test
    fun parseSessionMessagesJson_handlesWrappedAndLegacyShapes() {
        val wrapped = client.parseSessionMessagesJson(
            """{"data":[{"id":"m1","type":"assistant","content":[{"type":"reasoning","text":"thinking"},{"type":"text","text":"hello"},{"type":"tool","name":"bash"}]},{"id":"m2","type":"user","content":[{"type":"text","text":"hi"}]}]}""",
        )
        assertEquals(2, wrapped.size)
        assertEquals("m1", wrapped[0].id)
        assertEquals("assistant", wrapped[0].role)
        assertEquals("hello", wrapped[0].text)
        assertEquals("thinking", wrapped[0].reasoning)
        assertEquals("user", wrapped[1].role)
        assertEquals("hi", wrapped[1].text)

        val legacy = client.parseSessionMessagesJson(
            """[{"id":"m3","role":"assistant","parts":[{"type":"text","text":"legacy"}]}]""",
        )
        assertEquals(1, legacy.size)
        assertEquals("legacy", legacy[0].text)

        assertTrue(client.parseSessionMessagesJson("garbage").isEmpty())
        assertTrue(client.parseSessionMessagesJson("""{"data":[]}""").isEmpty())
    }

    @Test
    fun sessionLifecycle_createGetMissingAndInterruptAgainstLoopbackServer() = runTest {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort

        val worker = thread(isDaemon = true) {
            repeat(3) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val requestLine = reader.readLine().orEmpty()
                    var contentLength = 0
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        reader.read(buf, 0, contentLength)
                    }

                    val (status, json) = when {
                        requestLine.startsWith("POST /api/session ") ->
                            "200 OK" to """{"data":{"id":"ses_real_123","title":"Hello"}}"""
                        requestLine.startsWith("GET /api/session/ses_missing") ->
                            "404 Not Found" to """{"error":{"message":"Session not found"}}"""
                        requestLine.startsWith("POST /api/session/ses_real_123/interrupt") ->
                            "200 OK" to """{"interrupted":true}"""
                        else ->
                            "500 Internal Server Error" to """{"error":"unexpected"}"""
                    }
                    val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${json.toByteArray().size}\r\nConnection: close\r\n\r\n$json"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }

        try {
            val created = client.createSession(
                title = "Hello",
                openCodeProviderId = "openai",
                modelId = "gpt-4.1",
                port = port,
                password = "secret",
            )
            assertTrue(created.success)
            assertEquals("ses_real_123", created.sessionId)

            val lookup = client.getSession("ses_missing", port = port, password = "secret")
            assertTrue(lookup is OpenCodeSessionLookup.Missing)

            val interrupted = client.interruptSession("ses_real_123", port = port, password = "secret")
            assertTrue(interrupted.isSuccess)
            assertEquals(true, interrupted.getOrNull())
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test
    fun writeOpenCodeConfig_writesCustomOpenAiCompatibleWithoutPlaintextSecrets() {
        val tmpRoot = File.createTempFile("opencode_cfg_test", "").apply {
            delete()
            mkdirs()
        }
        try {
            val custom = ProviderConfigEntity(
                id = "prov_1",
                name = "Local Ollama",
                providerTypeId = ProviderType.CUSTOM_OPENAI_COMPATIBLE.id,
                openCodeProviderId = "custom-local-ollama",
                encryptedApiKey = "v1:encrypted_blob_not_plaintext",
                maskedKeyHint = "••••",
                baseUrl = "https://ollama.example.internal/v1",
                modelId = "qwen2.5-coder:32b",
                isDefault = true,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            )
            val result = client.writeOpenCodeConfig(tmpRoot, listOf(custom))
            assertTrue(result.isSuccess)
            val content = result.getOrThrow().readText()
            assertTrue(content.contains("custom-local-ollama/qwen2.5-coder:32b"))
            assertTrue(content.contains("@ai-sdk/openai-compatible"))
            assertTrue(content.contains("https://ollama.example.internal/v1"))
            assertFalse(content.contains("encrypted_blob"))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }
}
