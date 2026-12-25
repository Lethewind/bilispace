@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EmulatorAudioSinkTest {
    private var position = AudioSink.CURRENT_POSITION_NOT_SET
    private var parameters = PlaybackParameters.DEFAULT
    private val accepted = mutableListOf<Long>()
    private val sink = EmulatorAudioSink(Proxy.newProxyInstance(
        AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java),
    ) { _, method, args ->
        when (method.name) {
            "handleBuffer" -> accepted.add(args[1] as Long)
            "getCurrentPositionUs" -> position
            "setPlaybackParameters" -> { parameters = args[0] as PlaybackParameters; Unit }
            "getPlaybackParameters" -> parameters
            "play", "pause", "reset", "flush", "handleDiscontinuity" -> Unit
            else -> error(method.name)
        }
    } as AudioSink)

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun write(us: Long) = sink.handleBuffer(ByteBuffer.allocate(4), us, 1)

    @Test fun boundsFastMixerWithoutAdvancingASlowOneOrDroppingBuffers() {
        assertTrue(write(0))
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
        sink.play()
        advance(10_000)
        position = 20_000_000
        assertEquals(10_000_000L, sink.getCurrentPositionUs(false))
        assertFalse(write(10_500_000))
        assertEquals(listOf(0L), accepted)
        advance(200)
        assertTrue(write(10_500_000))
        assertEquals(listOf(0L, 10_500_000L), accepted)
        position = 10_100_000
        assertEquals(position, sink.getCurrentPositionUs(false))
    }

    @Test fun followsSeekPauseAndSpeedAndReanchorsAfterDiscontinuity() {
        position = 99_000_000
        sink.play()
        assertTrue(write(0))
        advance(500)
        sink.flush()
        assertTrue(write(32_000_000))
        advance(500)
        sink.pause()
        advance(3_000)
        assertEquals(32_500_000L, sink.getCurrentPositionUs(false))
        sink.setPlaybackParameters(PlaybackParameters(2f))
        sink.play()
        advance(1_000)
        assertEquals(34_500_000L, sink.getCurrentPositionUs(false))
        assertTrue(write(35_000_000))
        sink.handleDiscontinuity()
        assertTrue(write(60_000_000))
        assertEquals(60_000_000L, sink.getCurrentPositionUs(false))
        sink.reset()
        assertTrue(write(0))
        assertEquals(0L, sink.getCurrentPositionUs(false))
    }
}
