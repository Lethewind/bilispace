@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.SonicAudioProcessor
import com.google.common.collect.ImmutableList
import dev.lethewind.vibewindow.audio.PicoBridge
import dev.lethewind.vibewindow.audio.PicoBridge.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpatialBinauralAudioProcessorTest {
    private val stereo = AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT)
    private val surround = AudioFormat(RATE, 6, C.ENCODING_PCM_FLOAT)
    private val withJni = java.lang.Boolean.getBoolean("bilispace.testPicoJni")

    private fun direct(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    @Test fun dedicatedTagMirrorsProcessorLifecycleAndBypassExactlyOnce() {
        val processor = SpatialBinauralAudioProcessor()
        val prefix = "acoustics processor=${System.identityHashCode(processor)} "
        processor.configure(stereo)
        processor.flush()
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        processor.close()
        processor.close()
        fun lines(tag: String) = ShadowLog.getLogsForTag(tag)
            .filter { it.type == android.util.Log.INFO && it.msg.startsWith(prefix) }.map { it.msg }
        val events = lines("PicoAcoustics")
        assertEquals(lines("BiliSpace"), events)
        assertEquals(2, events.count { "event=configure" in it })
        assertEquals(1, events.count { "event=bypass reason=sample_rate" in it })
        assertEquals(1, events.count { "event=release" in it })
        if (withJni) {
            assertEquals(1, events.count { "event=open rate=48000" in it })
            assertEquals(1, events.count { "event=close pending=false" in it })
        }
    }

    private fun bypass(processor: SpatialBinauralAudioProcessor, format: AudioFormat) {
        val pipeline = AudioProcessingPipeline(ImmutableList.of(processor))
        assertEquals(format, pipeline.configure(format))
        pipeline.flush()
        assertFalse(pipeline.isOperational)
        assertEquals(0, processor.latencyFrames)
        assertEquals(1234L, processor.getDurationAfterProcessorApplied(1234L))
        val input = direct(256).apply {
            repeat(256) { put(it.toByte()) }
            flip()
        }
        val original = input.duplicate()
        processor.queueInput(input)
        assertEquals(original, processor.output)
        processor.queueEndOfStream()
        assertTrue(processor.isEnded)
        pipeline.reset()
    }

    @Test fun unsupportedRatesChannelsEncodingsAndDisabledSwitchAreBitExact() {
        val processor = SpatialBinauralAudioProcessor()
        for (format in listOf(
            AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT),
            AudioFormat(44_100, 1, C.ENCODING_PCM_FLOAT),
            AudioFormat(RATE, 1, C.ENCODING_PCM_16BIT),
            AudioFormat(RATE, 8, C.ENCODING_PCM_FLOAT),
            AudioFormat(RATE, 6, C.ENCODING_PCM_8BIT),
        )) bypass(processor, format)
        bypass(SpatialBinauralAudioProcessor(ROUTE_B, 0f, false) { true }, surround)
        bypass(SpatialBinauralAudioProcessor(ROUTE_B, 0f, true) { false }, stereo)
    }

    @Test fun missingNativeLibraryBypassesWithoutLosingAnyChannel() {
        // Also exercise the real loader failure when the optional host library is installed.
        val processor = SpatialBinauralAudioProcessor(ROUTE_B, 0f, true) {
            System.loadLibrary("bilispace_test_missing_pico")
            true
        }
        assertEquals(withJni, PicoBridge.isAvailable())
        bypass(processor, surround)
        bypass(processor, stereo)
        if (!withJni) bypass(SpatialBinauralAudioProcessor(), stereo)
    }

    @Test fun media3DrainsFragmentedPcmWithExactDryAndWetFrameBudgets() {
        assumeTrue(withJni)
        for (format in listOf(stereo, surround, AudioFormat(RATE, 6, C.ENCODING_PCM_16BIT),
            AudioFormat(RATE, 2, C.ENCODING_PCM_FLOAT))) {
            for (wet in listOf(0f, 0.3f)) {
                val processor = SpatialBinauralAudioProcessor(ROUTE_B, wet)
                val pipe = AudioProcessingPipeline(ImmutableList.of(processor))
                try {
                    val output = pipe.configure(format)
                    assertEquals(AudioFormat(RATE, 2, format.encoding), output)
                    pipe.flush()
                    assertTrue(pipe.isOperational)
                    assertEquals(48, processor.kernelLatencyFrames)
                    assertEquals(175, processor.maxLatencyFrames)
                    pipe.queueEndOfStream()
                    assertTrue(pipe.isEnded)
                    pipe.flush()
                    val frames = 257
                    val input = direct(frames * format.bytesPerFrame)
                    val last = (frames - 1) * format.bytesPerFrame
                    if (format.encoding == C.ENCODING_PCM_FLOAT) input.putFloat(last, 1f)
                    else input.putShort(last, Short.MAX_VALUE)
                    val tail = if (wet > 0f) 76_927 else 127
                    assertEquals(tail, processor.tailFrames)
                    assertEquals(1_000_000L + (tail * 1e6 / RATE).roundToLong(),
                        processor.getDurationAfterProcessorApplied(1_000_000))
                    val result = direct((frames + tail) * output.bytesPerFrame)
                    while (input.position() < input.capacity()) {
                        input.limit(minOf(input.capacity(), input.position() + 37))
                        pipe.queueInput(input)
                        result.put(pipe.output)
                    }
                    assertEquals(1, processor.bufferedInputFrames)
                    pipe.queueEndOfStream()
                    repeat(605) {
                        if (!pipe.isEnded) result.put(pipe.output)
                    }
                    assertTrue(pipe.isEnded)
                    assertFalse(result.hasRemaining())
                    assertFalse(pipe.output.hasRemaining())
                    result.flip().position(frames * output.bytesPerFrame)
                    assertTrue("last impulse survived", (result.position() until result.limit()).any {
                        result[it] != 0.toByte()
                    })
                } finally {
                    pipe.reset()
                }
                assertEquals(0, processor.latencyFrames)
            }
        }
    }

    @Test fun configureDoesNotReplaceTheEngineUntilFlushAndCloseIsTerminal() {
        assumeTrue(withJni)
        val p = SpatialBinauralAudioProcessor(ROUTE_A, 0f)
        p.configure(surround)
        p.flush()
        assertEquals(3, p.kernelLatencyFrames)
        p.queueInput(direct(surround.bytesPerFrame).putFloat(8, 1f))
        p.configure(stereo)
        assertSame(AudioFormat.NOT_SET, p.configure(AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)))
        p.queueEndOfStream()
        var bytes = 0
        while (!p.isEnded) bytes += p.output.remaining()
        assertEquals((1 + 512) * 8, bytes)
        p.flush()
        assertEquals(0, p.latencyFrames)
        p.configure(stereo)
        p.flush()
        p.configure(surround)
        p.close()
        p.close()
        assertFalse(p.pushPose(direct(POSE_BYTES).putFloat(32, 1f)))
        assertEquals(0, p.latencyFrames)
        assertSame(AudioFormat.NOT_SET, p.configure(stereo))
        p.reset()
    }

    @Test fun poseInterpolationTracksAudibleBlockTimeAtEachSpeed() {
        assumeTrue(withJni)
        fun impulse(speed: Float, moving: Boolean): FloatArray {
            SpatialBinauralAudioProcessor().use { processor ->
                processor.configure(surround)
                processor.flush()
                val start = 123_456_789_000L
                processor.anchorNextInput(speed)
                processor.setPlaybackStartTimeNs(start)
                val pose = direct(POSE_BYTES).putLong(0, start).putFloat(32, 1f)
                assertTrue(processor.pushPose(pose))
                // +Z is backwards. At normal speed the block ends halfway to z = 2 m.
                if (moving) {
                    pose.putLong(0, start + 5_333_333L).putFloat(16, 2f)
                    assertTrue(processor.pushPose(pose))
                }
                processor.queueInput(direct(BLOCK * surround.bytesPerFrame).putFloat(8, 1f))
                val out = processor.output
                return FloatArray(BLOCK * 2) { out.float }
            }
        }
        val reference = impulse(1f, false)
        assertTrue(reference.any { abs(it) > 0.05f })
        for (speed in listOf(0.5f, 1f, 2f)) {
            val moved = impulse(speed, true)
            val distance = 1f + 1f / speed
            for (i in moved.indices) assertEquals(reference[i] / distance, moved[i], 1e-6f)
        }
    }

    @Test fun seekAndResetFadeFromLastConsumedSampleAndDiscardPendingTail() {
        assumeTrue(withJni)
        val p = SpatialBinauralAudioProcessor()
        fun block(level: Short) = direct(BLOCK * stereo.bytesPerFrame).apply {
            repeat(BLOCK * 2) { putShort(level) }
            flip()
        }
        p.use {
            p.configure(stereo)
            p.flush()
            for (reset in listOf(false, true)) {
                repeat(5) {
                    p.queueInput(block(30_000))
                    p.output.apply { position(limit()) }
                }
                p.queueInput(block(-30_000))
                val partial = p.output
                partial.position(20 * stereo.bytesPerFrame)
                var previous = partial.getShort(partial.position() - 4).toInt()
                assertTrue(abs(previous) > 3000)
                p.queueEndOfStream()
                assertFalse(p.isEnded)
                if (reset) {
                    p.reset()
                    p.configure(stereo)
                }
                p.flush()
                assertFalse(p.output.hasRemaining())
                repeat(3) {
                    p.queueInput(block(0))
                    val out = p.output
                    repeat(BLOCK) {
                        val sample = out.short.toInt()
                        out.short
                        assertTrue(abs(sample - previous) < 0.01 * 32768)
                        previous = sample
                    }
                }
                assertEquals(0, previous)
            }
        }
    }

    @Test fun speedChangeDrainsOnlyStagingThenSonicFinishesTheFinalStream() {
        assumeTrue(withJni)
        val p = SpatialBinauralAudioProcessor(ROUTE_B, 0.25f)
        val sonic = SonicAudioProcessor()
        val pipe = AudioProcessingPipeline(ImmutableList.of(p, sonic))
        try {
            pipe.configure(stereo)
            pipe.flush()
            p.setFinalStream(false)
            pipe.queueInput(direct(17 * stereo.bytesPerFrame))
            pipe.queueEndOfStream()
            val staged = pipe.output
            assertEquals(17 * stereo.bytesPerFrame, staged.remaining())
            staged.position(staged.limit())
            assertTrue(pipe.isEnded)
            for (speed in listOf(0.5f, 2f)) {
                sonic.setSpeed(speed)
                p.anchorNextInput(speed)
                pipe.flush()
                val input = direct(4_800 * stereo.bytesPerFrame)
                var bytes = 0
                while (input.hasRemaining()) {
                    pipe.queueInput(input)
                    val out = pipe.output
                    bytes += out.remaining()
                    out.position(out.limit())
                }
                p.setFinalStream(true)
                pipe.queueEndOfStream()
                repeat(1500) {
                    if (!pipe.isEnded) {
                        val out = pipe.output
                        bytes += out.remaining()
                        out.position(out.limit())
                    }
                }
                assertTrue(pipe.isEnded)
                assertEquals((4_800 + 76_927) / speed.toDouble(), bytes / 4.0, 500.0)
            }
        } finally {
            pipe.reset()
        }
    }
}
