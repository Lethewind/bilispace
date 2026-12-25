package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.model.VideoChapter
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Cache the spline and gradients across clock ticks. The two clips move with the thumb.
// The wave ends at 21 dp, above even the expanded thumb halo (37 - 15 dp).
private fun Modifier.energyWave(
    samples: List<Float>,
    palette: BiliSpatialPalette,
    inset: Float,
    fraction: () -> Float,
) = semantics { stateDescription = "高能波形" }.drawWithCache {
    val bottom = 21.dp.toPx()
    val right = (size.width - inset).coerceAtLeast(inset)
    val dx = (right - inset) / samples.lastIndex
    val amplitude = 17.dp.toPx()
    fun y(i: Int) = bottom - 3.dp.toPx() - amplitude * (samples[i].takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f)
    val edge = Path().apply {
        moveTo(inset, y(0))
        for (i in 1..samples.lastIndex) {
            val x = inset + i * dx
            val mid = x - dx / 2
            cubicTo(mid, y(i - 1), mid, y(i), x, y(i))
        }
    }
    val area = Path().apply {
        addPath(edge)
        lineTo(right, bottom)
        lineTo(inset, bottom)
        close()
    }
    val pink = palette.wavePlayed
    val mist = palette.wavePending
    fun gradient(tint: Color) = Brush.verticalGradient(
        listOf(tint.copy(alpha = .62f), tint.copy(alpha = .14f)), endY = bottom,
    )
    val played = gradient(palette.pink)
    val pending = gradient(mist)
    val stroke = Stroke(1.4.dp.toPx())
    onDrawBehind {
        val x = inset + (right - inset) * fraction()
        clipRect(right = x) {
            drawPath(area, played)
            drawPath(edge, pink, style = stroke)
        }
        clipRect(left = x) {
            drawPath(area, pending)
            drawPath(edge, mist.copy(alpha = .78f), style = stroke)
        }
    }
}

@Composable
private fun QuickJumpTimeButton(
    seconds: State<Long>,
    enabled: Boolean,
    active: Boolean,
    scrubbing: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    SpatialTooltipBox("精准空降跳转", enabled = enabled) {
        Box(
            Modifier.width(84.dp).height(48.dp)
                .background(if (active) palette.pinkSoft else palette.controlFill, CircleShape)
                .semantics { selected = active }
                .biliClickable(radius = BiliTokens.PillRadius, enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = formatPlaybackTime(seconds.value * 1_000L),
                style = BiliType.mono(), maxLines = 1,
                color = if (active || scrubbing) palette.pinkInk else palette.primaryInk,
            )
        }
    }
}

/**
 * 52 dp tall hit area, 6 → 10 dp visual track on gaze/drag; tap to jump, drag to scrub (seek on release).
 * While hovering or dragging, a 240×135 dp frame preview (cropped from the `videoshot` sprite sheet with
 * `drawImage(src, dst)`, zero extra decode) + timestamp pill floats right above the thumb.
 */
@Composable
internal fun CinemaScrubber(
    positionMs: Long,
    abLoopStartMs: Long?,
    abLoopEndMs: Long?,
    chapters: List<VideoChapter>,
    energy: List<Float>?,
    durationMs: Long,
    bufferedMs: Long,
    videoshot: UiVideoshotInfo?,
    onPreview: (Boolean) -> Unit,
    onScrub: () -> Unit,
    quickJumpActive: Boolean,
    onQuickJump: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** Identifies the video on the track. A drag never carries over to the next one. */
    source: Any? = null,
) {
    val palette = LocalBiliPalette.current
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    var dragFraction by remember(source) { mutableStateOf<Float?>(null) }
    var hoverX by remember { mutableStateOf<Float?>(null) }
    var widthPx by remember { mutableIntStateOf(0) }
    val latestDuration by rememberUpdatedState(durationMs)
    val latestScrub by rememberUpdatedState(onScrub)
    val latestSeek by rememberUpdatedState(onSeek)
    val feedback = rememberBiliFeedback()
    val emphasized = hovered || dragFraction != null
    val trackHeight by animateDpAsState(if (emphasized) 10.dp else 6.dp, label = "scrub-track")
    val thumbRadius by animateDpAsState(if (emphasized) 11.dp else 8.dp, label = "scrub-thumb")

    val livePosition = LocalPlaybackPositionMs.current?.collectAsState()
    // Draw at clock cadence. Only recompose the time label when the displayed second changes.
    val seconds = remember(livePosition, positionMs, durationMs, source) {
        derivedStateOf {
            (dragFraction?.let { (it * durationMs).toLong() } ?: livePosition?.value ?: positionMs) / 1000L
        }
    }
    QuickJumpTimeButton(seconds, durationMs > 0L, quickJumpActive, dragFraction != null, onQuickJump)
    fun playedFraction(): Float {
        dragFraction?.let { return it }
        if (durationMs <= 0) return 0f
        return ((livePosition?.value ?: positionMs).toFloat() / durationMs).coerceIn(0f, 1f)
    }
    val buffered = if (durationMs > 0) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    // Keep chapter ticks, hit testing and previews aligned as the thumb expands on hover.
    val inset = with(LocalDensity.current) { 11.dp.toPx() }
    fun fraction(x: Float, width: Int) =
        ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val hoverFraction = hoverX?.takeIf { widthPx > 0 }?.let { fraction(it, widthPx) }
    val previewFraction = dragFraction ?: hoverFraction?.takeIf { hovered }
    val previewAlpha by animateFloatAsState(if (previewFraction != null && durationMs > 0) 1f else 0f, tween(140), label = "scrub-preview")
    val hasPreview = (previewFraction != null || previewAlpha > 0.01f) && durationMs > 0
    DisposableEffect(hasPreview) {
        onPreview(hasPreview)
        onDispose { onPreview(false) }
    }
    // Keep the last value while fading out so the card does not jump back to 00:00.
    var lastPreviewMs by remember { mutableLongStateOf(0L) }
    var lastPreviewFraction by remember { mutableFloatStateOf(0f) }
    if (previewFraction != null) {
        lastPreviewMs = (previewFraction * durationMs).toLong()
        lastPreviewFraction = previewFraction
    }

    Layout(
        content = {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .then(if (energy == null) Modifier else Modifier.energyWave(energy, palette, inset, ::playedFraction))
                    .semantics {
                        contentDescription = "播放进度条"
                        progressBarRangeInfo = ProgressBarRangeInfo(playedFraction(), 0f..1f)
                        if (durationMs > 0) {
                            setProgress { fraction ->
                                if (!fraction.isFinite() || latestDuration <= 0) return@setProgress false
                                latestSeek((fraction.coerceIn(0f, 1f).toDouble() * latestDuration).toLong())
                                true
                            }
                        }
                    }
                    .hoverable(hoverSource)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                when (event.type) {
                                    PointerEventType.Enter, PointerEventType.Move -> hoverX = event.changes.firstOrNull()?.position?.x
                                    PointerEventType.Exit -> hoverX = null
                                    else -> Unit
                                }
                            }
                        }
                    }
                    .pointerInput(inset) {
                        detectTapGestures { offset ->
                            val d = latestDuration
                            if (d > 0 && size.width > 0) {
                                feedback(BiliCue.Click)
                                latestSeek((fraction(offset.x, size.width) * d).toLong())
                            }
                        }
                    }
                    .pointerInput(inset, source) {
                        // Without a known duration there is nowhere to seek, so the thumb must not follow.
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (latestDuration > 0) dragFraction = fraction(offset.x, size.width)
                                latestScrub()
                            },
                            onDragEnd = {
                                val f = dragFraction
                                dragFraction = null
                                if (f != null && latestDuration > 0) {
                                    feedback(BiliCue.Click)
                                    latestSeek((f * latestDuration).toLong())
                                }
                            },
                            onDragCancel = { dragFraction = null; latestScrub() },
                        ) { change, _ ->
                            if (latestDuration > 0) dragFraction = fraction(change.position.x, size.width)
                            latestScrub()
                        }
                    },
            ) {
                val played = playedFraction()
                val h = trackHeight.toPx()
                val r = thumbRadius.toPx()
                val left = inset
                val usable = (size.width - 2 * inset).coerceAtLeast(1f)
                val centerY = size.height / 2f + if (energy != null) 11.dp.toPx() else 0f
                val top = centerY - h / 2f
                val corner = CornerRadius(h / 2f, h / 2f)
                drawRoundRect(color = palette.trackBase, topLeft = Offset(left, top), size = Size(usable, h), cornerRadius = corner)
                if (buffered > 0f) {
                    drawRoundRect(color = palette.trackBuffered, topLeft = Offset(left, top), size = Size(usable * buffered, h), cornerRadius = corner)
                }
                if (played > 0f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(listOf(BiliGradients.ProgressTip, palette.pink), startX = left, endX = left + usable * played),
                        topLeft = Offset(left, top),
                        size = Size(usable * played, h),
                        cornerRadius = corner,
                    )
                }
                if (durationMs > 0) {
                    if (abLoopStartMs != null) {
                        fun trackX(ms: Long) = left + usable * (ms.toFloat() / durationMs).coerceIn(0f, 1f)
                        val a = trackX(abLoopStartMs)
                        val b = abLoopEndMs?.let { trackX(it) }
                        val marker = if (b == null) palette.pink else palette.blue
                        val extent = 10.dp.toPx()
                        fun endpoint(x: Float) {
                            drawLine(marker, Offset(x, centerY - extent), Offset(x, centerY + extent), 3.dp.toPx())
                            drawCircle(marker, 4.dp.toPx(), Offset(x, centerY - extent))
                        }
                        if (b != null && b > a) {
                            drawRect(marker.copy(alpha = .34f), Offset(a, centerY - extent), Size(b - a, extent * 2))
                            drawRect(marker.copy(alpha = .8f), Offset(a, top), Size(b - a, h))
                            endpoint(b)
                        }
                        endpoint(a)
                    }
                    val tick = 3.dp.toPx()
                    for (chapter in chapters) {
                        val start = chapter.fromSec * 1000L
                        if (start <= 0L || start >= durationMs) continue
                        val x = left + usable * (start.toFloat() / durationMs)
                        drawRoundRect(
                            palette.primaryInk.copy(alpha = .78f),
                            Offset(x - tick / 2, top - tick), Size(tick, h + 2 * tick), CornerRadius(tick / 2),
                        )
                    }
                }
                val cx = left + usable * played
                drawCircle(color = palette.pink.copy(alpha = 0.35f), radius = r + 4.dp.toPx(), center = Offset(cx, centerY))
                drawCircle(color = Color.White, radius = r, center = Offset(cx, centerY))
                drawCircle(color = palette.hairline, radius = r, center = Offset(cx, centerY), style = Stroke(1.dp.toPx()))
            }
            if (previewAlpha > 0.01f) {
                ScrubPreviewCard(
                    timeMs = lastPreviewMs,
                    chapters = chapters,
                    videoshot = videoshot,
                    modifier = Modifier.graphicsLayer {
                        alpha = previewAlpha
                        translationY = (1f - previewAlpha) * 8.dp.toPx()
                    },
                )
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val track = measurables[0].measure(constraints)
        widthPx = track.width
        val preview = measurables.getOrNull(1)?.measure(Constraints())
        layout(track.width, track.height) {
            track.place(0, 0)
            if (preview != null) {
                val usable = (track.width - 2 * inset).coerceAtLeast(1f)
                val thumbX = (inset + usable * lastPreviewFraction).roundToInt()
                // Allow a little overhang past the track ends (the bar has 84 dp time labels on each side).
                val overhang = 84.dp.roundToPx()
                val x = (thumbX - preview.width / 2).coerceIn(-overhang, track.width - preview.width + overhang)
                val y = -12.dp.roundToPx() - preview.height
                preview.place(x, y, zIndex = 2f)
            }
        }
    }
}

internal fun List<VideoChapter>.chapterAt(timeMs: Long): VideoChapter? =
    lastOrNull { timeMs >= it.fromSec * 1000L && timeMs < it.toSec * 1000L }

/** 16:9 rounded glass thumbnail cropped from the sprite sheet + timestamp pill underneath. */
@Composable
internal fun ScrubPreviewCard(
    timeMs: Long,
    videoshot: UiVideoshotInfo?,
    modifier: Modifier = Modifier,
    deltaMs: Long? = null,
    chapters: List<VideoChapter> = emptyList(),
) {
    val palette = LocalBiliPalette.current
    val frame = remember(videoshot, timeMs / 1000L) { videoshot?.locateFrame(timeMs) }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (frame != null) {
            val sheetUrl = frame.sheetUrl
            val sheet by produceState<ImageBitmap?>(initialValue = BiliImageCache.peekSheet(sheetUrl), sheetUrl) {
                value = BiliImageCache.peekSheet(sheetUrl)
                if (value == null) value = BiliImageCache.loadSheet(sheetUrl)
            }
            // Prefetch only near a sheet boundary, after the current preview has settled.
            val neighbor = remember(videoshot, frame) {
                val urls = videoshot?.imageUrls.orEmpty()
                when {
                    urls.size < 2 -> null
                    frame.srcY + frame.srcHeight >= frame.sheetHeight -> urls.getOrNull(urls.indexOf(sheetUrl) + 1)
                    frame.srcY == 0 -> urls.getOrNull(urls.indexOf(sheetUrl) - 1)
                    else -> null
                }
            }
            LaunchedEffect(sheetUrl, neighbor, sheet != null) {
                if (neighbor != null && sheet != null) {
                    delay(150L)
                    BiliImageCache.loadSheet(neighbor)
                }
            }
            val shape = RoundedCornerShape(16.dp)
            Box(
                modifier = Modifier
                    .shadow(12.dp, shape, clip = false, ambientColor = palette.shadowAmbient, spotColor = palette.shadowSpot)
                    .clip(shape)
                    .background(palette.floatingGlass)
                    .biliRimHighlight(palette.rimLight, 16.dp)
                    .padding(4.dp),
            ) {
                val image = sheet
                Box(
                    Modifier
                        .size(CinemaTokens.PreviewWidth, CinemaTokens.PreviewHeight)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    if (image != null) {
                        val src = frame.scaledTo(image.width, image.height)
                        Canvas(Modifier.fillMaxSize().semantics { contentDescription = "进度预览帧" }) {
                            drawImage(
                                image = image,
                                srcOffset = IntOffset(src.srcX, src.srcY),
                                srcSize = IntSize(src.srcWidth, src.srcHeight),
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                filterQuality = FilterQuality.Low,
                            )
                        }
                    } else {
                        BiliSpinner(size = 28.dp, strokeWidth = 3.dp)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(BiliTokens.PillRadius))
                .background(palette.tooltipFill)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            val delta = deltaMs?.let { "  ${if (it >= 0) "+" else "−"}${abs(it) / 1000} 秒" }.orEmpty()
            val chapter = chapters.chapterAt(timeMs)?.let { " · ${it.title}" }.orEmpty()
            Text(
                text = formatPlaybackTime(timeMs) + delta + chapter,
                style = BiliType.mono(), color = palette.tooltipInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = CinemaTokens.PreviewWidth),
            )
        }
    }
}
