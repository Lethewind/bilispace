package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.PlaybackStats
import dev.lethewind.bilispace.player.Playback
import dev.lethewind.bilispace.player.PlaybackTimeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Main-thread bridge between the decoder clock and the window snapshots. */
internal class PlaybackUpdates(private val state: MutableStateFlow<MainBrowseUiState>) {
    private val position = MutableStateFlow(0L)
    val positionMs = position.asStateFlow()
    private var mediaError: String? = null
    private var formats = PlaybackStats()
    var timeline = PlaybackTimeline()
        private set

    fun reset(startMs: Long = 0L) {
        mediaError = null
        formats = PlaybackStats()
        timeline = PlaybackTimeline()
        position.value = startMs
    }

    fun segmentAt(ms: Long, duration: Long) =
        timeline.segments.firstOrNull { ms >= it.fromMs && ms < it.toMs && it.toMs <= duration }

    fun publish(p: Playback, force: Boolean = false) {
        position.value = p.positionMs
        val old = state.value.player
        // Clear only the error published by the decoder. Loading errors belong to the controller.
        val error = p.error ?: old.error?.takeUnless { it == mediaError }
        mediaError = p.error
        val text = timeline.text(p.positionMs, old.subtitlesEnabled)
        val inSegment = segmentAt(p.positionMs, p.durationMs) != null
        // bufferedMs can also move every tick. Sample it alongside the playhead.
        val sampleStats = old.positionMs / 1000 != p.positionMs / 1000 || formats != p.formatStats
        if (!force && !sampleStats &&
            old.isPlaying == p.playing && old.isBuffering == p.buffering && old.playWhenReady == p.playWhenReady &&
            old.canSeek == p.canSeek && old.durationMs == p.durationMs &&
            old.subtitleText == text && old.sponsorSegmentActive == inSegment &&
            error == old.error
        ) return

        formats = p.formatStats
        val stats = if (sampleStats) formats.copy(
            bufferAheadSec = ((p.bufferedMs - p.positionMs).coerceAtLeast(0L) / 1000L).toInt(),
        ) else old.playbackStats
        state.update { it.copy(player = it.player.copy(
            positionMs = p.positionMs, subtitleText = text, sponsorSegmentActive = inSegment,
            durationMs = p.durationMs, canSeek = p.canSeek, bufferedMs = p.bufferedMs,
            playbackStats = stats,
            isPlaying = p.playing, isBuffering = p.buffering, playWhenReady = p.playWhenReady, error = error,
        )) }
    }
}
