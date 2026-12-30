@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpatialPlaybackTest {
    private val clip = PlayStreamInfo("test", 1L, 80, emptyList(),
        listOf(DashStream(80, "https://example.org/test.wav")), emptyList())

    // Replace only the network source. Keep the actual renderers, sink and listener.
    private fun localPlayer(real: ExoPlayer, pcm: ByteArray) = object : ExoPlayer by real {
        override fun setMediaSource(mediaSource: MediaSource, startPositionMs: Long) {
            val local = ProgressiveMediaSource.Factory { ByteArrayDataSource(pcm) }
                .createMediaSource(MediaItem.fromUri("memory:///test.wav"))
            real.setMediaSource(local, startPositionMs)
        }
    }

    private fun pumpUntil(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 8_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            main.idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
        assertTrue("playback timed out", done())
    }

    @Test fun warmDecoderCanBecomeReadyWithItsFirstBufferHeldUntilSelection() {
        val context = RuntimeEnvironment.getApplication()
        val factory = playerFactory(context)
        val pcm = wav(48_000, 2, 4_813)
        val players = mutableListOf<ExoPlayer>()
        var ended = 0
        val media = BiliMediaPlayerController(
            BiliCookieStore(emptyMap()) {},
            createPlayer = { localPlayer(factory(it), pcm).also(players::add) },
            allowWarmSwitch = true, x86Emulator = false, tablesReady = AcousticTables.prepare(context),
        ) { ended++ }
        val switch = CoroutineScope(Dispatchers.Main.immediate).async {
            media.load(clip, 80, switching = true)
        }
        try {
            pumpUntil { switch.isCompleted }
            runBlocking { switch.await() }
            assertEquals(2, players.size)
            assertEquals(Player.STATE_READY, players.last().playbackState)
            media.resume()
            pumpUntil { ended == 1 }
            assertEquals(Player.STATE_ENDED, players.last().playbackState)
        } finally {
            switch.cancel()
            media.release()
        }
    }

    @Test fun dryAndCinemaTailsReachEndedAndAllowTheNextClip() {
        assumeTrue(java.lang.Boolean.getBoolean("bilispace.testPicoJni"))
        for (wet in listOf(0f, 0.3f)) {
            playTwoClips(48_000, 2, wet, if (wet == 0f) 127 else 76_927)
        }
    }

    @Test fun monoAnd44100PlayThroughTheRealSink() {
        playTwoClips(44_100, 2, 0f, 0)
        playTwoClips(48_000, 1, 0f, 0)
        if (!java.lang.Boolean.getBoolean("bilispace.testPicoJni")) playTwoClips(48_000, 2, 0f, 0)
    }

    private fun playTwoClips(rate: Int, channels: Int, wet: Float, tailFrames: Int) {
        val context = RuntimeEnvironment.getApplication()
        val factory = playerFactory(context)
        val frames = 4_813
        val pcm = wav(rate, channels, frames)
        val written = AtomicInteger()
        val audible = AtomicInteger()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, bytes, _ ->
            written.addAndGet(bytes.size)
            if (bytes.any { it != 0.toByte() }) audible.incrementAndGet()
        }
        lateinit var player: ExoPlayer
        var ended = 0
        val settings = SpatialAudioSettings.current
        SpatialAudioSettings.current = SpatialAudioSettings(enabled = true, wet = wet)
        val media = BiliMediaPlayerController(
            BiliCookieStore(emptyMap()) {},
            createPlayer = { processor ->
                localPlayer(factory(processor), pcm).also { player = it }
            },
            allowWarmSwitch = false, x86Emulator = false, tablesReady = AcousticTables.prepare(context),
        ) { ended++ }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            for (index in 1..2) {
                runBlocking { media.load(clip, 80) }
                pumpUntil { ended >= index || player.playerError != null }
                assertNull(player.playerError)
                assertEquals(Player.STATE_ENDED, player.playbackState)
                assertEquals(index, ended)
                assertEquals((frames + tailFrames) * channels * 2 * index, written.get())
                assertTrue(audible.getAndSet(0) > 0)
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            media.release()
            SpatialAudioSettings.current = settings
        }
    }

    private fun wav(rate: Int, channels: Int, frames: Int): ByteArray {
        val frameBytes = channels * 2
        val bytes = frames * frameBytes
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            putInt(rate * frameBytes).putShort(frameBytes.toShort()).putShort(16)
            put("data".toByteArray()).putInt(bytes)
            repeat(frames * channels) { putShort(((it % 31 - 15) * 512).toShort()) }
        }.array()
    }
}
