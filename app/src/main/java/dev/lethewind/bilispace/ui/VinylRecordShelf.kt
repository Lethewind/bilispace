package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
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
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = modifier
            .heightIn(min = BiliTokens.HitCompact)
            .clip(CircleShape)
            .background(palette.controlFill)
            .border(1.dp, palette.hairline, CircleShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryViewMode.entries.forEach { option ->
            val active = option == mode
            val icon = if (option == LibraryViewMode.GRID) R.drawable.ic_bili_grid else R.drawable.ic_bili_vinyl
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(if (active) palette.pinkSoft else Color.Transparent)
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
                BiliIcon(icon, tint = if (active) palette.pinkInk else palette.secondaryInk, size = 18.dp)
                Text(
                    text = option.label,
                    style = BiliType.meta().copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (active) palette.pinkInk else palette.secondaryInk,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Stereoscopic Vinyl Record Shelf view for Favorites.
 * Each favorite video is staged as a tactile record sleeve with a half-exposed textured vinyl disc;
 * tapping selects & pulls out the record with a subtle spatial tilt and reveals dual actions:
 * "直接观看" (standard cinema) and "躺平听播" (ambient audio-only mode).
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
) {
    var selectedBvid by remember(items.firstOrNull()?.bvid) { mutableStateOf(items.firstOrNull()?.bvid) }
    val selectedCard = resolveSelectedVinyl(items, selectedBvid)
    val listState = rememberLazyListState()
    val latestLoading by rememberUpdatedState(loadingMore)
    val latestLoadMore by rememberUpdatedState(onLoadMore)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val shelfWidth = maxWidth
        val columns = vinylShelfColumns(shelfWidth.value)
        val rows = remember(items, columns) { items.chunked(columns) }

        LaunchedEffect(listState, rows.size) {
            snapshotFlow {
                val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                rows.isNotEmpty() && last >= rows.lastIndex
            }.distinctUntilChanged().collect { nearEnd ->
                if (nearEnd && !latestLoading) latestLoadMore()
            }
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selectedCard != null) {
                VinylSelectionActionBar(
                    card = selectedCard,
                    compact = shelfWidth < 720.dp,
                    onWatch = { onWatch(selectedCard) },
                    onListenAudioOnly = { onListenAudioOnly(selectedCard) },
                    onOpenUploader = onOpenUploader,
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp, start = 4.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { rowIndex, row -> "shelf-$rowIndex-${row.first().bvid}" },
                ) { _, shelfRow ->
                    VinylShelfRow(
                        row = shelfRow,
                        columns = columns,
                        selectedBvid = selectedCard?.bvid,
                        onSelect = { card -> selectedBvid = card.bvid },
                    )
                }
                if (loadingMore) {
                    item(key = "vinyl-footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(60.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BiliSpinner(size = 26.dp, strokeWidth = 3.dp)
                                Spacer(Modifier.width(12.dp))
                                Text("正在加载更多唱片…", style = BiliType.meta(), color = LocalBiliPalette.current.tertiaryInk)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VinylSelectionActionBar(
    card: VideoCard,
    compact: Boolean,
    onWatch: () -> Unit,
    onListenAudioOnly: () -> Unit,
    onOpenUploader: (Long, String) -> Unit,
) {
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .biliThemedGlass(fill = palette.floatingGlass, radius = 20.dp, elevation = 4.dp)
            .border(1.dp, palette.pink.copy(alpha = 0.28f), shape)
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Mini vinyl badge with cover art
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(Color(0xFF12141C))
                .border(2.dp, palette.pink, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape),
            ) {
                BiliCoverImage(url = card.coverUrl, contentDescription = card.title, aspectRatio = 1f)
            }
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0E1016))
                    .border(1.5.dp, palette.pink, CircleShape),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = card.title,
                style = BiliType.subtitle(),
                color = palette.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val upClickable = card.authorMid > 0L
                Text(
                    text = card.authorName.ifBlank { "UP 主" },
                    style = BiliType.meta(),
                    color = palette.secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (upClickable) {
                        Modifier.biliClickable(radius = 8.dp) { onOpenUploader(card.authorMid, card.authorName) }
                    } else Modifier,
                )
                if (card.durationSec > 0) {
                    Text(
                        text = "· ${formatBiliDuration(card.durationSec)}",
                        style = BiliType.caption(),
                        color = palette.tertiaryInk,
                    )
                }
            }
        }
        BiliTextButton(
            text = "直接观看",
            icon = R.drawable.ic_bili_play,
            primary = false,
            onClick = onWatch,
        )
        BiliTextButton(
            text = "躺平听播",
            icon = R.drawable.ic_bili_headphones,
            accent = palette.pink,
            primary = true,
            onClick = onListenAudioOnly,
        )
    }
}

@Composable
private fun VinylShelfRow(
    row: List<VideoCard>,
    columns: Int,
    selectedBvid: String?,
    onSelect: (VideoCard) -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            row.forEach { card ->
                VinylRecordSleeve(
                    card = card,
                    isSelected = card.bvid == selectedBvid,
                    onSelect = { onSelect(card) },
                    modifier = Modifier.weight(1f),
                )
            }
            repeat(columns - row.size) {
                Spacer(Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(6.dp))
        // Tactile shelf ledge under each vinyl row
        val ledgeTop = if (palette.isLight) Color(0xFFE3DFD7) else Color(0xFF2B2834)
        val ledgeBottom = if (palette.isLight) Color(0xFFC9C3B8) else Color(0xFF17161F)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .shadow(elevation = 6.dp, shape = RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp))
                .background(Brush.verticalGradient(listOf(ledgeTop, ledgeBottom)))
                .border(0.75.dp, Color.White.copy(alpha = if (palette.isLight) 0.55f else 0.14f), RoundedCornerShape(6.dp)),
        )
    }
}

@Composable
private fun VinylRecordSleeve(
    card: VideoCard,
    isSelected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val hoverLift = rememberHoverLift(interactionSource)
    val pullProgress by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = BiliCalmSpring,
        label = "vinyl-pullout",
    )

    Column(
        modifier = modifier
            .graphicsLayer {
                val lift = (pullProgress * 0.035f) + (hoverLift.value * 0.02f)
                scaleX = 1f + lift
                scaleY = 1f + lift
                translationY = -(pullProgress * 8.dp.toPx())
                rotationZ = -2.2f * pullProgress
            }
            .semantics {
                selected = isSelected
                contentDescription = "黑胶唱片 ${card.title}"
            }
            .biliClickable(
                radius = BiliTokens.CardRadius,
                cue = BiliCue.Select,
                interactionSource = interactionSource,
                onClick = onSelect,
            )
            .padding(top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Sleeve + right-side half-exposed textured vinyl disc
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.24f),
        ) {
            val discDiameter: Dp = maxHeight * 0.90f
            val jacketSize: Dp = maxHeight * 0.96f
            val slideOutPx = with(androidx.compose.ui.platform.LocalDensity.current) {
                (maxWidth - jacketSize).coerceAtLeast(18.dp).toPx()
            }

            // Half-exposed vinyl record disc peeking out to the right of the jacket
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(discDiameter)
                    .graphicsLayer {
                        val baseShift = jacketSize.toPx() * 0.34f
                        val extraPull = slideOutPx * 0.58f * pullProgress
                        translationX = baseShift + extraPull
                        rotationZ = 24f * pullProgress
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(color = Color(0xFF101219), radius = radius, center = center)
                    drawCircle(
                        brush = Brush.sweepGradient(
                            0f to Color.Transparent,
                            0.14f to Color.White.copy(alpha = 0.14f),
                            0.28f to Color.Transparent,
                            0.64f to Color.White.copy(alpha = 0.10f),
                            0.80f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                        radius = radius * 0.96f,
                        center = center,
                    )
                    for (ring in listOf(0.92f, 0.82f, 0.72f, 0.62f)) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.16f),
                            radius = radius * ring,
                            center = center,
                            style = Stroke(width = 1.1f),
                        )
                    }
                    // Center sakura-pink vinyl label
                    drawCircle(color = BiliSpatialPalettes.Pink, radius = radius * 0.34f, center = center)
                    drawCircle(color = Color(0xFF101219), radius = radius * 0.10f, center = center)
                }
            }

            // Front stereoscopic record jacket
            val jacketShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(jacketSize)
                    .shadow(
                        elevation = if (isSelected) 12.dp else 5.dp,
                        shape = jacketShape,
                        ambientColor = palette.shadowAmbient,
                        spotColor = palette.shadowSpot,
                    )
                    .clip(jacketShape)
                    .background(palette.cardSurface)
                    .border(
                        width = if (isSelected) 2.5.dp else 1.dp,
                        color = if (isSelected) palette.pink else palette.rimLight.copy(alpha = 0.55f),
                        shape = jacketShape,
                    ),
            ) {
                BiliCoverImage(
                    url = card.coverUrl,
                    contentDescription = card.title,
                    aspectRatio = 1f,
                    modifier = Modifier.fillMaxSize(),
                )
                // Subtle left record-spine crease highlight
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .width(8.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Black.copy(alpha = 0.32f), Color.White.copy(alpha = 0.14f), Color.Transparent),
                            ),
                        ),
                )
                // Bottom scrim + duration badge
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.36f)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, BiliMediaColors.ScrimStrong))),
                )
                if (card.durationSec > 0) {
                    BiliPill(
                        text = formatBiliDuration(card.durationSec),
                        container = BiliMediaColors.CoverPill,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                    )
                }
                if (isSelected) {
                    BiliPill(
                        text = "已选",
                        container = palette.pink,
                        content = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = card.title,
                style = BiliType.cardTitleDense(),
                color = if (isSelected) palette.pinkInk else palette.primaryInk,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = card.authorName,
                style = BiliType.caption(),
                color = palette.secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
