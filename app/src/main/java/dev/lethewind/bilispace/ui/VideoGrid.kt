package dev.lethewind.bilispace.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FollowedUploader
import dev.lethewind.bilispace.model.VideoCard
import kotlinx.coroutines.flow.distinctUntilChanged

// =====================================================================================
// High-density video grid + card (3 / 4 / 5 columns, fewer when the window cannot hold them)
// =====================================================================================

@Composable
internal fun ScrollToTopOnReselect(grid: LazyGridState, request: Int) {
    // Changing library/category grids must not replay the previous grid's request.
    val initial = remember(grid) { request }
    LaunchedEffect(grid, request) {
        if (request != initial) grid.animateScrollToItem(0)
    }
}

/**
 * Scroll positions of the browse grids. Held above the page switch, so a visit to another tab, the settings or
 * an uploader's page comes back to the same row. A list that was emptied for a reload starts over at the top.
 */
@Stable
internal class BrowseGridStates {
    private val grids = HashMap<String, LazyGridState>()

    fun of(key: String): LazyGridState = grids.getOrPut(key) { LazyGridState() }
    fun forget(key: String) { grids.remove(key) }

    /** Only the latest search is worth returning to. */
    fun ofSearch(query: String, order: Any, duration: Any): LazyGridState {
        val key = "$SEARCH$order|$duration|$query"
        grids.keys.removeAll { it.startsWith(SEARCH) && it != key }
        return of(key)
    }

    fun forgetSearch() { grids.keys.removeAll { it.startsWith(SEARCH) } }

    private companion object { const val SEARCH = "search|" }
}

internal data class CardRemoval(val label: String, val remove: (Long, String) -> Unit)

/**
 * Produces stable LazyGrid keys from an item's natural ID without embedding list index, so removing
 * or inserting an item never forces every remaining card to dispose/recreate. Duplicate IDs still
 * stay unique (suffixed by per-ID occurrence) so LazyVerticalGrid never crashes.
 */
internal fun <T> stableUniqueKeys(items: List<T>, idOf: (T) -> Any): List<Any> {
    val seen = HashMap<Any, Int>(items.size)
    return items.map { item ->
        val id = idOf(item)
        val occurrence = seen.getOrDefault(id, 0)
        seen[id] = occurrence + 1
        if (occurrence == 0) id else "$id#$occurrence"
    }
}

@Composable
internal fun LoadMoreOnScroll(
    gridState: LazyGridState,
    count: Int,
    prefetchItems: Int,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    headKey: Any? = null,
) {
    val latestLoading by rememberUpdatedState(loadingMore)
    val latestLoadMore by rememberUpdatedState(onLoadMore)
    // Re-arm when a longer or replaced page is laid out, or when the user finishes another
    // forward/at-bottom scroll after a failed or skipped attempt — without firing on programmatic
    // scroll-to-top animations or auto-looping while idle on error.
    LaunchedEffect(gridState, count, prefetchItems, headKey) {
        var wasNearEnd = false
        var wasScrolling = false
        snapshotFlow {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            // Wait until layoutInfo matches the current item count (+ optional loading footer), so a
            // previous longer list's layout frame cannot prematurely consume wasNearEnd before the new
            // shorter list is laid out.
            val layoutReady = info.totalItemsCount in count..(count + 1)
            val nearEnd = layoutReady && last >= count - 1 - prefetchItems
            // A short list that fits inside the viewport cannot be scrolled forward; ignore a stale
            // backward scroll direction carried over from the previous page.
            val shortList = !gridState.canScrollForward && !gridState.canScrollBackward
            val backward = gridState.lastScrolledBackward && !shortList
            Triple(nearEnd, gridState.isScrollInProgress, backward)
        }.distinctUntilChanged().collect { (nearEnd, scrolling, scrolledBackward) ->
            val enteredEnd = nearEnd && !wasNearEnd && !scrolledBackward
            val finishedScrollAtEnd = nearEnd && wasScrolling && !scrolling && !scrolledBackward
            wasNearEnd = nearEnd
            wasScrolling = scrolling
            if ((enteredEnd || finishedScrollAtEnd) && !latestLoading) {
                latestLoadMore()
            }
        }
    }
}

// Width already excludes the navigation rail. Reserve both hover gutters and every gap
// before applying the user's column limit, for skeletons and loaded results alike.
private val videoGridPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 32.dp)

private val AuthorLine = 40.dp
private val CoverStatInset = 12.dp

internal class VideoGridLayout(width: Dp, height: Dp, requested: Int) {
    val gap = if (width >= 1100.dp) 24.dp else 18.dp
    private val available = width - 8.dp
    // One column would give a narrow split a single screen-high cover. Two smaller tiles scan better.
    private val minTile = if (width < 520.dp) 196.dp else 248.dp
    private val capacity = ((available + gap) / (minTile + gap)).toInt().coerceAtLeast(1)
    val columns = minOf(requested.coerceIn(3, 5), capacity)
    private val tileWidth = (available - gap * (columns - 1)) / columns
    val compact = height < 320.dp
    val dense = compact || tileWidth < 280.dp
    val rowGap = if (compact) 14.dp else gap
    val radius = if (compact) 16.dp else 20.dp
    val shape = RoundedCornerShape(radius)
    val cardWidth: Dp get() = tileWidth
    /** Known up front, so no tile needs a subcomposition to measure its own stat row. */
    val showDanmakuStat = tileWidth - CoverStatInset * 2 >= 188.dp
    // Leave room for the grid gutter, two title lines and the author touch target.
    val coverRatio = if (compact) (tileWidth / (height - 110.dp).coerceAtLeast(120.dp))
        .coerceIn(16f / 10f, 2.2f) else 16f / 10f
    val inset = if (dense) BiliTokens.CardInset else 16.dp
    val textTop = if (compact) 6.dp else 10.dp
    val textBottom = if (compact) 6.dp else inset
    val authorGap = if (compact) 2.dp else 6.dp
    /** The author target also owns the padding around its line: 48 dp compact, 58 dp and up otherwise. */
    val authorHeight = authorGap + AuthorLine + textBottom

    @Composable
    fun titleStyle(): TextStyle = if (dense) BiliType.cardTitleDense() else BiliType.cardTitle()
}

@Composable
internal fun VideoGrid(
    items: List<VideoCard>,
    columns: Int,
    loadingMore: Boolean,
    showProgress: Boolean,
    gridState: LazyGridState,
    watchLaterItems: List<VideoCard>,
    actions: BiliSpaceActions,
    onOpenUploader: (Long, String) -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (VideoCard) -> Unit = actions::openVideo,
    removal: CardRemoval? = null,
    watchLaterSynced: Boolean = true,
) {
    val savedIds = remember(watchLaterItems) { watchLaterItems.mapTo(hashSetOf()) { it.bvid } }
    val itemKeys = remember(items) { stableUniqueKeys(items) { it.bvid } }
    // Written by clicks only and never drawn, so it stays out of snapshot state.
    val lastOpen = remember { arrayOfNulls<Pair<String, Long>>(1) }
    val latestOpen by rememberUpdatedState(onOpen)
    val latestUploader by rememberUpdatedState(onOpenUploader)
    val openUploader = remember { { mid: Long, name: String -> latestUploader(mid, name) } }
    // Tiles read this while drawing. Reading it in composition would recompose every tile on each start and stop.
    val scrolling = remember(gridState) { { gridState.isScrollInProgress } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val grid = remember(maxWidth, maxHeight, columns) { VideoGridLayout(maxWidth, maxHeight, columns) }
        LoadMoreOnScroll(
            gridState = gridState,
            count = items.size + 1,
            prefetchItems = grid.columns * 2,
            loadingMore = loadingMore,
            onLoadMore = onLoadMore,
            headKey = items.firstOrNull()?.bvid,
        ) // Includes the footer.
        LazyVerticalGrid(
            columns = GridCells.Fixed(grid.columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = videoGridPadding,
            horizontalArrangement = Arrangement.spacedBy(grid.gap),
            verticalArrangement = Arrangement.spacedBy(grid.rowGap),
        ) {
            itemsIndexed(items, key = { index, _ -> itemKeys[index] }, contentType = { _, _ -> "video" }) { _, card ->
                val toggleWatchLater = remember(card, actions) { { actions.toggleCardWatchLater(card) } }
                val open = remember(card) {
                    {
                        val now = android.os.SystemClock.uptimeMillis()
                        val previous = lastOpen[0]
                        if (previous == null || previous.first != card.bvid || now - previous.second >= 400L) {
                            lastOpen[0] = card.bvid to now
                            latestOpen(card)
                        }
                    }
                }
                VideoCardTile(
                    card = card, grid = grid, showProgress = showProgress, scrolling = scrolling,
                    onOpenUploader = openUploader, removal = removal,
                    synced = watchLaterSynced, saved = watchLaterSynced && card.bvid in savedIds,
                    onToggleWatchLater = toggleWatchLater, onClick = open,
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "footer", contentType = "footer") {
                Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                    if (loadingMore) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BiliSpinner(size = 28.dp, strokeWidth = 3.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(text = "正在加载更多…", style = BiliType.meta(), color = LocalBiliPalette.current.tertiaryInk)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoCardTile(
    card: VideoCard,
    grid: VideoGridLayout,
    scrolling: () -> Boolean,
    showProgress: Boolean,
    onOpenUploader: (Long, String) -> Unit,
    removal: CardRemoval?,
    synced: Boolean,
    saved: Boolean,
    onToggleWatchLater: () -> Unit,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val source = remember { MutableInteractionSource() }
    val lift = rememberHoverLift(source)
    // One layer for the life of the tile. A resting tile never even observes the scroll state.
    val coverLift = Modifier.graphicsLayer {
        val raised = lift.value
        val scale = if (raised == 0f || scrolling()) 1f else 1f + 0.03f * raised
        scaleX = scale
        scaleY = scale
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(grid.shape)
            .background(palette.tileSurface)
            .semantics { contentDescription = "打开视频" }
            .biliClickable(radius = grid.radius, interactionSource = source, onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(grid.coverRatio).clipToBounds()) {
            BiliCoverImage(
                url = card.coverUrl, modifier = coverLift, contentDescription = card.title,
                aspectRatio = grid.coverRatio, scrolling = scrolling, width = grid.cardWidth,
            )
            // Soft bottom scrim keeps white metadata legible on bright covers.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.46f)
                    .drawWithCache {
                        val scrim = Brush.verticalGradient(*BiliMediaColors.CoverVignette, endY = size.height)
                        onDrawBehind { drawRect(scrim) }
                    },
            )
            if (card.badgeText.isNotBlank()) {
                BiliPill(
                    text = card.badgeText,
                    container = BiliMediaColors.CoverTag,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                )
            }
            if (removal == null) {
                val label = when {
                    !synced -> "同步稍后再看"
                    saved -> "移出稍后再看"
                    else -> "加入稍后再看"
                }
                SpatialTooltipBox(label, Modifier.align(Alignment.TopEnd)) {
                    Box(
                        Modifier.size(56.dp)
                            .semantics { selected = saved }
                            .biliClickable(radius = BiliTokens.PillRadius, onClick = onToggleWatchLater),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(36.dp)
                                .background(if (saved) Color.White else BiliMediaColors.CoverAction, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            BiliIcon(
                                when {
                                    !synced -> R.drawable.ic_bili_refresh
                                    saved -> R.drawable.ic_bili_check
                                    else -> R.drawable.ic_bili_watch_later
                                },
                                tint = if (saved) Color(0xFF12141A) else Color.White, size = 20.dp, contentDescription = label,
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = CoverStatInset, end = CoverStatInset, bottom = 9.dp),
            ) {
                val showDanmakuStat = grid.showDanmakuStat && card.danmakuCount > 0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showProgress && card.progressSec != 0) {
                            val text = if (card.progressSec < 0) "已看完" else "看到 ${formatBiliDuration(card.progressSec)}"
                            Text(text = text, style = BiliType.caption(), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            CoverStat(icon = R.drawable.ic_bili_play_count, text = formatBiliCount(card.playCount))
                            if (showDanmakuStat) {
                                Spacer(Modifier.width(7.dp))
                                CoverStat(icon = R.drawable.ic_bili_danmaku, text = formatBiliCount(card.danmakuCount))
                            }
                        }
                    }
                    if (card.durationSec > 0) {
                        Text(formatBiliDuration(card.durationSec), style = BiliType.caption(), color = Color.White, maxLines = 1)
                    }
                }
            }
            if (showProgress && card.progressSec != 0 && card.durationSec > 0) {
                val fraction = if (card.progressSec < 0) 1f else (card.progressSec.toFloat() / card.durationSec).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.22f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .background(Brush.horizontalGradient(listOf(palette.pink, BiliGradients.ProgressTip))),
                    )
                }
            }
        }
        val titleStyle = grid.titleStyle()
        Text(
            text = card.title,
            style = titleStyle,
            modifier = Modifier.padding(start = grid.inset, end = grid.inset, top = grid.textTop)
                .heightIn(min = with(LocalDensity.current) { titleStyle.lineHeight.toDp() * 2 + 4.dp }),
            color = palette.primaryInk,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Below the title the whole strip belongs to the author, out to the tile's edges.
        // A ray that drifts off the name still lands here, and never opens the video.
        val linked = card.authorMid > 0L
        Row(
            modifier = Modifier.fillMaxWidth()
                .then(if (linked) Modifier.pointerInput(Unit) { detectTapGestures {} } else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val removalHeight = if (removal == null) 0.dp else grid.authorGap + 48.dp + grid.textBottom
            Row(
                modifier = Modifier.weight(1f)
                    .heightIn(min = maxOf(grid.authorHeight, removalHeight))
                    .then(
                        if (linked) Modifier.biliClickable(radius = grid.radius) {
                            onOpenUploader(card.authorMid, card.authorName)
                        } else Modifier,
                    )
                    .padding(
                        start = grid.inset, end = if (removal == null) grid.inset else 0.dp,
                        top = grid.authorGap, bottom = grid.textBottom,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (card.authorFaceUrl.isNotBlank()) {
                    BiliAvatarImage(url = card.authorFaceUrl, name = card.authorName, size = 20.dp)
                } else {
                    BiliIcon(R.drawable.ic_bili_up_badge, tint = palette.tertiaryInk, size = 18.dp)
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = card.authorName,
                    style = BiliType.caption().copy(fontWeight = FontWeight.Medium),
                    color = palette.tertiaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val time = formatRelativeTime(card.pubDateSec)
                if (time.isNotEmpty()) {
                    Text(text = " · $time", style = BiliType.caption().copy(fontWeight = FontWeight.Medium), color = palette.tertiaryInk, maxLines = 1)
                }
            }
            if (removal != null) {
                SpatialTooltipIconButton(
                    label = removal.label,
                    icon = R.drawable.ic_bili_close,
                    onClick = { removal.remove(card.aid, card.bvid) },
                    modifier = Modifier
                        .padding(start = 8.dp, end = grid.inset, top = grid.authorGap, bottom = grid.textBottom)
                        .size(48.dp),
                    iconSize = 18.dp,
                    contentColor = palette.secondaryInk,
                )
            }
        }
    }
}

@Composable
private fun CoverStat(@DrawableRes icon: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        BiliIcon(icon, tint = Color.White, size = 15.dp)
        Spacer(Modifier.width(4.dp))
        Text(text = text, style = BiliType.caption(), color = Color.White, maxLines = 1)
    }
}

@Composable
internal fun SkeletonGrid(columns: Int) {
    val palette = LocalBiliPalette.current
    val shimmer = rememberBiliShimmer()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val grid = remember(maxWidth, maxHeight, columns) { VideoGridLayout(maxWidth, maxHeight, columns) }
        LazyVerticalGrid(
            columns = GridCells.Fixed(grid.columns),
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = false,
            contentPadding = videoGridPadding,
            horizontalArrangement = Arrangement.spacedBy(grid.gap),
            verticalArrangement = Arrangement.spacedBy(grid.rowGap),
        ) {
            items(grid.columns * 3) {
                Column(Modifier.fillMaxWidth().biliReadingSurface(palette.tileSurface, grid.radius)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(grid.coverRatio).biliShimmer(shimmer))
                    // Same insets, title block and author row as a loaded tile, so nothing jumps when it arrives.
                    val inset = grid.inset
                    val line = with(LocalDensity.current) { grid.titleStyle().lineHeight.toDp() }
                    Column(Modifier.padding(start = inset, end = inset, top = grid.textTop, bottom = grid.textBottom)) {
                        Column(
                            Modifier.height(line * 2 + 4.dp),
                            verticalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            SkeletonBar(shimmer, widthFraction = 0.92f, height = 14.dp)
                            SkeletonBar(shimmer, widthFraction = 0.64f, height = 14.dp)
                        }
                        Spacer(Modifier.height(grid.authorGap))
                        Box(Modifier.fillMaxWidth().height(AuthorLine), contentAlignment = Alignment.CenterStart) {
                            SkeletonBar(shimmer, widthFraction = 0.40f, height = 12.dp)
                        }
                    }
                }
            }
        }
    }
}

private val UploaderShape = RoundedCornerShape(BiliTokens.CardRadius)

@Composable
internal fun FollowingGrid(
    creators: List<FollowedUploader>,
    loading: Boolean,
    gridState: LazyGridState,
    actions: BiliSpaceActions,
) {
    val palette = LocalBiliPalette.current
    val creatorKeys = remember(creators) { stableUniqueKeys(creators) { it.mid } }
    LoadMoreOnScroll(gridState, creators.size, 0, loading, actions::loadMoreCurrentTab, headKey = creators.firstOrNull()?.mid)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(312.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GridGapH),
        verticalArrangement = Arrangement.spacedBy(BiliTokens.GridGapV),
    ) {
        itemsIndexed(creators, key = { index, _ -> creatorKeys[index] }, contentType = { _, _ -> "uploader" }) { _, up ->
            Row(
                Modifier.fillMaxWidth()
                    .background(palette.tileSurface, UploaderShape)
                    .biliRimHighlight(palette.rimLight, BiliTokens.CardRadius)
                    .biliClickable(radius = BiliTokens.CardRadius) { actions.openUpSpace(up.mid, up.name) }
                    .padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BiliAvatarImage(up.faceUrl, up.name, size = 56.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(up.name, style = BiliType.subtitle().copy(fontWeight = FontWeight.Bold),
                        color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(up.officialVerifyDesc.ifBlank { up.sign }.ifBlank { "这位 UP 主还没有填写签名" },
                        style = BiliType.meta(), color = palette.secondaryInk,
                        minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("进空间 →", style = BiliType.meta(), color = palette.primaryInk)
                }
            }
        }
        if (loading) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) { BiliSpinner(size = 28.dp) }
        }
    }
}
