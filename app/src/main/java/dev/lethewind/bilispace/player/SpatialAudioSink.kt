@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

internal class SpatialAudioSink(
    sink: AudioSink,
    private val processor: SpatialBinauralAudioProcessor,
) : ForwardingAudioSink(sink) {
    init {
        processor.setFinalStream(false)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // Keep the candidate's first decoded buffer in MediaCodec until handoff. Otherwise
        // a paused AudioTrack can already contain audio rendered against the wrong pose.
        if (!processor.isSelected) return false
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    override fun play() {
        processor.anchorNextInput(playbackParameters.speed)
        super.play()
    }

    override fun setPlaybackParameters(parameters: PlaybackParameters) {
        super.setPlaybackParameters(parameters)
        processor.anchorNextInput(playbackParameters.speed)
    }

    override fun playToEndOfStream() {
        // A regular handleBuffer can drain the same pipeline to change speed. Only
        // the renderer's end-of-stream callback should append the reverb tail.
        processor.setFinalStream(true)
        try {
            super.playToEndOfStream()
        } finally {
            processor.setFinalStream(false)
        }
    }
}
