package dev.lethewind.bilispace.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.RelationStatus
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.VideoDetail
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import dev.lethewind.bilispace.state.filterDanmaku
import kotlinx.coroutines.launch

@Composable
internal fun UploaderPill(
    detail: VideoDetail,
    onOpen: (Long, String) -> Unit,
    modifier: Modifier = Modifier,
    onVideo: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    if (detail.authorMid <= 0) return
    SpatialTooltipBox(label = "进入 UP 主投稿空间", modifier = modifier) {
        Row(
            Modifier.height(BiliTokens.HitMin).clip(CircleShape)
                .background(if (onVideo) BiliMediaColors.Plate else palette.controlFill)
                .biliClickable(radius = BiliTokens.PillRadius) { onOpen(detail.authorMid, detail.authorName) }
                .padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BiliAvatarImage(url = detail.authorFaceUrl, name = detail.authorName, size = 38.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = detail.authorName,
                style = BiliType.meta().copy(fontWeight = FontWeight.Bold),
                color = if (onVideo) Color.White else palette.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
private fun ChapterList(state: PlayerUiState, actions: BiliSpaceActions) {
    val palette = LocalBiliPalette.current
    val chapters = state.chapters
    // Chapter boundaries are whole seconds. Keep the sidebars on the window snapshot.
    val active = chapters.chapterAt(state.positionMs)
    val index = chapters.indexOf(active)
    val scroll = rememberLazyListState()
    LaunchedEffect(chapters, index) {
        scroll.scrollToItem((index - 1).coerceAtLeast(0))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("章节", style = BiliType.subtitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
            Text(if (index < 0) "共 ${chapters.size} 节" else "${index + 1} / ${chapters.size}",
                style = BiliType.mono(), color = palette.secondaryInk)
        }
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 196.dp),
            state = scroll,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(chapters, key = { it.fromSec }) { chapter ->
                val playing = chapter == active
                Row(
                    Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin)
                        .background(if (playing) palette.selectFill else palette.insetSurface,
                            RoundedCornerShape(BiliTokens.ControlRadius))
                        .semantics { selected = playing }
                        .biliClickable(enabled = state.seekable, cue = BiliCue.Select) { actions.seekTo(chapter.fromSec * 1000L) }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(formatPlaybackTime(chapter.fromSec * 1000L), style = BiliType.mono(),
                        color = if (playing) palette.primaryInk else palette.secondaryInk)
                    Text(chapter.title, style = BiliType.body(), color = palette.primaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (playing) BiliIcon(R.drawable.ic_bili_play, tint = palette.pinkInk, size = 18.dp)
                }
            }
        }
    }
}

@Composable
internal fun EmbeddedDetails(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    callbacks: UiV2Callbacks,
) {
    val palette = LocalBiliPalette.current
    val detail = state.detail
    // Not tied to the video: the next episode opens on the tab it was picked from.
    var intro by remember {
        mutableStateOf(
            state.activeCommentThread == null &&
                state.companionTab != CompanionTab.DANMAKU &&
                state.companionTab != CompanionTab.NOTES,
        )
    }
    LaunchedEffect(state.companionTab) {
        if (state.companionTab == CompanionTab.NOTES) intro = false
    }
    val threadOpen = state.activeCommentThread != null
    BoxWithConstraints(
        Modifier.size(BiliTokens.CompanionWidth, BiliTokens.CompanionHeight)
            .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius),
    ) {
        val short = maxHeight < 680.dp
        val inset = when {
            short && !intro -> 2.dp
            short -> 6.dp
            else -> 12.dp
        }
        Column(Modifier.fillMaxSize().padding(vertical = inset), verticalArrangement = Arrangement.spacedBy(inset)) {
            if (!threadOpen) {
                EmbeddedDetailsHeader(state, actions, v2, callbacks, short, intro) { intro = it }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
                when {
                    threadOpen || (!intro && state.companionTab == CompanionTab.COMMENTS) -> CommentsTab(state, actions, compact = short)
                    intro -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (detail != null) {
                            item { Text(detail.title, style = BiliType.subtitle(), color = palette.primaryInk) }
                            item {
                                Text(
                                    "${formatBiliCount(detail.viewCount)} 播放  ·  ${formatBiliCount(detail.danmakuCount)} 弹幕",
                                    style = BiliType.meta(), color = palette.tertiaryInk,
                                )
                            }
                            item { VideoDescription(detail, state.linkDurationSec, actions) }
                        } else item { DetailPending(state, actions) }
                    }
                    state.companionTab == CompanionTab.DANMAKU -> DanmakuListTab(state, actions)
                    state.companionTab == CompanionTab.PARTS -> PartsTab(state, actions)
                    state.companionTab == CompanionTab.NOTES -> SubtitleNotesPanel(state, actions)
                    else -> RelatedTab(state, actions, callbacks.onOpenUploaderSpace)
                }
            }
        }
    }
}

@Composable
private fun CloseDetailsButton(actions: BiliSpaceActions, size: Dp) = SpatialTooltipIconButton(
    label = "关闭详情", modifier = Modifier.size(size), icon = R.drawable.ic_bili_close,
    onClick = actions::closeCompanion, container = Color.Transparent,
)

@Composable
private fun EmbeddedDetailsHeader(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    callbacks: UiV2Callbacks,
    short: Boolean,
    intro: Boolean,
    onIntroChange: (Boolean) -> Unit,
) {
    val palette = LocalBiliPalette.current
    val detail = state.detail
    val height = if (short) BiliTokens.HitCompact else BiliTokens.HitMin
    // Leave more than half a short window for reading: drop the uploader row, never its close button.
    val reading = !intro && (state.companionTab == CompanionTab.COMMENTS || state.companionTab == CompanionTab.PARTS)
    val merged = short && reading
    if (!merged) Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (detail != null && detail.authorMid > 0) {
            UploaderPill(detail, callbacks.onOpenUploaderSpace, Modifier.weight(1f).height(height))
            if (state.canInteract) {
                Spacer(Modifier.width(6.dp))
                val label = if (detail.isFollowing) "已关注" else "关注"
                SpatialTooltipBox(if (detail.isFollowing) "取消关注" else "关注 UP 主") {
                    BiliChoiceChip(
                        label = label, selected = detail.isFollowing,
                        minHeight = height, onClick = actions::toggleFollowUp, option = false,
                    )
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        CloseDetailsButton(actions, height)
    }
    if (detail != null || merged) Row(verticalAlignment = Alignment.CenterVertically) {
        if (detail == null) Spacer(Modifier.weight(1f)) else BoxWithConstraints(Modifier.weight(1f)) {
            // PICO Subwindow is 360dp wide. Give each action a full 60dp even there, or about 50dp when
            // the close button shares the row, so that no action is pushed out of view.
            val rowWidth = maxOf((if (merged) 48.dp else BiliTokens.HitMin) * 6, maxWidth)
            Row(Modifier.horizontalScroll(rememberScrollState()).width(rowWidth).height(if (short) 56.dp else 64.dp)) {
                when (state.relationStatus) {
                    RelationStatus.RETRY -> DetailAction("重新同步互动", "重试同步", R.drawable.ic_bili_refresh,
                        false, actions::retryRelation)
                    RelationStatus.LOADING -> DetailAction("互动同步中", "同步中", R.drawable.ic_bili_refresh,
                        false, actions::retryRelation, enabled = false)
                    else -> DetailAction("一键三连", "三连", R.drawable.ic_bili_spark_tv, false, actions::tripleAction)
                }
                DetailAction(if (detail.isLiked) "取消点赞" else "点赞", formatBiliCount(detail.likeCount),
                    R.drawable.ic_bili_like, detail.isLiked, actions::toggleLike, state, actions::tripleAction,
                    enabled = state.canInteract)
                DetailAction(detail.coinLabel, if (detail.isCoined) detail.coinLabel else formatBiliCount(detail.coinCount),
                    R.drawable.ic_bili_coin, detail.isCoined, actions::giveCoin, enabled = state.canInteract && detail.canGiveCoin,
                    tooltipOverride = if (detail.canGiveCoin) "已投 ${detail.coinsGiven}/${detail.coinLimit} 枚，本次投 1 枚" else detail.coinLabel)
                DetailAction(state.favoriteLabel, formatBiliCount(detail.favoriteCount),
                    R.drawable.ic_bili_star, state.defaultFavorite?.containsVideo == true, callbacks.onToggleFavorite,
                    onLongClick = actions::openFavoritePicker, enabled = state.relationStatus != RelationStatus.LOADING,
                    tooltipOverride = "${state.favoriteLabel}（长按选收藏夹）")
                DetailAction(state.watchLaterLabel, if (!state.watchLaterSynced) "同步"
                    else v2.watchLaterCount?.let(::formatBiliCount) ?: if (state.isInWatchLater) "已加入" else "稍后",
                    R.drawable.ic_bili_watch_later, state.watchLaterSynced && state.isInWatchLater, actions::toggleWatchLater)
                DetailAction("选收藏夹", "收藏夹", R.drawable.ic_bili_list, false, actions::openFavoritePicker)
            }
        }
        // Outside the scrolling actions, so it stays in place.
        if (merged) CloseDetailsButton(actions, height)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        val tabs = listOf(
            null to "简介", CompanionTab.PARTS to "选集", CompanionTab.DANMAKU to "弹幕",
            CompanionTab.COMMENTS to "热评", CompanionTab.RELATED to "相关推荐", CompanionTab.NOTES to "笔记",
        )
        tabs.forEach { (tab, label) ->
            val active = if (intro) tab == null else state.companionTab == tab
            SpatialTooltipBox(label, Modifier.weight(if (tab == CompanionTab.RELATED) 1.55f else 1f)) {
                Box(
                    Modifier.fillMaxWidth().height(height).clip(CircleShape)
                        .background(if (active) palette.selectFill else palette.controlFill)
                        .semantics { selected = active }
                        .biliClickable(radius = BiliTokens.PillRadius, role = Role.Tab) {
                            onIntroChange(tab == null)
                            if (tab != null && state.companionTab != tab) actions.toggleCompanion(tab)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = BiliType.meta(), color = if (active) palette.primaryInk else palette.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (state.chapters.isNotEmpty() && (intro || state.companionTab.showsChapters)) {
        Box(Modifier.padding(horizontal = 12.dp).heightIn(max = if (short) 132.dp else 240.dp)) {
            ChapterList(state, actions)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.DetailAction(
    label: String,
    caption: String,
    @DrawableRes icon: Int,
    active: Boolean,
    onClick: () -> Unit,
    likeState: PlayerUiState? = null,
    triple: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    tooltipOverride: String? = null,
    enabled: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    val ink = palette.primaryInk
    val feedback = rememberBiliFeedback()
    val tooltip = tooltipOverride ?: if (likeState != null) "点赞（长按三连）" else label
    SpatialTooltipBox(tooltip, Modifier.weight(1f)) {
        val target = Modifier.fillMaxWidth().fillMaxHeight()
        val clickableModifier = when {
            !enabled -> target.biliClickable(enabled = false, onClick = onClick)
            likeState != null && triple != null -> target.likeGesture(likeState, onClick, triple)
            onLongClick != null -> {
                val source = remember { MutableInteractionSource() }
                target
                    .clip(RoundedCornerShape(BiliTokens.ControlRadius))
                    .biliSpatialHover(true)
                    .combinedClickable(
                        interactionSource = source,
                        indication = rememberBiliIndication(BiliTokens.ControlRadius),
                        role = Role.Button,
                        onClick = {
                            feedback(BiliCue.Click)
                            onClick()
                        },
                        onLongClick = {
                            feedback(BiliCue.Select)
                            onLongClick()
                        },
                    )
            }
            else -> target.biliClickable(radius = BiliTokens.ControlRadius, onClick = onClick)
        }
        Column(
            clickableModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BiliIcon(icon, tint = ink, size = 24.dp, contentDescription = label)
            Spacer(Modifier.height(4.dp))
            Text(
                caption, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                style = BiliType.caption(),
                color = ink, maxLines = 1, softWrap = false,
            )
        }
    }
}

internal fun filterAndSortDanmaku(
    list: List<DanmakuItem>,
    blockedKeywords: List<String>,
    query: String,
): List<DanmakuItem> {
    val keyword = query.trim()
    val allowed = filterDanmaku(list, DanmakuSettings(blockKeywords = blockedKeywords))
    val matches = if (keyword.isEmpty()) allowed else allowed.filter { it.text.contains(keyword, ignoreCase = true) }
    return matches.sortedBy { it.timeMs }
}

internal data class DanmakuRow(val item: DanmakuItem, val key: String) {
    val timeMs get() = item.timeMs
}

// Assign occurrences before searching so hiding an earlier duplicate never renumbers a visible row.
internal fun danmakuRows(sorted: List<DanmakuItem>): List<DanmakuRow> {
    val occurrences = mutableMapOf<Long, Int>()
    return sorted.map { item ->
        val occurrence = occurrences.getOrDefault(item.id, 0)
        occurrences[item.id] = occurrence + 1
        DanmakuRow(item, "${item.id}:${item.timeMs}:$occurrence")
    }
}

internal fun List<DanmakuRow>.matchingDanmaku(query: String): List<DanmakuRow> {
    val keyword = query.trim()
    return if (keyword.isEmpty()) this else filter { it.item.text.contains(keyword, ignoreCase = true) }
}

internal fun nearestDanmakuIndex(sorted: List<DanmakuRow>, positionMs: Long): Int {
    if (sorted.isEmpty()) return -1
    val result = sorted.binarySearchBy(positionMs) { it.timeMs }
    if (result >= 0) return result
    val next = -result - 1
    if (next == 0) return 0
    if (next == sorted.size) return sorted.lastIndex
    return if (positionMs - sorted[next - 1].timeMs <= sorted[next].timeMs - positionMs) next - 1 else next
}

@Composable
private fun DanmakuListTab(state: PlayerUiState, actions: BiliSpaceActions) {
    if (state.detail == null && !state.awaitingDetail) {
        DetailPending(state, actions)
        return
    }
    val palette = LocalBiliPalette.current
    val clock = LocalPlaybackPositionMs.current
    var query by remember(state.accountMid, state.detail?.bvid, state.currentPartIndex) { mutableStateOf("") }
    val blocked = state.danmakuSettings.blockKeywords
    val baseSorted = remember(state.danmakuList, blocked) {
        filterAndSortDanmaku(state.danmakuList, blocked, "")
    }
    val rows = remember(baseSorted) { danmakuRows(baseSorted) }
    val matches = remember(rows, query) { rows.matchingDanmaku(query) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.detail?.bvid, state.currentPartIndex, query) { listState.scrollToItem(0) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LocalFilterField(query, "搜索弹幕找名场面…", { query = it }, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("共 ${matches.size} 条", style = BiliType.meta(), color = palette.secondaryInk,
                modifier = Modifier.weight(1f).padding(start = 8.dp))
            SpatialTooltipBox("定位到当前播放时间") {
                CapsuleTextChip("定位当前", false, Modifier.widthIn(min = 104.dp).height(BiliTokens.HitCompact), enabled = matches.isNotEmpty()) {
                    // Read the live clock once per click, never collect it in the list.
                    val index = nearestDanmakuIndex(matches, clock?.value ?: state.positionMs)
                    if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
                }
            }
        }
        if (state.danmakuList.isEmpty() && (state.danmakuLoading || state.awaitingDetail)) {
            CompanionLoading("正在加载弹幕…")
        } else if (matches.isEmpty()) {
            // Scrollable, so the button stays reachable in a short window.
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    // Without any danmaku the keyword is not what hides them.
                    when {
                        rows.isNotEmpty() -> CompanionNoMatch("没有匹配的弹幕") { query = "" }
                        state.danmakuLoadFailed -> CompanionEmpty("弹幕加载失败", actions::retryDanmaku)
                        state.danmakuFilteredEmpty || state.danmakuList.isNotEmpty() ->
                            Text("弹幕已被过滤，请调整弹幕设置", color = palette.secondaryInk)
                        else -> Text("暂无弹幕", color = palette.secondaryInk)
                    }
                }
            }
        } else {
            val timeWidth = if (matches.last().timeMs >= 3_600_000L) 86.dp else 62.dp
            LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(matches, key = { it.key }) { row ->
                    val item = row.item
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitCompact)
                            .background(palette.insetSurface, RoundedCornerShape(BiliTokens.ControlRadius))
                            .biliClickable(enabled = state.seekable, cue = BiliCue.Select) { actions.seekTo(item.timeMs) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(formatPlaybackTime(item.timeMs), color = palette.blueInk,
                            style = BiliType.mono().copy(fontFamily = FontFamily.Monospace), textAlign = TextAlign.Center,
                            modifier = Modifier.width(timeWidth).background(palette.blueSoft, CircleShape).padding(vertical = 5.dp))
                        if (item.isSelf) {
                            Text("我", style = BiliType.caption(), color = palette.pinkInk,
                                modifier = Modifier.background(palette.pinkSoft, CircleShape).padding(horizontal = 6.dp, vertical = 3.dp))
                        }
                        Text(item.text, style = BiliType.body(), color = palette.primaryInk, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private val CompanionTab.showsChapters: Boolean
    get() = this == CompanionTab.PARTS || this == CompanionTab.RELATED

private fun CompanionTab.displayLabel(): String = when (this) {
    CompanionTab.PARTS -> "选集分P"
    CompanionTab.DANMAKU -> "弹幕列表"
    CompanionTab.COMMENTS -> "评论热评"
    CompanionTab.RELATED -> "相关推荐"
    CompanionTab.NOTES -> "字幕笔记"
}

@DrawableRes
private fun CompanionTab.icon(): Int = when (this) {
    CompanionTab.PARTS -> R.drawable.ic_bili_list
    CompanionTab.DANMAKU -> R.drawable.ic_bili_danmaku
    CompanionTab.COMMENTS -> R.drawable.ic_bili_comment
    CompanionTab.RELATED -> R.drawable.ic_bili_recommend
    CompanionTab.NOTES -> R.drawable.ic_bili_note
}

@Composable
internal fun BoxScope.CompanionPanel(state: PlayerUiState, actions: BiliSpaceActions, v2Callbacks: UiV2Callbacks) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .size(width = BiliTokens.CompanionWidth, height = BiliTokens.CompanionHeight)
            .biliThemedGlass(fill = palette.floatingGlass, radius = BiliTokens.WindowRadius, clipContent = false)
            .padding(horizontal = 8.dp, vertical = 16.dp),
    ) {
        val threadOpen = state.activeCommentThread != null
        if (!threadOpen) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CompanionTab.entries.forEach { tab ->
                        CompanionTabChip(
                            tab = tab,
                            selected = state.companionTab == tab,
                            onClick = { if (state.companionTab != tab) actions.toggleCompanion(tab) },
                            modifier = Modifier.width(BiliTokens.CompactButtonMinWidth),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                SpatialTooltipIconButton(
                    label = "收起伴随栏",
                    icon = R.drawable.ic_bili_close,
                    onClick = actions::closeCompanion,
                    cue = BiliCue.Close,
                    container = Color.Transparent,
                    placement = SpatialTooltipPlacement.Above,
                )
            }
            Spacer(Modifier.height(BiliTokens.GapCozy))
            if (state.detail != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BiliTextButton("选收藏夹", actions::openFavoritePicker, Modifier.weight(1f), R.drawable.ic_bili_star, primary = false)
                    SpatialTooltipIconButton(state.watchLaterLabel, R.drawable.ic_bili_watch_later,
                        actions::toggleWatchLater, active = state.watchLaterSynced && state.isInWatchLater, accent = palette.blue)
                }
                Spacer(Modifier.height(BiliTokens.GapCozy))
            }
            if (state.chapters.isNotEmpty() && state.companionTab.showsChapters) {
                ChapterList(state, actions)
                Spacer(Modifier.height(BiliTokens.GapCozy))
            }
        }
        // One call site for the comments, so the hot list keeps its place behind a reply thread.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                threadOpen || state.companionTab == CompanionTab.COMMENTS -> CommentsTab(state, actions)
                state.companionTab == CompanionTab.PARTS -> PartsTab(state, actions, v2Callbacks.onOpenUploaderSpace)
                state.companionTab == CompanionTab.DANMAKU -> DanmakuListTab(state, actions)
                state.companionTab == CompanionTab.NOTES -> SubtitleNotesPanel(state, actions)
                else -> RelatedTab(state, actions, v2Callbacks.onOpenUploaderSpace)
            }
        }
    }
}

@Composable
private fun CompanionTabChip(tab: CompanionTab, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalBiliPalette.current
    SpatialTooltipBox(tab.displayLabel(), modifier.widthIn(min = BiliTokens.CompactButtonMinWidth)) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = BiliTokens.HitMin)
                .clip(RoundedCornerShape(BiliTokens.ControlRadius))
                .background(if (selected) palette.selectFill else palette.controlFill)
                .biliClickable(radius = BiliTokens.ControlRadius, cue = BiliCue.Select, role = Role.Tab, onClick = onClick)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BiliIcon(tab.icon(), tint = if (selected) palette.pink else palette.secondaryInk, size = 20.dp)
            Spacer(Modifier.height(2.dp))
            Text(
                text = tab.displayLabel(),
                style = BiliType.caption(),
                color = if (selected) palette.primaryInk else palette.secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun <T> filteredEpisodeIndices(
    entries: List<T>,
    query: String,
    descending: Boolean,
    number: (Int) -> String = { (it + 1).toString() },
    title: (T) -> String,
): List<Int> {
    val needle = query.trim()
    val indices = if (descending) entries.indices.reversed() else entries.indices
    return indices.filter { index ->
        needle.isEmpty() || number(index).contains(needle, ignoreCase = true) ||
            title(entries[index]).contains(needle, ignoreCase = true)
    }
}

@Composable
private fun PartsTab(state: PlayerUiState, actions: BiliSpaceActions, onOpenUploader: ((Long, String) -> Unit)? = null) {
    val palette = LocalBiliPalette.current
    val detail = state.detail
    if (detail == null) {
        DetailPending(state, actions)
        return
    }
    val season = detail.season?.takeIf { it.episodes.isNotEmpty() }
    val parts = if (season == null || detail.parts.size > 1) detail.parts else emptyList()
    val episodes = season?.episodes.orEmpty()
    val count = parts.size + episodes.size
    var query by remember(detail.bvid, count > 4) { mutableStateOf("") }
    var descending by remember(detail.bvid) { mutableStateOf(false) }
    val partIndices = remember(parts, detail.title, query, descending) {
        filteredEpisodeIndices(parts, query, descending, { "P${parts[it].page}" }) { it.title.ifBlank { detail.title } }
    }
    val episodeIndices = remember(episodes, query, descending) {
        filteredEpisodeIndices(episodes, query, descending) { it.title }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (count > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (count > 4) {
                    LocalFilterField(query, "筛选选集标题…", { query = it }, Modifier.weight(1f))
                }
                BiliChoiceChip(if (descending) "倒序" else "正序", descending, { descending = !descending }, option = false)
            }
        }
        val listState = rememberLazyListState()
        LaunchedEffect(detail.bvid, parts.size, episodes.size, query, descending) {
            // Open a long list on the episode being watched, with the one before it still in sight.
            val part = if (parts.size > 1) partIndices.indexOf(state.currentPartIndex) else -1
            val episode = episodeIndices.indexOfFirst { episodes[it].bvid == detail.bvid }
            val lead = if (onOpenUploader != null && query.isBlank()) 1 else 0
            val row = when {
                query.isNotBlank() -> 0
                part >= 0 -> lead + 1 + part
                episode >= 0 -> lead + (if (partIndices.isEmpty()) 0 else partIndices.size + 1) + 1 + episode
                else -> 0
            }
            listState.scrollToItem(if (maxOf(part, episode) < 4) 0 else row - 1)
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (partIndices.isEmpty() && episodeIndices.isEmpty()) {
                item {
                    if (query.isBlank()) CompanionEmpty("暂无选集") else CompanionNoMatch("没有匹配的选集") { query = "" }
                }
            }
            if (onOpenUploader != null && query.isBlank()) item(key = "detail") { DetailCard(detail, state.linkDurationSec, actions, onOpenUploader) }
            if (partIndices.isNotEmpty()) {
                item(key = "parts-header") {
                    Text("选集 · 共 ${detail.parts.size} P", style = BiliType.subtitle(), color = palette.primaryInk,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp))
                }
                items(partIndices, key = { "part-$it-${detail.parts[it].cid}" }) { index ->
                    val part = detail.parts[index]
                    EpisodeRow("P${part.page}", part.title.ifBlank { detail.title }, part.durationSec,
                        index == state.currentPartIndex, enabled = index != state.currentPartIndex ||
                            state.error != null || state.awaitingAccountPlay) { actions.selectPart(index) }
                }
            }
            if (season != null && episodeIndices.isNotEmpty()) {
                item(key = "season-header") {
                    val current = remember(season, detail.bvid) {
                        season.episodes.indexOfFirst { it.bvid == detail.bvid }
                    }
                    val count = season.episodes.size
                    Row(
                        Modifier.fillMaxWidth().background(palette.cardSurface, RoundedCornerShape(BiliTokens.ControlRadius))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("${season.follow?.category ?: "合集"} · ${season.title}", style = BiliType.subtitle(), color = palette.primaryInk,
                            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        BiliPill(if (current < 0) "共 $count 集" else "第 ${current + 1} / $count 集",
                            container = palette.pinkSoft, content = palette.pinkInk)
                    }
                }
                items(episodeIndices, key = { "episode-$it-${season.episodes[it].bvid}" }) { index ->
                    val ep = season.episodes[index]
                    EpisodeRow("${index + 1}", ep.title, ep.durationSec, ep.bvid == detail.bvid) {
                        actions.openVideo(if (ep.episodeId > 0) season.episodeCard(ep) else VideoCard(
                            bvid = ep.bvid, aid = ep.aid, cid = ep.cid, title = ep.title, coverUrl = ep.coverUrl,
                            authorName = detail.authorName, authorFaceUrl = detail.authorFaceUrl,
                            authorMid = detail.authorMid, durationSec = ep.durationSec,
                        ))
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    number: String,
    title: String,
    duration: Int,
    playing: Boolean,
    enabled: Boolean = !playing,
    onPlay: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    SpatialTooltipBox("播放 $number · $title", enabled = enabled, highlightRadius = BiliTokens.ControlRadius) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp)
                .background(if (playing) palette.selectFill else palette.insetSurface, RoundedCornerShape(BiliTokens.ControlRadius))
                .semantics { selected = playing }
                .biliClickable(enabled = enabled, cue = BiliCue.Select, onClick = onPlay)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BiliPill(number, container = palette.controlFill, content = if (playing) palette.primaryInk else palette.secondaryInk)
            Text(title, style = BiliType.body(), color = palette.primaryInk,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                if (playing) Text("播放中", style = BiliType.caption(), color = palette.pinkInk)
                Text(formatBiliDuration(duration), style = BiliType.caption(), color = palette.secondaryInk)
            }
        }
    }
}

@Composable
private fun DetailCard(
    detail: VideoDetail,
    maxDurationSec: Int,
    actions: BiliSpaceActions,
    onOpenUploader: (Long, String) -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .biliReadingSurface(palette.insetSurface, BiliTokens.CardRadius)
            .padding(16.dp),
    ) {
        Text(text = detail.title, style = BiliType.subtitle(), color = palette.primaryInk, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            UploaderPill(detail, onOpenUploader, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Text(text = formatRelativeTime(detail.pubDateSec), style = BiliType.caption(), color = palette.tertiaryInk)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            StatCell("播放", detail.viewCount)
            StatCell("弹幕", detail.danmakuCount)
            StatCell("点赞", detail.likeCount, highlight = detail.isLiked)
            StatCell("投币", detail.coinCount, highlight = detail.isCoined)
            StatCell("收藏", detail.favoriteCount, highlight = detail.isFavorited)
        }
        Spacer(Modifier.height(12.dp))
        VideoDescription(detail, maxDurationSec, actions)
    }
}

internal val PlayerUiState.linkDurationSec: Int
    get() = if (durationMs > 0) (durationMs / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        else detail?.parts?.getOrNull(currentPartIndex)?.durationSec ?: 0

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoDescription(detail: VideoDetail, maxDurationSec: Int, actions: BiliSpaceActions) {
    val palette = LocalBiliPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val cleanDesc = detail.description.trim().takeUnless { it.isEmpty() || it == "-" } ?: "暂无简介"
        BiliLinkifiedText(cleanDesc, maxDurationSec, actions,
            BiliType.body(), palette.secondaryInk)
        if (detail.tags.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                detail.tags.forEach { tag ->
                    Box(
                        Modifier.heightIn(min = BiliTokens.HitCompact)
                            .background(palette.blueSoft, CircleShape)
                            .biliClickable(BiliTokens.PillRadius) { actions.searchTag(tag) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("# $tag", style = BiliType.meta(), color = palette.blueInk,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: Long, highlight: Boolean = false) {
    val palette = LocalBiliPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = formatBiliCount(value), style = BiliType.mono(), color = if (highlight) palette.pink else palette.primaryInk)
        Text(text = label, style = BiliType.caption(), color = palette.tertiaryInk)
    }
}

@Composable
private fun RelatedTab(state: PlayerUiState, actions: BiliSpaceActions, onUploader: (Long, String) -> Unit) {
    if (state.detail == null && !state.awaitingDetail) {
        DetailPending(state, actions)
        return
    }
    val items = state.relatedVideos
    if (items.isEmpty()) {
        if (state.relatedLoading || state.awaitingDetail) return CompanionLoading("正在加载相关推荐…")
        // Scrollable, so the button stays reachable below a chapter list in a short window.
        LazyColumn(Modifier.fillMaxSize()) { item { CompanionEmpty("暂无相关推荐", state.retry(actions, actions::retryRelated)) } }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(items, key = { index, card -> "r-$index-${card.bvid}" }) { _, card ->
            SpatialTooltipBox("播放推荐视频", highlightRadius = BiliTokens.CardRadius) {
                RelatedRow(card, onUploader) { actions.openVideo(card) }
            }
        }
    }
}

@Composable
private fun RelatedRow(card: VideoCard, onUploader: (Long, String) -> Unit, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliTokens.CardRadius))
            .background(palette.insetSurface)
            .biliClickable(radius = BiliTokens.CardRadius, onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(168.dp).clip(RoundedCornerShape(10.dp))) {
            BiliCoverImage(url = card.coverUrl, contentDescription = card.title)
            if (card.durationSec > 0) {
                BiliPill(
                    text = formatBiliDuration(card.durationSec),
                    container = BiliMediaColors.Pill,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(text = card.title, style = BiliType.meta().copy(fontWeight = FontWeight.SemiBold), color = palette.primaryInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Full width: a ray that misses the short name must not fall through to the video.
            SpatialTooltipBox("进入 UP 主投稿空间", enabled = card.authorMid > 0L, highlightRadius = BiliTokens.ControlRadius) {
                // The name is the whole target, so say what it does: the text alone would only read the name.
                Box(
                    Modifier.fillMaxWidth().height(48.dp)
                        .semantics { contentDescription = "进入 UP 主 ${card.authorName} 的投稿空间" }
                        .biliClickable(enabled = card.authorMid > 0L) { onUploader(card.authorMid, card.authorName) },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = card.authorName, style = BiliType.caption(), color = palette.secondaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = "${formatBiliCount(card.playCount)} 播放 · ${formatBiliCount(card.danmakuCount)} 弹幕",
                style = BiliType.caption(),
                color = palette.tertiaryInk,
                maxLines = 1,
            )
        }
    }
}

/** Lists that depend on the video cannot be called empty before it has loaded. */
internal val PlayerUiState.awaitingDetail: Boolean get() = detail == null && error == null

/** Lists belong to a loaded video. If the video itself failed, only loading that again can help. */
internal fun PlayerUiState.retry(actions: BiliSpaceActions, list: () -> Unit): () -> Unit =
    if (detail == null) actions::retryPlayback else list

@Composable
internal fun DetailPending(state: PlayerUiState, actions: BiliSpaceActions) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            if (state.awaitingDetail) CompanionLoading("视频信息加载中…")
            else CompanionEmpty("视频信息加载失败", actions::retryPlayback)
        }
    }
}

@Composable
internal fun CompanionLoading(text: String) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 160.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        BiliSpinner(size = 32.dp)
        Text(text, style = BiliType.meta(), color = LocalBiliPalette.current.tertiaryInk)
    }
}

@Composable
internal fun CompanionEmpty(text: String, onRetry: (() -> Unit)? = null) =
    CompanionMessage(text, "重试", R.drawable.ic_bili_refresh, onRetry)

@Composable
private fun CompanionNoMatch(text: String, onClear: () -> Unit) =
    CompanionMessage(text, "清空筛选", R.drawable.ic_bili_close, onClear)

@Composable
private fun CompanionMessage(text: String, action: String, @DrawableRes icon: Int, onAction: (() -> Unit)?) {
    val palette = LocalBiliPalette.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = if (onAction == null) 240.dp else 160.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(text = text, style = BiliType.body(), color = palette.tertiaryInk)
        if (onAction != null) BiliTextButton(action, onAction, icon = icon, primary = false)
    }
}
