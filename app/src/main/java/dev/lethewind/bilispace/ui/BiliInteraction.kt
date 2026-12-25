package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// =====================================================================================
//  One hover / press / focus language for every BiliSpace target.
//
//  - Ray hover: thin rim + faint wash. Skipped where PICO already draws its system glow.
//  - Pinch / trigger press: deeper wash, always drawn. A pinch without hover still gets an answer.
//  - Focus ring: only for D-pad / keyboard focus, never left behind by a ray click.
//
//  Everything animates in the draw phase. Sweeping the ray over a grid never recomposes it.
// =====================================================================================

/** Folds an interaction stream into what should be visible right now. */
internal class InteractionTracker {
    private var hovers = 0
    private var presses = 0
    private var focuses = 0
    private var pointerFocus = false

    val hovered: Boolean get() = hovers > 0
    val pressed: Boolean get() = presses > 0
    val focusRing: Boolean get() = focuses > 0 && !pointerFocus

    fun accept(interaction: Interaction) {
        when (interaction) {
            is HoverInteraction.Enter -> hovers++
            is HoverInteraction.Exit -> hovers = (hovers - 1).coerceAtLeast(0)
            is PressInteraction.Press -> {
                presses++
                // A ray click also moves focus here. Key presses arrive without a hovering pointer.
                if (hovered) pointerFocus = true
            }
            is PressInteraction.Release, is PressInteraction.Cancel -> {
                presses = (presses - 1).coerceAtLeast(0)
                if (presses == 0 && focuses == 0) pointerFocus = false
            }
            is FocusInteraction.Focus -> focuses++
            is FocusInteraction.Unfocus -> {
                focuses = (focuses - 1).coerceAtLeast(0)
                pointerFocus = false
            }
        }
    }
}

@Immutable
internal data class BiliIndication(
    val radius: Dp,
    val wash: Color,
    val rim: Color,
    val focus: Color,
    /** false when the PICO system hover glow is active on the same target. */
    val drawHover: Boolean,
    /** false when PicoTheme already tints the press (and plays its sound). */
    val drawPress: Boolean = true,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        BiliIndicationNode(this, interactionSource)
}

private class BiliIndicationNode(
    private val style: BiliIndication,
    private val source: InteractionSource,
) : Modifier.Node(), DrawModifierNode {
    private val hover = Animatable(0f)
    private val press = Animatable(0f)
    private val focus = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            val tracker = InteractionTracker()
            var pressJob: Job? = null
            source.interactions.collect { interaction ->
                val before = Triple(tracker.hovered, tracker.pressed, tracker.focusRing)
                tracker.accept(interaction)
                if (style.drawHover && tracker.hovered != before.first) {
                    val target = if (tracker.hovered) 1f else 0f
                    launch { hover.animateTo(target, tween(BiliMotion.HoverMs)) }
                }
                if (style.drawPress && tracker.pressed != before.second) {
                    val running = pressJob
                    pressJob = if (tracker.pressed) {
                        running?.cancel()
                        launch { press.animateTo(1f, tween(BiliMotion.PressMs)) }
                    } else {
                        // A quick pinch releases within a frame or two. Let it reach full depth first.
                        launch {
                            running?.join()
                            press.animateTo(0f, tween(BiliMotion.ReleaseMs))
                        }
                    }
                }
                if (tracker.focusRing != before.third) {
                    val target = if (tracker.focusRing) 1f else 0f
                    launch { focus.animateTo(target, tween(BiliMotion.HoverMs)) }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val h = hover.value
        val p = press.value
        val f = focus.value
        if (h == 0f && p == 0f && f == 0f) return
        val corner = style.radius.toPx().coerceAtMost(size.minDimension / 2f)
        drawRoundRect(style.wash, cornerRadius = CornerRadius(corner), alpha = (h * .2f + p * .8f).coerceIn(0f, 1f))
        if (h > 0f) outline(style.rim, 1.5.dp, corner, h)
        if (f > 0f) outline(style.focus, 3.dp, corner, f)
    }

    private fun ContentDrawScope.outline(color: Color, width: Dp, corner: Float, alpha: Float) {
        val stroke = width.toPx()
        if (size.minDimension <= stroke) return
        drawRoundRect(
            color,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((corner - stroke / 2).coerceAtLeast(0f)),
            style = Stroke(stroke),
            alpha = alpha,
        )
    }
}

internal fun biliIndication(palette: BiliSpatialPalette, radius: Dp, systemHover: Boolean) = BiliIndication(
    radius = radius,
    wash = palette.interactionWash,
    rim = palette.hoverRim,
    focus = palette.blueInk,
    drawHover = !systemHover,
)

@Composable
internal fun rememberBiliIndication(radius: Dp): BiliIndication {
    val palette = LocalBiliPalette.current
    val systemHover = usesSystemHover()
    return remember(palette, radius, systemHover) { biliIndication(palette, radius, systemHover) }
}

/** Draws nothing. Stands in for Compose's debug overlay where PicoTheme is unavailable. */
internal object SilentIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = object : Modifier.Node() {}
    override fun equals(other: Any?) = other === this
    override fun hashCode() = -1
}

/**
 * PicoTheme replaces LocalIndication with its own press tint and sound, without a hover rim or focus ring.
 * Share the button's [source] and add only what is missing.
 */
@Composable
internal fun Modifier.picoFeedback(source: InteractionSource): Modifier {
    val style = rememberBiliIndication(BiliTokens.PillRadius)
    return indication(source, remember(style) { style.copy(drawPress = !hasPicoSpaceWindowAttributes) })
}

/** 0 = resting, 1 = lifted under the ray. A press sinks part of the way back. Read it while drawing only. */
@Composable
internal fun rememberHoverLift(source: InteractionSource): State<Float> {
    val lift = remember(source) { Animatable(0f) }
    LaunchedEffect(source) {
        val tracker = InteractionTracker()
        source.interactions.collect { interaction ->
            tracker.accept(interaction)
            val target = when {
                !tracker.hovered -> 0f
                tracker.pressed -> .3f
                else -> 1f
            }
            if (target != lift.targetValue) launch { lift.animateTo(target, BiliCalmSpring) }
        }
    }
    return lift.asState()
}
