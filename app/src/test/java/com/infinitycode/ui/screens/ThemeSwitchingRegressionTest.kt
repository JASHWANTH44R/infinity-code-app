package com.infinitycode.ui.screens

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.model.AppThemeMode
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.WorkspaceInkDark
import com.infinitycode.ui.theme.WorkspaceInkLight
import com.infinitycode.ui.theme.WorkspaceSurfaceAltDark
import com.infinitycode.ui.theme.WorkspaceSurfaceAltLight
import com.infinitycode.viewmodel.EditorUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeSwitchingRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun themeSwitchUpdatesSurfaceVariantOnSurfaceAndLocalContentColor() {
        var mode by mutableStateOf(AppThemeMode.LIGHT)
        var capturedDark = false
        var capturedSurfaceVariant = Color.Unspecified
        var capturedOnSurface = Color.Unspecified
        var capturedContentColor = Color.Unspecified

        composeRule.setContent {
            InfinityCodeTheme(themeMode = mode) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    capturedDark = LocalInfinityDarkTheme.current
                    capturedSurfaceVariant = MaterialTheme.colorScheme.surfaceVariant
                    capturedOnSurface = MaterialTheme.colorScheme.onSurface
                    capturedContentColor = LocalContentColor.current
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(false, capturedDark)
        assertEquals(WorkspaceSurfaceAltLight, capturedSurfaceVariant)
        assertEquals(WorkspaceInkLight, capturedOnSurface)
        assertEquals(WorkspaceInkLight, capturedContentColor)

        composeRule.runOnIdle { mode = AppThemeMode.DARK }
        composeRule.waitForIdle()
        assertEquals(true, capturedDark)
        assertEquals(WorkspaceSurfaceAltDark, capturedSurfaceVariant)
        assertEquals(WorkspaceInkDark, capturedOnSurface)
        assertEquals(WorkspaceInkDark, capturedContentColor)
        assertNotEquals(Color.Black, capturedContentColor)
    }

    @Test
    fun chatMessageBubbleStaysMountedAndTracksLiveThemeSwitch() {
        var mode by mutableStateOf(AppThemeMode.LIGHT)
        val userMsg = ChatMessageEntity(
            id = "u1",
            chatLocalId = "c1",
            role = "user",
            content = "Hi",
            createdAtMs = 1_700_000_000_000L,
        )
        var bubbleObservedDark = false
        composeRule.setContent {
            InfinityCodeTheme(themeMode = mode) {
                bubbleObservedDark = LocalInfinityDarkTheme.current
                ChatMessageBubble(
                    message = userMsg,
                    showRegenerate = true,
                    isDark = bubbleObservedDark,
                )
            }
        }

        composeRule.onNodeWithTag("user_message_bubble_u1").assertIsDisplayed()
        assertEquals(false, bubbleObservedDark)

        composeRule.runOnIdle { mode = AppThemeMode.DARK }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("user_message_bubble_u1").assertIsDisplayed()
        assertEquals(true, bubbleObservedDark)
    }

    @Test
    fun ideEditorScreenRendersTopBarControlsInDarkMode() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                IdeEditorScreen(
                    state = EditorUiState(),
                    onBack = {},
                    onOpenFiles = {},
                    onSelectTab = {},
                    onCloseTab = {},
                    onContentEdited = { _, _ -> },
                    onSave = {},
                    onCheckExternalChanges = {},
                    onInspectExternalDiff = {},
                    onReloadFromDisk = {},
                    onKeepLocalEdits = {},
                    onForceLoadLargeFile = {},
                    onRunAiAction = {},
                    onCancelAiAction = {},
                    onApplyDiff = {},
                    onRejectDiff = {},
                    onDismissExplanation = {},
                    onSetTheme = {},
                    onAdjustFontSize = {},
                    onToggleLineNumbers = {},
                    onToggleSearchBar = {},
                    onSearchQueryChange = {},
                    onReplaceQueryChange = {},
                    onToggleCaseSensitive = {},
                    onToggleRegex = {},
                    onDismissBanner = {},
                )
            }
        }

        composeRule.onNodeWithTag("ide_editor_back").assertIsDisplayed()
        composeRule.onNodeWithTag("ide_editor_sidebar").assertIsDisplayed()
        composeRule.onNodeWithTag("ide_editor_more").assertIsDisplayed()
    }
}
