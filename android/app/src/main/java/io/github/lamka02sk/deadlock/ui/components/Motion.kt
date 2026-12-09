package io.github.lamka02sk.deadlock.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The app's motion: short and decelerating. Compose scales every duration by the system's animation
 * setting, so with animations turned off there all of this snaps.
 */
object Motion {
    const val Fast = 120
    const val Base = 220
    const val Slow = 300

    /** Arrives fast and settles: for what comes in, and for a state that changes in place. */
    val Out = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Leaves without lingering. */
    val In = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun <T> enter(ms: Int = Base) = tween<T>(ms, easing = Out)
    fun <T> exit(ms: Int = Fast) = tween<T>(ms, easing = In)
}

/**
 * Between screens: a deeper one ([dir] 1) comes in from the end and going back ([dir] -1) from the start,
 * each a short way with a fade; at the same depth (a root, another tab) the screens only fade.
 */
fun AnimatedContentTransitionScope<*>.screenTransition(dir: Int): ContentTransform {
    val fade = fadeIn(tween(Motion.Base, delayMillis = 50, easing = Motion.Out)) togetherWith fadeOut(tween(90))
    val move = if (dir == 0) fade else ContentTransform(
        fade.targetContentEnter + slideInHorizontally(Motion.enter(Motion.Slow)) { dir * it / 10 },
        fade.initialContentExit + slideOutHorizontally(Motion.exit()) { -dir * it / 10 },
    )
    // Every screen fills the window: there is no size to animate.
    return ContentTransform(move.targetContentEnter, move.initialContentExit, sizeTransform = null)
}

/**
 * The screen on [top] of a stack [depth] deep, changed with [screenTransition]: forward when the stack
 * grew, back when it shrank. The screen left behind stays composed until it has faded out, unless it is
 * [gone] (its tab closed): it would fade out an empty page over the background, so the next one is there at once.
 */
@Composable
fun <S> ScreenStack(top: S, depth: Int, modifier: Modifier = Modifier, gone: (S) -> Boolean = { false }, content: @Composable (S) -> Unit) {
    val before = remember { intArrayOf(depth) }
    val dir = depth.compareTo(before[0])
    SideEffect { before[0] = depth }
    AnimatedContent(
        top, modifier,
        transitionSpec = { if (gone(initialState)) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null) else screenTransition(dir) },
        label = "screen",
    ) { content(it) }
}

/** [color], reached with a short fade when it changes (a selection, an error, the theme). */
@Composable
fun animated(color: Color): Color = animateColorAsState(color, Motion.enter(Motion.Fast), label = "color").value

/** Shrinks to [to] while pressed and springs back. */
@Composable
fun Modifier.pressScale(source: InteractionSource, to: Float = 0.97f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) to else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Fades in and rises 12 dp once, when first shown: for the content of a screen with nothing to load. */
@Composable
fun Modifier.appear(): Modifier {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, Motion.enter(Motion.Slow)) }
    return graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * 12.dp.toPx()
    }
}

/**
 * A dialog's or sheet's way in and out: [progress] runs 0 → 1 when it appears, and [dismiss] runs it back
 * before telling the owner. An overlay its owner removes itself (a row picked, a button pressed) goes at once.
 */
class Entrance internal constructor(
    private val anim: Animatable<Float, AnimationVector1D>,
    private val scope: CoroutineScope,
    private val onDismiss: () -> Unit,
) {
    /** Read it in a draw or layer block, so a frame of the animation does not recompose. */
    val progress get() = anim.value

    fun dismiss() {
        scope.launch {
            anim.animateTo(0f, Motion.exit())
            onDismiss()
            anim.animateTo(1f, Motion.enter()) // the owner kept it open: show it again
        }
    }
}

@Composable
fun rememberEntrance(onDismiss: () -> Unit): Entrance {
    val anim = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onDismiss)
    LaunchedEffect(Unit) { anim.animateTo(1f, Motion.enter()) }
    return remember { Entrance(anim, scope) { latest() } }
}
