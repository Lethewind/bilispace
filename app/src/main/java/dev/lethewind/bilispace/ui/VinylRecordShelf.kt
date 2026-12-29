package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.LibraryViewMode
import dev.lethewind.bilispace.model.VideoCard
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Pure selection resolver for [VinylRecordShelf]: preserves the user's selected record if still
 * present in [items], otherwise cleanly falls back to the first record in the current folder.
 */
internal fun resolveSelectedVinyl(items: List<VideoCard>, selectedBvid: String?): VideoCard? =
    items.firstOrNull { it.bvid == selectedBvid } ?: items.firstOrNull()

/** Computes responsive shelf capacity from available width. */
internal fun vinylShelfColumns(availableWidthDp: Float): Int = when {
    availableWidthDp >= 1080f -> 4
    availableWidthDp >= 720f -> 3
    else -> 2
}

/**
 * Compact segmented toggle for switching Favorites between classic Grid and Vinyl Record Shelf.
 */
@Composable
internal fun LibraryViewModeToggle(
    mode: LibraryViewMode,
    onChange: (LibraryViewMode) -> Unit,
    modifier: Modifier = Modifier,
    /** Icons only, for bars without room for the two words. */
    compact: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = modifier
            .heightIn(min = BiliTokens.HitCompact)
            .clip(CircleShape)
            .background(palette.controlFill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryViewMode.entries.forEach { option ->
            val active = option == mode
            val icon = if (option == LibraryViewMode.GRID) R.drawable.ic_bili_grid else R.drawable.ic_bili_vinyl
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(if (active) palette.selectFill else Color.Transparent)
                    .semantics {
                        selected = active
                        contentDescription = "切换至${option.label}视图"
                    }
                    .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab) {
                        onChange(option)
                    }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BiliIcon(icon, tint = if (active) palette.primaryInk else palette.secondaryInk, size = 18.dp)
                if (!compact) Text(
                    text = option.label,
                    style = BiliType.meta().copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (active) palette.primaryInk else palette.secondaryInk,
                    maxLines = 1,
                )
            }
        }
    }
}

private val ShelfGap = 24.dp
private val ShelfInset = 8.dp
private val ShelfTop = 14.dp
private val ShelfBoard = 10.dp
/** Sleeve art is this much wider than tall. The spare width is where the record slides out. */
private const val SleeveAspect = 1.42f
/** Room under the last shelf, so the floating mini player never hides a title. */
private val MiniPlayerClearance = 104.dp

/**
 * Record shelf for Favorites. Every video is a printed sleeve with its record half out, standing on a board with
 * the title below it. Selecting one lifts the sleeve and slides the record further out. The selected record is
 * offered in a small floating player: "直接观看" (standard cinema) and "躺平听播" (ambient audio-only mode).
 */
@Composable
internal fun VinylRecordShelf(
    items: List<VideoCard>,
    loadingMore: Boolean,
    onWatch: (VideoCard) -> Unit,
    onListenAudioOnly: (VideoCard) -> Unit,
    onOpenUploader: (Long, String) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    topRequest: Int = 0,
    appendFailed: Boolean = false,
) {
    var selectedBvid by remember(items.firstOrNull()?.bvid) { mutableStateOf(items.firstOrNull()?.bvid) }
    val selectedCard = resolveSelectedVinyl(items, selectedBvid)
    val listState = rememberLazyListState()
    LaunchedEffect(topRequest) {
        if (topRequest > 0) listState.scrollToItem(0)
    }
    val latestLoading by rememberUpdatedState(loadingMore || appendFailed)
    val latestLoadMore by rememberUpdatedState(onLoadMore)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val shelfWidth = maxWidth
        val columns = vinylShelfColumns(shelfWidth.value)
        val rows = remember(items, columns) { items.chunked(columns) }
        // Reserve the player outside the scrolling viewport. Budget both text lines on every row,
        // including font scaling and rounding, before sizing the sleeves.
        val fontScale = LocalDensity.current.fontScale
        val clearance = MiniPlayerClearance + 40.dp * (fontScale - 1f).coerceAtLeast(0f)
        val rowChrome = ShelfTop + ShelfBoard + 20.dp + 42.dp * fontScale
        val available = maxHeight - clearance - 2.dp
        val gap = 12.dp
        val twoRows = (available - gap) / 2 - rowChrome
        val thirdRow = gap + ShelfTop + 26.dp
        val heightLimit = if (twoRows >= 96.dp) twoRows - thirdRow / 2 else available - rowChrome
        val artHeight = minOf(
            (shelfWidth - ShelfInset * 2 - ShelfGap * (columns - 1)) / columns / SleeveAspect,
            heightLimit.coerceAtLeast(96.dp),
        )

        LaunchedEffect(listState, items.size, loadingMore, appendFailed) {
            snapshotFlow {
                val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                rows.isNotEmpty() && last >= rows.lastIndex
            }.distinctUntilChanged().collect { nearEnd ->
                if (nearEnd && !latestLoading) latestLoadMore()
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(bottom = clearance),
            contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            itemsIndexed(
                items = rows,
                key = { rowIndex, row -> "shelf-$rowIndex-${row.first().bvid}" },
            ) { _, shelfRow ->
                VinylShelfRow(
                    row = shelfRow,
                    columns = columns,
                    artHeight = artHeight,
                    selectedBvid = selectedCard?.bvid,
                    onSelect = { card -> selectedBvid = card.bvid },
                )
            }
            if (appendFailed && !loadingMore) {
                item(key = "vinyl-retry") {
                    BiliTextButton("加载失败，重试更多唱片", onLoadMore, Modifier.fillMaxWidth())
                }
            } else if (loadingMore) {
                item(key = "vinyl-footer") {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(60.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    ) {
                        BiliSpinner(size = 26.dp, strokeWidth = 3.dp)
                        Text("正在加载更多唱片…", style = BiliType.meta(), color = LocalBiliPalette.current.tertiaryInk)
                    }
                }
            }
        }
        if (selectedCard != null) {
            VinylMiniPlayer(
                card = selectedCard,
                onWatch = { onWatch(selectedCard) },
                onListenAudioOnly = { onListenAudioOnly(selectedCard) },
                onOpenUploader = onOpenUploader,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 4.dp, vertical = 10.dp),
            )
        }
    }
}

/** Floating capsule over the shelf. It covers only the space reserved by [MiniPlayerClearance]. */
@Composable
private fun VinylMiniPlayer(
    card: VideoCard,
    onWatch: () -> Unit,
    onListenAudioOnly: () -> Unit,
    onOpenUploader: (Long, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = modifier
            .widthIn(max = 760.dp)
            .semantics { contentDescription = "黑胶播放栏" }
            .fillMaxWidth()
            // No blur behind it, so it is all but opaque: sleeves must not ghost through the title.
            .biliThemedGlass(fill = palette.floatingGlass.copy(alpha = .985f), radius = 38.dp, elevation = 12.dp)
            // Gaps in the capsule must not select the record behind it.
            .pointerInput(Unit) { detectTapGestures {} }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(56.dp).vinylGrooves(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(30.dp).clip(CircleShape)) {
                BiliCoverImage(url = card.coverUrl, aspectRatio = 1f)
            }
            Box(Modifier.matchParentSize().vinylSheen())
            Box(Modifier.size(5.dp).background(Color(0xFF0B0C10), CircleShape))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = card.title,
                style = BiliType.cardTitleDense(),
                color = palette.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = card.authorName.ifBlank { "UP 主" },
                    style = BiliType.caption().copy(fontWeight = FontWeight.Medium),
                    color = palette.secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).then(
                        if (card.authorMid > 0L) {
                            Modifier.biliClickable(radius = 8.dp) { onOpenUploader(card.authorMid, card.authorName) }
                        } else Modifier,
                    ).padding(vertical = 4.dp),
                )
                if (card.durationSec > 0) {
                    Text(
                        text = " · ${formatBiliDuration(card.durationSec)}",
                        style = BiliType.caption().copy(fontWeight = FontWeight.Medium),
                        color = palette.tertiaryInk,
                        maxLines = 1,
                    )
                }
            }
        }
        BiliTextButton(text = "直接观看", icon = R.drawable.ic_bili_play, primary = false, onClick = onWatch)
        BiliTextButton(text = "躺平听播", icon = R.drawable.ic_bili_headphones, onClick = onListenAudioOnly)
    }
}

@Composable
private fun VinylShelfRow(
    row: List<VideoCard>,
    columns: Int,
    artHeight: Dp,
    selectedBvid: String?,
    onSelect: (VideoCard) -> Unit,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shelfBoard(palette, top = ShelfTop + artHeight)
            .padding(horizontal = ShelfInset),
        horizontalArrangement = Arrangement.spacedBy(ShelfGap),
    ) {
        row.forEach { card ->
            VinylRecordSleeve(
                card = card,
                artHeight = artHeight,
                isSelected = card.bvid == selectedBvid,
                onSelect = { onSelect(card) },
                modifier = Modifier.weight(1f),
            )
        }
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** A slim smoked walnut (or pale ash) board: lit front edge, warm face, soft shade falling below. */
private fun Modifier.shelfBoard(palette: BiliSpatialPalette, top: Dp): Modifier = drawWithCache {
    val y = top.toPx()
    val board = ShelfBoard.toPx()
    val shade = 16.dp.toPx()
    val corner = CornerRadius(3.dp.toPx())
    val face = Brush.verticalGradient(
        if (palette.isLight) listOf(Color(0xFFD9D3C8), Color(0xFFBDB5A7)) else listOf(Color(0xFF51463E), Color(0xFF2B2420)),
        startY = y, endY = y + board,
    )
    // The lamp hangs up-left, so the edge glint dies out along the board.
    val glint = Brush.horizontalGradient(
        0f to Color.White.copy(alpha = .10f), 0.22f to Color.White.copy(alpha = if (palette.isLight) .8f else .46f),
        1f to Color.White.copy(alpha = .05f),
    )
    val fall = Brush.verticalGradient(
        listOf(Color.Black.copy(alpha = if (palette.isLight) .16f else .42f), Color.Transparent),
        startY = y + board, endY = y + board + shade,
    )
    onDrawBehind {
        drawRect(fall, Offset(corner.x, y + board), Size(size.width - corner.x * 2, shade))
        drawRoundRect(face, Offset(0f, y), Size(size.width, board), corner)
        drawRect(glint, Offset(corner.x, y), Size(size.width - corner.x * 2, 1.dp.toPx()))
    }
}

@Composable
private fun VinylRecordSleeve(
    card: VideoCard,
    artHeight: Dp,
    isSelected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hoverLift = rememberHoverLift(interactionSource)
    val pull = animateFloatAsState(if (isSelected) 1f else 0f, BiliCalmSpring, label = "vinyl-pullout")

    Column(
        modifier = modifier
            .semantics {
                selected = isSelected
                contentDescription = "黑胶唱片 ${card.title}"
            }
            .biliClickable(
                radius = BiliTokens.CardRadius,
                cue = BiliCue.Select,
                interactionSource = interactionSource,
                onClick = onSelect,
            ),
    ) {
        // The art keeps a margin inside the clickable clip, so shadows and the pulled record are never cut.
        Box(
            Modifier.fillMaxWidth().height(ShelfTop + artHeight).padding(start = 8.dp, top = ShelfTop)
                .graphicsLayer {
                    translationY = -(pull.value * 5.dp.toPx()) - hoverLift.value * 2.dp.toPx()
                },
        ) {
            Box(
                Modifier.align(Alignment.CenterStart)
                    .size(artHeight * .92f)
                    .graphicsLayer {
                        translationX = (artHeight * (.34f + .10f * pull.value + .02f * hoverLift.value)).toPx()
                    },
            ) {
                Box(Modifier.fillMaxSize().shadow(8.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                    .vinylGrooves().vinylPaperLabel())
                Box(Modifier.fillMaxSize().vinylSheen())
            }

            val jacketShape = RoundedCornerShape(8.dp)
            Box(
                Modifier.align(Alignment.CenterStart)
                    .size(artHeight)
                    .shadow(
                        elevation = if (isSelected) 18.dp else 10.dp,
                        shape = jacketShape,
                        ambientColor = Color.Black,
                        spotColor = Color.Black,
                    )
                    .clip(jacketShape)
                    .background(palette.insetSurface),
            ) {
                BiliCoverImage(
                    url = card.coverUrl,
                    contentDescription = card.title,
                    aspectRatio = 1f,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.36f)
                        .background(Brush.verticalGradient(*BiliMediaColors.CoverVignette)),
                )
                Box(Modifier.fillMaxSize().sleeveGloss().biliRimHighlight(Color.White.copy(alpha = .6f), 8.dp))
                if (isSelected) {
                    Box(Modifier.fillMaxSize().border(1.5.dp, Color.White.copy(alpha = .82f), jacketShape))
                }
                if (card.durationSec > 0) {
                    Text(
                        text = formatBiliDuration(card.durationSec),
                        style = BiliType.caption(),
                        color = Color.White,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }
        Column(
            Modifier.padding(start = 8.dp, end = 8.dp, top = ShelfBoard + 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isSelected) {
                    Box(Modifier.padding(end = 8.dp).size(6.dp).background(palette.pink, CircleShape))
                }
                Text(
                    text = card.title,
                    style = BiliType.cardTitleDense(),
                    color = if (isSelected) palette.primaryInk else palette.primaryInk.copy(alpha = .86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = card.authorName,
                style = BiliType.caption().copy(fontWeight = FontWeight.Medium),
                color = palette.tertiaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
