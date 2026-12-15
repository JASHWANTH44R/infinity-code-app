package com.infinitycode.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Infinity Code shape scale.
 *
 * The app keeps one coherent corner language: compact controls are gently rounded,
 * cards and sheets are clearly softer, and the largest surfaces use the fullest corners.
 * Component roles map to these tokens instead of inventing per-screen radii.
 */
val InfinityShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
