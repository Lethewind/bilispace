package dev.lethewind.bilispace.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.PlaybackLoopMode
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.VideoAspectMode

internal enum class ControlLayout { Narrow, Medium, Wide }

@Composable
internal fun CinemaControlBar(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    v2Callbacks: UiV2Callbacks,
    energy: List<Float>?,
    controls: ControlLayout,
    barWidth: Dp,
    onPreview: (Boolean) -> Unit,
    activePanel: CinemaPanel?,
    onTogglePanel: (CinemaPanel) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    val wide = controls == ControlLayout.Wide
    val narrow = controls == ControlLayout.Narrow
    val gap = when {
        narrow -> 4.dp
        barWidth < 800.dp -> 8.dp
        else -> 10.dp
    }
    val inset = when (controls) {
        ControlLayout.Narrow -> 8.dp
        ControlLayout.Medium -> 12.dp
        ControlLayout.Wide -> 18.dp
    }
    // Reserve both chips and all four gaps before sizing the three narrow-screen icons.
    // Below 48dp the chips give way instead.
    val iconSize = if (narrow) ((barWidth - inset * 2 - gap * 4 - 164.dp) / 3).coerceIn(MenuHit, BiliTokens.HitMin)
        else BiliTokens.HitMin
    val hasActiveMenuState = state.isMuted || state.playbackSpeed != 1f ||
        state.isMirrored ||
        state.theaterDimming ||
        state.statsOverlayVisible ||
        state.abLoopStartMs != null ||
        state.sleepTimerOption != SleepTimerOption.OFF ||
        state.playbackLoopMode != PlaybackLoopMode.AUTO_NEXT ||
        state.videoAspectMode != VideoAspectMode.FIT ||
        v2.video3dMode != UiVideo3dMode.MONO ||
        (v2.subtitleAvailable && v2.subtitleEnabled) ||
        v2.sponsorSegmentActive
    Column(
        modifier = modifier
            // clipContent = false → tooltips and the scrub preview can float above the bar.
            .biliThemedGlass(fill = palette.floatingGlass, radius = BiliTokens.WindowRadius, elevation = 6.dp, clipContent = false)
            .padding(horizontal = inset, vertical = 8.dp),
    ) {
        // Row 1 — pure, spacious scrubber row (tap current time for quick-jump)
        Row(verticalAlignment = Alignment.CenterVertically) {
            CinemaScrubber(
                positionMs = state.positionMs,
                abLoopStartMs = state.abLoopStartMs,
                abLoopEndMs = state.abLoopEndMs,
                chapters = state.chapters,
                energy = energy,
                durationMs = if (state.canSeek) state.durationMs else 0L,
                bufferedMs = state.bufferedMs,
                videoshot = v2.videoshot,
                onPreview = onPreview,
                onScrub = onInteraction,
                quickJumpActive = activePanel == CinemaPanel.QuickJump,
                source = state.detail?.bvid to state.currentPartIndex,
                onQuickJump = { onTogglePanel(CinemaPanel.QuickJump) },
                onSeek = { target ->
                    actions.seekTo(target)
                    onInteraction()
                },
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatPlaybackTime(state.durationMs),
                style = BiliType.mono(),
                color = palette.tertiaryInk,
                textAlign = TextAlign.End,
                modifier = Modifier.width(if (wide) 84.dp else 64.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (wide) SpatialTooltipIconButton(
                label = "后退 10 秒", icon = R.drawable.ic_bili_rewind,
                onClick = { actions.seekRelative(-10_000L); onInteraction() },
            )
            SpatialTooltipIconButton(
                label = if (state.playbackActive) "暂停" else "播放",
                icon = if (state.playbackActive) R.drawable.ic_bili_pause else R.drawable.ic_bili_play,
                modifier = Modifier.size(iconSize),
                onClick = { actions.togglePlayPause(); onInteraction() },
                container = palette.pink,
                contentColor = Color.White,
                iconSize = 28.dp,
            )
            if (wide) SpatialTooltipIconButton(
                label = "前进 10 秒", icon = R.drawable.ic_bili_forward,
                onClick = { actions.seekRelative(10_000L); onInteraction() },
            )
            if (!narrow) {
                MuteButton(state.isMuted) { actions.toggleMute(); onInteraction() }
            }
            Spacer(Modifier.weight(1f))
            val quality = state.qualityLabel()
            SpatialTooltipBox("切换清晰度", Modifier.widthIn(max = if (narrow) 96.dp else 100.dp)) {
                CapsuleTextChip(
                    text = if (quality.length > 8 || (narrow && barWidth < 360.dp && quality.length > 6)) "清晰度" else quality,
                    active = activePanel == CinemaPanel.Quality,
                    compact = narrow,
                ) { onTogglePanel(CinemaPanel.Quality) }
            }
            SpatialTooltipBox("播放倍速") {
                CapsuleTextChip(formatSpeed(state.playbackSpeed), activePanel == CinemaPanel.Speed, compact = narrow) {
                    onTogglePanel(CinemaPanel.Speed)
                }
            }
            val danmakuOn = state.danmakuSettings.enabled
            SpatialTooltipIconButton(
                modifier = Modifier.size(iconSize),
                label = if (danmakuOn) "关闭弹幕" else "开启弹幕",
                icon = if (danmakuOn) R.drawable.ic_bili_danmaku else R.drawable.ic_bili_danmaku_off,
                active = danmakuOn,
                accent = palette.blue,
                cue = if (danmakuOn) BiliCue.Off else BiliCue.On,
                onClick = { actions.updateDanmakuSettings { it.copy(enabled = !it.enabled) }; onInteraction() },
            )
            if (wide) {
                LikeQuickButton(state, actions, onInteraction)
                SpatialTooltipIconButton(
                    label = "全屏影院环境",
                    icon = R.drawable.ic_bili_cinema,
                    active = v2.theaterStageActive,
                    onClick = { v2Callbacks.onEnterCinemaStage(); onInteraction() },
                )
            }
            MoreMenuButton(
                size = iconSize,
                open = activePanel == CinemaPanel.More,
                hasActive = hasActiveMenuState,
                onClick = { onTogglePanel(CinemaPanel.More) },
            )
        }
    }
}

@Composable
private fun LikeQuickButton(state: PlayerUiState, actions: BiliSpaceActions, onInteraction: () -> Unit) {
    val palette = LocalBiliPalette.current
    val liked = state.detail?.isLiked == true
    SpatialTooltipBox("点赞（长按三连）") {
        Box(
            Modifier.size(BiliTokens.HitMin).clip(CircleShape)
                .background(if (liked) palette.pink.copy(alpha = .22f) else palette.controlFill)
                .likeGesture(state, { actions.toggleLike(); onInteraction() }, { actions.tripleAction(); onInteraction() }),
            contentAlignment = Alignment.Center,
        ) {
            BiliIcon(
                R.drawable.ic_bili_like,
                tint = if (liked) palette.pink else palette.primaryInk,
                contentDescription = if (liked) "取消点赞" else "点赞",
            )
        }
    }
}

@Composable
private fun MoreMenuButton(size: Dp, open: Boolean, hasActive: Boolean, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    val label = if (open) "收起更多功能" else "更多功能"
    val bg = when {
        open -> palette.pink.copy(alpha = 0.24f)
        hasActive -> palette.blue.copy(alpha = 0.22f)
        else -> palette.controlFill
    }
    val tint = when {
        open -> palette.pink
        hasActive -> palette.blue
        else -> palette.primaryInk
    }
    SpatialTooltipBox(label) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(bg)
                .semantics {
                    selected = open
                    if (hasActive) stateDescription = "有已启用的功能"
                }
                .biliClickable(radius = BiliTokens.PillRadius, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            BiliIcon(R.drawable.ic_bili_more, tint = tint, size = 24.dp, contentDescription = label)
            if (hasActive && !open) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 10.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(palette.pink),
                )
            }
        }
    }
}

internal val PlayerUiState.watchLaterLabel: String
    get() = if (isInWatchLater) "移出稍后再看" else "加入稍后再看"

@Composable
private fun MuteButton(muted: Boolean, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    val label = if (muted) "取消静音" else "静音"
    val ink = if (muted) palette.pinkInk else palette.primaryInk
    SpatialTooltipBox(label) {
        Box(
            Modifier.size(52.dp).background(if (muted) palette.pinkSoft else palette.controlFill, CircleShape)
                .semantics { contentDescription = label; selected = muted }
                .biliClickable(BiliTokens.PillRadius, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(26.dp)) {
                val unit = size.width / 24f
                val speaker = Path().apply {
                    moveTo(unit, 8 * unit)
                    lineTo(6 * unit, 8 * unit)
                    lineTo(12 * unit, 3 * unit)
                    lineTo(12 * unit, 21 * unit)
                    lineTo(6 * unit, 16 * unit)
                    lineTo(unit, 16 * unit)
                    close()
                }
                drawPath(speaker, ink)
                if (muted) {
                    drawLine(ink, Offset(15 * unit, 9 * unit), Offset(22 * unit, 16 * unit), 2 * unit)
                    drawLine(ink, Offset(15 * unit, 16 * unit), Offset(22 * unit, 9 * unit), 2 * unit)
                } else {
                    for (r in listOf(6 * unit, 10 * unit)) {
                        drawArc(ink, -48f, 96f, false, center - Offset(r, r), Size(2 * r, 2 * r), style = Stroke(2 * unit))
                    }
                }
            }
        }
    }
}

@Composable
internal fun CapsuleTextChip(
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    blue: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    Box(
        modifier = modifier
            .heightIn(min = BiliTokens.HitMin)
            .widthIn(min = if (compact) 56.dp else 72.dp)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(if (blue) palette.blueSoft else if (active) palette.pink.copy(alpha = 0.22f) else palette.controlFill)
            .semantics { selected = active }
            .biliClickable(radius = BiliTokens.PillRadius, onClick = onClick)
            .padding(horizontal = if (compact) 4.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = BiliType.mono(), color = if (blue) palette.blueInk else if (active) palette.pinkInk else palette.primaryInk, maxLines = 1)
    }
}
