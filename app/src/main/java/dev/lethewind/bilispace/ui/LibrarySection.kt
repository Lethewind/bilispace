package dev.lethewind.bilispace.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.LibraryViewMode
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.VideoCard

// =====================================================================================
// Popular categories, dynamic uploaders and library filters
// =====================================================================================

@Composable
internal fun PopularCategoryRow(categories: List<UiPopularCategory>, selectedRid: Int, onSelect: (UiPopularCategory) -> Unit) {
    if (categories.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = BiliTokens.GapCozy),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(categories, key = { "cat-${it.rid}" }) { category ->
            BiliChoiceChip(
                label = category.label,
                selected = category.rid == selectedRid,
                onClick = { if (category.rid != selectedRid) onSelect(category) },
            )
        }
    }
}

@Composable
internal fun DynamicUploaderRow(state: MainBrowseUiState, actions: BiliSpaceActions) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = BiliTokens.GapCozy),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
internal fun ChipStrip(modifier: Modifier, content: @Composable (ScrollState) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier.scrollEdgeFade(scroll).horizontalScroll(scroll),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content(scroll) }
}

/** Fades the edge that still has content behind it: the only hint that a strip scrolls. */
private fun Modifier.scrollEdgeFade(scroll: ScrollState): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        // No wider than a chip's own padding, so a revealed label is never dimmed.
        val width = 18.dp.toPx().coerceAtMost(size.width / 2)
        val left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = width)
        val right = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - width, size.width)
        onDrawWithContent {
            drawContent()
            if (scroll.canScrollBackward) drawRect(left, blendMode = BlendMode.DstIn)
            if (scroll.canScrollForward) drawRect(right, blendMode = BlendMode.DstIn)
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

@Composable
internal fun LibraryTabs(
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    query: String,
    onChange: (String) -> Unit,
    favViewMode: LibraryViewMode = LibraryViewMode.GRID,
    onFavViewModeChange: (LibraryViewMode) -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(bottom = BiliTokens.GapCozy)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Four tabs, a usable filter and the cleanup button need about 720 dp side by side.
            val compact = maxWidth < BiliBreakpoints.LibraryBarInline
            val fieldWidth = compactFieldWidth(maxWidth)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy)) {
                val filterable = state.librarySubTab != LibrarySubTab.FOLLOWINGS
                val tabs: @Composable (ScrollState?) -> Unit = { strip ->
                    LibrarySubTab.entries.forEach { tab ->
                        val active = state.librarySubTab == tab
                        BiliChoiceChip(
                            label = tab.label,
                            selected = active,
                            onClick = { actions.selectLibrarySubTab(tab) },
                            modifier = Modifier.revealWhen(active, strip),
                        )
                    }
                }
                if (compact) {
                    ChipStrip(Modifier.weight(1f)) { tabs(it) }
                    if (filterable) {
                        LocalFilterField(query, "筛选标题或 UP 主…", onChange, Modifier.width(fieldWidth))
                    }
                } else {
                    tabs(null)
                    if (filterable) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            LocalFilterField(query, "筛选标题或 UP 主…", onChange, Modifier.widthIn(max = 380.dp).fillMaxWidth())
                        }
                    }
                }
                if (state.librarySubTab == LibrarySubTab.WATCH_LATER && state.watchLaterItems.isNotEmpty()) {
                    if (compact) {
                        // Removing items is not undoable, so keep a word on it instead of a bare icon.
                        SpatialTooltipBox("清理已看完") {
                            BiliTextButton("清理", actions::clearWatchedFromWatchLater, primary = false)
                        }
                    } else {
                        BiliTextButton("清理已看完", actions::clearWatchedFromWatchLater, primary = false)
                    }
                }
            }
        }
        if (state.librarySubTab == LibrarySubTab.FAVORITES) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.favoriteFolders.isNotEmpty()) {
                    FavFolderRow(
                        folders = state.favoriteFolders,
                        selectedId = state.selectedFavoriteFolderId ?: state.favoriteFolders.first().id,
                        onSelect = actions::selectFavoriteFolder,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                LibraryViewModeToggle(mode = favViewMode, onChange = onFavViewModeChange)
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
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
            .background(if (selected) palette.pinkSoft else palette.controlFill, shape)
            .border(if (selected) 2.dp else 1.dp, if (selected) palette.pink else palette.hairline, shape)
            .semantics { this.selected = selected }
            .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab, onClick = onClick)
            .padding(start = if (faceUrl == null) 18.dp else 8.dp, end = if (count == null) 18.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        if (faceUrl != null) {
            BiliAvatarImage(url = faceUrl, name = label, size = 40.dp, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(
            text = label,
            style = BiliType.meta(),
            color = if (selected) palette.pinkInk else palette.primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 200.dp),
        )
        if (count != null) {
            BiliPill(text = count.toString(), container = palette.blueSoft, content = palette.blueInk)
        }
    }
}
