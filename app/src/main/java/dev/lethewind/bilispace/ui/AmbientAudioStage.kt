package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

internal data class AmbientSubtitlePair(
    val current: String = "",
    val next: String = "",
)

/**
 * Resolves the active subtitle line and immediate upcoming line for [positionMs].
 * Falls back gracefully to [fallbackCurrent] when cues haven't been loaded into the list.
 */
internal fun resolveAmbientSubtitles(
    cues: List<SubtitleCue>,
    positionMs: Long,
    fallbackCurrent: String = "",
): AmbientSubtitlePair {
    if (cues.isEmpty()) return AmbientSubtitlePair(current = fallbackCurrent.trim(), next = "")
    var low = 0
    var high = cues.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (cues[mid].fromMs <= positionMs) low = mid + 1 else high = mid
    }
    val candidateIndex = low - 1
    val candidate = cues.getOrNull(candidateIndex)
    return if (candidate != null && positionMs < candidate.toMs) {
        AmbientSubtitlePair(
            current = candidate.content.trim(),
            next = cues.getOrNull(candidateIndex + 1)?.content?.trim().orEmpty(),
        )
    } else {
        val upcoming = cues.getOrNull(low)?.content?.trim().orEmpty()
        AmbientSubtitlePair(current = fallbackCurrent.trim(), next = upcoming)
    }
}

private val AmbientNightTop = Color(0xFF070910)
private val AmbientNightBottom = Color(0xFF101420)
private val AmbientCardBg = Color(0xCC161A27)
private val AmbientPillBg = Color(0x22FFFFFF)
private val AmbientInkWarm = Color(0xFFF3F4F8)
private val AmbientInkMuted = Color(0xFF9EA6BA)
private val AmbientVinylDark = Color(0xFF0E1016)
private val AmbientVinylGroove = Color(0x28FFFFFF)

/**
 * Eye-care low-brightness spatial vinyl turntable stage for "躺平音频化" mode.
 * Mounts over the live video surface without detaching the decoder so switching back to video
 * is instantaneous with zero audio drop, zero black frame, and zero progress loss.
 */
@Composable
internal fun AmbientAudioStage(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    embedded: Boolean,
    onOpenSpeed: () -> Unit,
    onOpenStoryboard: (() -> Unit)? = null,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clock = LocalPlaybackPositionMs.current
    val livePositionMs = if (clock != null) clock.collectAsState().value else state.positionMs
    val subtitles = remember(state.subtitleCues, livePositionMs, state.subtitleText) {
        resolveAmbientSubtitles(state.subtitleCues.orEmpty(), livePositionMs, state.subtitleText)
    }
    val spinning = state.isPlaying && !state.isBuffering

    CompositionLocalProvider(LocalBiliPalette provides BiliSpatialPalettes.ObsidianDark) {
        val palette = LocalBiliPalette.current
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(AmbientNightTop, AmbientNightBottom))),
        ) {
            val containerWidth = maxWidth
            val wide = containerWidth >= 740.dp && maxHeight >= 420.dp
            val compactHeight = maxHeight < 460.dp
            val discSize = when {
                wide && maxHeight >= 580.dp -> 252.dp
                wide -> 208.dp
                compactHeight -> 132.dp
                else -> 176.dp
            }

            // Subtle ambient sakura-pink aura behind the vinyl deck — kept dim for dark-room comfort.
            Canvas(Modifier.fillMaxSize()) {
                val center = if (wide) Offset(size.width * 0.28f, size.height * 0.48f)
                else Offset(size.width * 0.5f, size.height * 0.34f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            BiliSpatialPalettes.Pink.copy(alpha = 0.11f),
                            Color(0xFF1D243B).copy(alpha = 0.08f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = size.minDimension * 0.62f,
                    ),
                    center = center,
                    radius = size.minDimension * 0.62f,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (wide) 28.dp else 16.dp, vertical = if (compactHeight) 12.dp else 18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                AmbientTopBar(
                    state = state,
                    embedded = embedded,
                    compact = containerWidth < 540.dp,
                    onOpenStoryboard = onOpenStoryboard?.let { open ->
                        {
                            open()
                            onInteraction()
                        }
                    },
                    onOpenNotes = {
                        actions.toggleCompanion(CompanionTab.NOTES)
                        onInteraction()
                    },
                    onRestoreVideo = {
                        actions.setAudioOnlyMode(false)
                        onInteraction()
                    },
                    onClose = actions::closePlayer,
                )

                val bodyModifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = if (compactHeight) 8.dp else 14.dp)

                if (wide) {
                    Row(
                        modifier = bodyModifier,
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier.weight(0.95f),
                            contentAlignment = Alignment.Center,
                        ) {
                            AmbientVinylTurntable(
                                coverUrl = state.detail?.coverUrl.orEmpty(),
                                title = state.detail?.title.orEmpty(),
                                spinning = spinning,
                                size = discSize,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1.25f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            AmbientSubtitleCard(subtitles = subtitles, spinning = spinning)
                            AmbientSleepTimerBar(
                                current = state.sleepTimerOption,
                                remainingSec = state.sleepTimerRemainingSec,
                                onSelect = {
                                    actions.setSleepTimer(it)
                                    onInteraction()
                                },
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = bodyModifier.verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    ) {
                        AmbientVinylTurntable(
                            coverUrl = state.detail?.coverUrl.orEmpty(),
                            title = state.detail?.title.orEmpty(),
                            spinning = spinning,
                            size = discSize,
                        )
                        AmbientSubtitleCard(subtitles = subtitles, spinning = spinning)
                        AmbientSleepTimerBar(
                            current = state.sleepTimerOption,
                            remainingSec = state.sleepTimerRemainingSec,
                            onSelect = {
                                actions.setSleepTimer(it)
                                onInteraction()
                            },
                        )
                    }
                }

                AmbientTransportDock(
                    state = state,
                    positionMs = livePositionMs,
                    compact = containerWidth < 680.dp,
                    onSeekRelative = {
                        actions.seekRelative(it)
                        onInteraction()
                    },
                    onTogglePlay = {
                        actions.togglePlayPause()
                        onInteraction()
                    },
                    onOpenSpeed = {
                        onOpenSpeed()
                        onInteraction()
                    },
                    onCaptureNote = {
                        actions.captureSubtitleNote()
                        onInteraction()
                    },
                    onRestoreVideo = {
                        actions.setAudioOnlyMode(false)
                        onInteraction()
                    },
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun AmbientTopBar(
    state: PlayerUiState,
    embedded: Boolean,
    compact: Boolean = false,
    onOpenStoryboard: (() -> Unit)? = null,
    onOpenNotes: () -> Unit,
    onRestoreVideo: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val detail = state.detail
    val notesActive = state.companionOpen && state.companionTab == CompanionTab.NOTES
    val notesCount = state.videoNotes.size
    val iconSize = if (compact) 48.dp else BiliTokens.HitMin
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp),
    ) {
        if (embedded) {
            if (compact) {
                SpatialTooltipIconButton(
                    label = "返回列表",
                    icon = R.drawable.ic_bili_back,
                    onClick = onClose,
                    modifier = Modifier.size(iconSize),
                    cue = BiliCue.Close,
                    container = AmbientPillBg,
                    contentColor = AmbientInkWarm,
                    iconSize = 20.dp,
                )
            } else {
                SpatialTooltipBox("返回列表") {
                    Row(
                        modifier = Modifier
                            .heightIn(min = BiliTokens.HitCompact)
                            .clip(CircleShape)
                            .background(AmbientPillBg)
                            .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Close, onClick = onClose)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BiliIcon(R.drawable.ic_bili_back, tint = AmbientInkWarm, size = 20.dp, contentDescription = "返回列表")
                        Text("返回列表", style = BiliType.meta(), color = AmbientInkWarm, maxLines = 1)
                    }
                }
            }
        }
        if (!compact) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(palette.pinkSoft)
                    .border(1.dp, palette.pink.copy(alpha = 0.45f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BiliIcon(R.drawable.ic_bili_headphones, tint = palette.pinkInk, size = 16.dp)
                Text("躺平听播", style = BiliType.caption(), color = palette.pinkInk, maxLines = 1)
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = detail?.title.orEmpty().ifBlank { "沉浸音频播放" },
                style = BiliType.subtitle(),
                color = AmbientInkWarm,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null && detail.authorName.isNotBlank()) {
                Text(
                    text = detail.authorName,
                    style = BiliType.caption(),
                    color = AmbientInkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onOpenStoryboard != null) {
            SpatialTooltipIconButton(
                label = "打开画面墙",
                icon = R.drawable.ic_bili_grid,
                onClick = onOpenStoryboard,
                modifier = Modifier.size(iconSize),
                container = AmbientPillBg,
                contentColor = AmbientInkWarm,
                iconSize = if (compact) 20.dp else 24.dp,
            )
        }
        if (compact) {
            SpatialTooltipIconButton(
                label = if (notesCount > 0) "展开字幕与笔记 ($notesCount)" else "展开字幕与笔记",
                icon = R.drawable.ic_bili_note,
                onClick = onOpenNotes,
                modifier = Modifier.size(iconSize),
                active = notesActive,
                accent = palette.pink,
                container = if (notesActive) palette.pinkSoft else AmbientPillBg,
                contentColor = AmbientInkWarm,
                iconSize = 20.dp,
            )
        } else {
            SpatialTooltipBox("展开字幕与笔记") {
                Row(
                    modifier = Modifier
                        .heightIn(min = BiliTokens.HitCompact)
                        .clip(CircleShape)
                        .background(if (notesActive) palette.pinkSoft else AmbientPillBg)
                        .biliClickable(radius = BiliTokens.PillRadius, onClick = onOpenNotes)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BiliIcon(R.drawable.ic_bili_note, tint = AmbientInkWarm, size = 18.dp)
                    Text(
                        text = if (notesCount > 0) "笔记 ($notesCount)" else "笔记",
                        style = BiliType.meta(),
                        color = AmbientInkWarm,
                        maxLines = 1,
                    )
                }
            }
        }
        if (!embedded) {
            SpatialTooltipIconButton(
                label = "关闭",
                icon = R.drawable.ic_bili_close,
                onClick = onClose,
                modifier = Modifier.size(iconSize),
                cue = BiliCue.Close,
                container = AmbientPillBg,
                contentColor = AmbientInkWarm,
                iconSize = if (compact) 20.dp else 24.dp,
            )
        } else {
            SpatialTooltipIconButton(
                label = "恢复看画面",
                icon = R.drawable.ic_bili_window,
                onClick = onRestoreVideo,
                modifier = Modifier.size(iconSize),
                container = AmbientPillBg,
                contentColor = AmbientInkWarm,
                iconSize = if (compact) 20.dp else 24.dp,
            )
        }
    }
}

@Composable
private fun AmbientVinylTurntable(
    coverUrl: String,
    title: String,
    spinning: Boolean,
    size: Dp,
) {
    // Smooth coast-to-stop rotation: decelerates gracefully on pause without resetting angle.
    var rotationDeg by remember { mutableFloatStateOf(0f) }
    var velocityDegPerSec by remember { mutableFloatStateOf(if (spinning) 26f else 0f) }
    LaunchedEffect(spinning) {
        var lastNanos = 0L
        val target = if (spinning) 26f else 0f
        while (spinning || velocityDegPerSec > 0.25f) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    val factor = 1f - exp(-dt * 4.5f)
                    velocityDegPerSec += (target - velocityDegPerSec) * factor
                    rotationDeg = (rotationDeg + velocityDegPerSec * dt) % 360f
                }
                lastNanos = now
            }
        }
        if (!spinning) velocityDegPerSec = 0f
    }
    val tonearmDeg by animateFloatAsState(
        targetValue = if (spinning) 18f else -4f,
        animationSpec = tween(420),
        label = "vinyl-tonearm",
    )

    Box(
        modifier = Modifier
            .size(size + 36.dp, size + 16.dp)
            .semantics { contentDescription = if (spinning) "黑胶唱片旋转中" else "黑胶唱片已暂停" },
        contentAlignment = Alignment.Center,
    ) {
        // Rotating vinyl record with cover label
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { rotationZ = rotationDeg },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                drawCircle(color = AmbientVinylDark, radius = radius, center = center)
                drawCircle(
                    brush = Brush.sweepGradient(
                        0f to Color.Transparent,
                        0.12f to Color.White.copy(alpha = 0.08f),
                        0.25f to Color.Transparent,
                        0.62f to Color.White.copy(alpha = 0.06f),
                        0.76f to Color.Transparent,
                        1f to Color.Transparent,
                    ),
                    radius = radius * 0.96f,
                    center = center,
                )
                for (ring in listOf(0.94f, 0.86f, 0.78f, 0.70f, 0.62f)) {
                    drawCircle(
                        color = AmbientVinylGroove,
                        radius = radius * ring,
                        center = center,
                        style = Stroke(width = 1.2f),
                    )
                }
                drawCircle(
                    color = BiliSpatialPalettes.Pink.copy(alpha = 0.75f),
                    radius = radius * 0.50f,
                    center = center,
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
            Box(
                modifier = Modifier
                    .size(size * 0.48f)
                    .clip(CircleShape)
                    .border(2.dp, BiliSpatialPalettes.Pink.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                BiliCoverImage(
                    url = coverUrl,
                    contentDescription = title,
                    aspectRatio = 1f,
                    modifier = Modifier.fillMaxSize(),
                )
                // Center spindle cap
                Box(
                    modifier = Modifier
                        .size(size * 0.09f)
                        .clip(CircleShape)
                        .background(AmbientNightTop)
                        .border(2.dp, BiliSpatialPalettes.Pink, CircleShape),
                )
            }
        }

        // Sleek minimal tonearm on top-right edge
        Canvas(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(size * 0.45f, size * 0.72f),
        ) {
            val pivot = Offset(this.size.width * 0.76f, this.size.height * 0.14f)
            val armLength = this.size.height * 0.68f
            val rad = Math.toRadians((105.0 + tonearmDeg))
            val tip = Offset(
                x = pivot.x + (cos(rad) * armLength).toFloat(),
                y = pivot.y + (sin(rad) * armLength).toFloat(),
            )
            drawCircle(color = Color(0xFF2B3144), radius = 10.dp.toPx(), center = pivot)
            drawCircle(color = BiliSpatialPalettes.Pink, radius = 4.dp.toPx(), center = pivot)
            drawLine(
                color = Color(0xFFD5DAE8),
                start = pivot,
                end = tip,
                strokeWidth = 3.5.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawCircle(color = BiliSpatialPalettes.Pink, radius = 4.5.dp.toPx(), center = tip)
        }
    }
}

@Composable
private fun AmbientSubtitleCard(
    subtitles: AmbientSubtitlePair,
    spinning: Boolean,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(AmbientCardBg)
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(22.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (spinning) palette.pink else AmbientInkMuted),
            )
            Text(
                text = if (spinning) "护眼字幕 · 实时听播" else "已暂停 · 护眼字幕",
                style = BiliType.caption(),
                color = if (spinning) palette.pinkInk else AmbientInkMuted,
            )
        }
        val mainLine = subtitles.current.ifBlank {
            if (subtitles.next.isNotBlank()) "…" else "暂无字幕 · 可随时点「记一句笔记」标记当前时刻"
        }
        Text(
            text = mainLine,
            style = BiliType.title().copy(
                fontSize = if (subtitles.current.isNotBlank()) 24.sp else 18.sp,
                lineHeight = if (subtitles.current.isNotBlank()) 34.sp else 26.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = if (subtitles.current.isNotBlank()) AmbientInkWarm else AmbientInkMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitles.next.isNotBlank()) {
            Text(
                text = "下一句：${subtitles.next}",
                style = BiliType.body().copy(fontSize = 16.sp, lineHeight = 23.sp),
                color = AmbientInkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmbientSleepTimerBar(
    current: SleepTimerOption,
    remainingSec: Int?,
    onSelect: (SleepTimerOption) -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x99141824))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BiliIcon(R.drawable.ic_bili_history, tint = palette.pinkInk, size = 18.dp)
                Text("睡眠定时", style = BiliType.meta(), color = AmbientInkWarm)
            }
            val status = when {
                current == SleepTimerOption.OFF -> "未开启"
                current == SleepTimerOption.END_OF_VIDEO -> "播完本集自动暂停"
                remainingSec != null -> "剩余 ${formatBiliDuration(remainingSec)}"
                else -> current.label
            }
            Text(
                text = status,
                style = BiliType.mono(),
                color = if (current != SleepTimerOption.OFF) palette.pinkInk else AmbientInkMuted,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SleepTimerOption.entries.forEach { option ->
                val active = option == current
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(if (active) palette.pinkSoft else AmbientPillBg)
                        .border(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) palette.pink else Color.White.copy(alpha = 0.10f),
                            shape = CircleShape,
                        )
                        .semantics { selected = active }
                        .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.RadioButton) {
                            onSelect(option)
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        style = BiliType.meta().copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (active) palette.pinkInk else AmbientInkWarm,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmbientTransportDock(
    state: PlayerUiState,
    positionMs: Long,
    compact: Boolean,
    onSeekRelative: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onOpenSpeed: () -> Unit,
    onCaptureNote: () -> Unit,
    onRestoreVideo: () -> Unit,
    palette: BiliSpatialPalette,
) {
    val durationMs = state.durationMs.coerceAtLeast(0L)
    val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xD9141824))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(24.dp))
            .padding(horizontal = if (compact) 14.dp else 22.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Calm progress indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = formatPlaybackTime(positionMs),
                style = BiliType.mono(),
                color = AmbientInkWarm,
                modifier = Modifier.widthIn(min = 56.dp),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction)
                        .clip(CircleShape)
                        .background(Brush.horizontalGradient(listOf(palette.pink, BiliGradients.ProgressTip))),
                )
            }
            Text(
                text = formatPlaybackTime(durationMs),
                style = BiliType.mono(),
                color = AmbientInkMuted,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 56.dp),
            )
        }

        // Large-target controls
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AmbientActionPill(
                label = "快退 15s",
                icon = R.drawable.ic_bili_rewind,
                onClick = { onSeekRelative(-15_000L) },
            )
            SpatialTooltipBox(if (state.playbackActive) "暂停" else "播放") {
                Box(
                    modifier = Modifier
                        .size(if (compact) 60.dp else 68.dp)
                        .clip(CircleShape)
                        .background(palette.pink)
                        .semantics { contentDescription = if (state.playbackActive) "暂停" else "播放" }
                        .biliClickable(radius = BiliTokens.PillRadius, onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    BiliIcon(
                        res = if (state.playbackActive) R.drawable.ic_bili_pause else R.drawable.ic_bili_play,
                        tint = Color.White,
                        size = 30.dp,
                    )
                }
            }
            AmbientActionPill(
                label = "快进 15s",
                icon = R.drawable.ic_bili_forward,
                onClick = { onSeekRelative(15_000L) },
            )
            AmbientActionPill(
                label = "倍速 ${formatSpeed(state.playbackSpeed)}",
                icon = R.drawable.ic_bili_speed,
                active = state.playbackSpeed != 1.0f,
                onClick = onOpenSpeed,
            )
            AmbientActionPill(
                label = "记一句笔记",
                icon = R.drawable.ic_bili_note,
                accentPink = true,
                onClick = onCaptureNote,
            )
            AmbientActionPill(
                label = "恢复看画面",
                icon = R.drawable.ic_bili_window,
                onClick = onRestoreVideo,
            )
        }
    }
}

@Composable
private fun AmbientActionPill(
    label: String,
    icon: Int,
    active: Boolean = false,
    accentPink: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val fill = when {
        accentPink -> palette.pinkSoft
        active -> palette.blueSoft
        else -> AmbientPillBg
    }
    val ink = when {
        accentPink -> palette.pinkInk
        active -> palette.blueInk
        else -> AmbientInkWarm
    }
    Row(
        modifier = Modifier
            .heightIn(min = BiliTokens.HitMin)
            .clip(CircleShape)
            .background(fill)
            .border(
                width = 1.dp,
                color = if (accentPink) palette.pink.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.12f),
                shape = CircleShape,
            )
            .biliClickable(radius = BiliTokens.PillRadius, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BiliIcon(icon, tint = ink, size = 20.dp)
        Text(
            text = label,
            style = BiliType.body().copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            color = ink,
            maxLines = 1,
        )
    }
}
