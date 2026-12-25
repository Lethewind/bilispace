@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BiliMediaPlayerControllerTest {
    private class Decoder {
        var listener: Player.Listener? = null
        var position = 0L
        var play = false
        var parameters = PlaybackParameters.DEFAULT
        var volume = 1f
        var surface: Surface? = null
        var prepares = 0
        var releases = 0
        var state = Player.STATE_READY
        var rejectOutput = false
        val urls = mutableListOf<String>()

        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)) { _, method, args ->
            check(releases == 0) { "Call after release: ${method.name}" }
            when (method.name) {
                "addListener" -> listener = args.single() as Player.Listener
                "removeListener" -> listener = null
                "setMediaSource" -> {
                    urls += (args[0] as MediaSource).mediaItem.localConfiguration!!.uri.toString()
                    position = args[1] as Long
                }
                "prepare" -> prepares++
                "getCurrentPosition", "getBufferedPosition" -> position
                "getDuration" -> 90_000L
                "getPlaybackState" -> state
                "getPlayWhenReady", "isPlaying" -> play
                "setPlayWhenReady" -> play = args.single() as Boolean
                "pause" -> play = false
                "getPlaybackParameters" -> parameters
                "setPlaybackParameters" -> parameters = args.single() as PlaybackParameters
                "setPlaybackSpeed" -> parameters = PlaybackParameters(args.single() as Float)
                "setVolume" -> volume = args.single() as Float
                "setVideoSurface" -> surface = args.single() as Surface
                "clearVideoSurface" -> surface = null
                "setVideoTextureView" -> {
                    check(!rejectOutput)
                    surface = null
                }
                "getVideoFormat", "getAudioFormat", "getPlayerError" -> null
                "isCurrentMediaItemSeekable" -> true
                "release" -> releases++
                else -> error("Unexpected operation ${method.name}")
            }
        } as ExoPlayer

        fun fail(error: PlaybackException) {
            checkNotNull(listener).onPlayerError(error)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val primary = "https://example.org/main"
    private val backup = "https://example.org/backup"
    private val decoders = mutableListOf<Decoder>()
    private var createDecoder = { Decoder() }
    private val media = BiliMediaPlayerController(BiliCookieStore(emptyMap()) {}, {
        createDecoder().also(decoders::add).player
    }, allowWarmSwitch = true, x86Emulator = false) {}

    private fun load(vararg backups: String) = runBlocking {
        media.load(PlayStreamInfo("video", 1L, 80, emptyList(),
            listOf(DashStream(80, primary, backups.toList())), emptyList()), 80)
    }

    @After fun release() = media.release()

    private fun flushFailure() = IllegalStateException().apply {
        stackTrace = arrayOf(
            StackTraceElement("android.media.MediaCodec", "flush", "MediaCodec.java", 2350),
            StackTraceElement("androidx.media3.exoplayer.video.MediaCodecVideoRenderer",
                "onPositionReset", "MediaCodecVideoRenderer.java", 814),
        )
    }

    @Test fun flushRebuildsAtLivePositionWithSameOutputAndKeepsBackupForNetworkFailure() {
        load(backup)
        val old = decoders.single()
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            media.attachSurface(surface)
            media.setSpeed(1.75f)
            media.setMuted(true)
            old.position = 34_567L
            val error = ExoPlaybackException.createForUnexpected(flushFailure(),
                PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
            repeat(2) { checkNotNull(old.listener).onPlayerError(error) }
            assertEquals(1, decoders.size)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(2, decoders.size)
            assertEquals(1, old.releases)
            assertNull(old.listener)
            assertNull(old.surface)
            assertEquals(listOf(primary), old.urls)
            val next = decoders.last()
            assertEquals(listOf(primary), next.urls)
            assertEquals(1, next.prepares)
            assertEquals(34_567L, media.playback.value.positionMs)
            assertTrue(media.playback.value.playing)
            assertEquals(1.75f, next.parameters.speed, 0f)
            assertEquals(0f, next.volume, 0f)
            assertSame(surface, next.surface)
            assertNull(media.playback.value.error)

            next.fail(PlaybackException("network", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            assertEquals(listOf(primary, backup), next.urls)
            assertNull(media.playback.value.error)
        } finally {
            media.detachSurface(surface)
            surface.release()
            texture.release()
        }
    }

    @Test fun exhaustedBudgetReportsFailureUntilManualRetryRestoresPlaybackAndBudget() {
        load()
        media.pause()
        @Suppress("DEPRECATION") // Exercise the single-argument factory's UNSPECIFIED error code.
        val error = ExoPlaybackException.createForUnexpected(flushFailure())
        decoders.single().position = 18_500L
        decoders.single().fail(error)
        assertEquals(2, decoders.size)
        val next = decoders.last()
        assertFalse(next.play)
        assertEquals(18_500L, next.position)
        assertNull(media.playback.value.error)
        repeat(2) { next.fail(error) }
        assertEquals(2, decoders.size)
        assertEquals(1, next.prepares)
        assertEquals("播放失败 (${error.errorCodeName})", media.playback.value.error)

        next.position = 19_000L
        assertTrue(media.retryFromCurrentPosition())
        assertEquals(2, next.prepares)
        assertEquals(19_000L, next.position)
        assertTrue(next.play)
        assertNull(media.playback.value.error)
        next.fail(error)
        assertEquals(3, decoders.size)
        assertEquals(19_000L, decoders.last().position)
        assertTrue(decoders.last().play)
        assertNull(media.playback.value.error)
    }

    @Test fun unrelatedIllegalStateUsesNormalFallbackWithoutRebuilding() {
        load(backup)
        val old = decoders.single()
        val error = ExoPlaybackException.createForUnexpected(IllegalStateException("MediaCodec.flush"),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
        old.fail(error)
        assertEquals(listOf(primary, backup), old.urls)
        old.fail(error)
        assertEquals(1, decoders.size)
        assertEquals("播放失败 (${error.errorCodeName})", media.playback.value.error)
    }

    @Test fun nestedFlushOnDecodingFailureRebuildsOnCurrentMirror() {
        load(backup)
        val old = decoders.single()
        old.fail(PlaybackException("network", flushFailure(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals(listOf(primary, backup), old.urls)
        old.fail(PlaybackException("video", RuntimeException(flushFailure()),
            PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals(2, decoders.size)
        assertEquals(listOf(backup), decoders.last().urls)
        assertNull(media.playback.value.error)
    }

    @Test fun failedOutputBindingReleasesCandidateAndLeavesManualRetryAvailable() {
        load(backup)
        val old = decoders.single()
        old.position = 12_000L
        createDecoder = { Decoder().apply { rejectOutput = true } }
        val error = ExoPlaybackException.createForUnexpected(flushFailure(),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
        repeat(2) { checkNotNull(old.listener).onPlayerError(error) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, decoders.last().releases)
        assertEquals(0, old.releases)
        assertNotNull(old.listener)
        assertEquals(listOf(primary), old.urls)
        assertNotNull(media.playback.value.error)
        assertTrue(media.retryFromCurrentPosition())
        assertEquals(12_000L, old.position)
        assertEquals(2, old.prepares)
        assertNull(media.playback.value.error)
    }

    @Test fun flushDuringWarmSwitchDiscardsPendingPlayerAndLoadsRequestedQuality() = runTest {
        load()
        val old = decoders.single()
        old.position = 8_000L
        val pending = Decoder().apply { state = Player.STATE_BUFFERING }
        createDecoder = { pending }
        val hd = PlayStreamInfo("video", 1L, 120, emptyList(),
            listOf(DashStream(120, "https://example.org/hd")), emptyList())
        val loading = launch(start = CoroutineStart.UNDISPATCHED) { media.load(hd, 120, switching = true) }
        assertEquals(1, pending.prepares)
        createDecoder = { Decoder() }
        old.fail(ExoPlaybackException.createForUnexpected(flushFailure(),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK))
        loading.join()
        assertFalse(loading.isCancelled)
        assertEquals(1, old.releases)
        assertEquals(1, pending.releases)
        assertEquals(listOf(primary, "https://example.org/hd"), decoders.last().urls)
        assertEquals(8_000L, decoders.last().position)
        assertNull(media.playback.value.error)
    }
}
