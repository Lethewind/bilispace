package dev.lethewind.bilispace.ui

import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

// =====================================================================================
//  Gaze-dwell tooltip (PICO-native behaviour): look at an icon without pinching → after a short dwell
//  the action name floats up right ABOVE the target in a high-contrast capsule; look away → it fades out.
//
//  - Pure observer: hover via `MutableInteractionSource` + `collectIsHoveredAsState()`, press observed on
//    `PointerEventPass.Initial` WITHOUT consuming → never steals focus, never blocks the click.
//  - Silent: no sound, no haptic (commit-only feedback rule).
//  - Laid out outside the target bounds (zero layout shift); auto-flips below when the target hugs the
//    window's top edge so the label is never cut off.
// =====================================================================================

object SpatialTooltipDefaults {
    /** Dwell before showing. ≥ 160 ms filters saccades; 180 ms feels instant yet never flickers while scanning. */
    const val DelayMillis: Long = 180L
    const val FadeInMillis: Int = 160
    const val FadeOutMillis: Int = 120
    val Gap: Dp = 10.dp
    val Lift: Dp = 6.dp
}

enum class SpatialTooltipPlacement { Above, Below }

/**
 * Suppresses gaze tooltip popups inside an occluded or unplaced subtree (e.g. browse window hidden
 * behind an embedded player or covered by a login modal), preventing floating Popup windows from
 * staying stranded over the active layer when hover-exit events are no longer dispatched.
 */
internal val LocalSpatialTooltipsSuppressed = compositionLocalOf { false }

/**
 * Wraps any gaze target and shows [label] above it after [delayMillis] of continuous hover.
 * The wrapper adopts the size of [content]; the bubble is placed outside it and does not affect layout.
 */
@Composable
fun SpatialTooltipBox(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    delayMillis: Long = SpatialTooltipDefaults.DelayMillis,
    placement: SpatialTooltipPlacement = SpatialTooltipPlacement.Above,
    interactionSource: MutableInteractionSource? = null,
    highlightRadius: Dp = BiliTokens.PillRadius,
    highlightEnabled: Boolean = enabled,
    content: @Composable () -> Unit,
) {
    val suppressedByHost = LocalSpatialTooltipsSuppressed.current
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    var suppressed by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    val wanted = hovered && enabled && !suppressedByHost && label.isNotBlank() && !suppressed
    // Lists hold dozens of targets that nobody looks at. Timers and the fade exist only from the first hover
    // until the label is gone again.
    var awake by remember { mutableStateOf(false) }
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(highlightRadius)
    // Flat windows already get a rim that follows the target's own shape. Never outline it twice.
    val highlight = if (highlightEnabled && !suppressedByHost && hovered && palette.isLight && usesSystemHover()) {
        Modifier.shadow(5.dp, shape, clip = false)
            .background(Color.White, shape)
            .border(1.5.dp, palette.hoverRing, shape)
    } else Modifier
    Box(
        propagateMinConstraints = true,
        modifier = modifier
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press) {
                            // A touch without hover has no exit event to re-arm the next gaze.
                            suppressed = hovered
                            armed = false
                        }
                    }
                }
            }
            .hoverable(source)
            .then(highlight),
    ) {
        content()
        if (hovered || awake) {
            LaunchedEffect(wanted, delayMillis) {
                if (wanted) {
                    delay(delayMillis)
                    armed = true
                } else {
                    armed = false
                }
            }
            val fade = animateFloatAsState(
                targetValue = if (armed) 1f else 0f,
                animationSpec = tween(if (armed) SpatialTooltipDefaults.FadeInMillis else SpatialTooltipDefaults.FadeOutMillis),
                label = "spatial-tooltip",
            )
            val visible by remember(fade) { derivedStateOf { armed || fade.value > 0.01f } }
            LaunchedEffect(hovered, visible) {
                // A pinch hides the label until the gaze leaves and comes back.
                if (!hovered) suppressed = false
                awake = hovered || visible
            }
            if (visible && !suppressedByHost && !suppressed) {
                val gap = with(LocalDensity.current) { SpatialTooltipDefaults.Gap.roundToPx() }
                Popup(
                    popupPositionProvider = remember(placement, gap) { TooltipPosition(placement, gap) },
                    // Equivalent to focusable = false, plus pass through touches over the popup itself.
                    properties = PopupProperties(
                        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        dismissOnBackPress = false,
                        dismissOnClickOutside = false,
                    ),
                ) {
                    Box(Modifier.graphicsLayer {
                        alpha = fade.value
                        translationY = (1f - fade.value) * SpatialTooltipDefaults.Lift.toPx()
                    }.padding(8.dp)) {
                        SpatialTooltipBubble(label)
                    }
                }
            }
        }
    }
}

internal class TooltipPosition(
    private val placement: SpatialTooltipPlacement,
    private val gap: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val above = anchorBounds.top - gap - popupContentSize.height
        val below = anchorBounds.bottom + gap
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val y = when (placement) {
            SpatialTooltipPlacement.Above -> if (above >= 0) above else below
            SpatialTooltipPlacement.Below -> if (below <= maxY) below else above
        }
        return IntOffset(
            (anchorBounds.center.x - popupContentSize.width / 2)
                .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, maxY),
        )
    }
}

/** High-contrast rounded capsule (inverse of the glass: ink on light, white on dark). */
@Composable
fun SpatialTooltipBubble(label: String, modifier: Modifier = Modifier) {
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(BiliTokens.PillRadius)
    Box(
        modifier = modifier
            .shadow(6.dp, shape, clip = false, ambientColor = BiliTooltipShadow.Ambient, spotColor = BiliTooltipShadow.Spot)
            .background(palette.tooltipFill, shape)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = BiliType.tooltip().copy(fontWeight = FontWeight.Bold),
            color = palette.tooltipInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * [BiliIconButton] + gaze tooltip. [label] doubles as the accessibility content description,
 * so every icon-only control in BiliSpace has exactly one source of truth for its name.
 */
@Composable
fun SpatialTooltipIconButton(
    label: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    accent: Color = LocalBiliPalette.current.pink,
    enabled: Boolean = true,
    container: Color = LocalBiliPalette.current.controlFill,
    cue: BiliCue = BiliCue.Click,
    iconSize: Dp = BiliTokens.IconSize,
    iconRotation: (() -> Float)? = null,
    contentColor: Color? = null,
    placement: SpatialTooltipPlacement = SpatialTooltipPlacement.Above,
) {
    SpatialTooltipBox(
        label = label,
        modifier = modifier,
        placement = placement,
        highlightEnabled = enabled,
    ) {
        BiliIconButton(
            icon = icon,
            contentDescription = label,
            onClick = onClick,
            active = active,
            accent = accent,
            enabled = enabled,
            container = container,
            cue = cue,
            iconSize = iconSize,
            iconRotation = iconRotation,
            contentColor = contentColor,
        )
    }
}
