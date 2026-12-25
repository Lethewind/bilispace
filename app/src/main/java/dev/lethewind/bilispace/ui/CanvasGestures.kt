package dev.lethewind.bilispace.ui

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal class MusicVolume(private val service: AudioManager?) {
    private val stream = AudioManager.STREAM_MUSIC
    private val range = runCatching {
        service?.takeUnless { it.isVolumeFixed }?.let {
            VolumeRange(it.getStreamMinVolume(stream), it.getStreamMaxVolume(stream)).takeIf { r -> r.max > r.min }
        }
    }.getOrNull()
    private var lastIndex: Int? = null

    fun read(): Float? = runCatching {
        range?.fraction(checkNotNull(service).getStreamVolume(stream).also { lastIndex = it })
    }.getOrNull()

    fun apply(level: Float): Float? {
        val steps = range ?: return null
        val target = steps.index(level)
        return runCatching {
            if (target != lastIndex) {
                checkNotNull(service).setStreamVolume(stream, target, 0)
                read()
            } else steps.fraction(target)
        }.getOrNull()
    }
}

private data class Hint(val text: String, val level: Float? = null, val held: Boolean = false, val nonce: Long = 0L)

private const val BOOST_HOLD_MS = 420L
private const val TAP_BLOCK_MS = 300L

/** A sibling behind the controls. Neither the bar nor the companion is a descendant. */
@Composable
internal fun BoxScope.CanvasGestures(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    videoshot: UiVideoshotInfo?,
    brightness: Float,
    onBrightness: (Float) -> Unit,
    onTap: () -> Unit,
    onDrag: () -> Unit,
) {
    val current by rememberUpdatedState(state)
    // Sample on down / double tap. A running drag keeps its original anchor.
    val positionFlow by rememberUpdatedState(LocalPlaybackPositionMs.current)
    fun playhead() = positionFlow?.value ?: current.positionMs
    val latestActions by rememberUpdatedState(actions)
    val tap by rememberUpdatedState(onTap)
    val drag by rememberUpdatedState(onDrag)
    val feedback = rememberBiliFeedback()
    val context = LocalContext.current
    val volume = remember(context) {
        MusicVolume(runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull())
    }
    val currentBrightness by rememberUpdatedState(brightness)
    var seek by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var hint by remember { mutableStateOf<Hint?>(null) }
    var show by remember { mutableStateOf(false) }
    var hintNonce by remember { mutableLongStateOf(0L) }
    var blockedUntil by remember { mutableLongStateOf(0L) }
    var boostSpeed by remember { mutableStateOf<Float?>(null) }
    fun restoreSpeed() {
        boostSpeed = null
        latestActions.setTemporarySpeed(null)
    }
    DisposableEffect(Unit) {
        onDispose { restoreSpeed() }
    }

    LaunchedEffect(hint) {
        show = hint != null
        if (hint?.held == false) {
            delay(1_000)
            show = false
            delay(180)
            hint = null
        }
    }

    Box(Modifier.fillMaxSize()
        .pointerInput(state.canSeek) {
            // Observe before Tap consumes down. Consuming motion invalidates Tap's pending release.
            awaitEachGesture {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                if (SystemClock.uptimeMillis() < blockedUntil) {
                    down.consume()
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        restoreSpeed()
                    }
                    return@awaitEachGesture
                }
                val origin = down.position
                val slop = maxOf(24.dp.toPx(), viewConfiguration.touchSlop)
                val router = PlayerGestureRouter(
                    origin.x, size.width, size.height, slop,
                    playhead(), if (current.canSeek) current.durationMs else 0L,
                    currentBrightness, if (origin.x >= size.width * .7f) volume.read() else null,
                )
                var released = false
                var moved = false
                var awaitingHold = current.isPlaying
                val deadline = down.uptimeMillis + BOOST_HOLD_MS
                try {
                    while (true) {
                        // Keep the original deadline through sub-slop jitter, even with no move events.
                        val event = if (awaitingHold && !moved) {
                            withTimeoutOrNull(deadline - SystemClock.uptimeMillis()) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                        } else awaitPointerEvent(PointerEventPass.Initial)
                        if (event == null) {
                            awaitingHold = false
                            if (current.isPlaying) {
                                val boost = if (current.playbackSpeed < 2f) 2f else 3f
                                down.consume()
                                blockedUntil = SystemClock.uptimeMillis() + TAP_BLOCK_MS
                                hint = null
                                boostSpeed = boost
                                latestActions.setTemporarySpeed(boost)
                            }
                            continue
                        }
                        val change = event.changes.singleOrNull()
                        if (change == null || change.id != down.id || change.isConsumed) {
                            moved = true
                            event.changes.forEach { it.consume() }
                            break
                        }
                        if (boostSpeed != null) {
                            change.consume()
                            if (!change.pressed) break
                            continue
                        }
                        val delta = change.position - origin
                        if (!delta.x.isFinite() || !delta.y.isFinite()) {
                            change.consume()
                            break
                        }
                        router.move(delta.x, delta.y)
                        if (moved || router.axis != DragAxis.PENDING || delta.getDistance() > slop) {
                            if (!moved) {
                                drag()
                                hint = null
                            }
                            moved = true
                            change.consume()
                            blockedUntil = SystemClock.uptimeMillis() + TAP_BLOCK_MS
                            when (router.axis) {
                                DragAxis.SEEK -> seek = router.targetMs?.let { it to router.startMs }
                                DragAxis.BRIGHTNESS -> router.level?.let {
                                    onBrightness(it)
                                    hint = Hint("亮度", it, held = true)
                                }
                                DragAxis.VOLUME -> {
                                    val actual = router.level?.let(volume::apply)
                                    hint = Hint(if (actual == null) "音量不可调" else "音量", actual, held = true)
                                }
                                else -> Unit
                            }
                        }
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    restoreSpeed()
                    val target = router.finish(cancelled = !released)
                    if (moved || !released) {
                        blockedUntil = SystemClock.uptimeMillis() + TAP_BLOCK_MS
                        seek = null
                        if (!released) {
                            hint = null
                            router.level?.let {
                                if (router.axis == DragAxis.BRIGHTNESS) onBrightness(it) else volume.apply(it)
                            }
                        } else {
                            hint = hint?.copy(held = false)
                            target?.let(latestActions::seekTo)
                        }
                    }
                }
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { if (SystemClock.uptimeMillis() >= blockedUntil) tap() },
                onDoubleTap = { point ->
                    if (SystemClock.uptimeMillis() < blockedUntil || size.width <= 0) return@detectTapGestures
                    val zone = doubleTapZone(point.x / size.width)
                    if (zone == CanvasZone.PLAY) {
                        hint = Hint(if (current.playbackActive) "暂停" else "播放", nonce = ++hintNonce)
                        latestActions.togglePlayPause()
                    } else {
                        if (!current.canSeek) return@detectTapGestures
                        val target = zone.seekTarget(playhead(), current.durationMs) ?: return@detectTapGestures
                        latestActions.seekTo(target)
                        hint = Hint(if (zone == CanvasZone.BACK) "−10 秒" else "+10 秒", nonce = ++hintNonce)
                    }
                    feedback(BiliCue.Click)
                },
            )
        })

    boostSpeed?.let { speed ->
        val glow = LocalBiliPalette.current.pink
        Box(
            Modifier.align(Alignment.TopCenter).padding(top = 88.dp)
                .shadow(10.dp, CircleShape, ambientColor = glow, spotColor = glow)
                .background(BiliMediaColors.BoostPill, CircleShape)
                .border(1.dp, glow.copy(alpha = .55f), CircleShape)
                .padding(horizontal = 20.dp, vertical = 9.dp),
        ) {
            Text("▶▶ ${speed}x 倍速播放中", color = Color.White, style = BiliType.mono())
        }
    }

    val opacity by animateFloatAsState(if (show) 1f else 0f, tween(160), label = "gesture-hint")
    Box(Modifier.align(Alignment.TopCenter).fillMaxHeight(.7f), contentAlignment = Alignment.Center) {
        seek?.let { (target, start) ->
            ScrubPreviewCard(target, videoshot, deltaMs = target - start, chapters = state.chapters)
        }
        hint?.let { h ->
            Column(
                Modifier.alpha(opacity).background(BiliMediaColors.GestureHint, CircleShape)
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val label = h.level?.let { "${h.text}  ${(it * 100).roundToInt()}%" } ?: h.text
                Text(label, color = Color.White, style = BiliType.mono())
                h.level?.let {
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.width(128.dp).height(4.dp).background(Color.White.copy(alpha = .28f), CircleShape)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(it).background(Color.White, CircleShape))
                    }
                }
            }
        }
    }
}
