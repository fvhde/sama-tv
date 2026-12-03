package com.perso.samatv.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * How things move when the remote changes focus. Scrolling follows the focus with an eased glide
 * (Material's "emphasized" curve) instead of Compose's default TV behaviour, which centres the
 * focused item.
 */

private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Lists sliding to follow the focus. */
val ScrollMotion: AnimationSpec<Float> = tween(durationMillis = 340, easing = Emphasized)

/** Focus zoom: a soft spring, without overshoot. */
val FocusZoomMotion: AnimationSpec<Float> = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)

/** Outlines and colours appearing on focus. */
val FocusFadeMotion: AnimationSpec<Float> = tween(durationMillis = 180)
val FocusColorMotion: AnimationSpec<Color> = tween(durationMillis = 180)

/** Rows: the focused card stays at the row's start padding while the row slides underneath. */
@OptIn(ExperimentalFoundationApi::class)
private class FixedStartSpec(private val startPx: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = ScrollMotion
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - startPx
}

/** Pages: scroll only as much as needed to keep the focused item clear of the top and bottom edges. */
@OptIn(ExperimentalFoundationApi::class)
private class KeepVisibleSpec(private val topPx: Float, private val bottomPx: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = ScrollMotion
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val leading = offset - topPx
        val trailing = offset + size - (containerSize - bottomPx)
        return when {
            size + topPx + bottomPx > containerSize -> leading
            leading < 0 -> leading
            trailing > 0 -> trailing
            else -> 0f
        }
    }
}

/** Vertical scrolling for a whole screen. [top] leaves room for a row's title above its cards. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SmoothPageScroll(top: Dp = 96.dp, bottom: Dp = 48.dp, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val spec = remember(density, top, bottom) { with(density) { KeepVisibleSpec(top.toPx(), bottom.toPx()) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/** Horizontal scrolling for a row of cards whose content starts at [start]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SmoothRowScroll(start: Dp = ScreenPadding, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val spec = remember(density, start) { with(density) { FixedStartSpec(start.toPx()) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * Text fields keep ▲ / ▼ from the remote for themselves: pass them on, so the remote can leave
 * the field (e.g. go down to the search results).
 */
@Composable
fun Modifier.leaveWithDpad(): Modifier {
    val focusManager = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            else -> false
        }
    }
}
