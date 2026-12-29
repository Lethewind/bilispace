package dev.lethewind.bilispace.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.QualityOption
import dev.lethewind.bilispace.model.VideoChapter
import kotlin.math.abs

private val DefaultQualities = listOf(
    QualityOption(qn = 120, label = "4K", needsLogin = true, needsVip = true),
    QualityOption(qn = 116, label = "1080P60", needsLogin = true, needsVip = true),
    QualityOption(qn = 80, label = "1080P", needsLogin = true),
    QualityOption(qn = 64, label = "720P"),
)

internal val SpeedOptions = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/** The next speed of the panel above or below [current], or null at the end of the list. */
internal fun adjacentSpeed(current: Float, faster: Boolean): Float? =
    if (faster) SpeedOptions.firstOrNull { it > current + 0.01f } else SpeedOptions.lastOrNull { it < current - 0.01f }

internal fun PlayerUiState.qualityOptions(): List<QualityOption> =
    streamInfo?.availableQualities?.takeIf { it.isNotEmpty() } ?: DefaultQualities

internal fun PlayerUiState.qualityLabel(): String =
    qualityOptions().firstOrNull { it.qn == selectedQn }?.label
        ?: DefaultQualities.firstOrNull { it.qn == selectedQn }?.label
        ?: "自动"

internal fun formatSpeed(speed: Float): String {
    val text = if (abs(speed - speed.toInt()) < 0.001f) "${speed.toInt()}.0" else "$speed"
    return "${text}x"
}

internal val PopoverInset = 16.dp

internal val BiliSpatialPalette.cinemaGlass: Color
    get() = floatingGlass.copy(alpha = if (isLight) .99f else .95f)

/** Rows can end exactly at the fold in a short window. The thumb is then the only sign of more below. */
internal fun Modifier.scrollThumb(state: ScrollState, color: Color, offset: Dp, inset: Dp) = drawWithContent {
    drawContent()
    val hidden = state.maxValue
    if (hidden in 1 until Int.MAX_VALUE) {
        val track = size.height - inset.toPx() * 2
        val thumb = track * size.height / (size.height + hidden)
        val width = 3.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width + offset.toPx() - width / 2, inset.toPx() + (track - thumb) * state.value / hidden),
            size = Size(width, thumb),
            cornerRadius = CornerRadius(width / 2),
        )
    }
}

@Composable
internal fun PopoverSurface(
    maxWidth: Dp = 520.dp,
    padding: Dp = 20.dp,
    scrollState: ScrollState? = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .widthIn(min = 320.dp, max = maxWidth)
            .biliThemedGlass(
                fill = palette.cinemaGlass,
                radius = BiliTokens.WindowRadius, elevation = 8.dp,
            )
            .then(
                if (scrollState == null) Modifier
                else Modifier.scrollThumb(scrollState, palette.tertiaryInk, (-3).dp, BiliTokens.WindowRadius)
                    .verticalScroll(scrollState),
            )
            .padding(padding),
        content = content,
    )
}

@Composable
internal fun QuickJumpPanel(
    durationMs: Long,
    chapters: List<VideoChapter>,
    actions: BiliSpaceActions,
    onClose: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    fun jump(targetMs: Long) {
        actions.seekTo(targetMs)
        onClose()
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("精准空降", style = BiliType.title(), color = palette.primaryInk)
        Spacer(Modifier.width(14.dp))
        BiliPill("总长 ${formatPlaybackTime(durationMs)}", container = palette.blueSoft, content = palette.blueInk)
        Spacer(Modifier.weight(1f))
        Box(
            Modifier.size(48.dp).background(palette.controlFill, CircleShape)
                .semantics { contentDescription = "关闭精准空降" }
                .biliClickable(radius = BiliTokens.PillRadius, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Text("×", style = BiliType.title(), color = palette.primaryInk)
        }
    }
    QuickJumpRow("快捷步进") {
        items(listOf(-60, -15, 15, 60)) { sec ->
            CapsuleTextChip(if (sec > 0) "+${sec}s" else "${sec}s", false, Modifier.fillParentMaxWidth(0.235f)) {
                actions.seekRelative(sec * 1_000L)
            }
        }
    }
    QuickJumpRow("比例直达") {
        items(listOf(0, 25, 50, 75, 90)) { percent ->
            val target = quickJumpPercentTargetMs(durationMs, percent)
            CapsuleTextChip("$percent% · ${formatPlaybackTime(target)}", false, Modifier.widthIn(min = 122.dp), blue = true) {
                jump(target)
            }
        }
    }
    val sortedChapters = remember(chapters) { chapters.sortedBy { it.fromSec } }
    if (sortedChapters.isNotEmpty()) {
        QuickJumpRow("章节速跳") {
            items(sortedChapters) { chapter ->
                val target = chapter.fromSec * 1_000L
                CapsuleTextChip("${formatPlaybackTime(target)} · ${chapter.title}", false, Modifier.widthIn(max = 280.dp)) {
                    jump(target)
                }
            }
        }
    }
}

@Composable
private fun QuickJumpRow(label: String, content: LazyListScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = BiliType.body(), color = LocalBiliPalette.current.secondaryInk, modifier = Modifier.width(92.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun PanelTitle(text: String, hint: String? = null) {
    val palette = LocalBiliPalette.current
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp)) {
        Text(text = text, style = BiliType.subtitle(), color = palette.primaryInk)
        if (hint != null) {
            Spacer(Modifier.width(10.dp))
            Text(text = hint, style = BiliType.meta(), color = palette.tertiaryInk)
        }
    }
}

internal fun qualityPanelHint(
    options: List<QualityOption>,
    userLoggedIn: Boolean,
    userIsVip: Boolean,
): String? {
    val hasVipTier = options.any { it.needsVip || it.qn >= 112 }
    val hasLoginTier = options.any { it.needsLogin || it.qn >= 80 }
    return when {
        userLoggedIn && userIsVip -> if (hasVipTier) "大会员画质已解锁" else null
        userLoggedIn -> if (hasVipTier) "高码率画质需大会员" else null
        hasVipTier -> "大会员画质需登录"
        hasLoginTier -> "高画质需登录"
        else -> null
    }
}

@Composable
internal fun QualityPanel(
    state: PlayerUiState,
    onSelect: (Int) -> Unit,
    userLoggedIn: Boolean = false,
    userIsVip: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    val options = state.qualityOptions()
    PanelTitle("清晰度", qualityPanelHint(options, userLoggedIn, userIsVip))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val selected = option.qn == state.selectedQn
            SpatialTooltipBox("切换至${option.label}", highlightRadius = BiliTokens.ControlRadius) {
                Row(
                    modifier = Modifier
                        .width(320.dp)
                        .heightIn(min = BiliTokens.HitMin)
                        .clip(RoundedCornerShape(BiliTokens.ControlRadius))
                        .background(if (selected) palette.selectFill else Color.Transparent)
                        .semantics { this.selected = selected }
                        .biliClickable(radius = BiliTokens.ControlRadius, cue = BiliCue.Select, role = Role.RadioButton) { onSelect(option.qn) }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = option.label,
                        style = BiliType.body().copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                        color = palette.primaryInk,
                        modifier = Modifier.weight(1f),
                    )
                    if (option.needsVip) {
                        BiliPill(text = "大会员", container = palette.controlFill, content = palette.pinkInk)
                        Spacer(Modifier.width(8.dp))
                    } else if (option.needsLogin) {
                        BiliPill(text = "登录", container = palette.blueSoft, content = palette.blueInk)
                        Spacer(Modifier.width(8.dp))
                    }
                    if (selected) BiliIcon(R.drawable.ic_bili_check, tint = palette.pink, size = 22.dp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedPanel(current: Float, onSelect: (Float) -> Unit) {
    PanelTitle("播放速度")
    FlowRow(
        modifier = Modifier.width(360.dp),
        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
        verticalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
    ) {
        SpeedOptions.forEach { speed ->
            SpatialTooltipBox("播放倍速 ${formatSpeed(speed)}") {
                BiliChoiceChip(
                    label = formatSpeed(speed),
                    selected = abs(speed - current) < 0.01f,
                    onClick = { onSelect(speed) },
                    minHeight = BiliTokens.HitMin,
                    modifier = Modifier.width(104.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DanmakuSettingsPanel(
    settings: DanmakuSettings,
    editing: Boolean,
    onSelectPanel: (CinemaPanel) -> Unit,
    onChange: ((DanmakuSettings) -> DanmakuSettings) -> Unit,
) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 640.dp
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (editing) {
                BiliChoiceChip("返回弹幕设置", false, { onSelectPanel(CinemaPanel.Danmaku) }, minHeight = MenuHit, option = false)
                KeywordFilter(settings.blockKeywords, onChange, compact = true)
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 4.dp)) {
                Text("弹幕设置", style = BiliType.subtitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
                BiliChoiceChip("防遮挡", settings.protectPicture, {
                    onChange { it.copy(protectPicture = !it.protectPicture) }
                }, minHeight = MenuHit)
                Spacer(Modifier.width(12.dp))
                Text(if (settings.enabled) "已开启" else "已关闭", style = BiliType.meta(), color = palette.tertiaryInk)
                Spacer(Modifier.width(12.dp))
                SpatialTooltipBox(if (settings.enabled) "关闭弹幕" else "开启弹幕") {
                    BiliSwitch(checked = settings.enabled, onCheckedChange = { on -> onChange { it.copy(enabled = on) } })
                }
            }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    DanmakuAppearance(settings, onChange, Modifier.weight(1f))
                    DanmakuFilters(settings, onChange, Modifier.weight(1f)) { onSelectPanel(CinemaPanel.BlockKeywords) }
                }
            } else {
                DanmakuAppearance(settings, onChange, Modifier.fillMaxWidth())
                DanmakuFilters(settings, onChange, Modifier.fillMaxWidth()) { onSelectPanel(CinemaPanel.BlockKeywords) }
            }
        }
    }
}

@Composable
private fun DanmakuAppearance(
    settings: DanmakuSettings,
    onChange: ((DanmakuSettings) -> DanmakuSettings) -> Unit,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingRow("不透明度", listOf("30%" to 0.3f, "55%" to 0.55f, "85%" to 0.85f, "100%" to 1f), settings.opacity) { v -> onChange { it.copy(opacity = v) } }
        SettingRow("字号", listOf("小" to 0.8f, "标准" to 1f, "大" to 1.25f, "特大" to 1.5f), settings.fontScale) { v -> onChange { it.copy(fontScale = v) } }
        SettingRow("显示区域", listOf("1/4" to 0.25f, "半屏" to 0.5f, "3/4" to 0.75f, "满屏" to 1f), settings.displayAreaFraction) { v -> onChange { it.copy(displayAreaFraction = v) } }
        SettingRow("速度", listOf("慢" to 0.75f, "标准" to 1f, "快" to 1.35f, "极快" to 1.75f), settings.speedMultiplier) { v -> onChange { it.copy(speedMultiplier = v) } }
    }
}

@Composable
private fun DanmakuFilters(
    settings: DanmakuSettings,
    onChange: ((DanmakuSettings) -> DanmakuSettings) -> Unit,
    modifier: Modifier,
    onManageKeywords: () -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingRow(
            "同屏上限",
            listOf(24, 48, 96, DanmakuSettings.MAX_ON_SCREEN).map { it.toString() to it.toFloat() },
            settings.screenLimit.toFloat(),
        ) { v -> onChange { it.copy(maxOnScreen = v.toInt()) } }
        OptionRow("弹幕类型") {
            DanmakuOption("顶部弹幕", "顶部", settings.showTop) { onChange { it.copy(showTop = !it.showTop) } }
            DanmakuOption("底部弹幕", "底部", settings.showBottom) { onChange { it.copy(showBottom = !it.showBottom) } }
            DanmakuOption("彩色弹幕", "彩色", settings.showColor) { onChange { it.copy(showColor = !it.showColor) } }
        }
        BiliChoiceChip(
            "管理屏蔽词（${settings.blockKeywords.size}）", false, onManageKeywords,
            Modifier.fillMaxWidth(), minHeight = MenuHit, option = false,
        )
    }
}

@Composable
private fun SettingRow(label: String, options: List<Pair<String, Float>>, current: Float, onPick: (Float) -> Unit) {
    val nearest = options.minByOrNull { abs(it.second - current) }?.second
    OptionRow(label) {
        options.forEach { (text, value) ->
            DanmakuOption("$label $text", text, value == nearest) { onPick(value) }
        }
    }
}

/** The label sits beside its options, so 48dp targets take no more height than the old stacked rows. */
@Composable
private fun OptionRow(label: String, options: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = BiliType.meta(), color = LocalBiliPalette.current.secondaryInk, maxLines = 1,
            modifier = Modifier.width(60.dp))
        options()
    }
}

@Composable
private fun RowScope.DanmakuOption(hint: String, text: String, active: Boolean, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    SpatialTooltipBox(hint, Modifier.weight(1f)) {
        Box(
            Modifier.fillMaxWidth().height(MenuHit)
                .background(if (active) palette.blueSoft else palette.controlFill, CircleShape)
                .semantics { selected = active }
                .biliClickable(BiliTokens.PillRadius, cue = BiliCue.Select, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = BiliType.meta(), color = if (active) palette.blueInk else palette.primaryInk, maxLines = 1)
        }
    }
}
