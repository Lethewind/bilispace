package dev.lethewind.bilispace.state

import android.content.Context
import androidx.core.content.edit
import dev.lethewind.bilispace.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A bounded last successful view. Paging cursors always come from a fresh first page. */
@Serializable
internal data class LibrarySnapshot(
    val mid: Long,
    val history: List<VideoCard>,
    val later: List<VideoCard>,
    val seasons: List<FollowedSeason>,
    val tab: LibrarySubTab,
) {
    fun restore(state: MainBrowseUiState): MainBrowseUiState {
        if (state.user?.mid != mid) return state
        return state.withWatchLater(later, synced = false).copy(
            historyItems = history, followedSeasons = seasons,
            librarySubTab = if (state.activeTab == MainNavTab.LIBRARY) state.librarySubTab else tab,
        )
    }
}

internal class LibraryStore(context: Context) {
    private val preferences = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun restore(state: MainBrowseUiState): MainBrowseUiState {
        val raw = preferences.getString("snapshot", null) ?: return state
        return runCatching { json.decodeFromString<LibrarySnapshot>(raw).restore(state) }.getOrDefault(state)
    }

    fun save(view: LibrarySnapshot) {
        val bounded = view.copy(history = view.history.take(60), later = view.later.take(1000), seasons = view.seasons.take(90))
        preferences.edit { putString("snapshot", json.encodeToString(bounded)) }
    }

    fun clear() = preferences.edit { remove("snapshot") }
}

internal fun MainBrowseUiState.recordLibraryProgress(
    detail: VideoDetail,
    part: VideoPart,
    positionMs: Long,
    durationMs: Long,
): MainBrowseUiState {
    val finished = durationMs > 0 && positionMs > durationMs - 15_000L
    val seconds = (positionMs / 1_000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    fun List<VideoCard>.checkpoint(): List<VideoCard> {
        val index = indexOfFirst { it.bvid == detail.bvid }
        if (index < 0) return this
        val updated = get(index).copy(cid = part.cid, watched = finished, progressSec = if (finished) 0 else seconds)
        return toMutableList().apply { set(index, updated) }
    }
    val season = detail.season
    val episode = season?.episodes?.firstOrNull { it.cid == part.cid && it.episodeId > 0 }
    val seasons = if (episode == null) followedSeasons else followedSeasons.map { row ->
        if (row.id != season.id) row else row.copy(
            episodeId = episode.episodeId, positionSec = if (finished) -1 else seconds,
            progress = "看到 ${episode.title}", checkpointMs = System.currentTimeMillis(),
        )
    }
    val selected = if (episode != null && selectedSeason?.id == season.id) {
        selectedSeason.copy(follow = seasons.firstOrNull { it.id == season.id } ?: selectedSeason.follow)
    } else selectedSeason
    return copy(
        selectedSeason = selected, followedSeasons = seasons,
        historyItems = historyItems.checkpoint(),
        historyMatches = historyMatches.checkpoint(),
        watchLaterItems = watchLaterItems.checkpoint(),
    )
}
