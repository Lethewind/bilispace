package dev.lethewind.bilispace.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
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
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.VideoCard

@Composable
internal fun ResumePill(positionMs: Long, onRestart: () -> Unit) {
    RestartPill("已从 ${formatPlaybackTime(positionMs)} 继续播放", "重头看", onRestart)
}

@Composable
internal fun IntroSkipPill(sec: Int, onRestart: () -> Unit) {
    RestartPill("已跳过片头 ${formatPlaybackTime(sec * 1_000L)}", "从头看", onRestart)
}

@Composable
private fun RestartPill(message: String, label: String, onRestart: () -> Unit) {
    val palette = LocalBiliPalette.current
    Row(
        Modifier.biliThemedGlass(palette.floatingGlass, BiliTokens.PillRadius)
            .padding(start = 20.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, style = BiliType.body(), color = palette.primaryInk)
        Text(
            label, style = BiliType.subtitle(), color = palette.pinkInk,
            modifier = Modifier.background(palette.pinkSoft, CircleShape)
                .biliClickable(radius = BiliTokens.PillRadius, onClick = onRestart)
                .padding(horizontal = 18.dp, vertical = 18.dp),
        )
    }
}

@Composable
internal fun UpNextCard(video: VideoCard, countdown: Int, watchLater: Boolean, actions: BiliSpaceActions) {
    val palette = LocalBiliPalette.current
    Row(
        Modifier.widthIn(max = 428.dp).biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, 6.dp)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(134.dp).clip(RoundedCornerShape(BiliTokens.ControlRadius))) {
            BiliCoverImage(video.coverUrl, contentDescription = video.title)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (watchLater) {
                    Text("稍后再看连播", style = BiliType.caption(), color = palette.pinkInk, maxLines = 1,
                        modifier = Modifier.background(palette.pinkSoft, CircleShape).padding(horizontal = 8.dp, vertical = 4.dp))
                }
                Text("$countdown 秒后即将播放", style = BiliType.meta(), color = palette.blueInk)
            }
            Text(video.title, style = BiliType.subtitle(), color = palette.primaryInk,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(video.authorName, style = BiliType.meta(), color = palette.secondaryInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BiliTextButton("立即播放", onClick = actions::playUpNextNow, modifier = Modifier.weight(1.4f))
                BiliTextButton("取消", onClick = actions::cancelUpNext, modifier = Modifier.weight(1f), primary = false)
            }
        }
    }
}

@Composable
internal fun CanvasInfoStrip(
    width: Dp,
    state: PlayerUiState,
    v2: UiV2PlayerExtra,
    feedback: String?,
    onUploader: (Long, String) -> Unit,
    onDetails: () -> Unit,
    onClose: () -> Unit,
) {
    val embedded = v2.hostMode == UiPlayerHostMode.EMBEDDED
    val detail = state.detail
    val iconsOnly = width < 360.dp
    val showUploader = !embedded || width >= (if (state.companionOpen) 620.dp else 560.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(BiliMediaColors.ScrimStrong, BiliMediaColors.ScrimMid, Color.Transparent)))
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (embedded) {
            SpatialTooltipBox(label = "返回列表", placement = SpatialTooltipPlacement.Above) {
                Row(
                    modifier = Modifier
                        .heightIn(min = BiliTokens.HitMin)
                        .clip(RoundedCornerShape(BiliTokens.PillRadius))
                        .background(BiliMediaColors.ScrimStrong)
                        .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Close, onClick = onClose)
                        .padding(start = 14.dp, end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliIcon(R.drawable.ic_bili_back, tint = Color.White, size = 24.dp, contentDescription = "返回列表")
                    if (!iconsOnly) {
                        Spacer(Modifier.width(6.dp))
                        Text(text = "返回列表", style = BiliType.body().copy(fontWeight = FontWeight.SemiBold), color = Color.White, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.width(BiliTokens.GapMin))
        }
        if (feedback != null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { ToastPill(feedback, compact = true) }
        } else Column(Modifier.weight(1f)) {
            Text(
                text = detail?.title ?: "",
                style = BiliType.subtitle().copy(fontSize = 20.sp, lineHeight = 26.sp),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Spacer(Modifier.height(4.dp))
                val part = detail.parts.getOrNull(state.currentPartIndex)
                val meta = buildString {
                    if (detail.parts.size > 1 && part != null) append("P${part.page} ${part.title}  ·  ")
                    append("${formatBiliCount(detail.viewCount)} 播放  ·  ${formatBiliCount(detail.danmakuCount)} 弹幕")
                }
                Text(text = meta, style = BiliType.meta(), color = BiliMediaColors.SecondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(BiliTokens.GapMin))
        if (detail != null && showUploader && feedback == null) {
            UploaderPill(detail, onUploader, Modifier.widthIn(max = 210.dp), onVideo = true)
            Spacer(Modifier.width(BiliTokens.GapMin))
        }
        if (embedded) {
            val label = if (state.companionOpen) "收起详情" else "详情 / 评论"
            SpatialTooltipBox(label = label) {
                Row(
                    Modifier.height(BiliTokens.HitMin).clip(CircleShape).background(BiliMediaColors.ScrimStrong)
                        .biliClickable(radius = BiliTokens.PillRadius, onClick = onDetails)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliIcon(R.drawable.ic_bili_comment, tint = Color.White, size = 22.dp, contentDescription = if (iconsOnly) label else null)
                    if (!iconsOnly) {
                        Spacer(Modifier.width(8.dp))
                        Text(label, style = BiliType.meta(), color = Color.White, maxLines = 1)
                    }
                }
            }
        } else {
            BiliPill(text = state.qualityLabel(), container = BiliMediaColors.QualityFill, content = BiliMediaColors.QualityInk, style = BiliType.mono())
            Spacer(Modifier.width(BiliTokens.GapMin))
            SpatialTooltipIconButton(
                label = if (state.companionOpen) "收起伴随栏" else "展开伴随栏（选集 · 弹幕 · 热评 · 推荐）",
                icon = R.drawable.ic_bili_companion,
                active = state.companionOpen,
                accent = LocalBiliPalette.current.blue,
                container = BiliMediaColors.ScrimStrong,
                contentColor = Color.White,
                onClick = onDetails,
            )
            Spacer(Modifier.width(BiliTokens.GapSection))
            SpatialTooltipIconButton(
                label = "关闭",
                icon = R.drawable.ic_bili_close,
                onClick = onClose,
                cue = BiliCue.Close,
                container = BiliMediaColors.CloseFill,
                contentColor = Color.White,
                placement = SpatialTooltipPlacement.Above,
            )
        }
    }
}

@Composable
internal fun ToastHost(message: String?, modifier: Modifier = Modifier) {
    var lastMessage by remember { mutableStateOf("") }
    if (message != null) lastMessage = message
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
        modifier = modifier,
    ) {
        ToastPill(lastMessage, compact = false)
    }
}

@Composable
internal fun ToastPill(message: String, compact: Boolean) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier.widthIn(max = 480.dp)
            .semantics(mergeDescendants = true) {}
            .biliThemedGlass(
                fill = if (compact) palette.blueSoft.compositeOver(palette.cinemaGlass) else palette.cinemaGlass,
                radius = BiliTokens.PillRadius, elevation = if (compact) 0.dp else 4.dp,
            )
            .padding(horizontal = if (compact) 10.dp else 24.dp, vertical = if (compact) 5.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(palette.pink))
        Spacer(Modifier.width(10.dp))
        Text(
            text = message, style = if (compact) BiliType.meta() else BiliType.body(),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun StageErrorCard(
    message: String,
    onRetry: () -> Unit,
    onChangeQuality: () -> Unit,
    onClose: () -> Unit,
    closeLabel: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(modifier.widthIn(max = 520.dp)) {
        val compact = maxHeight < 340.dp
        // The top strip already provides close/back when the canvas is narrow.
        val showCloseButton = maxWidth >= 480.dp
        Column(
            modifier = Modifier
                .biliThemedGlass(fill = palette.floatingGlass, radius = BiliTokens.WindowRadius)
                .padding(horizontal = 20.dp, vertical = if (compact) 10.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!compact) {
                Box(Modifier.size(72.dp).clip(CircleShape).background(palette.dangerContainer), contentAlignment = Alignment.Center) {
                    BiliIcon(R.drawable.ic_bili_warning, tint = palette.danger, size = 34.dp)
                }
                Spacer(Modifier.height(16.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (compact) {
                    BiliIcon(R.drawable.ic_bili_warning, tint = palette.danger, size = 22.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(text = "播放出错了", style = if (compact) BiliType.subtitle() else BiliType.title(), color = palette.primaryInk)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                modifier = Modifier.weight(1f, fill = false),
                style = if (compact) BiliType.meta() else BiliType.body(),
                color = palette.secondaryInk,
                textAlign = TextAlign.Center,
                maxLines = if (compact) 2 else 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(if (compact) 8.dp else BiliTokens.GapSection))
            Row(horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapMin)) {
                if (showCloseButton) {
                    SpatialTooltipBox(closeLabel) {
                        BiliTextButton(text = closeLabel, primary = false, cue = BiliCue.Close, onClick = onClose)
                    }
                }
                SpatialTooltipBox("切换清晰度") {
                    BiliTextButton(text = "切换清晰度", primary = false, onClick = onChangeQuality)
                }
                SpatialTooltipBox("重试") {
                    BiliTextButton(text = "重试", icon = R.drawable.ic_bili_refresh, onClick = onRetry)
                }
            }
        }
    }
}
