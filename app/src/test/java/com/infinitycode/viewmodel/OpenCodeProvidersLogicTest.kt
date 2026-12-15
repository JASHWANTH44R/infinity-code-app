package com.infinitycode.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeProvidersLogicTest {

    @Test
    fun maskKeyShowsOnlyTheLastFour() {
        assertEquals("…7890", OpenCodeProvidersLogic.maskKey("sk-1234567890"))
        assertEquals("…****", OpenCodeProvidersLogic.maskKey("abc"))
        assertEquals("", OpenCodeProvidersLogic.maskKey("  "))
    }

    @Test
    fun safeErrorNeverLeaksKeyValues() {
        val text = OpenCodeProvidersLogic.safeErrorMessage(401, "key: sk-secret-value rejected")
        assertFalse(text.contains("sk-secret-value"))
        assertTrue(text.contains("HTTP 401"))
    }

    @Test
    fun integrationApiUnsupportedOnlyFor404Or405() {
        assertTrue(OpenCodeProvidersLogic.integrationApiUnsupported(404))
        assertTrue(OpenCodeProvidersLogic.integrationApiUnsupported(405))
        assertFalse(OpenCodeProvidersLogic.integrationApiUnsupported(200))
        assertFalse(OpenCodeProvidersLogic.integrationApiUnsupported(null))
    }

    @Test
    fun filterModelsHonoursHiddenProvidersAndModels() {
        val models = listOf("openai/gpt-5", "openai/o3", "anthropic/claude")
        val visible = OpenCodeProvidersLogic.filterModels(
            modelIds = models,
            hiddenProviders = setOf("openai"),
            hiddenModels = setOf("anthropic/claude"),
            providerIdOf = { it.substringBefore('/') },
        )

        assertTrue(visible.isEmpty())
    }

    @Test
    fun toggleAddsThenRemoves() {
        var set = emptySet<String>()
        set = OpenCodeProvidersLogic.toggle(set, "openai")
        assertTrue("openai" in set)
        set = OpenCodeProvidersLogic.toggle(set, "openai")
        assertFalse("openai" in set)
    }

    @Test
    fun extractsUserCodeFromInstructionsOrUrl() {
        assertEquals("ABCD-1234", OpenCodeProvidersLogic.userCode("Enter code: ABCD-1234", ""))
        assertEquals("ABCD-1234", OpenCodeProvidersLogic.userCode("CODE ABCD-1234", ""))
        assertEquals("WXYZ-9876", OpenCodeProvidersLogic.userCode("", "https://x/device?user_code=WXYZ-9876"))
        assertNull(OpenCodeProvidersLogic.userCode("no code here", ""))
        assertNull(OpenCodeProvidersLogic.userCode("Enter code: WORDS", ""))
    }

    @Test
    fun loopbackRedirectIsDetectedInTheSignInUrl() {
        assertTrue(
            OpenCodeProvidersLogic.returnsToLoopback(
                "https://provider.example/authorize?redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fcallback",
            ),
        )
        assertFalse(
            OpenCodeProvidersLogic.returnsToLoopback(
                "https://provider.example/authorize?redirect_uri=https%3A%2F%2Fexample.com%2Fcallback",
            ),
        )
    }

    @Test
    fun waitingStateCarriesTheAttemptDetails() {
        val waiting = OpenCodeProvidersLogic.waitingForCode(
            code = "ABCD-1234",
            attemptId = "a1",
            expiresInSeconds = 120,
            url = "https://provider.example/device",
            instructions = "Enter the code",
            paste = true,
            mode = "code",
            returnsToLoopback = false,
            expiresAtMs = 1_700_000_000_000L,
        ) as SignInState.WaitingForCode

        assertEquals("https://provider.example/device", waiting.url)
        assertEquals("Enter the code", waiting.instructions)
        assertEquals("code", waiting.mode)
        assertTrue(waiting.paste)
        assertEquals(120, waiting.expiresInSeconds)
        assertEquals(1_700_000_000_000L, waiting.expiresAtMs)
    }

    @Test
    fun signInStateMachineFlow() {
        assertEquals(SignInState.Starting, OpenCodeProvidersLogic.start())
        assertEquals(
            SignInState.WaitingForBrowser("a1"),
            OpenCodeProvidersLogic.waitingForCode("", "a1", 60),
        )
        assertEquals(
            SignInState.WaitingForCode("ABCD-1234", "a1", 60),
            OpenCodeProvidersLogic.waitingForCode("ABCD-1234", "a1", 60),
        )
        assertTrue(OpenCodeProvidersLogic.start().isBusy)
        assertEquals(SignInState.Connected("Signed in"), OpenCodeProvidersLogic.onSuccess("Signed in"))
        assertTrue(OpenCodeProvidersLogic.onTimeout() is SignInState.Failed)
        assertEquals(SignInState.Starting, OpenCodeProvidersLogic.retry(SignInState.Failed("x")))
        assertEquals(SignInState.Connected("y"), OpenCodeProvidersLogic.retry(SignInState.Connected("y")))
    }
}