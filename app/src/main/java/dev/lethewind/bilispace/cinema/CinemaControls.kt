package dev.lethewind.bilispace.cinema

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import dev.lethewind.bilispace.ui.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// The panel floats 2.8 m away instead of 1.75 m. The larger steps of the shared type ladder
// (title 22 sp, hero 30 sp) keep the same visual angle as body text in the windows.
private val KeyHeight = 62.dp
private val ProgressHeight = 68.dp
private val TrackInset = 12.dp

private val sizes = listOf("标准" to 1f, "巨幕" to 1.2f, "IMAX" to 1.4f)

private enum class KeyStyle { Plain, Option, Primary, Exit }

@Composable
private fun Key(
    label: String,
    selected: Boolean = false,
    style: KeyStyle = KeyStyle.Plain,
    cue: BiliCue = BiliCue.Click,
    action: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val fill = when {
        style == KeyStyle.Primary -> palette.buttonFill(palette.pink)
        style == KeyStyle.Exit -> palette.pinkSoft
        selected -> palette.pink.copy(alpha = 0.22f)
        else -> palette.controlFill
    }
    val ink = when {
        style == KeyStyle.Primary -> palette.onAccent
        style == KeyStyle.Exit -> palette.pinkInk
        selected || style == KeyStyle.Plain -> palette.primaryInk
        else -> palette.secondaryInk
    }
    Box(
        Modifier.height(KeyHeight)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(fill)
            .then(if (style == KeyStyle.Option) Modifier.semantics { this.selected = selected } else Modifier)
            .biliClickable(radius = BiliTokens.PillRadius, cue = cue, onClick = action)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = BiliType.title(), color = ink, maxLines = 1)
        if (selected) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 7.dp)
                .size(width = 22.dp, height = 3.dp).background(palette.pink, CircleShape))
        }
    }
}

@Composable
private fun OptionKey(label: String, selected: Boolean, action: () -> Unit) =
    Key(label, selected, KeyStyle.Option, BiliCue.Select, action)

internal fun PlayerUiState.cinemaDanmaku(): DanmakuSettings =
    if (subtitlesEnabled && (subtitleAvailable || subtitleText.isNotBlank())) danmakuSettings.copy(
        displayAreaFraction = danmakuSettings.displayAreaFraction.coerceAtMost(0.75f),
        showBottom = false,
    ) else danmakuSettings

/** Hands out the State itself. Reading it inside a composable body would recompose that body every tick. */
@Composable
internal fun PlayerUiState.cinemaPosition(): State<Long> =
    LocalPlaybackPositionMs.current?.collectAsState() ?: rememberUpdatedState(positionMs)

internal val CinemaDanmakuDefaultWidth = 1280.dp
internal val CinemaDanmakuDefaultHeight = 540.dp

/** Keep the frame-driven overlay separate from transport visibility and the subtitle baseline. */
@Composable
internal fun CinemaDanmaku(
    p: PlayerUiState,
    modifier: Modifier = Modifier,
    width: Dp = CinemaDanmakuDefaultWidth,
    height: Dp = CinemaDanmakuDefaultHeight,
) {
    Box(modifier.width(width).height(height)) {
        if (p.danmakuSettings.enabled && p.danmakuList.isNotEmpty()) {
            // The overlay follows the live clock by itself. The snapshot only serves hosts without one.
            DanmakuOverlay(p.danmakuList, p.positionMs, p.isPlaying && !p.isBuffering,
                p.playbackSpeed, p.cinemaDanmaku(), Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun CinemaControls(
    p: PlayerUiState,
    pinned: Boolean,
    controller: BiliSpaceActions,
    wake: MutableIntState,
    scaleGesture: CinemaScaleGesture = remember { CinemaScaleGesture() },
    canAdjust: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    var visible by remember { mutableStateOf(true) }
    // The dragged fraction belongs to one video. Moving on to the next one drops it, along with the gesture.
    val scrub = remember(p.detail?.bvid, p.currentPartIndex) { mutableStateOf<Float?>(null) }
    val scrubbing by remember(scrub) { derivedStateOf { scrub.value != null } }
    val adjusting = scaleGesture.adjusting
    val saved = scaleGesture.savedPercent
    fun interact(action: () -> Unit) {
        if (!scaleGesture.canTap()) return
        wake.intValue++
        action()
    }

    LaunchedEffect(saved) {
        if (saved != null) {
            delay(1_200)
            scaleGesture.clearHint()
        }
    }
    LaunchedEffect(wake.intValue, pinned, p.playbackActive, adjusting, scrubbing) {
        visible = true
        if (!pinned && p.playbackActive && !adjusting && !scrubbing) {
            delay(4_000)
            visible = false
        }
    }

    // Keep the subtitle baseline fixed even when the transport controls fold away.
    Column(Modifier.width(1280.dp).height(348.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(100.dp), contentAlignment = Alignment.Center) {
            val cue = p.error ?: p.subtitleText.takeIf { p.subtitlesEnabled }.orEmpty()
            if (cue.isNotBlank()) Text(cue, color = Color.White, style = BiliType.hero(), maxLines = 2,
                // Subtitles sit on the film, so they stay white on black in both themes.
                modifier = Modifier.background(palette.theaterBackdrop.copy(alpha = 0.7f),
                    RoundedCornerShape(BiliTokens.ControlRadius)).padding(16.dp, 6.dp))
        }
        if (!visible) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { wake.intValue++ } })
            return@Column
        }
        Column(Modifier.fillMaxWidth()
            .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, clipContent = false)
            .padding(BiliTokens.GapSection, BiliTokens.CardInset),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CinemaProgress(p, scrub) { target -> interact { controller.seekTo(target) } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
                verticalAlignment = Alignment.CenterVertically) {
                Key("−10 秒") { interact { controller.seekRelative(-10_000) } }
                Key(if (p.playbackActive) "暂停" else "播放", style = KeyStyle.Primary) { interact(controller::togglePlayPause) }
                Key("+10 秒") { interact { controller.seekRelative(10_000) } }
                Spacer(Modifier.weight(1f))
                Video3dMode.entries.forEach { mode ->
                    OptionKey(mode.label, mode == p.video3dMode) { interact { controller.setVideo3dMode(mode) } }
                }
                Spacer(Modifier.weight(1f))
                if (saved != null || adjusting) {
                    val percent = ((scaleGesture.preview ?: p.cinemaScreenScale) * 100).roundToInt()
                    Text(if (saved != null) "已保存 · $saved%" else "双手捏合幕布 · $percent%",
                        style = BiliType.title(), color = palette.blueInk, maxLines = 1,
                        modifier = Modifier.background(palette.blueSoft, RoundedCornerShape(BiliTokens.PillRadius))
                            .padding(14.dp, 8.dp))
                }
                Key("退出影院", style = KeyStyle.Exit, cue = BiliCue.Close) {
                    scaleGesture.setAdjustmentMode(false)
                    controller.exitCinemaStage()
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy)) {
                CinemaEnvironment.entries.forEach { env ->
                    OptionKey(env.label, env == p.cinemaEnvironment) { interact { controller.setCinemaEnvironment(env) } }
                }
                Spacer(Modifier.weight(1f))
                if (canAdjust) {
                    OptionKey(if (adjusting) "完成调整" else "调整幕布", adjusting) {
                        scaleGesture.setAdjustmentMode(!adjusting)
                        wake.intValue++
                    }
                }
                sizes.forEach { (label, scale) ->
                    OptionKey(label, scale == (scaleGesture.preview ?: p.cinemaScreenScale)) {
                        interact {
                            scaleGesture.clearHint()
                            controller.setCinemaScreenScale(scale)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                OptionKey("常驻播控", pinned) {
                    interact { controller.updateSettings { it.copy(alwaysShowPlayerControls = !it.alwaysShowPlayerControls) } }
                }
            }
        }
    }
}

/**
 * Tap to jump, drag to scrub. While dragging, the elapsed label and the bubble above the thumb show the target.
 * The seek is sent once, on release. The live clock is read while drawing, and by one label once per second.
 */
@Composable
private fun CinemaProgress(p: PlayerUiState, scrub: MutableState<Float?>, onSeek: (Long) -> Unit) {
    val palette = LocalBiliPalette.current
    val live = p.cinemaPosition()
    val feedback = rememberBiliFeedback()
    val duration by rememberUpdatedState(p.durationMs)
    val buffered by rememberUpdatedState(p.bufferedMs)
    val seek by rememberUpdatedState(onSeek)
    val source = remember { MutableInteractionSource() }
    val lift = rememberHoverLift(source)
    fun played() = scrub.value ?: if (duration > 0) (live.value.toFloat() / duration).coerceIn(0f, 1f) else 0f
    fun seekToFraction(fraction: Float) {
        if (duration <= 0) return
        feedback(BiliCue.Click)
        seek((fraction.toDouble() * duration).toLong())
    }
    val seconds = remember(live, scrub) {
        derivedStateOf { (scrub.value?.let { (it.toDouble() * duration).toLong() } ?: live.value) / 1000L }
    }
    // Fixed label widths: a changing digit must not move the track under a dragging finger.
    val label = Modifier.widthIn(min = if (p.durationMs >= 3_600_000L) 104.dp else 72.dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ElapsedLabel(seconds, label)
        Box(Modifier.weight(1f).height(ProgressHeight)) {
            Canvas(Modifier.fillMaxSize()
                .semantics {
                    contentDescription = "播放进度条"
                    progressBarRangeInfo = ProgressBarRangeInfo(played(), 0f..1f)
                    if (p.durationMs > 0) setProgress { fraction ->
                        if (!fraction.isFinite() || duration <= 0) return@setProgress false
                        seekToFraction(fraction.coerceIn(0f, 1f))
                        true
                    }
                }
                .hoverable(source)
                .pointerInput(Unit) {
                    detectTapGestures { seekToFraction(trackFraction(it.x, size.width, TrackInset.toPx())) }
                }
                .pointerInput(scrub) {
                    fun move(x: Float) {
                        if (duration > 0) scrub.value = trackFraction(x, size.width, TrackInset.toPx())
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { move(it.x) },
                        onDragEnd = {
                            val target = scrub.value
                            scrub.value = null
                            if (target != null) seekToFraction(target)
                        },
                        onDragCancel = { scrub.value = null },
                    ) { change, _ -> move(change.position.x) }
                },
            ) {
                val emphasis = if (scrub.value != null) 1f else lift.value
                val left = TrackInset.toPx()
                val width = (size.width - 2 * left).coerceAtLeast(1f)
                val height = (8 + 4 * emphasis).dp.toPx()
                val top = center.y - height / 2
                fun bar(color: Color, fraction: Float) = drawRoundRect(
                    color, Offset(left, top), Size(width * fraction, height), CornerRadius(height / 2))
                bar(palette.trackBase, 1f)
                if (duration > 0) bar(palette.trackBuffered, (buffered.toFloat() / duration).coerceIn(0f, 1f))
                bar(palette.pink, played())
                val thumb = Offset(left + width * played(), center.y)
                drawCircle(palette.pink.copy(alpha = 0.35f), (9 + 3 * emphasis).dp.toPx(), thumb)
                drawCircle(Color.White, (6 + 3 * emphasis).dp.toPx(), thumb)
            }
            ScrubBubble(scrub, seconds)
        }
        Text(formatPlaybackTime(p.durationMs), label, style = BiliType.title(), color = palette.secondaryInk,
            textAlign = TextAlign.End, maxLines = 1)
    }
}

/** The thumb never leaves the track, so touches map to the inset width. */
internal fun trackFraction(x: Float, width: Int, inset: Float): Float =
    ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)

@Composable
private fun ElapsedLabel(seconds: State<Long>, modifier: Modifier) =
    Text(formatPlaybackTime(seconds.value * 1000), modifier, style = BiliType.title(),
        color = LocalBiliPalette.current.primaryInk, maxLines = 1)

/** Follows the thumb in the layout phase and ends 6 dp above it, clear of the subtitle over the panel. */
@Composable
private fun ScrubBubble(scrub: State<Float?>, seconds: State<Long>) {
    val shown by remember(scrub) { derivedStateOf { scrub.value != null } }
    if (!shown) return
    val palette = LocalBiliPalette.current
    Text(
        formatPlaybackTime(seconds.value * 1000), style = BiliType.title(), color = palette.tooltipInk, maxLines = 1,
        modifier = Modifier
            .layout { measurable, constraints ->
                val bubble = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val inset = TrackInset.toPx()
                val thumb = inset + (constraints.maxWidth - 2 * inset) * (scrub.value ?: 0f)
                val bottom = constraints.maxHeight / 2f - 18.dp.toPx()
                layout(constraints.maxWidth, constraints.maxHeight) {
                    bubble.place((thumb - bubble.width / 2f).roundToInt(), (bottom - bubble.height).roundToInt())
                }
            }
            .background(palette.tooltipFill, RoundedCornerShape(BiliTokens.PillRadius))
            .padding(horizontal = 14.dp),
    )
}
