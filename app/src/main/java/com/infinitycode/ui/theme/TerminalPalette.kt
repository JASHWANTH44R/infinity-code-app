package com.infinitycode.ui.theme

import androidx.annotation.ColorInt
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Theme-owned colours for the embedded terminal.
 *
 * The terminal renderer only consumes this palette; screens never hard-code terminal colours.
 * ANSI entries are resolved by index so the emulator core stays independent from the theme.
 */
@Immutable
data class TerminalPalette(
    @ColorInt val background: Int,
    @ColorInt val foreground: Int,
    @ColorInt val surface: Int,
    @ColorInt val border: Int,
    @ColorInt val muted: Int,
    @ColorInt val accent: Int,
    @ColorInt val error: Int,
    @ColorInt val success: Int,
    @ColorInt val cursor: Int,
    @ColorInt val selection: Int,
    @ColorInt val ansi: List<Int>,
) {
    fun ansiColor(index: Int): Int = when {
        index in ansi.indices -> ansi[index]
        index >= 232 -> {
            val gray = 8 + (index - 232) * 10
            (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
        else -> {
            val n = (index - 16).coerceAtLeast(0)
            val r = (n / 36) * 51
            val g = ((n % 36) / 6) * 51
            val b = (n % 6) * 51
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

private fun Int.withAlpha(alpha: Int): Int = (this and 0x00FFFFFF) or (alpha shl 24)

val LightTerminalPalette = TerminalPalette(
    background = Color(0xFFF7F7F5).toArgb(),
    foreground = WorkspaceInkLight.toArgb(),
    surface = WorkspaceSurfaceLight.toArgb(),
    border = WorkspaceOutlineLight.toArgb(),
    muted = WorkspaceMutedLight.toArgb(),
    accent = InfinityBrandBlue.toArgb(),
    error = ErrorRed.toArgb(),
    success = SuccessGreen.toArgb(),
    cursor = InfinityBrandBlue.toArgb(),
    selection = InfinityBrandBlue.toArgb().withAlpha(0x4D),
    ansi = listOf(
        Color(0xFF24292F).toArgb(),
        Color(0xFFCF222E).toArgb(),
        Color(0xFF116329).toArgb(),
        Color(0xFF7A4D00).toArgb(),
        Color(0xFF0969DA).toArgb(),
        Color(0xFF8250DF).toArgb(),
        Color(0xFF1B7C83).toArgb(),
        Color(0xFF6E7781).toArgb(),
        Color(0xFF57606A).toArgb(),
        Color(0xFFA40E26).toArgb(),
        Color(0xFF1A7F37).toArgb(),
        Color(0xFF9A6700).toArgb(),
        Color(0xFF218BFF).toArgb(),
        Color(0xFFA475F9).toArgb(),
        Color(0xFF3192AA).toArgb(),
        Color(0xFF8C959F).toArgb(),
    ),
)

val DarkTerminalPalette = TerminalPalette(
    background = Color(0xFF0B0F17).toArgb(),
    foreground = WorkspaceInkDark.toArgb(),
    surface = WorkspaceSurfaceDark.toArgb(),
    border = WorkspaceOutlineDark.toArgb(),
    muted = WorkspaceMutedDark.toArgb(),
    accent = Color(0xFF60A5FA).toArgb(),
    error = Color(0xFFF87171).toArgb(),
    success = Color(0xFF4ADE80).toArgb(),
    cursor = Color(0xFF60A5FA).toArgb(),
    selection = Color(0xFF60A5FA).toArgb().withAlpha(0x4D),
    ansi = listOf(
        Color(0xFF3B4048).toArgb(),
        Color(0xFFE06C75).toArgb(),
        Color(0xFF98C379).toArgb(),
        Color(0xFFE5C07B).toArgb(),
        Color(0xFF61AFEF).toArgb(),
        Color(0xFFC678DD).toArgb(),
        Color(0xFF56B6C2).toArgb(),
        Color(0xFFD7DAE0).toArgb(),
        Color(0xFF5C6370).toArgb(),
        Color(0xFFFF7B86).toArgb(),
        Color(0xFFB5E890).toArgb(),
        Color(0xFFFFD88A).toArgb(),
        Color(0xFF7CC4FF).toArgb(),
        Color(0xFFDC94FF).toArgb(),
        Color(0xFF6AD5E2).toArgb(),
        Color(0xFFFFFFFF).toArgb(),
    ),
)

val LocalTerminalPalette = staticCompositionLocalOf { LightTerminalPalette }
