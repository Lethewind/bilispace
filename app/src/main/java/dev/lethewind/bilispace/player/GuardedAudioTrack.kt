@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import dev.lethewind.bilispace.state.diagnostic

/**
 * Media3 1.5.1 treats every timestamp below the previous one as a 32-bit wrap and adds 2^32 frames for
 * the rest of the track. B3110 can step back a little after a source switch, which then logs a "frame
 * position mismatch" on every poll and disables timestamps. Refusing the bad sample keeps Media3 on the
 * playback head until the device catches up.
 */
internal class AudioTimestampGuard(private val sampleRate: Int) {
    private var last = -1L
    var rejected = 0
        private set

    fun accept(framePosition: Long, headPosition: Int): Boolean {
        val backwards = last >= 0 && framePosition < last && last - framePosition < HALF_WRAP
        // Both counters wrap at 32 bits, so compare them by their signed difference.
        val aheadOfHead = framePosition.toInt() - headPosition > sampleRate
        if (backwards || aheadOfHead) {
            rejected++
            return false
        }
        last = framePosition
        return true
    }

    private companion object {
        const val HALF_WRAP = 1L shl 31
    }
}

private class GuardedAudioTrack(
    attributes: android.media.AudioAttributes, format: AudioFormat, bufferSize: Int, session: Int,
) : AudioTrack(attributes, format, bufferSize, MODE_STREAM, session) {
    private val guard = AudioTimestampGuard(format.sampleRate)

    override fun getTimestamp(timestamp: AudioTimestamp): Boolean {
        if (!super.getTimestamp(timestamp)) return false
        if (guard.accept(timestamp.framePosition, playbackHeadPosition)) return true
        if (guard.rejected == 1) {
            diagnostic("audio timestamp rejected frame=${timestamp.framePosition} head=$playbackHeadPosition")
        }
        return false
    }
}

/** Plain PCM tracks get the guard. Offloaded and tunneled ones keep Media3's own construction. */
internal object GuardedAudioTrackProvider : DefaultAudioSink.AudioTrackProvider {
    override fun getAudioTrack(
        config: AudioSink.AudioTrackConfig, attributes: AudioAttributes, audioSessionId: Int,
    ): AudioTrack {
        if (config.offload || config.tunneling || !Util.isEncodingLinearPcm(config.encoding)) {
            return DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, audioSessionId)
        }
        return GuardedAudioTrack(
            attributes.audioAttributesV21.audioAttributes,
            Util.getAudioFormat(config.sampleRate, config.channelConfig, config.encoding),
            config.bufferSize, audioSessionId,
        )
    }
}
