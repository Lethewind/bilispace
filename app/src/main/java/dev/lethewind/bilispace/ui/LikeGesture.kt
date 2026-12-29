package dev.lethewind.bilispace.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.PlayerUiState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun Modifier.likeGesture(
    state: PlayerUiState,
    onLike: () -> Unit,
    onTriple: () -> Unit,
): Modifier {
    val latestLike by rememberUpdatedState(onLike)
    val latestTriple by rememberUpdatedState(onTriple)
    val feedback = rememberBiliFeedback()
    val palette = LocalBiliPalette.current
    val enabled = state.detail != null && state.canInteract && !state.theaterStageActive && LocalWindowInfo.current.isWindowFocused
    var progress by remember { mutableFloatStateOf(0f) }
    val ring = remember(palette) { Brush.sweepGradient(listOf(palette.pink, palette.gold, palette.pink)) }
    return this
        .drawWithContent {
            drawContent()
            if (progress > 0f) {
                val side = size.minDimension - 4.dp.toPx()
                drawArc(ring, -90f, 360f * progress, false,
                    topLeft = center - Offset(side / 2, side / 2), size = Size(side, side),
                    style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        .semantics { if (progress > 0f) contentDescription = "一键三连进度" }
        .pointerInput(enabled, state.gestureSession, state.detail?.bvid, state.currentPartIndex) {
            if (!enabled) return@pointerInput
            fun dispatch(action: LikeAction?) {
                if (action == null) return
                feedback(BiliCue.Success)
                if (action == LikeAction.TRIPLE) latestTriple() else latestLike()
            }
            coroutineScope {
                awaitEachGesture {
                    // Own pointer presses here. Keep clickable below for keyboard and accessibility.
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    down.consume()
                    val downTime = SystemClock.uptimeMillis()
                    val hold = LikeHold(downTime, viewConfiguration.longPressTimeoutMillis)
                    val timer = launch {
                        while (true) {
                            val now = SystemClock.uptimeMillis()
                            progress = hold.progress(now)
                            if (progress >= 1f) {
                                dispatch(hold.advance(now))
                                break
                            }
                            delay(minOf(16L, hold.thresholdMs - (now - downTime)))
                        }
                    }
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                            if (change.isConsumed || change.id != down.id ||
                                change.position.x !in 0f..size.width.toFloat() ||
                                change.position.y !in 0f..size.height.toFloat() ||
                                (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                            ) break
                            if (!change.pressed) {
                                change.consume()
                                dispatch(hold.advance(SystemClock.uptimeMillis(), released = true))
                                break
                            }
                        }
                    } finally {
                        timer.cancel()
                        hold.advance(SystemClock.uptimeMillis(), cancelled = true)
                        progress = 0f
                    }
                }
            }
        }
        .biliClickable(enabled = enabled, radius = 32.dp, cue = BiliCue.Success, onClick = onLike)
}
