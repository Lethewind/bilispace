package dev.lethewind.bilispace.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.PlaybackLoopMode
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.RelationStatus
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.VideoAspectMode

/** Smallest target in the menu and the danmaku settings, in every window size. */
internal val MenuHit = 48.dp
private val MenuGap = 3.dp
private val MenuHeading = 20.dp

private enum class MoreMenuPage(val label: String) { Common("常用"), Tools("画面与工具") }

internal enum class MoreMenuAction {
    Compose, ToggleDanmaku, DanmakuSettings, Subtitle, QuickNote, Like, Triple, Coin, Favorite, WatchLater,
    PreviousChapter, NextChapter, Rewind, Forward, Mute,
    Loop, Aspect, AbLoop, Mirror, Stereo, Theater, AudioOnly, Intro, Outro, Sponsor, Stage, Window,
    Timer, Stats, Share, Guide, Storyboard,
}

/** Holds only values, so a tile skips recomposition until something it shows has changed. */
internal data class MoreMenuItem(
    val action: MoreMenuAction,
    @DrawableRes val icon: Int,
    val label: String,
    val tooltip: String = label,
    val active: Boolean = false,
    val blue: Boolean = false,
    val enabled: Boolean = true,
)

internal data class MoreMenuGroup(val title: String, val items: List<MoreMenuItem>)

private val IntroSkipSteps = listOf(0, 30, 60, 90, 120)
private val OutroSkipSteps = listOf(0, 15, 30, 60, 90)

private fun List<Int>.after(current: Int): Int = firstOrNull { it > current } ?: first()

internal fun commonMenu(state: PlayerUiState, v2: UiV2PlayerExtra, controls: ControlLayout): List<MoreMenuGroup> {
    val detail = state.detail
    val danmaku = state.danmakuSettings.enabled
    val liked = detail?.isLiked == true
    val coined = detail?.isCoined == true
    val favorited = state.defaultFavorite?.containsVideo == true
    val interaction = listOf(
        MoreMenuItem(
            MoreMenuAction.Compose, R.drawable.ic_bili_comment,
            label = if (state.danmakuSending) "发送中…" else "发弹幕",
            tooltip = if (state.danmakuSending) "正在发送弹幕" else "发送弹幕",
            enabled = state.hasPart && !state.danmakuSending,
        ),
        MoreMenuItem(
            MoreMenuAction.ToggleDanmaku,
            if (danmaku) R.drawable.ic_bili_danmaku else R.drawable.ic_bili_danmaku_off,
            label = if (danmaku) "弹幕 · 开" else "弹幕 · 关",
            tooltip = if (danmaku) "关闭弹幕" else "开启弹幕",
            active = danmaku, blue = true,
        ),
        MoreMenuItem(MoreMenuAction.DanmakuSettings, R.drawable.ic_bili_tune, "弹幕设置"),
        MoreMenuItem(
            MoreMenuAction.Subtitle, R.drawable.ic_bili_subtitle,
            label = when {
                state.subtitleLoadFailed -> "重试字幕"
                state.subtitleMetadataLoading -> "字幕加载中"
                !v2.subtitleAvailable -> "暂无字幕"
                v2.subtitleEnabled -> "字幕 · 开"
                else -> "字幕"
            },
            tooltip = when {
                state.subtitleLoadFailed -> "字幕加载失败，点击重试"
                state.subtitleMetadataLoading -> "正在读取字幕信息"
                !v2.subtitleAvailable -> "暂无字幕"
                v2.subtitleEnabled -> "关闭字幕"
                else -> "开启 ${v2.subtitleLabel.ifBlank { "AI 字幕" }}"
            },
            active = v2.subtitleEnabled && v2.subtitleAvailable, blue = true,
            enabled = !state.subtitleMetadataLoading && (v2.subtitleAvailable || state.subtitleLoadFailed),
        ),
        MoreMenuItem(
            MoreMenuAction.QuickNote, R.drawable.ic_bili_note,
            label = "记一句",
            tooltip = "摘录当前字幕并记笔记",
            enabled = state.hasPart,
        ),
        MoreMenuItem(
            MoreMenuAction.Like, R.drawable.ic_bili_like, if (liked) "取消点赞" else "点赞",
            active = liked, enabled = detail != null && state.canInteract,
        ),
        MoreMenuItem(
            MoreMenuAction.Triple, if (state.canInteract) R.drawable.ic_bili_spark_tv else R.drawable.ic_bili_refresh,
            when (state.relationStatus) {
                RelationStatus.RETRY -> "重试同步"
                RelationStatus.LOADING -> "同步中"
                else -> "三连"
            },
            if (state.canInteract) "一键三连" else "重新同步互动状态",
            enabled = detail != null && state.relationStatus != RelationStatus.LOADING,
        ),
        MoreMenuItem(
            MoreMenuAction.Coin, R.drawable.ic_bili_coin, detail?.coinLabel ?: "投币",
            tooltip = if (detail?.canGiveCoin == true) "已投 ${detail.coinsGiven}/${detail.coinLimit} 枚，本次投 1 枚" else "已达投币上限",
            active = coined, enabled = detail?.canGiveCoin == true && state.canInteract,
        ),
        MoreMenuItem(
            MoreMenuAction.Favorite, R.drawable.ic_bili_star,
            label = state.favoriteLabel,
            active = favorited, enabled = detail != null && state.relationStatus != RelationStatus.LOADING,
        ),
        MoreMenuItem(
            MoreMenuAction.WatchLater, R.drawable.ic_bili_watch_later,
            label = if (!state.watchLaterSynced) "同步稍后" else if (state.isInWatchLater) "已加稍后" else "稍后再看",
            tooltip = state.watchLaterLabel,
            active = state.watchLaterSynced && state.isInWatchLater, blue = true, enabled = detail != null,
        ),
    )
    val shortcuts = buildList {
        add(MoreMenuItem(MoreMenuAction.Storyboard, R.drawable.ic_bili_grid, "摊开看", "摊开看画面墙",
            enabled = canOpenStoryboard(state)))
        if (state.chapters.isNotEmpty()) {
            add(MoreMenuItem(MoreMenuAction.PreviousChapter, R.drawable.ic_bili_prev_chapter, "上一章", "跳到上一章", enabled = state.seekable))
            add(MoreMenuItem(MoreMenuAction.NextChapter, R.drawable.ic_bili_next_chapter, "下一章", "跳到下一章", enabled = state.seekable))
        }
        // The wide transport bar already carries these.
        if (controls != ControlLayout.Wide) {
            add(MoreMenuItem(MoreMenuAction.Rewind, R.drawable.ic_bili_rewind, "后退 10 秒", enabled = state.seekable))
            add(MoreMenuItem(MoreMenuAction.Forward, R.drawable.ic_bili_forward, "前进 10 秒", enabled = state.seekable))
        }
        if (controls == ControlLayout.Narrow) {
            add(MoreMenuItem(MoreMenuAction.Mute, R.drawable.ic_bili_tune,
                if (state.isMuted) "取消静音" else "静音", active = state.isMuted))
        }
    }
    return listOf(MoreMenuGroup("弹幕与互动", interaction), MoreMenuGroup("快捷操作", shortcuts))
        .filter { it.items.isNotEmpty() }
}

internal fun toolsMenu(
    state: PlayerUiState,
    v2: UiV2PlayerExtra,
    settings: AppSettings,
    controls: ControlLayout,
): List<MoreMenuGroup> {
    val mode = state.playbackLoopMode
    val aspect = state.videoAspectMode
    val timer = state.sleepTimerOption
    val hasA = state.abLoopStartMs != null
    val looping = hasA && state.abLoopEndMs != null
    val intro = settings.skipIntroSec
    val outro = settings.skipOutroSec
    val playback = buildList {
        add(MoreMenuItem(
            MoreMenuAction.Loop, R.drawable.ic_bili_repeat,
            label = when (mode) {
                PlaybackLoopMode.AUTO_NEXT -> "连播"
                PlaybackLoopMode.SINGLE_LOOP -> "单集循环"
                PlaybackLoopMode.PAUSE_AFTER -> "播完暂停"
            },
            tooltip = "切换循环模式 · ${mode.label}",
            active = mode != PlaybackLoopMode.AUTO_NEXT,
        ))
        add(MoreMenuItem(MoreMenuAction.Aspect, R.drawable.ic_bili_window, aspect.label,
            "切换画面比例 · ${aspect.label}", active = aspect != VideoAspectMode.FIT))
        add(MoreMenuItem(
            MoreMenuAction.AbLoop, R.drawable.ic_bili_ab_loop,
            label = if (looping) "A-B ✓" else if (hasA) "设 B" else "A-B",
            tooltip = if (looping) "关闭 A-B 复读" else if (hasA) "设置 B 点" else "设置 A 点",
            active = hasA, blue = looping, enabled = looping || state.canSetLoop,
        ))
        add(MoreMenuItem(MoreMenuAction.Mirror, R.drawable.ic_bili_appearance, "镜像", "水平镜像画面",
            active = state.isMirrored))
        val compat = BuildConfig.FLAVOR == "compat3d"
        if (!compat) {
            add(MoreMenuItem(MoreMenuAction.Stereo, R.drawable.ic_bili_3d, "3D · ${v2.video3dMode.label}",
                "立体模式在空间影院中生效", active = v2.video3dMode != UiVideo3dMode.MONO))
        }
        add(MoreMenuItem(MoreMenuAction.Theater, R.drawable.ic_bili_theater,
            if (compat) "环境调暗" else "影院调暗",
            if (compat) state.cinemaActionLabel else if (state.theaterDimming) "退出影院调暗" else "影院调暗",
            active = state.theaterDimming))
        add(MoreMenuItem(MoreMenuAction.AudioOnly, R.drawable.ic_bili_headphones, "躺平听播",
            if (state.audioOnlyMode) "退出躺平听播" else "切入躺平听播", active = state.audioOnlyMode))
        add(MoreMenuItem(MoreMenuAction.Intro, R.drawable.ic_bili_skip,
            if (intro > 0) "片头 ${intro}秒" else "跳过片头",
            if (intro > 0) "自动跳过片头 · ${intro}秒" else "自动跳过片头 · 关", active = intro > 0))
        add(MoreMenuItem(MoreMenuAction.Outro, R.drawable.ic_bili_skip,
            if (outro > 0) "片尾 ${outro}秒" else "跳过片尾",
            if (outro > 0) "提前跳过片尾 · ${outro}秒" else "提前跳过片尾 · 关", active = outro > 0))
        add(MoreMenuItem(
            MoreMenuAction.Sponsor, R.drawable.ic_bili_skip, "跳过恰饭",
            tooltip = if (v2.sponsorBlockAutoSkip) "关闭自动跳过恰饭" else "开启自动跳过恰饭",
            active = v2.sponsorBlockAutoSkip, blue = true,
        ))
        if (!compat && controls != ControlLayout.Wide) {
            add(MoreMenuItem(MoreMenuAction.Stage, R.drawable.ic_bili_cinema, "全屏影院", state.cinemaActionLabel,
                active = v2.theaterStageActive))
        }
        // The flat build has a single Activity and no second window to move to.
        if (!compat) {
            val embedded = v2.hostMode == UiPlayerHostMode.EMBEDDED
            add(MoreMenuItem(MoreMenuAction.Window, R.drawable.ic_bili_window,
                if (embedded) "独立窗口" else "内嵌窗口",
                if (embedded) "切换到独立巨幕窗口" else "切换到主窗口内嵌播放"))
        }
    }
    val tools = buildList {
        add(MoreMenuItem(
            MoreMenuAction.Timer, R.drawable.ic_bili_history,
            label = when (timer) {
                SleepTimerOption.OFF -> "定时"
                SleepTimerOption.END_OF_VIDEO -> "本集后停"
                else -> formatBiliDuration(state.sleepTimerRemainingSec ?: timer.minutes * 60)
            },
            tooltip = "睡前定时关闭",
            active = timer != SleepTimerOption.OFF,
        ))
        add(MoreMenuItem(MoreMenuAction.Stats, R.drawable.ic_bili_speed, "统计", "播放统计信息",
            active = state.statsOverlayVisible))
        if (state.detail != null) {
            add(MoreMenuItem(MoreMenuAction.Share, R.drawable.ic_bili_qr, "扫码接力", "手机扫码接力 / 分享"))
        }
        add(MoreMenuItem(MoreMenuAction.Guide, R.drawable.ic_bili_info, "手势指南"))
    }
    return listOf(MoreMenuGroup("播放与画面", playback), MoreMenuGroup("工具与帮助", tools))
}

private data class MoreMenuGrid(val columns: Int, val tileHeight: Dp, val headings: Boolean, val height: Dp)

/**
 * One grid for both pages, so switching tabs moves neither the tabs nor the tiles. Gives up tile height, then
 * width, then headings, but never the 48dp target. Only when even that is too tall does the page scroll.
 * Sums rounded pixels as layout does, or fractional densities would leave a page scrolling by one pixel.
 */
private fun Density.moreMenuGrid(pages: Collection<List<MoreMenuGroup>>, width: Dp, height: Dp): MoreMenuGrid {
    val maxColumns = ((width + MenuGap) / (72.dp + MenuGap)).toInt().coerceAtLeast(1)
    val columns = minOf(if (width >= 560.dp) 5 else 4, maxColumns)
    fun grid(columns: Int, tile: Dp, headings: Boolean): MoreMenuGrid {
        val gap = MenuGap.roundToPx()
        fun block(items: Int): Int {
            val rows = (items + columns - 1) / columns
            return tile.roundToPx() * rows + gap * (rows - 1)
        }
        val tallest = pages.maxOf { groups ->
            if (!headings) block(groups.sumOf { it.items.size })
            else gap * (groups.size - 1) + groups.sumOf { MenuHeading.roundToPx() + block(it.items.size) }
        }
        return MoreMenuGrid(columns, tile, headings, tallest.toDp())
    }
    val candidates = sequence {
        yield(grid(columns, BiliTokens.HitCompact, true))
        for (headings in listOf(true, false)) for (n in columns..maxColumns) yield(grid(n, MenuHit, headings))
    }
    return candidates.firstOrNull { it.height <= height } ?: grid(maxColumns, MenuHit, false)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoreMenuPanel(
    controls: ControlLayout,
    contentSize: DpSize,
    feedback: String?,
    state: PlayerUiState,
    settings: AppSettings,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    v2Callbacks: UiV2Callbacks,
    onOpenPanel: (CinemaPanel) -> Unit,
    onShare: () -> Unit,
    onShowGuide: () -> Unit,
    onDismiss: () -> Unit,
    onInteraction: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    var page by remember { mutableStateOf(MoreMenuPage.Common) }
    val pages = mapOf(
        MoreMenuPage.Common to commonMenu(state, v2, controls),
        MoreMenuPage.Tools to toolsMenu(state, v2, settings, controls),
    )
    val perform by rememberUpdatedState<(MoreMenuAction) -> Unit> { action ->
        when (action) {
            MoreMenuAction.Compose -> onOpenPanel(CinemaPanel.Composer)
            MoreMenuAction.ToggleDanmaku -> actions.updateDanmakuSettings { it.copy(enabled = !it.enabled) }
            MoreMenuAction.DanmakuSettings -> onOpenPanel(CinemaPanel.Danmaku)
            MoreMenuAction.Subtitle -> if (state.subtitleLoadFailed) actions.requestSubtitleCues() else v2Callbacks.onToggleSubtitle()
            MoreMenuAction.QuickNote -> actions.captureSubtitleNote()
            MoreMenuAction.Like -> actions.toggleLike()
            MoreMenuAction.Triple -> if (state.relationStatus == RelationStatus.RETRY) actions.retryRelation() else actions.tripleAction()
            MoreMenuAction.Coin -> actions.giveCoin()
            MoreMenuAction.Favorite -> v2Callbacks.onToggleFavorite()
            MoreMenuAction.WatchLater -> actions.toggleWatchLater()
            MoreMenuAction.PreviousChapter -> actions.jumpChapter(-1)
            MoreMenuAction.NextChapter -> actions.jumpChapter(1)
            MoreMenuAction.Rewind -> actions.seekRelative(-10_000L)
            MoreMenuAction.Forward -> actions.seekRelative(10_000L)
            MoreMenuAction.Mute -> actions.toggleMute()
            MoreMenuAction.Loop -> actions.cyclePlaybackLoopMode()
            MoreMenuAction.Aspect -> actions.cycleVideoAspectMode()
            MoreMenuAction.AbLoop -> actions.setAbLoopPoint()
            MoreMenuAction.Mirror -> actions.toggleMirror()
            MoreMenuAction.Stereo -> onOpenPanel(CinemaPanel.Stereo)
            MoreMenuAction.Theater -> actions.toggleTheaterDimming()
            MoreMenuAction.AudioOnly -> { onDismiss(); actions.toggleAudioOnlyMode() }
            MoreMenuAction.Intro -> actions.updateSettings { it.copy(skipIntroSec = IntroSkipSteps.after(it.skipIntroSec)) }
            MoreMenuAction.Outro -> actions.updateSettings { it.copy(skipOutroSec = OutroSkipSteps.after(it.skipOutroSec)) }
            MoreMenuAction.Sponsor -> actions.toggleSponsorBlock()
            MoreMenuAction.Stage -> { onDismiss(); v2Callbacks.onEnterCinemaStage() }
            MoreMenuAction.Window -> {
                onDismiss()
                val detached = v2.hostMode == UiPlayerHostMode.EMBEDDED
                actions.updateSettings { it.copy(detachedPlayerWindow = detached) }
            }
            MoreMenuAction.Timer -> onOpenPanel(CinemaPanel.SleepTimer)
            MoreMenuAction.Stats -> actions.toggleStatsOverlay()
            MoreMenuAction.Share -> onShare()
            MoreMenuAction.Guide -> onShowGuide()
            MoreMenuAction.Storyboard -> onOpenPanel(CinemaPanel.Storyboard)
        }
        onInteraction()
    }
    val onAction = remember { { action: MoreMenuAction -> perform(action) } }

    // The header stays put. Feedback only replaces what is left of the tabs, so no target ever shifts.
    val roomy = contentSize.width >= 600.dp
    Row(
        Modifier.fillMaxWidth().height(BiliTokens.HitCompact),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (contentSize.width < 340.dp) Spacer(Modifier.weight(1f)) // Both tabs matter more than the title.
        else if (roomy || feedback == null) {
            Text("更多功能", style = BiliType.subtitle(), color = palette.primaryInk, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = if (roomy) Modifier else Modifier.weight(1f))
        }
        if (feedback != null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { ToastPill(feedback, compact = true) }
        } else if (roomy) FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MenuStatus("画质 ${state.qualityLabel()}")
            MenuStatus("倍速 ${formatSpeed(state.playbackSpeed)}", active = state.playbackSpeed != 1f)
            if (state.abLoopStartMs != null) {
                MenuStatus(if (state.abLoopEndMs != null) "A-B 复读中" else "已设 A 点", active = true)
            }
            if (state.isMirrored) MenuStatus("水平镜像", active = true)
            if (state.audioOnlyMode) MenuStatus("躺平听播", active = true)
            if (state.sleepTimerOption != SleepTimerOption.OFF) MenuStatus("定时 ${state.sleepTimerOption.label}", active = true)
            if (state.isMuted) MenuStatus("已静音", active = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MoreMenuPage.entries.forEach { entry -> MoreMenuTab(entry.label, page == entry) { page = entry; onInteraction() } }
        }
        SpatialTooltipIconButton(
            label = "关闭更多功能",
            modifier = Modifier.size(BiliTokens.HitCompact),
            icon = R.drawable.ic_bili_close,
            onClick = onDismiss,
            iconSize = 20.dp,
        )
    }
    Spacer(Modifier.height(MenuGap))

    val bodyHeight = (contentSize.height - BiliTokens.HitCompact - MenuGap).coerceAtLeast(0.dp)
    val grid = with(LocalDensity.current) { moreMenuGrid(pages.values, contentSize.width, bodyHeight) }
    key(page) {
        val scroll = rememberScrollState()
        Column(
            Modifier.fillMaxWidth().height(minOf(grid.height, bodyHeight))
                .scrollThumb(scroll, palette.tertiaryInk, 3.dp, 4.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(MenuGap),
        ) {
            val groups = pages.getValue(page)
            if (grid.headings) groups.forEach { group ->
                Column {
                    Text(
                        text = group.title,
                        style = BiliType.caption(),
                        color = palette.tertiaryInk,
                        modifier = Modifier.height(MenuHeading).padding(start = 4.dp),
                    )
                    MoreMenuTiles(group.items, grid, contentSize.width, onAction)
                }
            } else MoreMenuTiles(groups.flatMap { it.items }, grid, contentSize.width, onAction)
        }
    }
}

@Composable
private fun MoreMenuTab(label: String, active: Boolean, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    Box(
        Modifier.height(BiliTokens.HitCompact).widthIn(min = BiliTokens.CompactButtonMinWidth)
            .background(if (active) palette.selectFill else palette.controlFill, CircleShape)
            .semantics { selected = active }
            .biliClickable(BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = BiliType.meta().copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = if (active) palette.primaryInk else palette.secondaryInk, maxLines = 1)
    }
}

/** Slimmer than [BiliPill]: two lines have to fit beside the tabs. */
@Composable
private fun MenuStatus(label: String, active: Boolean = false) {
    val palette = LocalBiliPalette.current
    Text(
        label, style = BiliType.caption(), color = if (active) palette.blueInk else palette.secondaryInk, maxLines = 1,
        modifier = Modifier.background(if (active) palette.blueSoft else palette.controlFill, CircleShape)
            .padding(horizontal = 8.dp, vertical = 1.dp),
    )
}

@Composable
private fun MoreMenuTiles(items: List<MoreMenuItem>, grid: MoreMenuGrid, width: Dp, onAction: (MoreMenuAction) -> Unit) {
    val stacked = (width - MenuGap * (grid.columns - 1)) / grid.columns < 106.dp
    Column(verticalArrangement = Arrangement.spacedBy(MenuGap)) {
        items.chunked(grid.columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(MenuGap)) {
                row.forEach { item ->
                    key(item.action) { MoreMenuTile(item, stacked, Modifier.weight(1f).height(grid.tileHeight), onAction) }
                }
                // Keep a short last row on the same columns.
                repeat(grid.columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// Installed only by composition tests. No effect is scheduled in the player by default.
internal val LocalMoreMenuTileObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
private fun MoreMenuTile(item: MoreMenuItem, stacked: Boolean, modifier: Modifier, onAction: (MoreMenuAction) -> Unit) {
    val palette = LocalBiliPalette.current
    val bg = when {
        !item.enabled || !item.active -> palette.controlFill
        item.blue -> palette.blueSoft
        else -> palette.selectFill
    }
    val ink = when {
        !item.enabled -> palette.secondaryInk.copy(alpha = 0.65f)
        !item.active -> palette.primaryInk
        item.blue -> palette.blueInk
        else -> palette.primaryInk
    }
    LocalMoreMenuTileObserver.current?.let { observer -> SideEffect { observer(item.label) } }
    val icon: @Composable () -> Unit = {
        Box {
            BiliIcon(item.icon, tint = ink, size = if (stacked) 18.dp else 20.dp)
            if (item.active) {
                Box(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp)
                    .size(6.dp).background(ink, CircleShape))
            }
        }
    }
    val label: @Composable () -> Unit = {
        Text(
            text = item.label,
            style = BiliType.meta().copy(
                fontSize = if (stacked) 12.sp else 14.sp,
                lineHeight = if (stacked) 16.sp else 19.sp,
                fontWeight = if (item.active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    SpatialTooltipBox(item.tooltip, modifier = modifier, enabled = item.enabled, highlightRadius = BiliTokens.ControlRadius) {
        val target = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(BiliTokens.ControlRadius))
            .background(bg)
            .semantics {
                contentDescription = item.tooltip
                selected = item.active
            }
            .biliClickable(radius = BiliTokens.ControlRadius, enabled = item.enabled) { onAction(item.action) }
        // Narrow columns put the icon on top and leave the full width to the label.
        if (stacked) Column(
            target.padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon()
            label()
        } else Row(
            target.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            label()
        }
    }
}
