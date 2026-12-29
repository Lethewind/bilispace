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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.cinema.CinemaProgress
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

private val AmbientNightTop = Color(0xFF08090C)
private val AmbientNightBottom = Color(0xFF13151B)
/** One faint plate for every group on this stage. No outlines: the light edge does the separating. */
private val AmbientPlate = Color(0x0FFFFFFF)
private val AmbientPillBg = Color(0x14FFFFFF)
private val AmbientInkWarm = Color(0xFFF4F3F0)
private val AmbientInkMuted = Color(0xFFA3A6AF)

private fun Modifier.ambientPlate(radius: Dp): Modifier =
    clip(RoundedCornerShape(radius)).background(AmbientPlate).biliRimHighlight(Color(0x40FFFFFF), radius)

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
                wide && containerWidth >= 1080.dp && maxHeight >= 760.dp -> 372.dp
                wide && maxHeight >= 580.dp -> 252.dp
                wide -> 208.dp
                compactHeight -> 132.dp
                else -> 176.dp
            }

            // A dim warm lamp over the deck, kept low for dark-room comfort.
            Canvas(Modifier.fillMaxSize()) {
                val center = if (wide) Offset(size.width * 0.28f, size.height * 0.48f)
                else Offset(size.width * 0.5f, size.height * 0.34f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0x24E9DCCB),
                            Color(0x0DE9DCCB),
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
                            AmbientSubtitleCard(state, subtitles, spinning, actions)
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
                        AmbientSubtitleCard(state, subtitles, spinning, actions)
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
                    compact = containerWidth < 680.dp,
                    onSeek = {
                        actions.seekTo(it)
                        onInteraction()
                    },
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
                    .background(AmbientPillBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BiliIcon(R.drawable.ic_bili_headphones, tint = palette.pink, size = 16.dp)
                Text("躺平听播", style = BiliType.caption(), color = AmbientInkWarm, maxLines = 1)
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
                container = if (notesActive) palette.selectFill else AmbientPillBg,
                contentColor = AmbientInkWarm,
                iconSize = 20.dp,
            )
        } else {
            SpatialTooltipBox("展开字幕与笔记") {
                Row(
                    modifier = Modifier
                        .heightIn(min = BiliTokens.HitCompact)
                        .clip(CircleShape)
                        .background(if (notesActive) palette.selectFill else AmbientPillBg)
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
        targetValue = if (spinning) 11f else -8f,
        animationSpec = tween(420),
        label = "vinyl-tonearm",
    )

    Box(
        modifier = Modifier
            .size(size + 36.dp, size + 16.dp)
            .semantics { contentDescription = if (spinning) "黑胶唱片旋转中" else "黑胶唱片已暂停" },
        contentAlignment = Alignment.Center,
    ) {
        // Platter: brushed charcoal rim that stays put under the turning record.
        Box(
            Modifier.size(size + 14.dp).shadow(24.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .background(Brush.verticalGradient(listOf(Color(0xFF34363D), Color(0xFF17181C))), CircleShape),
        )
        // Rotating vinyl record with cover label
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { rotationZ = rotationDeg },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxSize().vinylGrooves())
            Box(
                modifier = Modifier
                    .size(size * 0.38f)
                    .clip(CircleShape),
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
                        .size(size * 0.045f)
                        .background(AmbientNightTop, CircleShape)
                        .border(1.dp, Color.White.copy(alpha = .5f), CircleShape),
                )
            }
        }

        // The lamp does not turn with the record.
        Box(Modifier.size(size).vinylSheen(.85f))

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
            val alloy = Color(0xFFC9CCD3)
            drawCircle(color = Color(0xFF3A3D45), radius = 13.dp.toPx(), center = pivot)
            drawCircle(color = Color(0xFF1C1E23), radius = 9.dp.toPx(), center = pivot)
            // A soft cast shadow lifts the arm off the disc.
            val drop = Offset(3.dp.toPx(), 5.dp.toPx())
            drawLine(Color(0x66000000), pivot + drop, tip + drop, 5.dp.toPx(), StrokeCap.Round)
            drawLine(alloy, pivot, tip, 3.dp.toPx(), StrokeCap.Round)
            val shell = tip + (pivot - tip) * .12f
            drawLine(Color(0xFFE9EBF0), shell, tip, 8.dp.toPx(), StrokeCap.Round)
            drawCircle(color = alloy, radius = 4.dp.toPx(), center = pivot)
            drawCircle(color = BiliSpatialPalettes.Pink, radius = 2.dp.toPx(), center = tip)
        }
    }
}

@Composable
private fun AmbientSubtitleCard(
    state: PlayerUiState,
    subtitles: AmbientSubtitlePair,
    spinning: Boolean,
    actions: BiliSpaceActions,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .ambientPlate(24.dp)
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (spinning) palette.pink else AmbientInkMuted),
            )
            Text(
                text = if (spinning) "护眼字幕 · 实时听播" else "已暂停 · 护眼字幕",
                style = BiliType.caption(),
                color = AmbientInkMuted,
            )
        }
        if (!state.hasPart && state.error != null) {
            AmbientActionPill("视频信息加载失败，点击重试", R.drawable.ic_bili_refresh, onClick = actions::retryPlayback)
            return@Column
        }
        if (state.subtitleLoadFailed) {
            AmbientActionPill("字幕加载失败，点击重试", R.drawable.ic_bili_refresh, onClick = actions::requestSubtitleCues)
            return@Column
        }
        val mainLine = subtitles.current.ifBlank {
            when {
                !state.hasPart -> "视频信息加载中…"
                state.awaitingAccountPlay -> "点击播放后加载字幕"
                state.subtitleCues == null -> "正在加载字幕…"
                subtitles.next.isNotBlank() -> "…"
                else -> "暂无字幕 · 可随时点「记一句笔记」标记当前时刻"
            }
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
            .ambientPlate(24.dp)
            .padding(horizontal = 20.dp, vertical = 14.dp),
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
                BiliIcon(R.drawable.ic_bili_history, tint = AmbientInkMuted, size = 18.dp)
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
                color = if (current != SleepTimerOption.OFF) AmbientInkWarm else AmbientInkMuted,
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
                        .background(if (active) palette.selectFill else AmbientPillBg)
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
                        color = if (active) palette.primaryInk else AmbientInkWarm,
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
    compact: Boolean,
    onSeek: (Long) -> Unit,
    onSeekRelative: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onOpenSpeed: () -> Unit,
    onCaptureNote: () -> Unit,
    onRestoreVideo: () -> Unit,
    palette: BiliSpatialPalette,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .ambientPlate(28.dp)
            .padding(horizontal = if (compact) 14.dp else 24.dp)
            .padding(top = 12.dp, bottom = 16.dp),
    ) {
        CinemaProgress(state, onSeek = onSeek)

        // Large-target controls
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AmbientActionPill(
                label = "快退 15s", enabled = state.seekable,
                icon = R.drawable.ic_bili_rewind,
                onClick = { onSeekRelative(-15_000L) },
            )
            SpatialTooltipBox(if (state.playbackActive) "暂停" else "播放") {
                Box(
                    modifier = Modifier
                        .size(BiliTokens.HitMin)
                        .clip(CircleShape)
                        .background(palette.keyFill)
                        .semantics { contentDescription = if (state.playbackActive) "暂停" else "播放" }
                        .biliClickable(radius = BiliTokens.PillRadius, onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    BiliIcon(
                        res = if (state.playbackActive) R.drawable.ic_bili_pause else R.drawable.ic_bili_play,
                        tint = palette.onKey,
                        size = 30.dp,
                    )
                }
            }
            AmbientActionPill(
                label = "快进 15s", enabled = state.seekable,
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
                label = if (state.hasPart) "记一句笔记" else "等待视频信息", enabled = state.hasPart,
                icon = R.drawable.ic_bili_note,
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
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val fill = if (active) palette.selectFill else AmbientPillBg
    val ink = AmbientInkWarm
    Row(
        modifier = Modifier
            .heightIn(min = BiliTokens.HitMin)
            .clip(CircleShape)
            .background(fill)
            .biliClickable(radius = BiliTokens.PillRadius, enabled = enabled, onClick = onClick)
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
