package com.infinitycode.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import com.infinitycode.model.AppThemeMode

private object NoOpHapticFeedback : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

const val MAX_APP_FONT_SCALE = 1.15f

val LocalInfinityDarkTheme = staticCompositionLocalOf { false }

private val InfinityLightColorScheme = lightColorScheme(
    primary = InfinityBrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE8FF),
    onPrimaryContainer = Color(0xFF0B1C3D),
    secondary = ComposerSendTerracotta,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFBE3D9),
    onSecondaryContainer = Color(0xFF4A1808),
    tertiary = Color(0xFF7C3AED),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEFE2FF),
    onTertiaryContainer = Color(0xFF2E1065),
    error = ErrorRed,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = WorkspaceCreamBg,
    onBackground = WorkspaceInkLight,
    surface = WorkspaceSurfaceLight,
    onSurface = WorkspaceInkLight,
    surfaceVariant = WorkspaceSurfaceAltLight,
    onSurfaceVariant = WorkspaceMutedLight,
    surfaceTint = InfinityBrandBlue,
    inverseSurface = Color(0xFF2E3036),
    inverseOnSurface = Color(0xFFF4F1EA),
    inversePrimary = Color(0xFFA9C3FF),
    surfaceDim = WorkspaceSurfaceDimLight,
    surfaceBright = WorkspaceSurfaceBrightLight,
    surfaceContainerLowest = WorkspaceContainerLowestLight,
    surfaceContainerLow = WorkspaceContainerLowLight,
    surfaceContainer = WorkspaceContainerLight,
    surfaceContainerHigh = WorkspaceContainerHighLight,
    surfaceContainerHighest = WorkspaceContainerHighestLight,
    outline = WorkspaceOutlineLight,
    outlineVariant = WorkspaceOutlineVariantLight,
    scrim = Color.Black,
)

private val InfinityDarkColorScheme = darkColorScheme(
    primary = Color(0xFFA9C3FF),
    onPrimary = Color(0xFF0A2A66),
    primaryContainer = Color(0xFF1B3E77),
    onPrimaryContainer = Color(0xFFD8E2FF),
    secondary = ComposerSendTerracottaDark,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF4A2114),
    onSecondaryContainer = Color(0xFFFFD9CC),
    tertiary = Color(0xFFD3B8FF),
    onTertiary = Color(0xFF3B1A6B),
    tertiaryContainer = Color(0xFF4A2A7A),
    onTertiaryContainer = Color(0xFFEDDCFF),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF3F1517),
    onErrorContainer = Color(0xFFFECACA),
    background = WorkspaceDarkBg,
    onBackground = WorkspaceInkDark,
    surface = WorkspaceSurfaceDark,
    onSurface = WorkspaceInkDark,
    surfaceVariant = WorkspaceSurfaceAltDark,
    onSurfaceVariant = WorkspaceMutedDark,
    surfaceTint = Color(0xFFA9C3FF),
    inverseSurface = WorkspaceInkDark,
    inverseOnSurface = Color(0xFF2E3036),
    inversePrimary = InfinityBrandBlue,
    surfaceDim = WorkspaceSurfaceDimDark,
    surfaceBright = WorkspaceSurfaceBrightDark,
    surfaceContainerLowest = WorkspaceContainerLowestDark,
    surfaceContainerLow = WorkspaceContainerLowDark,
    surfaceContainer = WorkspaceContainerDark,
    surfaceContainerHigh = WorkspaceContainerHighDark,
    surfaceContainerHighest = WorkspaceContainerHighestDark,
    outline = WorkspaceOutlineDark,
    outlineVariant = WorkspaceOutlineVariantDark,
    scrim = Color.Black,
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun InfinityCodeTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    val colorScheme = if (useDark) InfinityDarkColorScheme else InfinityLightColorScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity()
            val window = activity?.window
            if (window != null) {
                runCatching {
                    window.decorView.setBackgroundColor(colorScheme.background.toArgb())
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !useDark
                    controller.isAppearanceLightNavigationBars = !useDark
                }
            }
            if (activity is ComponentActivity) {
                runCatching {
                    val transparent = Color.Transparent.toArgb()
                    val darkScrim = Color(0x80111216).toArgb()
                    val lightScrim = Color(0xE6FFFFFF).toArgb()
                    activity.enableEdgeToEdge(
                        statusBarStyle = if (useDark) {
                            SystemBarStyle.dark(transparent)
                        } else {
                            SystemBarStyle.light(transparent, transparent)
                        },
                        navigationBarStyle = if (useDark) {
                            SystemBarStyle.dark(darkScrim)
                        } else {
                            SystemBarStyle.light(transparent, lightScrim)
                        },
                    )
                }
            }
        }
    }

    val currentDensity = LocalDensity.current
    val currentHaptics = LocalHapticFeedback.current
    val effectiveHaptics = if (hapticsEnabled) currentHaptics else NoOpHapticFeedback
    val cappedDensity = Density(
        density = currentDensity.density,
        fontScale = currentDensity.fontScale.coerceAtMost(MAX_APP_FONT_SCALE),
    )
    CompositionLocalProvider(
        LocalDensity provides cappedDensity,
        LocalInfinityDarkTheme provides useDark,
        LocalHapticFeedback provides effectiveHaptics,
        LocalTerminalPalette provides if (useDark) DarkTerminalPalette else LightTerminalPalette,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = InfinityTypography,
            shapes = InfinityShapes,
            content = content,
        )
    }
}
