@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackResilienceTest {
    private class Decoder {
        var listener: Player.Listener? = null
        var position = 0L
        var buffered = 0L
        var play = false
        var state = Player.STATE_IDLE
        var error: PlaybackException? = null
        val starts = mutableListOf<Pair<String, Long>>()

        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)) { _, method, args ->
            when (method.name) {
                "addListener" -> listener = args.single() as Player.Listener
                "removeListener" -> listener = null
                "setMediaSource" -> {
                    starts += (args[0] as MediaSource).mediaItem.localConfiguration!!.uri.lastPathSegment!! to args[1] as Long
                    position = args[1] as Long
                }
                "prepare" -> { state = Player.STATE_READY; error = null }
                "stop" -> state = Player.STATE_IDLE
                "getCurrentPosition" -> position
                "getBufferedPosition" -> buffered.coerceAtLeast(position)
                "getDuration" -> 3_600_000L
                "getPlaybackState" -> state
                "getPlayWhenReady" -> play
                "isPlaying" -> play && state == Player.STATE_READY
                "setPlayWhenReady" -> play = args.single() as Boolean
                "play" -> play = true
                "pause" -> play = false
                "seekTo" -> position = args.single() as Long
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getVideoFormat", "getAudioFormat" -> null
                "getPlayerError" -> error
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "isCurrentMediaItemSeekable" -> true
                "clearMediaItems", "release", "setVideoTextureView", "clearVideoSurface" -> Unit
                else -> error("Unexpected operation ${method.name}")
            }
        } as ExoPlayer

        /** Like Media3: the player is idle and keeps its error until the next prepare. */
        fun fail(failure: PlaybackException) {
            state = Player.STATE_IDLE
            error = failure
            checkNotNull(listener).onPlayerError(failure)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val decoder = Decoder()
    private val media = BiliMediaPlayerController(BiliCookieStore(emptyMap()) {}, { decoder.player },
        allowWarmSwitch = false, x86Emulator = false) {}

    @After fun release() = media.release()

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun load(vararg qualities: Int, backups: List<String> = emptyList(), startMs: Long = 0L) = runBlocking {
        media.load(PlayStreamInfo("BV1", 1L, qualities.first(), emptyList(),
            qualities.map { DashStream(it, "https://example.org/$it", backups, codecId = 7) }, emptyList()),
            qualities.first(), startMs)
    }

    private fun http(code: Int) = PlaybackException("http", HttpDataSource.InvalidResponseCodeException(
        code, "HTTP $code", IOException(), emptyMap(), DataSpec.Builder().setUri("https://example.org/v").build(),
        ByteArray(0)), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)

    private val timeout = PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)

    @Test fun onlyTemporaryNetworkFailuresAreRetriedLater() {
        for (code in listOf(500, 502, 503, 599, 408, 429)) assertTrue("$code", http(code).isTransientNetworkFailure())
        for (code in listOf(403, 404, 410, 416)) assertFalse("$code", http(code).isTransientNetworkFailure())
        assertTrue(timeout.isTransientNetworkFailure())
        assertFalse(PlaybackException("io", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED).isTransientNetworkFailure())
    }

    @Test fun serverErrorsTryMirrorsThenBackOffThenFailWithoutLooping() {
        load(80, backups = listOf("https://example.org/backup"))
        decoder.position = 42_000
        decoder.fail(http(503))
        assertEquals("backup" to 42_000L, decoder.starts.last())
        for (delayMs in listOf(1_000L, 2_000L, 4_000L)) {
            val before = decoder.starts.size
            decoder.fail(http(503))
            // A duplicate report must not start a second timer.
            decoder.fail(http(503))
            assertNull(media.playback.value.error)
            assertTrue(media.playback.value.buffering)
            advance(delayMs - 1)
            assertEquals(before, decoder.starts.size)
            advance(1)
            assertEquals(before + 1, decoder.starts.size)
            assertEquals("80" to 42_000L, decoder.starts.last())
            decoder.fail(http(503))
            assertEquals("backup" to 42_000L, decoder.starts.last())
        }
        val spent = decoder.starts.size
        decoder.fail(http(503))
        assertNotNull(media.playback.value.error)
        assertFalse(media.playback.value.buffering)
        advance(60_000)
        assertEquals(spent, decoder.starts.size)
        assertTrue(media.retryFromCurrentPosition())
        assertEquals("80" to 42_000L, decoder.starts.last())
        assertEquals(RecoveryCounts(), media.diagnostics()!!.recovery)
    }

    @Test fun pauseSeekAndStopAreObeyedWhileWaitingToRetry() {
        load(80)
        decoder.position = 10_000
        decoder.fail(timeout)
        assertTrue(media.isActivelyPlaying())
        media.pause()
        assertFalse(media.isActivelyPlaying())
        media.seekTo(25_000)
        advance(1_000)
        assertEquals("80" to 25_000L, decoder.starts.last())
        assertFalse(decoder.play)

        decoder.fail(timeout)
        media.resume()
        advance(2_000)
        assertTrue(decoder.play)

        decoder.fail(timeout)
        val before = decoder.starts.size
        media.stop()
        advance(10_000)
        assertEquals(before, decoder.starts.size)
    }

    @Test fun retryUsesTheLastKnownPositionWhenTheFailedPlayerReportsZero() {
        load(80, startMs = 5_000)
        decoder.position = 0
        decoder.state = Player.STATE_BUFFERING
        decoder.fail(timeout)
        advance(1_000)
        assertEquals("80" to 5_000L, decoder.starts.last())
        decoder.position = 90_000
        advance(300)
        decoder.position = 0
        decoder.fail(timeout)
        advance(2_000)
        assertEquals("80" to 90_000L, decoder.starts.last())
        // Going back to the start on purpose is still honoured, and so is a new video.
        media.seekTo(0)
        decoder.fail(timeout)
        advance(4_000)
        assertEquals("80" to 0L, decoder.starts.last())
        decoder.position = 70_000
        advance(300)
        load(80)
        decoder.fail(timeout)
        advance(1_000)
        assertEquals("80" to 0L, decoder.starts.last())
    }

    @Test fun exhaustedNetworkRetriesStepDownTwoQualitiesAtTheSamePosition() {
        load(120, 80, 64, 32)
        assertEquals(120, media.playback.value.activeQuality)
        decoder.position = 33_000
        for (delayMs in listOf(1_000L, 2_000L, 4_000L)) {
            decoder.fail(timeout)
            advance(delayMs)
        }
        decoder.fail(timeout)
        assertEquals("80" to 33_000L, decoder.starts.last())
        assertEquals(80, media.playback.value.activeQuality)
        decoder.fail(timeout)
        assertEquals("64" to 33_000L, decoder.starts.last())
        decoder.fail(timeout)
        assertEquals("64", decoder.starts.last().first)
        assertNotNull(media.playback.value.error)
        assertEquals(2, media.diagnostics()!!.recovery.qualityDrops)
    }

    @Test fun decoderFailureWithNoOtherCodecStepsDownInsteadOfStopping() {
        load(80, 64)
        decoder.position = 7_000
        decoder.fail(PlaybackException("codec", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertEquals("64" to 7_000L, decoder.starts.last())
        assertNull(media.playback.value.error)
    }

    @Test fun exhaustedLowBufferRecoveryStepsDownBeforeReportingAnError() {
        load(80, 64)
        decoder.position = 15_000
        fun starve(ms: Long) {
            decoder.state = Player.STATE_BUFFERING
            decoder.buffered = 15_500
            advance(ms)
        }
        starve(14_500)
        starve(18_500)
        assertEquals(listOf("80", "80", "80"), decoder.starts.map { it.first })
        starve(15_500)
        assertEquals("64" to 15_000L, decoder.starts.last())
        assertNull(media.playback.value.error)
        starve(15_500)
        assertEquals("缓冲超时，请点击重试或切换清晰度", media.playback.value.error)
    }

    @Test fun aMinuteOfRealProgressRestoresTheErrorBudgetButStandingStillDoesNot() {
        load(80)
        decoder.position = 1_000
        decoder.fail(timeout)
        advance(1_000)
        advance(90_000)
        assertEquals(1, media.diagnostics()!!.recovery.networkRetries)
        repeat(29) { decoder.position += 1_000; advance(1_000) }
        assertEquals(1, media.diagnostics()!!.recovery.networkRetries)
        repeat(4) { decoder.position += 1_000; advance(1_000) }
        assertEquals(0, media.diagnostics()!!.recovery.networkRetries)
        assertEquals("the total stays visible", 1, media.diagnostics()!!.recovery.total)

        decoder.fail(timeout)
        advance(1_000)
        media.pause()
        advance(120_000)
        assertEquals(1, media.diagnostics()!!.recovery.networkRetries)
    }

    @Test fun planOffersTheNextLowerQualityOnly() {
        val builder = StreamSourceBuilder(BiliCookieStore(emptyMap()) {})
        fun lower(qn: Int) = builder.buildPlan(PlayStreamInfo("BV1", 1L, 120, emptyList(),
            listOf(32, 120, 80).map { DashStream(it, "https://example.org/$it") } + DashStream(64, " "), emptyList()),
            qn, 0L, false, true, false, false, AvcFallbacks()).lowerQuality
        assertEquals(80, lower(120))
        assertEquals("64 has no address", 32, lower(80))
        assertNull(lower(32))
    }

    @Test fun decoderNamesFollowEachPlayerAndSurviveALateReleaseOfTheOldCodec() {
        val names = DecoderNames()
        val event = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)
        val other = Decoder().player
        val listener = names.listener(decoder.player)
        names.listener(other).onVideoDecoderInitialized(event, "other", 0, 0)
        listener.onVideoDecoderInitialized(event, "c2.avc", 0, 0)
        listener.onVideoDecoderInitialized(event, "c2.hevc", 0, 0)
        listener.onVideoDecoderReleased(event, "c2.avc")
        listener.onAudioDecoderInitialized(event, "c2.aac", 0, 0)
        assertEquals("c2.hevc", names.video(decoder.player))
        assertEquals("c2.aac", names.audio(decoder.player))
        assertEquals("other", names.video(other))
        listener.onPlayerReleased(event)
        assertEquals("", names.video(decoder.player))
    }

    @Test fun snapshotNamesTheActualFormatsRouteAndBudgetsOnOneLine() {
        load(80)
        media.danmakuMode = DanmakuRenderMode.CINEMA_ARC
        decoder.position = 2_000
        decoder.buffered = 9_000
        val live = media.diagnostics()!!
        assertEquals(80, live.quality)
        assertEquals(AudioPath.DRY, live.audioPath)
        assertEquals(7_000L, live.bufferAheadMs)
        val text = live.copy(videoDecoder = "c2.avc", audioPath = AudioPath.BINAURAL).summary()
        for (part in listOf("qn=80", "video=H.264", "decoder=c2.avc", "audioDecoder=-", "audioPath=BINAURAL",
            "danmaku=CINEMA_ARC", "aheadMs=7000", "recoveries=0", "rebuilt=false")) {
            assertTrue("$part in $text", part in text.split(' '))
        }
        assertFalse(text.contains("example.org"))
        media.release()
        assertNull(media.diagnostics())
    }

    @Test fun audioPathReportsTheSwitchAndTheNativeEngineSeparately() {
        val processor = SpatialBinauralAudioProcessor()
        try {
            assertEquals(AudioPath.BINAURAL_UNAVAILABLE, processor.audioPath())
            processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            processor.flush()
            assertEquals(AudioPath.BINAURAL, processor.audioPath())
            processor.setEnabled(false)
            assertEquals(AudioPath.DRY, processor.audioPath())
        } finally {
            processor.close()
        }
        assertFalse("spatial sound stays off by default", SpatialAudioSettings().enabled)
    }
}
