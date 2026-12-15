package com.infinitycode.viewmodel

import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeProviderPortLogicTest {

    private fun methodJson(raw: String) = OpenCodeProviderPortLogic.parseMethod(JSONObject(raw))

    private fun model(provider: String, id: String) = CachedCatalogModelEntity(
        compositeId = "$provider/$id",
        providerId = provider,
        providerName = provider,
        modelId = id,
        modelName = id,
    )

    @Test
    fun parsesMethodFieldsAndOptions() {
        val method = methodJson(
            """{"id":"device","type":"oauth","label":"Sign in with GitHub","form":[
                {"key":"enterprise","title":"Enterprise URL","type":"string","required":true,"placeholder":"https://github.example.com"},
                {"key":"kind","title":"Kind","type":"select","options":[{"value":"cloud","label":"Cloud"},{"value":"server","label":"Server"}]}
            ]}""",
        )

        assertEquals("device", method.id)
        assertTrue(method.isOAuth)
        assertEquals(2, method.fields.size)
        assertEquals("Enterprise URL", method.fields[0].title)
        assertEquals(
            listOf(AuthOption("cloud", "Cloud"), AuthOption("server", "Server")),
            method.fields[1].options,
        )
    }

    @Test
    fun conditionsShowFieldsOnlyForMatchingAnswers() {
        val method = methodJson(
            """{"id":"device","type":"oauth","form":[
                {"key":"deployment","title":"Deployment","default":"cloud","options":[{"value":"cloud","label":"Cloud"},{"value":"enterprise","label":"Enterprise"}]},
                {"key":"url","title":"Enterprise URL","required":true,"when":[{"key":"deployment","op":"eq","value":"enterprise"}]}
            ]}""",
        )

        assertEquals(listOf("deployment"), OpenCodeProviderPortLogic.visibleFields(method.fields, emptyMap()).map { it.key })
        assertEquals(
            listOf("deployment", "url"),
            OpenCodeProviderPortLogic.visibleFields(method.fields, mapOf("deployment" to "enterprise")).map { it.key },
        )
        assertEquals("Enterprise URL", OpenCodeProviderPortLogic.missing(method.fields, mapOf("deployment" to "enterprise")))
        assertNull(OpenCodeProviderPortLogic.missing(method.fields, emptyMap()))
    }

    @Test
    fun customChoiceFieldsAndPatternsAreValidated() {
        val method = methodJson(
            """{"id":"key","type":"key","form":[
                {"key":"region","title":"Region","options":[{"value":"us","label":"US"}],"custom":true},
                {"key":"account","title":"Account","required":true,"pattern":"^[a-z0-9-]+$"}
            ]}""",
        )

        assertEquals("Account", OpenCodeProviderPortLogic.missing(method.fields, mapOf("account" to "Not Valid")))
        assertNull(OpenCodeProviderPortLogic.missing(method.fields, mapOf("account" to "ok-1")))
        assertTrue(method.fields[0].custom)
        assertEquals("^[a-z0-9-]+$", method.fields[1].pattern)
    }

    @Test
    fun parsesIntegrationConnectionsAndCredentials() {
        val integration = OpenCodeProviderPortLogic.parseIntegration(
            JSONObject(
                """{"id":"github-copilot","name":"GitHub Copilot","methods":[{"type":"oauth","id":"device"}],
                    "connections":[{"id":"cred_1","label":"Work","method":"oauth"}]}""",
            ),
        )!!

        assertEquals("github-copilot", integration.id)
        assertTrue(integration.connected)
        assertEquals(1, integration.connections.size)
        assertEquals("oauth", integration.connections[0].method)
        assertEquals("device", integration.signInMethods.single().id)

        val credential = OpenCodeProviderPortLogic.parseCredential(
            JSONObject("""{"id":"cred_1","integrationID":"github-copilot","label":"Work","active":true,"type":"oauth"}"""),
        )!!

        assertEquals("github-copilot", credential.integrationId)
        assertTrue(credential.active)
        assertEquals("oauth", credential.type)
    }

    @Test
    fun accountRowsFallBackToCredentialsWithoutConnections() {
        val integration = OpenCodeProviderPortLogic.parseIntegration(
            JSONObject("""{"id":"openai","name":"OpenAI"}"""),
        )!!

        val rows = OpenCodeProviderPortLogic.accountRows(
            integration,
            listOf(AuthCredential("cred_1", "openai", "Work", active = true, type = "key")),
        )

        assertEquals(1, rows.size)
        assertEquals("Work", rows.single().connection.label)
        assertTrue(rows.single().active)
        assertTrue(rows.single().canDisconnect)
        assertFalse(rows.single().canActivate)
    }

    @Test
    fun signInMethodsPreferSubscriptionThenServerThenKey() {
        val integration = OpenCodeProviderPortLogic.parseIntegration(
            JSONObject(
                """{"id":"openai","name":"OpenAI","methods":[
                    {"type":"key","id":"key"},
                    {"type":"external","id":"external"},
                    {"type":"oauth","id":"browser"},
                    {"type":"oauth","id":"device"},
                    {"type":"env","names":["OPENAI_API_KEY"]}
                ]}""",
            ),
        )!!

        assertEquals(listOf("device", "browser", "external", "key"), integration.signInMethods.map { it.id })
    }

    @Test
    fun accountRowsPairConnectionsWithCredentials() {
        val integration = OpenCodeProviderPortLogic.parseIntegration(
            JSONObject(
                """{"id":"openai","name":"OpenAI","connections":[
                    {"id":"cred_1","label":"Work","method":"key"},
                    {"id":"cred_2","label":"Personal","method":"oauth"}
                ]}""",
            ),
        )!!

        val rows = OpenCodeProviderPortLogic.accountRows(
            integration,
            listOf(
                AuthCredential("cred_1", "openai", "Work", active = false, type = "key"),
                AuthCredential("cred_2", "openai", "Personal", active = true, type = "oauth"),
            ),
        )

        assertEquals(listOf(false, true), rows.map { it.active })
        assertEquals(listOf(true, false), rows.map { it.canActivate })
        assertEquals(listOf(false, true), rows.map { it.inUse })
        assertTrue(rows.all { it.canDisconnect })
    }

    @Test
    fun hiddenFieldsAreNotShownOrSent() {
        val method = methodJson(
            """{"id":"key","type":"key","form":[
                {"key":"url","title":"URL","required":true},
                {"key":"secret_form","title":"Internal","hidden":true}
            ]}""",
        )

        val visible = OpenCodeProviderPortLogic.visibleFields(method.fields, emptyMap())
        assertEquals(listOf("url"), visible.map { it.key })

        val answer = OpenCodeProviderPortLogic.answer(method.fields, mapOf("url" to " https://x ", "secret_form" to "leak"))
        assertEquals(mapOf("url" to "https://x"), answer)
    }

    @Test
    fun missingRequiredFieldReturnsItsTitle() {
        val method = methodJson(
            """{"id":"key","type":"key","form":[{"key":"url","title":"Enterprise URL","required":true}]}""",
        )

        assertEquals("Enterprise URL", OpenCodeProviderPortLogic.missing(method.fields, emptyMap()))
        assertNull(OpenCodeProviderPortLogic.missing(method.fields, mapOf("url" to "x")))
    }

    @Test
    fun defaultsFillBlankAnswers() {
        val method = methodJson(
            """{"id":"key","type":"key","form":[{"key":"kind","title":"Kind","default":"cloud"}]}""",
        )

        assertEquals(mapOf("kind" to "cloud"), OpenCodeProviderPortLogic.answer(method.fields, emptyMap()))
    }

    @Test
    fun typedAnswersKeepJsonTypes() {
        val method = methodJson(
            """{"id":"key","type":"key","form":[
                {"key":"port","title":"Port","type":"integer"},
                {"key":"ratio","title":"Ratio","type":"number"},
                {"key":"local","title":"Local","type":"boolean"}
            ]}""",
        )

        assertEquals(
            mapOf<String, Any>("port" to 8080L, "ratio" to 0.5, "local" to true),
            OpenCodeProviderPortLogic.answerValues(
                method.fields,
                mapOf("port" to "8080", "ratio" to "0.5", "local" to "true"),
            ),
        )
    }

    @Test
    fun accountsMarkActiveAndInUse() {
        val rows = OpenCodeProviderPortLogic.accounts(
            connections = listOf("Work key" to "key", "Personal" to "oauth"),
            activeCredentialLabels = listOf("Work key"),
        )

        assertEquals(2, rows.size)
        assertTrue(rows[0].active)
        assertTrue(rows[0].inUse)
        assertEquals("API key", rows[0].label)
        assertEquals("Signed in", rows[1].label)
    }

    @Test
    fun countsRespectHiddenProviderAndModels() {
        val models = listOf(
            model("anthropic", "a"),
            model("anthropic", "b"),
            model("openai", "c"),
        )

        assertEquals(2 to 2, OpenCodeProviderPortLogic.modelCounts(models, "anthropic", emptySet(), emptySet()))
        assertEquals(1 to 2, OpenCodeProviderPortLogic.modelCounts(models, "anthropic", emptySet(), setOf("b")))
        assertEquals(0 to 2, OpenCodeProviderPortLogic.modelCounts(models, "anthropic", setOf("anthropic"), emptySet()))
    }

    @Test
    fun migrationSectionsMatchProviderKinds() {
        assertEquals(ProviderSection.MANUAL, OpenCodeProviderPortLogic.sectionFor(ProviderType.CUSTOM_OPENAI_COMPATIBLE))
        assertEquals(ProviderSection.MANUAL, OpenCodeProviderPortLogic.sectionFor(ProviderType.OLLAMA_LOCAL))
        assertEquals(ProviderSection.MANUAL, OpenCodeProviderPortLogic.sectionFor(ProviderType.OPENAI_RESPONSES))
        assertEquals(ProviderSection.MANUAL, OpenCodeProviderPortLogic.sectionFor(ProviderType.ANTHROPIC_COMPATIBLE))
        assertEquals(ProviderSection.YOUR_PROVIDERS, OpenCodeProviderPortLogic.sectionFor(ProviderType.OPENAI))
        assertEquals(ProviderSection.YOUR_PROVIDERS, OpenCodeProviderPortLogic.sectionFor(ProviderType.ANTHROPIC))
        assertEquals(ProviderSection.YOUR_PROVIDERS, OpenCodeProviderPortLogic.sectionFor(ProviderType.GEMINI))
        assertEquals(ProviderSection.YOUR_PROVIDERS, OpenCodeProviderPortLogic.sectionFor(ProviderType.OPENROUTER))
        assertEquals(ProviderSection.YOUR_PROVIDERS, OpenCodeProviderPortLogic.sectionFor(ProviderType.DEEPSEEK))
    }

    @Test
    fun connectedIdsMergeIntegrationsAndActiveCredentials() {
        assertEquals(
            setOf("anthropic", "openai"),
            OpenCodeProviderPortLogic.connectedProviderIds(listOf("anthropic"), listOf("openai", " ")),
        )
    }
}