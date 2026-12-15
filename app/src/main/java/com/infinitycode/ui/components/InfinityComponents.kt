package com.infinitycode.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Help
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.infinitycode.R
import com.infinitycode.model.LogEntry
import com.infinitycode.model.StageStatus
import com.infinitycode.ui.theme.CreamBase
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.GlassWhite
import com.infinitycode.ui.theme.InfinityBrandGradient
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfinityPurple
import com.infinitycode.ui.theme.InfoBlue
import com.infinitycode.ui.theme.JetBrainsMonoFamily
import com.infinitycode.ui.theme.LavenderGlow
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.PeachGlow
import com.infinitycode.ui.theme.PlayfairDisplayFamily
import com.infinitycode.ui.theme.SkyBlueGlow
import com.infinitycode.ui.theme.SlateSecondary
import com.infinitycode.ui.theme.SubtleBorder
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.TerminalErrorText
import com.infinitycode.ui.theme.TerminalSurface
import com.infinitycode.ui.theme.TerminalText
import com.infinitycode.ui.theme.WorkspaceDarkBg

/**
 * Soft atmospheric backdrop supporting both Light (warm pastel) and Dark (deep indigo slate) modes.
 */
@Composable
fun AtmosphericPastelBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val isDark = LocalInfinityDarkTheme.current
    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseGradient = if (isDark) {
                listOf(WorkspaceDarkBg, Color(0xFF15172A), Color(0xFF0E1B2E))
            } else {
                listOf(CreamBase, Color(0xFFF3EEFF), Color(0xFFE7F3FF))
            }
            drawRect(brush = Brush.verticalGradient(colors = baseGradient))

            val topGlowColor = if (isDark) InfinityPurple.copy(alpha = 0.18f) else PeachGlow.copy(alpha = 0.72f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(topGlowColor, Color.Transparent),
                    center = Offset(size.width * 0.10f, size.height * 0.08f),
                    radius = size.width * 0.75f,
                ),
                center = Offset(size.width * 0.10f, size.height * 0.08f),
                radius = size.width * 0.75f,
            )

            val midGlowColor = if (isDark) InfinityIndigo.copy(alpha = 0.18f) else LavenderGlow.copy(alpha = 0.65f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(midGlowColor, Color.Transparent),
                    center = Offset(size.width * 0.18f, size.height * 0.56f),
                    radius = size.width * 0.70f,
                ),
                center = Offset(size.width * 0.18f, size.height * 0.56f),
                radius = size.width * 0.70f,
            )

            val rightGlowColor = if (isDark) InfinityCyan.copy(alpha = 0.15f) else SkyBlueGlow.copy(alpha = 0.85f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(rightGlowColor, Color.Transparent),
                    center = Offset(size.width * 0.92f, size.height * 0.34f),
                    radius = size.width * 0.78f,
                ),
                center = Offset(size.width * 0.92f, size.height * 0.34f),
                radius = size.width * 0.78f,
            )

            val bottomLeftColor = if (isDark) InfinityPurple.copy(alpha = 0.12f) else PeachGlow.copy(alpha = 0.50f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(bottomLeftColor, Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.92f),
                    radius = size.width * 0.55f,
                ),
                center = Offset(size.width * 0.12f, size.height * 0.92f),
                radius = size.width * 0.55f,
            )

            val bottomRightColor = if (isDark) InfinityIndigo.copy(alpha = 0.15f) else SkyBlueGlow.copy(alpha = 0.70f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(bottomRightColor, Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.90f),
                    radius = size.width * 0.60f,
                ),
                center = Offset(size.width * 0.88f, size.height * 0.90f),
                radius = size.width * 0.60f,
            )
        }
        content()
    }
}

@Composable
fun InfinityTopHeader(
    onBack: (() -> Unit)?,
    onHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalInfinityDarkTheme.current
    val pillBg = if (isDark) MaterialTheme.colorScheme.surface.copy(alpha = 0.88f) else GlassWhite
    val pillBorder = if (isDark) MaterialTheme.colorScheme.outline else SubtleBorder
    val titleColor = if (isDark) MaterialTheme.colorScheme.onBackground else DeepNavyInk
    val subtitleColor = if (isDark) MaterialTheme.colorScheme.onSurfaceVariant else SlateSecondary
    val infoTint = if (isDark) MaterialTheme.colorScheme.primary else InfoBlue

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (onBack != null) {
            Surface(
                onClick = onBack,
                shape = CircleShape,
                color = pillBg,
                border = BorderStroke(1.dp, pillBorder),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("top_back_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back_content_desc),
                        tint = titleColor,
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.size(48.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InfinityLogoMark(width = 36.dp, height = 20.dp)
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    fontFamily = PlayfairDisplayFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.app_tagline),
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                )
            }
        }

        Surface(
            onClick = onHelp,
            shape = RoundedCornerShape(50),
            color = pillBg,
            border = BorderStroke(1.dp, pillBorder),
            shadowElevation = 2.dp,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("top_help_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Help,
                    contentDescription = stringResource(R.string.help_button),
                    tint = infoTint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.help_button),
                    style = MaterialTheme.typography.labelMedium,
                    color = titleColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun InfinityGlassCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.extraLarge
    val cardBg = MaterialTheme.colorScheme.surfaceContainerLow
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val clickMod = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else Modifier

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = if (selected) 2.dp else 0.dp, shape = shape, clip = false)
            .clip(shape)
            .background(cardBg)
            .border(width = if (selected) 1.5.dp else 1.dp, color = borderColor, shape = shape)
            .then(clickMod)
            .padding(contentPadding),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun InfinityGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    testTagName: String = "primary_gradient_button",
) {
    val shape = RoundedCornerShape(50)
    val brush = if (enabled) {
        Brush.horizontalGradient(InfinityBrandGradient)
    } else {
        Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        )
    }
    val contentColor = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .shadow(elevation = if (enabled) 4.dp else 0.dp, shape = shape, clip = false)
            .clip(shape)
            .background(brush)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp)
            .testTag(testTagName),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = contentColor,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun InfinityInfoBanner(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
fun StageStatusIcon(status: StageStatus, modifier: Modifier = Modifier) {
    when (status) {
        StageStatus.DONE -> Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = "Complete",
            tint = SuccessGreen,
            modifier = modifier.size(24.dp),
        )
        StageStatus.RUNNING -> CircularProgressIndicator(
            strokeWidth = 2.6.dp,
            color = InfinityIndigo,
            modifier = modifier.size(22.dp),
        )
        StageStatus.FAILED -> Icon(
            imageVector = Icons.Rounded.Error,
            contentDescription = "Failed",
            tint = ErrorRed,
            modifier = modifier.size(24.dp),
        )
        StageStatus.PENDING -> Icon(
            imageVector = Icons.Rounded.Schedule,
            contentDescription = "Pending",
            tint = Color(0xFF94A3B8),
            modifier = modifier.size(22.dp),
        )
    }
}

@Composable
fun LiveLogConsole(
    logs: List<LogEntry>,
    modifier: Modifier = Modifier,
    maxHeightDp: Int = 200,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = TerminalSurface,
        border = BorderStroke(1.dp, Color(0xFF334155)),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = InfinityCyan,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Live Process Output (${logs.size} lines)",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFCBD5E1),
                )
            }
            if (logs.isEmpty()) {
                Text(
                    text = "Waiting for real process output…",
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxHeightDp.dp),
                    reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(logs.asReversed()) { entry ->
                        Text(
                            text = "[${entry.timestamp}] ${entry.tag}: ${entry.message}",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = if (entry.isError) TerminalErrorText else TerminalText,
                        )
                    }
                }
            }
        }
    }
}
