@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.lethewind.bilispace.model.PlaybackStats

data class Playback(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val error: String? = null,
    val canSeek: Boolean = false,
    val formatStats: PlaybackStats = PlaybackStats(),
    val playWhenReady: Boolean = false,
)

/**
 * Collects playback timeline snapshots and caches immutable decoder format metadata
 * across 60ms/250ms clock ticks until the active source or decoded track changes.
 */
internal class PlaybackStatsCollector {
    private val emptyStats = PlaybackStats()
    private var cachedSource: PlaybackSource? = null
    private var cachedVideoFormat: Format? = null
    private var cachedAudioFormat: Format? = null
    private var cachedStats: PlaybackStats? = null

    fun formatStats(source: PlaybackSource?, videoFormat: Format?, audioFormat: Format?): PlaybackStats {
        if (source == null) {
            clear()
            return emptyStats
        }
        if (cachedSource === source && cachedVideoFormat === videoFormat && cachedAudioFormat === audioFormat) {
            cachedStats?.let { return it }
        }
        val stats = playbackFormats(videoFormat, audioFormat, source.videoTrack, source.audioTrack)
        cachedSource = source
        cachedVideoFormat = videoFormat
        cachedAudioFormat = audioFormat
        cachedStats = stats
        return stats
    }

    fun collect(player: ExoPlayer, source: PlaybackSource?, error: String?): Playback {
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val durationMs = player.duration.coerceAtLeast(0L)
        val bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
        return Playback(
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedMs = bufferedMs,
            playing = player.isPlaying,
            buffering = player.playbackState == Player.STATE_BUFFERING,
            error = error,
            canSeek = player.isCurrentMediaItemSeekable,
            formatStats = formatStats(source, player.videoFormat, player.audioFormat),
            playWhenReady = player.playWhenReady,
        )
    }

    fun clear() {
        cachedSource = null
        cachedVideoFormat = null
        cachedAudioFormat = null
        cachedStats = null
    }
}
