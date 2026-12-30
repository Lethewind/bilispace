@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import dev.lethewind.bilispace.model.PlaybackStats
import java.util.IdentityHashMap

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
    /** The quality actually playing. Recovery can lower it below the one that was selected; 0 if unknown. */
    val activeQuality: Int = 0,
)

/** What reaches the ears. UNAVAILABLE: switched on, but no native engine accepted the stream (yet). */
internal enum class AudioPath { DRY, BINAURAL, BINAURAL_UNAVAILABLE }

/** Which layer draws the danmaku. */
internal enum class DanmakuRenderMode { WINDOW, CINEMA_PANEL, CINEMA_ARC }

/** Names of the running codecs, per player. Main thread only, like the players themselves. */
internal class DecoderNames {
    private class Entry { var video = ""; var audio = "" }
    private val entries = IdentityHashMap<Player, Entry>()

    fun video(player: Player) = entries[player]?.video.orEmpty()
    fun audio(player: Player) = entries[player]?.audio.orEmpty()

    fun track(player: ExoPlayer) = player.addAnalyticsListener(listener(player))

    internal fun listener(player: Player): AnalyticsListener {
        val entry = Entry().also { entries[player] = it }
        return object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long,
            ) { entry.video = decoderName }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long,
            ) { entry.audio = decoderName }

            override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                if (entry.video == decoderName) entry.video = ""
            }

            override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                if (entry.audio == decoderName) entry.audio = ""
            }

            override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
                entries.remove(player)
            }
        }
    }
}

/** One moment of playback for the device log. Holds no address, title or account data. */
internal data class PlaybackDiagnostics(
    val quality: Int,
    val formats: PlaybackStats,
    val videoDecoder: String,
    val audioDecoder: String,
    val audioPath: AudioPath,
    val danmaku: DanmakuRenderMode,
    val recovery: RecoveryCounts,
    val positionMs: Long,
    val bufferAheadMs: Long,
) {
    fun summary(): String {
        fun String.orDash() = filterNot(Char::isWhitespace).ifEmpty { "-" }
        return "qn=$quality size=${formats.resolution.orDash()} fps=${formats.fps.orDash()} " +
            "video=${formats.videoCodec.orDash()} bitrate=${formats.videoBitrateMbps.orDash()} " +
            "decoder=${videoDecoder.orDash()} audio=${formats.audioCodec.orDash()} " +
            "audioDecoder=${audioDecoder.orDash()} audioPath=$audioPath danmaku=$danmaku " +
            "positionMs=$positionMs aheadMs=$bufferAheadMs recoveries=${recovery.total} " +
            "network=${recovery.networkRetries} switches=${recovery.sourceSwitches} " +
            "refreshes=${recovery.urlRefreshes} stalls=${recovery.stalls} lowBuffer=${recovery.lowBuffer} " +
            "drops=${recovery.qualityDrops} rebuilt=${recovery.decoderRebuilt}"
    }
}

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

    fun diagnose(
        player: ExoPlayer, source: PlaybackSource?, quality: Int, decoders: DecoderNames,
        audioPath: AudioPath, danmaku: DanmakuRenderMode, recovery: RecoveryCounts,
    ): PlaybackDiagnostics {
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        return PlaybackDiagnostics(
            quality = quality,
            formats = formatStats(source, player.videoFormat, player.audioFormat),
            videoDecoder = decoders.video(player),
            audioDecoder = decoders.audio(player),
            audioPath = audioPath,
            danmaku = danmaku,
            recovery = recovery,
            positionMs = positionMs,
            bufferAheadMs = (player.bufferedPosition - positionMs).coerceAtLeast(0L),
        )
    }

    fun clear() {
        cachedSource = null
        cachedVideoFormat = null
        cachedAudioFormat = null
        cachedStats = null
    }
}
