package com.infinitycode.ui.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Shared motion tokens and composable primitives for Infinity Code:
 * - **Skeleton handoff** ([SkeletonHandoff], [SkeletonShimmerBlock], [SkeletonCardPlaceholder])
 * - **Shared element transition** ([LocalSharedTransitionScope], [LocalAnimatedVisibilityScope],
 *   [infinitySharedElement], [infinitySharedBounds])
 * - **Tab pill glide** ([tabPillSpring], [tabContentTransform], [tabSlideDirection])
 * - **Stack recede** ([stackEnter], [stackExitRecede], [stackPopEnter], [stackPopExit])
 */
object InfinityMotion {
    const val PUSH_DURATION_MS = 320
    const val POP_DURATION_MS = 280
    const val TAB_DURATION_MS = 240
    const val SKELETON_HANDOFF_MS = 260
    const val SHIMMER_CYCLE_MS = 1150

    const val RECEDE_SCALE = 0.94f
    const val RECEDE_OFFSET_FRACTION = 0.08f
    const val RECEDE_ALPHA = 0.72f
    const val TAB_PILL_STIFFNESS = 460f
    const val TAB_PILL_DAMPING = 0.82f

    val EmphasizedDecel = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedAccel = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun tabPillSpring() = spring<Dp>(
        dampingRatio = TAB_PILL_DAMPING,
        stiffness = TAB_PILL_STIFFNESS,
    )

    fun iconScaleSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = 520f,
    )

    /** +1 when sliding toward a later tab, -1 toward an earlier tab, 0 when unchanged. */
    fun tabSlideDirection(fromIndex: Int, toIndex: Int): Int = when {
        toIndex > fromIndex -> 1
        toIndex < fromIndex -> -1
        else -> 0
    }

    /** Incoming route slides smoothly from the trailing edge. */
    fun stackEnter(): EnterTransition =
        slideInHorizontally(
            animationSpec = tween(PUSH_DURATION_MS, easing = EmphasizedDecel),
            initialOffsetX = { fullWidth -> fullWidth },
        ) + fadeIn(
            animationSpec = tween(PUSH_DURATION_MS / 2, easing = FastOutSlowInEasing),
            initialAlpha = 0.88f,
        )

    /** Underlying route recedes slightly left, scales down, and dims to convey stack depth. */
    fun stackExitRecede(): ExitTransition =
        slideOutHorizontally(
            animationSpec = tween(PUSH_DURATION_MS, easing = EmphasizedDecel),
            targetOffsetX = { fullWidth -> -(fullWidth * RECEDE_OFFSET_FRACTION).toInt() },
        ) + scaleOut(
            animationSpec = tween(PUSH_DURATION_MS, easing = EmphasizedDecel),
            targetScale = RECEDE_SCALE,
            transformOrigin = TransformOrigin.Center,
        ) + fadeOut(
            animationSpec = tween(PUSH_DURATION_MS, easing = EmphasizedDecel),
            targetAlpha = RECEDE_ALPHA,
        )

    /** Underlying route rises back forward when the top screen pops. */
    fun stackPopEnter(): EnterTransition =
        slideInHorizontally(
            animationSpec = tween(POP_DURATION_MS, easing = EmphasizedDecel),
            initialOffsetX = { fullWidth -> -(fullWidth * RECEDE_OFFSET_FRACTION).toInt() },
        ) + scaleIn(
            animationSpec = tween(POP_DURATION_MS, easing = EmphasizedDecel),
            initialScale = RECEDE_SCALE,
            transformOrigin = TransformOrigin.Center,
        ) + fadeIn(
            animationSpec = tween(POP_DURATION_MS, easing = EmphasizedDecel),
            initialAlpha = RECEDE_ALPHA,
        )

    /** Popped route slides smoothly off the trailing edge. */
    fun stackPopExit(): ExitTransition =
        slideOutHorizontally(
            animationSpec = tween(POP_DURATION_MS, easing = EmphasizedAccel),
            targetOffsetX = { fullWidth -> fullWidth },
        ) + fadeOut(
            animationSpec = tween(POP_DURATION_MS, easing = EmphasizedAccel),
            targetAlpha = 0.88f,
        )

    /** Directional slide + crossfade transform for workspace tab switching. */
    fun tabContentTransform(fromIndex: Int, toIndex: Int): ContentTransform {
        val dir = tabSlideDirection(fromIndex, toIndex)
        val slideOffsetSpec = tween<IntOffset>(TAB_DURATION_MS, easing = EmphasizedDecel)
        val enter = slideInHorizontally(
            animationSpec = slideOffsetSpec,
            initialOffsetX = { width -> (width * 0.08f * dir).toInt() },
        ) + fadeIn(
            animationSpec = tween(TAB_DURATION_MS, easing = FastOutSlowInEasing),
        ) + scaleIn(
            animationSpec = tween(TAB_DURATION_MS, easing = EmphasizedDecel),
            initialScale = 0.985f,
        )
        val exit = slideOutHorizontally(
            animationSpec = slideOffsetSpec,
            targetOffsetX = { width -> -(width * 0.06f * dir).toInt() },
        ) + fadeOut(
            animationSpec = tween(TAB_DURATION_MS / 2, easing = EmphasizedAccel),
        )
        return enter togetherWith exit
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

val LocalAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Applies a shared-element morph when both [LocalSharedTransitionScope] and
 * [LocalAnimatedVisibilityScope] are present; otherwise safely returns `this`.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
fun Modifier.infinitySharedElement(key: String): Modifier = composed {
    val sharedScope = LocalSharedTransitionScope.current
    val visibilityScope = LocalAnimatedVisibilityScope.current
    if (sharedScope != null && visibilityScope != null) {
        with(sharedScope) {
            this@composed.sharedElement(
                sharedContentState = rememberSharedContentState(key = key),
                animatedVisibilityScope = visibilityScope,
                boundsTransform = { _, _ ->
                    spring(
                        dampingRatio = 0.86f,
                        stiffness = 380f,
                    )
                },
            )
        }
    } else {
        this
    }
}

/**
 * Applies a shared-bounds container morph when both scopes are present; otherwise returns `this`.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
fun Modifier.infinitySharedBounds(key: String): Modifier = composed {
    val sharedScope = LocalSharedTransitionScope.current
    val visibilityScope = LocalAnimatedVisibilityScope.current
    if (sharedScope != null && visibilityScope != null) {
        with(sharedScope) {
            this@composed.sharedBounds(
                sharedContentState = rememberSharedContentState(key = key),
                animatedVisibilityScope = visibilityScope,
                enter = fadeIn(tween(InfinityMotion.TAB_DURATION_MS)),
                exit = fadeOut(tween(InfinityMotion.TAB_DURATION_MS / 2)),
            )
        }
    } else {
        this
    }
}

@Composable
fun infinitySharedElementModifier(key: String): Modifier =
    Modifier.infinitySharedElement(key)

@Composable
fun infinitySharedBoundsModifier(key: String): Modifier =
    Modifier.infinitySharedBounds(key)

/**
 * Animated shimmer brush for skeleton placeholders, derived from active Material 3 surface tokens.
 */
@Composable
fun rememberSkeletonShimmerBrush(
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    highlightColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
): Brush {
    val transition = rememberInfiniteTransition(label = "infinity_skeleton_shimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = InfinityMotion.SHIMMER_CYCLE_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "skeleton_sweep",
    )
    val startX = -320f + progress * 960f
    return Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(startX, 0f),
        end = Offset(startX + 320f, 120f),
    )
}

@Composable
fun SkeletonShimmerBlock(
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
    shape: Shape = RoundedCornerShape(8.dp),
) {
    val brush = rememberSkeletonShimmerBrush()
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(brush),
    )
}

/**
 * Multi-line shimmering card skeleton used inside [SkeletonHandoff].
 */
@Composable
fun SkeletonCardPlaceholder(
    lines: Int = 3,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (i in 0 until lines) {
            val fraction = when {
                i == 0 -> 0.45f
                i == lines - 1 -> 0.72f
                else -> 0.94f
            }
            SkeletonShimmerBlock(
                modifier = Modifier.fillMaxWidth(fraction),
                height = if (i == 0) 16.dp else 12.dp,
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

/**
 * Smooth **Skeleton Handoff**: keeps the shimmering placeholder until [loading] becomes false,
 * then crossfades with a subtle settle scale into the live [content].
 */
@Composable
fun SkeletonHandoff(
    loading: Boolean,
    modifier: Modifier = Modifier,
    skeleton: @Composable () -> Unit = { SkeletonCardPlaceholder() },
    content: @Composable () -> Unit,
) {
    AnimatedContent(
        targetState = loading,
        transitionSpec = {
            (
                fadeIn(tween(InfinityMotion.SKELETON_HANDOFF_MS, easing = InfinityMotion.EmphasizedDecel)) +
                    scaleIn(
                        animationSpec = tween(InfinityMotion.SKELETON_HANDOFF_MS, easing = InfinityMotion.EmphasizedDecel),
                        initialScale = 0.985f,
                    )
                ) togetherWith fadeOut(tween(InfinityMotion.SKELETON_HANDOFF_MS / 2, easing = InfinityMotion.EmphasizedAccel))
        },
        label = "skeleton_handoff",
        modifier = modifier,
    ) { isLoading ->
        if (isLoading) {
            skeleton()
        } else {
            content()
        }
    }
}
