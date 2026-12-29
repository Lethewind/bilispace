package dev.lethewind.bilispace.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.LibraryViewMode
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.VideoCard

// =====================================================================================
// Popular categories, dynamic uploaders and library filters
// =====================================================================================

@Composable
internal fun PopularCategoryRow(
    categories: List<UiPopularCategory>,
    selectedRid: Int,
    onSelect: (UiPopularCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    ChipStrip(modifier, gap = 4.dp) {
        categories.forEach { category ->
            key(category.rid) {
                BiliChoiceChip(
                    label = category.label,
                    selected = category.rid == selectedRid,
                    onClick = { onSelect(category) },
                    minHeight = BiliTokens.HitMin,
                    quiet = true,
                )
            }
        }
    }
}

@Composable
internal fun DynamicUploaderRow(state: MainBrowseUiState, actions: BiliSpaceActions, modifier: Modifier = Modifier) {
    val row = rememberLazyListState()
    LazyRow(
        state = row,
        modifier = modifier.scrollEdgeFade({ row.canScrollBackward }, { row.canScrollForward }),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        item(key = "all") {
            BrowseFilterChip(
                label = "全部",
                selected = state.selectedDynamicUploaderMid == null,
                onClick = { actions.selectDynamicUploader(null) },
            )
        }
        items(state.dynamicUploaders, key = { it.mid }) { uploader ->
            BrowseFilterChip(
                label = uploader.name,
                faceUrl = uploader.faceUrl,
                selected = state.selectedDynamicUploaderMid == uploader.mid,
                onClick = { actions.selectDynamicUploader(uploader.mid) },
            )
        }
    }
}

internal fun filterLibraryVideos(items: List<VideoCard>, query: String): List<VideoCard> {
    val needle = query.trim()
    if (needle.isEmpty()) return items
    return items.filter { it.title.contains(needle, ignoreCase = true) || it.authorName.contains(needle, ignoreCase = true) }
}

/** Narrow toolbars scroll their chips and keep the text field usable, instead of squeezing it to zero. */
@Composable
internal fun ChipStrip(modifier: Modifier, gap: Dp = 8.dp, content: @Composable (ScrollState) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier.scrollEdgeFade({ scroll.canScrollBackward }, { scroll.canScrollForward })
            // A small lateral movement during a pinch should only start a scroll if there is overflow.
            .horizontalScroll(scroll, enabled = scroll.maxValue > 0),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) { content(scroll) }
}

/** Fades the edge that still has content behind it: the only hint that a strip scrolls. */
private fun Modifier.scrollEdgeFade(back: () -> Boolean, forward: () -> Boolean): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        // No wider than a chip's own padding, so a revealed label is never dimmed.
        val width = 18.dp.toPx().coerceAtMost(size.width / 2)
        val left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = width)
        val right = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - width, size.width)
        onDrawWithContent {
            drawContent()
            if (back()) drawRect(left, blendMode = BlendMode.DstIn)
            if (forward()) drawRect(right, blendMode = BlendMode.DstIn)
        }
    }

/** Scrolls the active chip into view, again whenever its [ChipStrip] is resized. No-op without a strip. */
@Composable
internal fun Modifier.revealWhen(active: Boolean, strip: ScrollState?): Modifier {
    if (strip == null) return this
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(active, strip.viewportSize) {
        if (active && strip.viewportSize > 0) requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
}

internal fun compactFieldWidth(available: Dp): Dp = (available * .38f).coerceIn(148.dp, 240.dp)

/**
 * The whole library header. One bar holds the tabs, the filter and the view switch; only favorites add a second,
 * quiet line of folders. Where one bar cannot hold everything, the tools move down to that second line,
 * so the header never grows past two.
 */
@Composable
internal fun LibraryHeader(
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    query: String,
    onChange: (String) -> Unit,
    barHeight: Dp,
    favViewMode: LibraryViewMode = LibraryViewMode.GRID,
    onFavViewModeChange: (LibraryViewMode) -> Unit = {},
    /** Refresh and account, at the end of the first line. */
    trailing: @Composable () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val favorites = state.librarySubTab == LibrarySubTab.FAVORITES
    val filterable = state.librarySubTab != LibrarySubTab.FOLLOWINGS
    val cleanable = state.librarySubTab == LibrarySubTab.WATCH_LATER && state.watchLaterItems.isNotEmpty()
    var confirming by remember(cleanable, state.user?.mid, state.watchLaterItems.map { it.bvid }) { mutableStateOf(false) }
    val prepareConfirmation = rememberOverlayBackHandler({ confirming }) { confirming = false }
    val clearAll: @Composable () -> Unit = {
        BiliChoiceChip("清空", false, {
            prepareConfirmation()
            confirming = true
        }, option = false)
    }
    if (confirming) {
        WindowOverlayPortal("clear-watch-later") {
            ConfirmationDialog(
                "清空稍后再看？", "将移除列表中的全部 ${state.watchLaterItems.size} 个视频。", "确认清空",
                onDismiss = { confirming = false },
                onConfirm = {
                    if (confirming) {
                        confirming = false
                        actions.clearWatchLater()
                    }
                },
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = maxWidth
        val inline = available >= BiliBreakpoints.LibraryHeaderInline
        val filter: @Composable (Modifier) -> Unit = { LocalFilterField(query,
            if (state.librarySubTab == LibrarySubTab.BANGUMI) "搜索追番…" else "筛选标题或 UP 主…", onChange, it) }
        val folders: @Composable (Modifier) -> Unit = { slot ->
            if (state.favoriteFolders.isEmpty()) Spacer(slot) else FavFolderRow(
                folders = state.favoriteFolders,
                selectedId = state.selectedFavoriteFolderId ?: state.favoriteFolders.first().id,
                onSelect = actions::selectFavoriteFolder,
                modifier = slot,
            )
        }
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().height(barHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
            ) {
                if (available >= BiliBreakpoints.LibraryBarInline || tabTitleWidth > 0.dp) {
                    Text(
                        MainNavTab.LIBRARY.label, style = BiliType.pageTitle(), color = palette.primaryInk, maxLines = 1,
                        modifier = Modifier.widthIn(min = tabTitleWidth).padding(start = 6.dp, end = 4.dp),
                    )
                }
                ChipStrip(Modifier.weight(1f), gap = 2.dp) { strip ->
                    LibrarySubTab.entries.forEach { tab ->
                        val active = state.librarySubTab == tab
                        BiliChoiceChip(
                            label = tab.label,
                            selected = active,
                            onClick = { actions.selectLibrarySubTab(tab) },
                            modifier = Modifier.revealWhen(active, strip),
                            minHeight = BiliTokens.HitMin,
                            quiet = true,
                        )
                    }
                }
                if (inline) {
                    if (filterable) filter(Modifier.width(236.dp))
                    if (cleanable) {
                        BiliTextButton("清理已看完", actions::clearWatchedFromWatchLater, primary = false)
                        clearAll()
                    }
                    if (favorites) LibraryViewModeToggle(mode = favViewMode, onChange = onFavViewModeChange)
                }
                trailing()
            }
            if (inline && favorites && state.favoriteFolders.isNotEmpty()) {
                folders(Modifier.fillMaxWidth().padding(bottom = 8.dp))
            } else if (!inline && filterable) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = BiliTokens.GapCozy),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
                ) {
                    if (favorites) {
                        folders(Modifier.weight(1f))
                        LibraryViewModeToggle(
                            mode = favViewMode, onChange = onFavViewModeChange,
                            compact = available < BiliBreakpoints.SettingChipsInline - 40.dp,
                        )
                        filter(Modifier.width(compactFieldWidth(available)))
                    } else {
                        filter(Modifier.weight(1f))
                    }
                    if (cleanable) {
                        // Removing items is not undoable, so keep a word on it instead of a bare icon.
                        SpatialTooltipBox("清理已看完") {
                            BiliTextButton("清理", actions::clearWatchedFromWatchLater, primary = false)
                        }
                        clearAll()
                    }
                }
            }
        }
    }
}

@Composable
private fun FavFolderRow(
    folders: List<FavoriteFolder>,
    selectedId: Long,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val row = rememberLazyListState()
    LazyRow(
        state = row,
        modifier = modifier.scrollEdgeFade({ row.canScrollBackward }, { row.canScrollForward }),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(folders, key = { it.id }) { folder ->
            BrowseFilterChip(
                label = folder.title,
                count = folder.mediaCount,
                selected = folder.id == selectedId,
                onClick = { onSelect(folder.id) },
            )
        }
    }
}

@Composable
private fun BrowseFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    faceUrl: String? = null,
    count: Int? = null,
) {
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(BiliTokens.PillRadius)
    Row(
        modifier = Modifier
            .heightIn(min = BiliTokens.HitCompact)
            .widthIn(min = 72.dp)
            .background(if (selected) palette.selectFill else Color.Transparent, shape)
            .semantics { this.selected = selected }
            .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab, onClick = onClick)
            .padding(start = if (faceUrl == null) 18.dp else 8.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (faceUrl != null) {
            BiliAvatarImage(url = faceUrl, name = label, size = 40.dp, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(
            text = label,
            style = BiliType.meta().copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = if (selected) palette.primaryInk else palette.secondaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 200.dp),
        )
        if (count != null) {
            Text(count.toString(), style = BiliType.caption(), color = palette.tertiaryInk, maxLines = 1)
        }
    }
}
