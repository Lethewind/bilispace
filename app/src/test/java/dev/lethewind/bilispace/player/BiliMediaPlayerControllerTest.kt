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
        var duration = 90_000L
        var play = false
        var parameters = PlaybackParameters.DEFAULT
        var volume = 1f
        var surface: Surface? = null
        var prepares = 0
        var releases = 0
        var state = Player.STATE_READY
        var seekEntersBuffering = false
        var buffered = 0L
        var stops = 0
        var rejectOutput = false
        val urls = mutableListOf<String>()
        val seeks = mutableListOf<Long>()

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
                "stop" -> stops++
                "getCurrentPosition" -> position
                "getBufferedPosition" -> buffered.coerceAtLeast(position)
                "getDuration" -> duration
                "getPlaybackState" -> state
                "getPlayWhenReady", "isPlaying" -> play
                "setPlayWhenReady" -> play = args.single() as Boolean
                "play" -> play = true
                "pause" -> play = false
                "seekTo" -> {
                    val target = args.single() as Long
                    seeks += target
                    position = target
                    if (seekEntersBuffering) state = Player.STATE_BUFFERING
                }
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
                "getVideoSize" -> androidx.media3.common.VideoSize(1920, 1080)
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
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

    @Test fun warmSwitchWaitsForPostSeekReadyBeforeSwappingSurfaceAndReleasingOld() = runTest {
        load()
        val old = decoders.single()
        old.play = true
        old.position = 10_000L
        val next = Decoder().apply {
            state = Player.STATE_BUFFERING
            seekEntersBuffering = true
        }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        assertEquals(1, next.prepares)

        // Simulate slow initial buffering (~2s): old has advanced past target, forcing a live seek on next.
        kotlinx.coroutines.delay(50)
        old.position = 13_500L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)

        // After next.seekTo(13_500L), next enters STATE_BUFFERING; old MUST remain active and unreleased.
        assertEquals(listOf(13_500L), next.seeks)
        assertEquals(Player.STATE_BUFFERING, next.state)
        assertEquals(0, old.releases)
        assertNotNull(old.listener)

        // Once post-seek buffering completes (STATE_READY), warm switch commits cleanly.
        next.state = Player.STATE_READY
        switching.join()
        assertFalse(switching.isCancelled)
        assertEquals(1, old.releases)
        assertEquals(0, next.releases)
        assertNotNull(next.listener)
        assertEquals(13_500L, next.position)
        assertTrue(next.play)
    }

    @Test fun warmSwitchPostSeekTimeoutAbortsAndFallsBackToStandardPrepare() = runTest {
        load()
        val old = decoders.single()
        old.play = true
        old.position = 20_000L
        val next = Decoder().apply {
            state = Player.STATE_BUFFERING
            seekEntersBuffering = true
        }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        kotlinx.coroutines.delay(50)
        old.position = 24_000L
        next.state = Player.STATE_READY
        // Never leave STATE_BUFFERING after seekTo -> must time out, release next, keep old, and call prepare().
        switching.join()

        assertFalse(switching.isCancelled)
        assertEquals(listOf(24_000L), next.seeks)
        assertEquals(1, next.releases)
        assertEquals(0, old.releases)
        assertNotNull(old.listener)
        assertEquals(listOf(primary, "https://example.org/1080p-plus"), old.urls)
        assertEquals(2, old.prepares)
        assertEquals(24_000L, old.position)
        assertTrue(old.play)
    }

    @Test fun lowBufferBufferingDeadlockTriggersWatchdogRecoveryWithBackoffAndRetryLimit() = runTest {
        load(backup)
        val decoder = decoders.single()
        decoder.play = true
        decoder.position = 15_000L
        decoder.buffered = 15_500L // Only 500ms ahead (< 3000ms high-buffer threshold)
        decoder.state = Player.STATE_BUFFERING

        // Still inside running 13s low-buffer stall window -> no premature recovery.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(12_500))
        assertEquals(1, decoder.prepares)
        assertNull(media.playback.value.error)

        // Crossing 13s with zero position & zero buffer progress triggers attempt 1 (switch to backup mirror).
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_000))
        assertEquals(2, decoder.prepares)
        assertEquals(listOf(primary, backup), decoder.urls)
        assertNull(media.playback.value.error)

        // Attempt 2 uses backoff (18s): still no trigger at 16s.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16_000))
        assertEquals(2, decoder.prepares)

        // Crossing 18s backoff triggers attempt 2 (re-prepare same source without consuming decoder rebuild budget).
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3_000))
        assertEquals(3, decoder.prepares)
        assertEquals(0, decoder.stops)
        assertNull(media.playback.value.error)

        // Budget exhausted (maxLowBufferRecoveries = 2): after 15s more with zero progress, reports actionable error and stops looping.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(15_500))
        assertEquals(3, decoder.prepares)
        assertEquals("缓冲超时，请点击重试或切换清晰度", media.playback.value.error)

        // Further waiting never triggers an infinite retry loop.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30_000))
        assertEquals(3, decoder.prepares)
    }

    @Test fun lowBufferWatchdogResetsOnBufferGrowthPauseInteractionAndSeek() = runTest {
        load()
        val decoder = decoders.single()
        decoder.play = true
        decoder.position = 5_000L
        decoder.buffered = 5_500L
        decoder.state = Player.STATE_BUFFERING

        // Buffer advancing resets watchdog even though ahead < 3000ms.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000))
        decoder.buffered = 6_200L
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000))
        assertEquals(1, decoder.prepares)

        // Pause resets watchdog.
        media.pause()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20_000))
        assertEquals(1, decoder.prepares)
        media.resume()

        // User dragging/interacting resets watchdog.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000))
        media.setInteracting(true)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20_000))
        media.setInteracting(false)
        assertEquals(1, decoder.prepares)

        // Seeking resets watchdog.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000))
        media.seekTo(8_000L)
        decoder.buffered = 8_200L
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10_000))
        assertEquals(1, decoder.prepares)

        // Single-source deadlock after 14s triggers safe re-prepare on the current source.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(5_000))
        assertEquals(2, decoder.prepares)
        assertEquals(0, decoder.stops)
        assertNull(media.playback.value.error)
    }

    @Test fun warmSwitchCalibratesWhenOldAdvancesNormallyDuringPostSeekWait() = runTest {
        load()
        val old = decoders.single()
        old.play = true
        old.position = 10_000L
        val next = Decoder().apply {
            state = Player.STATE_BUFFERING
            seekEntersBuffering = true
        }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        kotlinx.coroutines.delay(50)
        old.position = 13_500L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)

        // First seek targets 13_500L, entering STATE_BUFFERING.
        assertEquals(listOf(13_500L), next.seeks)
        assertEquals(Player.STATE_BUFFERING, next.state)

        // While next buffers the seek, old continues normal playback forward by 1.5s.
        old.position = 15_000L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)

        // Drift (1500ms > 400ms) triggers 1 calibration seek with speed-adjusted lead (15_000 + 300).
        assertEquals(listOf(13_500L, 15_300L), next.seeks)
        assertEquals(Player.STATE_BUFFERING, next.state)
        assertEquals(0, old.releases)

        // Calibration completes while old is at 15_200L -> commits cleanly without rewinding to 13_500L.
        old.position = 15_200L
        next.state = Player.STATE_READY
        switching.join()

        assertFalse(switching.isCancelled)
        assertEquals(1, old.releases)
        assertEquals(0, next.releases)
        assertNotNull(next.listener)
        assertEquals(15_300L, next.position)
        assertTrue(next.position >= 15_000L)
        assertTrue(next.play)
    }

    @Test fun warmSwitchFallsBackWhenDriftRemainsExcessiveAfterCalibration() = runTest {
        load()
        val old = decoders.single()
        old.play = true
        old.position = 10_000L
        val next = Decoder().apply {
            state = Player.STATE_BUFFERING
            seekEntersBuffering = true
        }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        kotlinx.coroutines.delay(50)
        old.position = 13_500L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)
        assertEquals(listOf(13_500L), next.seeks)

        // First wait: old advances 1.5s -> triggers single calibration seek to 15_300L.
        old.position = 15_000L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)
        assertEquals(listOf(13_500L, 15_300L), next.seeks)

        // Second wait: old advances another 1.5s -> still > 400ms behind -> abort warm switch safely.
        old.position = 16_500L
        next.state = Player.STATE_READY
        switching.join()

        assertFalse(switching.isCancelled)
        assertEquals(listOf(13_500L, 15_300L), next.seeks)
        assertEquals(1, next.releases)
        assertEquals(0, old.releases)
        assertEquals(2, old.prepares)
        assertEquals(16_500L, old.position)
        assertTrue(old.play)
    }

    @Test fun warmSwitchAbortsAndPreservesLargeUserSeekDuringPostSeekWait() = runTest {
        load()
        val old = decoders.single()
        old.duration = 900_000L
        old.play = true
        old.position = 60_000L
        val next = Decoder().apply {
            duration = 900_000L
            state = Player.STATE_BUFFERING
            seekEntersBuffering = true
        }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        kotlinx.coroutines.delay(50)
        old.position = 63_000L
        next.state = Player.STATE_READY
        kotlinx.coroutines.delay(100)
        assertEquals(listOf(63_000L), next.seeks)
        assertEquals(Player.STATE_BUFFERING, next.state)

        // User scrubs from 63s to 600s while next is still seeking to 63s.
        media.seekTo(600_000L)
        next.state = Player.STATE_READY
        switching.join()

        // Must abort warm switch immediately and prepare at 600s, never swallowing the scrub back to 63s.
        assertFalse(switching.isCancelled)
        assertEquals(listOf(63_000L), next.seeks)
        assertEquals(1, next.releases)
        assertEquals(0, old.releases)
        assertEquals(2, old.prepares)
        assertEquals(600_000L, old.position)
        assertTrue(old.play)
    }

    @Test fun warmSwitchSlowSpeedCatchupUsesWallClockTimeoutWithoutPrematureSeek() = runTest {
        load()
        val old = decoders.single()
        old.play = true
        old.position = 10_000L
        media.setSpeed(0.5f)
        // At 0.5x, ahead = 750ms media time, which requires 1500ms wall clock to catch up.
        val next = Decoder().apply { state = Player.STATE_READY }
        createDecoder = { next }
        val highBitrate = PlayStreamInfo("video", 1L, 112, emptyList(),
            listOf(DashStream(112, "https://example.org/1080p-plus")), emptyList())

        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(highBitrate, 112, switching = true)
        }
        // Advance 15 steps x 100ms wall clock = 1500ms at 0.5x (+50ms media per step -> 10_750L).
        // Previously catchupTimeoutMs was 750 + 300 = 1050ms and timed out early before 1500ms.
        repeat(15) {
            kotlinx.coroutines.delay(100)
            old.position += 50L
        }
        switching.join()

        assertFalse(switching.isCancelled)
        assertTrue("Slow-speed catchup must complete without premature post-catchup seek", next.seeks.isEmpty())
        assertEquals(1, old.releases)
        assertEquals(0, next.releases)
        assertEquals(10_750L, next.position)
    }

    @Test fun lowBufferBudgetRestoresAfterStablePlaybackAndDoesNotConsumeDecoderRebuildBudget() = runTest {
        load(backup)
        val decoder = decoders.single()
        decoder.play = true
        decoder.position = 15_000L
        decoder.buffered = 15_500L
        decoder.state = Player.STATE_BUFFERING

        // Exhaust both low-buffer recovery attempts (attempt 1 switches mirror, attempt 2 re-prepares).
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(13_500))
        assertEquals(2, decoder.prepares)
        assertEquals(0, decoder.stops)

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(18_500))
        assertEquals(3, decoder.prepares)
        assertEquals(0, decoder.stops)
        assertNull(media.playback.value.error)

        // Simulate >= 10s of continuous healthy playback with advancing position -> resets low-buffer budget.
        decoder.state = Player.STATE_READY
        decoder.buffered = 40_000L
        repeat(11) {
            decoder.position += 1_000L
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_000))
        }

        // A third short low-buffer stall later in the video must recover cleanly instead of failing immediately.
        decoder.state = Player.STATE_BUFFERING
        decoder.buffered = decoder.position + 500L
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(13_500))
        assertEquals(4, decoder.prepares)
        assertEquals(0, decoder.stops)
        assertNull(media.playback.value.error)

        // Low-buffer stalls never consumed the decoder rebuild budget, so a flush failure can still rebuild.
        decoder.fail(ExoPlaybackException.createForUnexpected(flushFailure(),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK))
        assertEquals(2, decoders.size)
        assertNull(media.playback.value.error)
    }
}
