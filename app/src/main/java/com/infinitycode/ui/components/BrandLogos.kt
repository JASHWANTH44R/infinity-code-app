package com.infinitycode.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.infinitycode.ui.theme.AlpineBlueBright
import com.infinitycode.ui.theme.AlpineBlueDark
import com.infinitycode.ui.theme.AndroidGreen
import com.infinitycode.ui.theme.DeepNavyInk
import com.infinitycode.ui.theme.InfinityCyan
import com.infinitycode.ui.theme.InfinityIndigo
import com.infinitycode.ui.theme.InfinityPurple
import com.infinitycode.ui.theme.UbuntuOrange
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Glowing purple-to-indigo-to-cyan Infinity Code mark drawn cleanly in Jetpack Compose.
 */
@Composable
fun InfinityLogoMark(
    modifier: Modifier = Modifier,
    width: Dp = 84.dp,
    height: Dp = 44.dp,
) {
    Canvas(modifier = modifier.size(width = width, height = height)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val leftCx = w * 0.28f
        val rightCx = w * 0.72f
        val rx = w * 0.22f
        val ry = h * 0.34f
        val strokeW = h * 0.21f

        val path = Path().apply {
            moveTo(w * 0.50f, cy)
            cubicTo(w * 0.60f, cy - ry * 1.45f, rightCx + rx * 1.15f, cy - ry * 1.35f, rightCx + rx, cy)
            cubicTo(rightCx + rx * 1.15f, cy + ry * 1.35f, w * 0.60f, cy + ry * 1.45f, w * 0.50f, cy)
            cubicTo(w * 0.40f, cy - ry * 1.45f, leftCx - rx * 1.15f, cy - ry * 1.35f, leftCx - rx, cy)
            cubicTo(leftCx - rx * 1.15f, cy + ry * 1.35f, w * 0.40f, cy + ry * 1.45f, w * 0.50f, cy)
        }

        // Soft outer luminous halo
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                listOf(
                    InfinityPurple.copy(alpha = 0.26f),
                    InfinityIndigo.copy(alpha = 0.22f),
                    InfinityCyan.copy(alpha = 0.28f),
                )
            ),
            style = Stroke(width = strokeW * 1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Core vibrant gradient stroke
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(listOf(InfinityPurple, InfinityIndigo, InfinityCyan)),
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Subtle specular sheen
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                listOf(
                    Color.White.copy(alpha = 0.42f),
                    Color.White.copy(alpha = 0.10f),
                    Color.White.copy(alpha = 0.46f),
                )
            ),
            style = Stroke(width = strokeW * 0.24f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Official Ubuntu Circle of Friends badge in Ubuntu Orange (#E95420).
 */
@Composable
fun UbuntuLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val center = Offset(r, r)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFFF6D3A), UbuntuOrange),
                center = Offset(r * 0.7f, r * 0.65f),
                radius = r * 1.3f,
            ),
            radius = r,
            center = center,
        )

        val ringRadius = r * 0.48f
        val ringStroke = r * 0.14f
        // Broken ring (3 arcs leaving room for the 3 nodes at 180°, 60°, 300°)
        for (startAngle in listOf(-42f, 78f, 198f)) {
            drawArc(
                color = Color.White,
                startAngle = startAngle,
                sweepAngle = 84f,
                useCenter = false,
                topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                size = Size(ringRadius * 2f, ringRadius * 2f),
                style = Stroke(width = ringStroke, cap = StrokeCap.Round),
            )
        }

        // Three Circle-of-Friends nodes
        val nodeDist = r * 0.54f
        val nodeRadius = r * 0.125f
        for (deg in listOf(180.0, 60.0, 300.0)) {
            val rad = deg * PI / 180.0
            val pos = Offset(
                x = center.x + (nodeDist * cos(rad)).toFloat(),
                y = center.y + (nodeDist * sin(rad)).toFloat(),
            )
            drawCircle(color = UbuntuOrange, radius = nodeRadius * 1.38f, center = pos)
            drawCircle(color = Color.White, radius = nodeRadius, center = pos)
        }
    }
}

/**
 * Debian swirl badge (Debian red, #D70A53) with a simplified white spiral.
 */
@Composable
fun DebianLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val center = Offset(r, r)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFE8246B), Color(0xFFD70A53)),
                center = Offset(r * 0.72f, r * 0.68f),
                radius = r * 1.25f,
            ),
            radius = r,
            center = center,
        )
        // Simplified Debian swirl: a broken ring plus an inner hook.
        val ringRadius = r * 0.46f
        val ringStroke = r * 0.15f
        drawArc(
            color = Color.White,
            startAngle = 200f,
            sweepAngle = 250f,
            useCenter = false,
            topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
            size = Size(ringRadius * 2f, ringRadius * 2f),
            style = Stroke(width = ringStroke, cap = StrokeCap.Round),
        )
        drawArc(
            color = Color.White,
            startAngle = 20f,
            sweepAngle = 110f,
            useCenter = false,
            topLeft = Offset(center.x - ringRadius * 0.48f, center.y - ringRadius * 0.48f),
            size = Size(ringRadius * 0.96f, ringRadius * 0.96f),
            style = Stroke(width = ringStroke * 0.8f, cap = StrokeCap.Round),
        )
    }
}

/**
 * Official Alpine Linux geometric mountain emblem inside a blue rounded hexagon.
 */
@Composable
fun AlpineLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.48f

        val hex = Path().apply {
            for (i in 0 until 6) {
                val angle = (60.0 * i - 30.0) * PI / 180.0
                val x = cx + (r * cos(angle)).toFloat()
                val y = cy + (r * sin(angle)).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }

        drawPath(
            path = hex,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF0055FF), AlpineBlueBright, AlpineBlueDark),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )

        val peaks = Path().apply {
            moveTo(w * 0.21f, h * 0.67f)
            lineTo(w * 0.43f, h * 0.34f)
            lineTo(w * 0.64f, h * 0.67f)
            moveTo(w * 0.54f, h * 0.52f)
            lineTo(w * 0.66f, h * 0.39f)
            lineTo(w * 0.80f, h * 0.67f)
        }
        drawPath(
            path = peaks,
            color = Color.White,
            style = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * OpenCode geometric folded-ribbon emblem.
 */
@Composable
fun OpenCodeLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        val ribbon = Path().apply {
            moveTo(w * 0.14f, h * 0.70f)
            lineTo(w * 0.14f, h * 0.32f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.86f, h * 0.32f)
            lineTo(w * 0.86f, h * 0.72f)
            lineTo(w * 0.50f, h * 0.54f)
            lineTo(w * 0.14f, h * 0.70f)
        }

        drawPath(
            path = ribbon,
            brush = Brush.linearGradient(
                colors = listOf(InfinityPurple, InfinityIndigo, InfinityCyan),
                start = Offset(0f, h),
                end = Offset(w, 0f),
            ),
            style = Stroke(width = w * 0.16f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Friendly vector Linux Tux penguin mascot illustration (with optional mini laptop or thumbs-up badge).
 */
@Composable
fun TuxMascotIllustration(
    modifier: Modifier = Modifier,
    size: Dp = 88.dp,
    withLaptop: Boolean = false,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Soft shadow under Tux
        drawOval(
            color = InfinityIndigo.copy(alpha = 0.14f),
            topLeft = Offset(w * 0.14f, h * 0.82f),
            size = Size(w * 0.72f, h * 0.14f),
        )
        // Left & right golden feet
        drawOval(
            color = Color(0xFFFFB703),
            topLeft = Offset(w * 0.16f, h * 0.74f),
            size = Size(w * 0.27f, h * 0.15f),
        )
        drawOval(
            color = Color(0xFFFFB703),
            topLeft = Offset(w * 0.57f, h * 0.74f),
            size = Size(w * 0.27f, h * 0.15f),
        )
        // Black body
        drawOval(
            color = Color(0xFF141923),
            topLeft = Offset(w * 0.20f, h * 0.16f),
            size = Size(w * 0.60f, h * 0.68f),
        )
        // Head
        drawCircle(
            color = Color(0xFF141923),
            radius = w * 0.23f,
            center = Offset(w * 0.50f, h * 0.26f),
        )
        // White belly
        drawOval(
            color = Color(0xFFFDFEFF),
            topLeft = Offset(w * 0.30f, h * 0.39f),
            size = Size(w * 0.40f, h * 0.40f),
        )
        // Eyes
        drawCircle(Color.White, radius = w * 0.068f, center = Offset(w * 0.42f, h * 0.23f))
        drawCircle(Color.White, radius = w * 0.068f, center = Offset(w * 0.58f, h * 0.23f))
        drawCircle(DeepNavyInk, radius = w * 0.036f, center = Offset(w * 0.43f, h * 0.23f))
        drawCircle(DeepNavyInk, radius = w * 0.036f, center = Offset(w * 0.57f, h * 0.23f))
        // Beak
        val beak = Path().apply {
            moveTo(w * 0.39f, h * 0.30f)
            lineTo(w * 0.61f, h * 0.30f)
            lineTo(w * 0.50f, h * 0.40f)
            close()
        }
        drawPath(beak, color = Color(0xFFFFB703))

        if (withLaptop) {
            drawRoundRect(
                brush = Brush.linearGradient(listOf(Color(0xFF1E293B), Color(0xFF334155))),
                topLeft = Offset(w * 0.48f, h * 0.52f),
                size = Size(w * 0.44f, h * 0.30f),
                cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
            )
            // Tiny infinity glow on laptop lid
            drawCircle(
                color = InfinityCyan,
                radius = w * 0.045f,
                center = Offset(w * 0.74f, h * 0.67f),
                style = Stroke(width = w * 0.02f),
            )
            drawCircle(
                color = InfinityPurple,
                radius = w * 0.045f,
                center = Offset(w * 0.66f, h * 0.67f),
                style = Stroke(width = w * 0.02f),
            )
        }
    }
}

/**
 * Official Android Green (#3DDC84) Bugdroid robot coding illustration for Splash.
 */
@Composable
fun AndroidRobotIllustration(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Luminous platform rings
        drawOval(
            brush = Brush.horizontalGradient(
                listOf(InfinityPurple.copy(alpha = 0.25f), InfinityCyan.copy(alpha = 0.35f))
            ),
            topLeft = Offset(w * 0.08f, h * 0.72f),
            size = Size(w * 0.84f, h * 0.20f),
        )
        drawOval(
            color = InfinityCyan.copy(alpha = 0.55f),
            topLeft = Offset(w * 0.13f, h * 0.75f),
            size = Size(w * 0.74f, h * 0.14f),
            style = Stroke(width = w * 0.022f),
        )

        // Antennae
        drawLine(
            color = AndroidGreen,
            start = Offset(w * 0.33f, h * 0.27f),
            end = Offset(w * 0.25f, h * 0.14f),
            strokeWidth = w * 0.042f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = AndroidGreen,
            start = Offset(w * 0.55f, h * 0.27f),
            end = Offset(w * 0.63f, h * 0.14f),
            strokeWidth = w * 0.042f,
            cap = StrokeCap.Round,
        )
        // Dome head
        drawArc(
            color = AndroidGreen,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(w * 0.22f, h * 0.22f),
            size = Size(w * 0.44f, h * 0.38f),
        )
        // Eyes
        drawCircle(Color.White, radius = w * 0.032f, center = Offset(w * 0.35f, h * 0.33f))
        drawCircle(Color.White, radius = w * 0.032f, center = Offset(w * 0.53f, h * 0.33f))

        // Torso
        drawRoundRect(
            color = AndroidGreen,
            topLeft = Offset(w * 0.22f, h * 0.44f),
            size = Size(w * 0.44f, h * 0.33f),
            cornerRadius = CornerRadius(w * 0.07f, w * 0.07f),
        )
        // Left arm
        drawRoundRect(
            color = AndroidGreen,
            topLeft = Offset(w * 0.11f, h * 0.46f),
            size = Size(w * 0.09f, h * 0.25f),
            cornerRadius = CornerRadius(w * 0.045f, w * 0.045f),
        )
        // Mini laptop on right
        drawRoundRect(
            brush = Brush.linearGradient(listOf(Color(0xFF1E1B4B), Color(0xFF1E3A8A))),
            topLeft = Offset(w * 0.54f, h * 0.50f),
            size = Size(w * 0.35f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
        )
        drawCircle(
            color = InfinityPurple,
            radius = w * 0.036f,
            center = Offset(w * 0.68f, h * 0.63f),
            style = Stroke(width = w * 0.018f),
        )
        drawCircle(
            color = InfinityCyan,
            radius = w * 0.036f,
            center = Offset(w * 0.74f, h * 0.63f),
            style = Stroke(width = w * 0.018f),
        )
    }
}
