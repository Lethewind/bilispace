package dev.lethewind.bilispace.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState

@Composable
internal fun BangumiGrid(
    state: MainBrowseUiState,
    grid: LazyGridState,
    query: String,
    actions: BiliSpaceActions,
    clearFilter: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val matches = remember(state.followedSeasons, query) {
        state.followedSeasons.filter { it.title.contains(query.trim(), true) || it.category.contains(query.trim()) }
    }
    if (matches.isEmpty()) {
        EmptyState(R.drawable.ic_bili_search, "没有匹配的追番", "试试其他片名", "清空筛选", clearFilter)
        return
    }
    if (query.isBlank()) {
        LoadMoreOnScroll(grid, matches.size, 2, state.libraryLoading, actions::loadMoreCurrentTab, matches.first().id)
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(432.dp),
        state = grid,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(6.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(matches, key = { it.id }) { season ->
            val selected = state.selectedSeason?.takeIf { it.id == season.id }
            val loading = state.loadingSeasonId == season.id
            Column(
                Modifier.fillMaxWidth().biliThemedGlass(palette.tileSurface, BiliTokens.CardRadius).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    BiliCoverImage(season.cover, Modifier.width(100.dp).height(140.dp)
                        .clip(RoundedCornerShape(12.dp)), aspectRatio = null)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(season.title, color = palette.primaryInk, style = BiliType.subtitle(),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(season.category, season.update, season.progress).filter(String::isNotBlank).joinToString(" · "),
                            color = palette.secondaryInk, style = BiliType.meta(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            BiliTextButton(if (loading) "加载中" else "续看",
                                { actions.openSeason(season, resume = true) }, enabled = !loading)
                            BiliChoiceChip(if (selected == null) "选集" else "收起", selected != null, {
                                if (selected == null) actions.openSeason(season, resume = false) else actions.dismissSeason()
                            }, option = false)
                        }
                    }
                }
                if (selected != null) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(selected.episodes, key = { it.episodeId }) { episode ->
                            val last = selected.follow?.takeIf { it.episodeId == episode.episodeId }
                            BiliChoiceChip(episode.title, last != null, {
                                actions.openVideo(selected.episodeCard(episode, last?.positionSec?.coerceAtLeast(0) ?: 0))
                            }, option = false)
                        }
                    }
                }
            }
        }
    }
}
