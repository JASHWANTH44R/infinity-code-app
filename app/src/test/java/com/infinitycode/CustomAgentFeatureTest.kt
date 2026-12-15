package com.infinitycode

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.CustomAgentScopeMode
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ChatViewModel
import java.io.File
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CustomAgentFeatureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempRoot: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = File(System.getProperty("java.io.tmpdir"), "ic_custom_agent_${System.nanoTime()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun customAgentPersistenceAndOpenCodeMarkdownSyncWorkEndToEnd() = runTest {
        val prefs = InstallPreferencesRepository(context)
        val first = CustomAgentConfig(
            name = "Kotlin Reviewer",
            description = "Strict Kotlin checks",
            systemPrompt = "Review Kotlin code for coroutine leaks and null safety.",
            scopeMode = CustomAgentScopeMode.PRIMARY,
            modelOverride = "opencode/big-pickle",
        )
        val duplicateSlug = CustomAgentConfig(
            name = "Kotlin@Reviewer!",
            systemPrompt = "Second specialist agent",
            scopeMode = CustomAgentScopeMode.SUBAGENT,
        )

        val savedOnce = prefs.saveCustomAgent(first)
        assertEquals(1, savedOnce.size)
        val savedTwice = prefs.saveCustomAgent(duplicateSlug)
        assertEquals(2, savedTwice.size)
        assertEquals("kotlin-reviewer", savedTwice[0].slug)
        assertEquals("kotlin-reviewer-2", savedTwice[1].slug)

        prefs.setSelectedCustomAgentId(savedTwice[0].id)
        val snap = prefs.getSnapshot()
        assertEquals(2, snap.customAgents.size)
        assertEquals(savedTwice[0].id, snap.selectedCustomAgentId)

        // Sync to opencode.json & managed Markdown files in root/.config/opencode/agents/
        val client = OpenCodeClient()
        val configFile = client.writeOpenCodeConfig(
            rootfsDir = tempRoot,
            providers = emptyList(),
            customAgents = snap.customAgents,
        ).getOrThrow()

        val rootJson = JSONObject(configFile.readText())
        val agentsObj = rootJson.getJSONObject("agents")
        assertTrue(agentsObj.has("kotlin-reviewer"))
        assertTrue(agentsObj.has("kotlin-reviewer-2"))
        assertEquals(
            "Review Kotlin code for coroutine leaks and null safety.",
            agentsObj.getJSONObject("kotlin-reviewer").getString("system"),
        )

        val mdFile1 = File(tempRoot, "root/.config/opencode/agents/kotlin-reviewer.md")
        assertTrue(mdFile1.exists())
        val mdText = mdFile1.readText()
        assertTrue(mdText.contains("mode: primary"))
        assertTrue(mdText.contains("model: \"opencode/big-pickle\""))
        assertTrue(mdText.contains("Review Kotlin code for coroutine leaks and null safety."))

        // Non-managed user Markdown file must stay untouched when managed custom agents are deleted
        val externalUserMd = File(tempRoot, "root/.config/opencode/agents/user-handcrafted.md").apply {
            writeText("---\nmode: subagent\n---\nKeep me")
        }

        val afterDelete = prefs.deleteCustomAgent(savedTwice[0].id)
        assertEquals(1, afterDelete.size)
        assertEquals("", prefs.getSnapshot().selectedCustomAgentId)

        client.writeOpenCodeConfig(tempRoot, emptyList(), customAgents = afterDelete).getOrThrow()
        assertFalse(mdFile1.exists())
        assertTrue(File(tempRoot, "root/.config/opencode/agents/kotlin-reviewer-2.md").exists())
        assertTrue("External user-created .md must never be deleted", externalUserMd.exists())

        // Verify prompt directive formatting includes custom agent instructions
        val formatted = ChatViewModel.buildPromptWithModeAndPermissions(
            prompt = "Inspect MainActivity.kt",
            mode = ChatAgentMode.AGENT,
            policy = ChatPermissionPolicy.READ_ONLY,
            customAgent = first,
        )
        assertTrue(formatted.contains("Custom Agent: Kotlin Reviewer"))
        assertTrue(formatted.contains("Review Kotlin code for coroutine leaks and null safety."))
        assertTrue(formatted.contains("Read-only"))
        assertTrue(formatted.endsWith("Inspect MainActivity.kt"))
    }

    @Test
    fun homeComposerSheetAllowsCreatingSelectingAndDisplayingCustomAgentChip() {
        var customAgents by mutableStateOf<List<CustomAgentConfig>>(emptyList())
        var selectedCustomAgentId by mutableStateOf<String?>(null)

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        linuxInstalled = true,
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServiceRunning = true,
                        isServerAlive = true,
                        lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    ),
                    chatState = ChatScreenUiState(
                        customAgents = customAgents,
                        selectedCustomAgentId = selectedCustomAgentId,
                        activeModelDisplayLabel = "Free model",
                        activeModelIsFree = true,
                    ),
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                    onSelectCustomAgent = { selectedCustomAgentId = it },
                    onSaveCustomAgent = { saved ->
                        customAgents = customAgents.filterNot { it.id == saved.id } + saved
                        selectedCustomAgentId = saved.id
                    },
                    onDeleteCustomAgent = { id ->
                        customAgents = customAgents.filterNot { it.id == id }
                        if (selectedCustomAgentId == id) selectedCustomAgentId = null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Open (+) sheet -> expand Mode -> tap Add Agent
        composeRule.onNodeWithTag("composer_attach_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("attach_sheet_mode_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("attach_sheet_add_custom_agent_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Fill out Custom Agent dialog and create
        composeRule.onNodeWithTag("custom_agent_editor_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_agent_name_input").performTextInput("Security Auditor")
        composeRule.onNodeWithTag("custom_agent_prompt_input").performTextInput("Audit code for injection and hardcoded secrets.")
        composeRule.onNodeWithTag("custom_agent_save_button").performClick()
        composeRule.waitForIdle()

        // Active custom agent chip now appears above composer!
        assertEquals(1, customAgents.size)
        assertEquals("Security Auditor", customAgents.first().name)
        composeRule.onNodeWithTag("composer_active_custom_agent_chip").assertIsDisplayed()
    }

    @Test
    fun bundledCodeProAgentAndMarkdownImportWorkEndToEnd() = runTest {
        val codePro = BundledOpenCodeAgents.loadCodeProAgent(context)
        assertNotNull("Bundled CODE PRO agent must load from assets", codePro)
        assertEquals("Code Pro", codePro!!.name)
        assertEquals("code-pro", codePro.slug)
        assertTrue(codePro.systemPrompt.contains("# Assistant Operating Specification"))

        val prefs = InstallPreferencesRepository(context)
        val seeded = prefs.ensureBundledAgentsSeeded()
        assertTrue(seeded.any { it.slug == "code-pro" })

        // User-deleted Code Pro must stay deleted across subsequent ensureBundledAgentsSeeded calls
        val afterDelete = prefs.deleteCustomAgent(codePro.id)
        assertFalse(afterDelete.any { it.slug == "code-pro" })
        val afterReseedCheck = prefs.ensureBundledAgentsSeeded()
        assertFalse(afterReseedCheck.any { it.slug == "code-pro" })

        // Parse plain Markdown (CODE PRO.md style) and YAML-frontmatter Markdown
        val plainParsed = BundledOpenCodeAgents.parseOpenCodeAgentMarkdown(
            rawMarkdown = codePro.systemPrompt,
            fallbackName = "CODE PRO.md",
        )
        assertNotNull(plainParsed)
        assertEquals("CODE PRO", plainParsed!!.name)
        assertEquals("code-pro", plainParsed.slug)
        assertEquals(CustomAgentScopeMode.PRIMARY, plainParsed.scopeMode)

        val frontmatterParsed = BundledOpenCodeAgents.parseOpenCodeAgentMarkdown(
            rawMarkdown = """
                ---
                name: "Rust Auditor"
                description: "Memory safety specialist"
                mode: subagent
                model: "anthropic/claude-sonnet-4"
                ---

                Audit unsafe blocks strictly.
            """.trimIndent(),
            fallbackName = "fallback.md",
        )
        assertNotNull(frontmatterParsed)
        assertEquals("Rust Auditor", frontmatterParsed!!.name)
        assertEquals("rust-auditor", frontmatterParsed.slug)
        assertEquals("Memory safety specialist", frontmatterParsed.description)
        assertEquals(CustomAgentScopeMode.SUBAGENT, frontmatterParsed.scopeMode)
        assertEquals("anthropic/claude-sonnet-4", frontmatterParsed.modelOverride)
        assertEquals("Audit unsafe blocks strictly.", frontmatterParsed.systemPrompt)

        // Sync Code Pro into OpenCode config and agents/code-pro.md
        val client = OpenCodeClient()
        val configFile = client.writeOpenCodeConfig(
            rootfsDir = tempRoot,
            providers = emptyList(),
            customAgents = listOf(codePro),
        ).getOrThrow()
        val rootJson = JSONObject(configFile.readText())
        assertTrue(rootJson.getJSONObject("agents").has("code-pro"))
        val mdFile = File(tempRoot, "root/.config/opencode/agents/code-pro.md")
        assertTrue(mdFile.exists())
        assertTrue(mdFile.readText().contains("# Assistant Operating Specification"))
    }

    @Test
    fun compactHomeComposerMaintains48dpTargetsAndBottomRowAgentChipAtLargeFontScale() {
        val codePro = CustomAgentConfig(
            id = "bundled_code_pro",
            name = "Code Pro",
            slug = "code-pro",
            systemPrompt = "Act as Code Pro.",
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f)) {
                InfinityCodeTheme {
                    HomeChatScreen(
                        persistedState = PersistedInstallState(
                            linuxInstalled = true,
                            openCodeInstalled = true,
                        ),
                        runtimeHealth = RuntimeHealthState(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                        ),
                        chatState = ChatScreenUiState(
                            customAgents = listOf(codePro),
                            selectedCustomAgentId = codePro.id,
                            activeModelDisplayLabel = "Free model",
                            activeModelIsFree = true,
                        ),
                        providers = emptyList(),
                        onComposerChange = {},
                        onVoiceResult = {},
                        onAttachFile = {},
                        onRemoveAttachment = {},
                        onSetProjectTag = {},
                        onSelectProvider = {},
                        onOpenProviderSetup = {},
                        onStartOpenCodeServer = {},
                        onSend = {},
                        onStop = {},
                        onRetry = {},
                        onRegenerate = {},
                        onContinueInNewSession = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_text_input").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_attach_button").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_provider_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_active_custom_agent_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Agent: Code Pro").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_send_button").assertIsDisplayed()

        // Interactive touch targets must all remain >= 48.dp
        listOf(
            "composer_attach_button",
            "composer_provider_selector",
            "composer_active_custom_agent_chip",
            "composer_send_button",
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag).getBoundsInRoot()
            assertTrue("$tag width (${bounds.width}) must be >= 48.dp", bounds.width >= 47.9.dp)
            assertTrue("$tag height (${bounds.height}) must be >= 48.dp", bounds.height >= 47.9.dp)
        }

        // Model selector stays permanently in the bottom row below the text input;
        // custom agent chip sits cleanly in the scrolling context row above without shifting or overlapping the model chip.
        val inputBounds = composeRule.onNodeWithTag("composer_text_input").getBoundsInRoot()
        val modelBounds = composeRule.onNodeWithTag("composer_provider_selector").getBoundsInRoot()
        val agentBounds = composeRule.onNodeWithTag("composer_active_custom_agent_chip").getBoundsInRoot()
        assertTrue(
            "Model selector top (${modelBounds.top}) should stay below input bottom (${inputBounds.bottom})",
            modelBounds.top >= inputBounds.bottom,
        )
        assertTrue(
            "Model selector and agent chip must not overlap",
            agentBounds.bottom <= modelBounds.top + 0.5.dp || agentBounds.left >= modelBounds.right - 0.5.dp,
        )
    }
}
