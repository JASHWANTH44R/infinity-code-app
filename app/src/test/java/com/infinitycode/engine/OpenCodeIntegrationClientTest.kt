package com.infinitycode.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The provider sign-in protocol against a local fake of OpenCode's integration API: method-aware
 * bodies, attempt parsing, status polling, and account activation/removal.
 */
class OpenCodeIntegrationClientTest {

    private fun HttpExchange.reply(body: String, status: Int = 200) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun HttpExchange.bodyText(): String = requestBody.bufferedReader().use { it.readText() }

    @Test
    fun parsesIntegrationsCredentialsAndSendsMethodAwareBodies() = runTest {
        val requests = mutableMapOf<String, String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/integration") { ex ->
                when {
                    ex.requestURI.path == "/api/integration" -> ex.reply(
                        """
                        {"data":[{"id":"github-copilot","name":"GitHub Copilot","methods":[
                          {"id":"device","type":"oauth","label":"Login with GitHub","form":[
                            {"key":"deploymentType","title":"Deployment","default":"github.com",
                             "options":[{"value":"github.com","label":"GitHub.com"},{"value":"enterprise","label":"Enterprise"}]}
                          ]}
                        ],"connections":[{"id":"cred_1","label":"Work","method":"oauth"}]}]}
                        """.trimIndent(),
                    )
                    ex.requestURI.path.endsWith("/connect/oauth") -> {
                        requests["oauth"] = ex.bodyText()
                        ex.reply("""{"data":{"attemptID":"att_1","url":"https://github.com/login/device","instructions":"Enter code: ABCD-1234","mode":"code","paste":false,"time":{"expires":9999999999999}}}""")
                    }
                    ex.requestURI.path.endsWith("/connect/key") -> {
                        requests["key"] = ex.bodyText()
                        ex.reply("""{"success":true}""")
                    }
                    ex.requestURI.path.endsWith("/connect/external") -> {
                        requests["external"] = ex.bodyText()
                        ex.reply("""{"success":true}""")
                    }
                    ex.requestURI.path.endsWith("/activate") -> {
                        requests["activate"] = ""
                        ex.reply("""{"success":true}""")
                    }
                    else -> ex.reply("""{"success":true}""")
                }
            }
            server.createContext("/api/credential") { ex ->
                when (ex.requestMethod) {
                    "GET" -> ex.reply(
                        """{"data":[{"id":"cred_1","integrationID":"github-copilot","label":"Work","active":true,"type":"oauth"}]}""",
                    )
                    "POST" -> {
                        requests["activate"] = ex.requestURI.path
                        ex.reply("""{"success":true}""")
                    }
                    "DELETE" -> {
                        requests["remove"] = ex.requestURI.path
                        ex.reply("""{"success":true}""")
                    }
                    else -> ex.reply("""{"success":true}""")
                }
            }
            server.createContext("/api/integration/github-copilot/connect/oauth") { ex ->
                if (ex.requestMethod == "GET") {
                    ex.reply("""{"data":{"status":"complete"}}""")
                } else {
                    requests["oauth"] = ex.bodyText()
                    ex.reply("""{"data":{"attemptID":"att_1","url":"https://github.com/login/device","instructions":"Enter code: ABCD-1234","mode":"code","paste":false,"time":{"expires":9999999999999}}}""")
                }
            }
            server.start()
            val client = OpenCodeClient(client = OkHttpClient())
            val port = server.address.port

            val integrations = client.listIntegrations(port = port, password = "pw").getOrThrow()
            assertEquals(1, integrations.size)
            assertEquals("GitHub Copilot", integrations[0].name)
            assertTrue(integrations[0].connected)
            assertEquals("device", integrations[0].signInMethods.single().id)

            val credentials = client.listCredentials(port = port, password = "pw").getOrThrow()
            assertEquals("github-copilot", credentials.single().integrationId)
            assertTrue(credentials.single().active)

            val attempt = client.startOAuth(
                integrationId = "github-copilot",
                methodId = "device",
                answers = mapOf("deploymentType" to "enterprise"),
                port = port,
                password = "pw",
            ).getOrThrow()
            assertEquals("att_1", attempt.attemptId)
            assertEquals("code", attempt.mode)
            assertEquals("ABCD-1234", OpenCodeProvidersLogicForTest.userCode(attempt.instructions, attempt.url))
            assertTrue((attempt.expiresAtMs ?: 0L) > System.currentTimeMillis())
            val oauthBody = JSONObject(requests.getValue("oauth"))
            assertEquals("device", oauthBody.getString("methodID"))
            assertEquals("enterprise", oauthBody.getJSONObject("answer").getString("deploymentType"))
            assertEquals("Added from Infinity Code", oauthBody.getString("label"))

            val status = client.oauthStatus("github-copilot", "att_1", port = port, password = "pw").getOrThrow()
            assertEquals(OpenCodeClient.OpenCodeOAuthStatus.Complete, status)

            client.connectIntegrationWithKey(
                integrationId = "github-copilot",
                key = "sk-secret",
                answers = mapOf("url" to "https://example.test"),
                port = port,
                password = "pw",
            ).getOrThrow()
            val keyBody = JSONObject(requests.getValue("key"))
            assertEquals("sk-secret", keyBody.getString("key"))
            assertEquals("https://example.test", keyBody.getJSONObject("answer").getString("url"))

            client.connectIntegrationExternal(
                integrationId = "github-copilot",
                methodId = "external",
                answers = mapOf("profile" to "work"),
                port = port,
                password = "pw",
            ).getOrThrow()
            val externalBody = JSONObject(requests.getValue("external"))
            assertEquals("external", externalBody.getString("methodID"))
            assertEquals("work", externalBody.getJSONObject("answer").getString("profile"))

            client.activateCredential("cred_1", port = port, password = "pw").getOrThrow()
            assertEquals("/api/credential/cred_1/activate", requests["activate"])

            client.removeCredential("cred_1", port = port, password = "pw").getOrThrow()
            assertEquals("/api/credential/cred_1", requests["remove"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun missingIntegrationEndpointIsUnsupportedNotAFatalError() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/integration") { ex -> ex.reply("""{"error":"not found"}""", 404) }
            server.start()
            val result = OpenCodeClient(client = OkHttpClient()).listIntegrations(port = server.address.port, password = "pw")
            assertTrue(result.exceptionOrNull() is OpenCodeClient.UnsupportedIntegrationApiException)
            assertFalse(result.isSuccess)
        } finally {
            server.stop(0)
        }
    }
}

/** Keeps the protocol test independent from the VM helpers (which are covered separately). */
private object OpenCodeProvidersLogicForTest {
    fun userCode(instructions: String, url: String): String? =
        com.infinitycode.viewmodel.OpenCodeProvidersLogic.userCode(instructions, url)
}
