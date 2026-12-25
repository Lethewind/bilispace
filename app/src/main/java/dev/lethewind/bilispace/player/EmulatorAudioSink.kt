@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.StandaloneMediaClock
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

// Some x86 mixers consume 44.1 kHz PCM at twice real time. Each AudioTrack timestamp
// refresh then jumps the video clock forward. Bound both queued audio and the reported
// position, leaving the sink in charge whenever it runs at or below playback speed.
internal class EmulatorAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val limit = StandaloneMediaClock(Clock.DEFAULT)
    private var anchored = false

    override fun play() {
        super.play()
        limit.start()
    }

    override fun pause() {
        limit.stop()
        super.pause()
    }

    override fun setPlaybackParameters(parameters: PlaybackParameters) {
        super.setPlaybackParameters(parameters)
        limit.playbackParameters = playbackParameters
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!anchored) {
            limit.resetPosition(presentationTimeUs)
            anchored = true
        }
        // Allow normal AudioTrack prebuffering. Returning false asks Media3 to retry
        // the same buffer on the playback thread without blocking or losing samples.
        val aheadUs = limit.playbackParameters.getMediaTimeUsForPlayoutTimeMs(350)
        if (presentationTimeUs > limit.positionUs + aheadUs) return false
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        return if (anchored) minOf(position, limit.positionUs) else position
    }

    override fun handleDiscontinuity() {
        anchored = false
        super.handleDiscontinuity()
    }

    override fun flush() {
        anchored = false
        super.flush()
    }

    override fun reset() {
        anchored = false
        limit.stop()
        super.reset()
    }
}
