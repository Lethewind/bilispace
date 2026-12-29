@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace

import android.app.Application
import android.graphics.SurfaceTexture
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.View.MeasureSpec
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import dev.lethewind.bilispace.cinema.*
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.model.PlaybackStats
import dev.lethewind.bilispace.model.VideoAspectMode
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.PlaybackLoopMode
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.player.CinemaView
import dev.lethewind.bilispace.player.StreamKey
import dev.lethewind.bilispace.player.playbackFormats
import dev.lethewind.bilispace.state.BiliSpaceController
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaPlayerHandoffTest {
    private class Decoder {
        var state = Player.STATE_READY
        var failure: ExoPlaybackException? = null
        val starts = mutableListOf<Long>()
        var play = true
        var reportPlaying = false
        var position = 125L
        var buffered = 125L
        var suppressed = false
        var stops = 0
        var duration = 9000L
        var seekable = false
        var video: Format? = null
        var audio: Format? = null
        var size = VideoSize(7680, 2160)
        var pauses = 0
        var plays = 0
        val seeks = mutableListOf<Long>()
        var releases = 0
        var prepares = 0
        var binds = 0
        var rejectBinding = false
        var listener: Player.Listener? = null
        var analytics: AnalyticsListener? = null
        var target: Surface? = null
        var rateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS

        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
            check(releases == 0) { "Call after release: ${method.name}" }
            when (method.name) {
                "getVideoChangeFrameRateStrategy" -> rateStrategy
                "setVideoChangeFrameRateStrategy" -> rateStrategy = args.single() as Int
                "addAnalyticsListener" -> { analytics = args.single() as AnalyticsListener; Unit }
                "removeAnalyticsListener" -> { if (analytics === args.single()) analytics = null; Unit }
                "addListener" -> { listener = args.single() as Player.Listener; Unit }
                "removeListener" -> { listener = null; Unit }
                "getCurrentPosition" -> position
                "getBufferedPosition" -> buffered
                "getPlaybackSuppressionReason" -> if (suppressed) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    else Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getDuration" -> duration
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getPlaybackState" -> state
                "getVideoSize" -> size
                "getPlayerError" -> failure
                "getVideoFormat" -> video
                "getAudioFormat" -> audio
                "getPlayWhenReady" -> play
                "setPlayWhenReady" -> { play = args.single() as Boolean; Unit }
                "isPlaying" -> reportPlaying && play && state == Player.STATE_READY
                "isCurrentMediaItemSeekable" -> seekable
                "setPlaybackSpeed" -> Unit
                "seekTo" -> {
                    seeks.add(args.single() as Long)
                    state = Player.STATE_READY
                    Unit
                }
                "prepare" -> prepares++
                "pause" -> { pauses++; play = false; Unit }
                "play" -> { plays++; play = true; Unit }
                "setVideoSurface" -> {
                    target = args.single() as Surface
                    if (rejectBinding) {
                        rejectBinding = false
                        error("Surface binding failed")
                    }
                }
                "setVideoTextureView" -> {
                    target = null
                    binds++
                    check(!rejectBinding)
                }
                "release" -> releases++
                "setMediaSource" -> starts.add(args[1] as Long)
                "stop" -> stops++
                "setPlaybackParameters", "clearVideoSurface", "clearMediaItems" -> Unit
                else -> error("Unexpected operation ${method.name}")
            }
        } as ExoPlayer
    }

    private val info = PlayStreamInfo("video", 1L, 80, emptyList(),
        listOf(DashStream(80, "https://example.org/main", listOf("https://example.org/backup"))), emptyList())
    private val cookies = BiliCookieStore(emptyMap()) {}

    private fun withPlayback(test: (BiliSpaceController, Decoder) -> Unit) {
        val decoder = Decoder().apply { reportPlaying = true }
        // An early failure could overtake openVideo on a busy machine and leave a load error in the state.
        val finished = java.util.concurrent.CountDownLatch(1)
        val offline = OkHttpClient.Builder().addInterceptor {
            finished.await()
            throw IOException("offline")
        }.build()
        val controller = BiliSpaceController(RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended -> BiliMediaPlayerController(store, { decoder.player }, false, ended) },
        ) { BiliApiClient(it, offline) }
        try {
            controller.openVideo(VideoCard("BVtest", title = "clip", coverUrl = "", authorName = ""))
            assertTrue(controller.state.value.player.isPlaying)
            test(controller, decoder)
        } finally {
            finished.countDown()
            controller.closePlayer()
        }
    }

    @Test fun eventsPreferDecoderFormatsAndRetryUsesTheCurrentTrackThroughMp4() = withPlayback { c, decoder ->
        val media = checkNotNull(c.media)
        val hevc = DashStream(80, "https://example.org/hevc", codecs = "hvc1.1", width = 1920, height = 1080,
            frameRate = "30000/1001", bandwidth = 8_000_000)
        val avc = hevc.copy(baseUrl = "https://example.org/avc", codecs = "avc1.6", frameRate = "30")
        val audio = DashStream(30251, "https://example.org/audio")
        runBlocking {
            media.load(info.copy(videoStreams = listOf(hevc, avc), audioStreams = listOf(audio),
                fallbackMp4Url = "https://example.org/clip.mp4"), 80)
        }
        fun stats() = c.state.value.player.playbackStats
        val initial = PlaybackStats("1920×1080", "30fps", "H.264", "8.0 Mbps", "Hi-Res FLAC", "DASH")
        assertEquals(initial, stats())
        decoder.video = Format.Builder().setWidth(3840).setHeight(2160).setFrameRate(60f)
            .setAverageBitrate(12_400_000).setCodecs("av01.0.08M.08").build()
        decoder.audio = Format.Builder().setSampleMimeType("audio/mp4a-latm").build()
        val listener = checkNotNull(decoder.listener)
        listener.onEvents(decoder.player, Player.Events(FlagSet.Builder().build()))
        assertEquals(PlaybackStats("3840×2160", "60fps", "AV1", "12.4 Mbps", "AAC", "DASH"), stats())
        decoder.video = null
        decoder.audio = null
        fun retry() {
            listener.onPlayerError(PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            shadowOf(Looper.getMainLooper()).idle()
        }
        retry()
        assertEquals(initial.copy(videoCodec = "HEVC", fps = "29.97fps"), stats())
        retry()
        assertEquals(PlaybackStats(streamType = "MP4"), stats())
        media.stop()
        assertEquals(PlaybackStats(), stats())
    }

    @Test fun formatAliasesFractionalRateAndIncompleteDecoderMetadata() {
        val video = Format.Builder().setSampleMimeType("video/avc").setFrameRate(29.97003f).build()
        val stream = DashStream(80, "video", width = 1280, height = 720, bandwidth = 3_300_000)
        assertEquals(PlaybackStats("1280×720", "29.97fps", "H.264", "3.3 Mbps", "Dolby", "DASH"),
            playbackFormats(video, null, stream, DashStream(30250, "audio")))
        for ((codec, expected) in mapOf("HEV1.1" to "HEVC", "hevc" to "HEVC", "av1" to "AV1", "vp09.2" to "VP9")) {
            assertEquals(expected, playbackFormats(null, null, stream.copy(codecs = codec), null).videoCodec)
        }
        for ((codec, expected) in mapOf("ec-3" to "Dolby", "ac-3" to "Dolby", "fLaC" to "Hi-Res FLAC",
            "mp4a.40.2" to "AAC", "aac" to "AAC")) {
            assertEquals(expected, playbackFormats(null, Format.Builder().setCodecs(codec).build(), null, null).audioCodec)
        }
        assertEquals("", playbackFormats(null, null, stream.copy(frameRate = "60/0"), null).fps)
    }

    @Test fun aspectCycleMeasuresRealTextureAndSurvivesSizeChangesAndRebind() = withPlayback { c, decoder ->
        val engine = checkNotNull(c.media)
        var view = CinemaView(RuntimeEnvironment.getApplication())
        decoder.size = VideoSize(1200, 900)
        engine.attach(view)
        fun verify(mode: VideoAspectMode, resize: Int, width: Int, height: Int) {
            assertEquals(mode, c.state.value.settings.videoAspectMode)
            assertEquals(mode, c.state.value.player.videoAspectMode)
            assertEquals(resize, (view.texture.parent as AspectRatioFrameLayout).resizeMode)
            view.measure(MeasureSpec.makeMeasureSpec(1680, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY))
            assertEquals(width, view.texture.measuredWidth)
            assertEquals(height, view.texture.measuredHeight)
        }
        verify(VideoAspectMode.FIT, AspectRatioFrameLayout.RESIZE_MODE_FIT, 1440, 1080)
        c.windowActions.cycleVideoAspectMode()
        verify(VideoAspectMode.FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, 1680, 1260)
        c.cycleVideoAspectMode()
        verify(VideoAspectMode.RATIO_16_9, AspectRatioFrameLayout.RESIZE_MODE_FILL, 1680, 945)
        c.cycleVideoAspectMode()
        assertEquals("画面比例：21:9", c.state.value.player.toastMessage)
        decoder.size = VideoSize(900, 900)
        checkNotNull(decoder.listener).onVideoSizeChanged(decoder.size)
        verify(VideoAspectMode.RATIO_21_9, AspectRatioFrameLayout.RESIZE_MODE_FILL, 1680, 720)
        view = CinemaView(RuntimeEnvironment.getApplication())
        engine.attach(view)
        verify(VideoAspectMode.RATIO_21_9, AspectRatioFrameLayout.RESIZE_MODE_FILL, 1680, 720)
        c.cycleVideoAspectMode()
        verify(VideoAspectMode.FIT, AspectRatioFrameLayout.RESIZE_MODE_FIT, 1080, 1080)
    }

    @Test fun jumpClampsSeekAndFormatsTheActualTarget() = withPlayback { c, decoder ->
        c.jumpToTimestamp(500)
        assertTrue(decoder.seeks.isEmpty())
        decoder.seekable = true
        checkNotNull(decoder.listener).onEvents(decoder.player, Player.Events(FlagSet.Builder().build()))
        c.windowActions.jumpToTimestamp(-300)
        assertEquals("已空降至 00:00", c.state.value.player.toastMessage)
        c.jumpToTimestamp(12345)
        assertEquals("已空降至 00:09", c.state.value.player.toastMessage)
        decoder.duration = 0L
        checkNotNull(decoder.listener).onEvents(decoder.player, Player.Events(FlagSet.Builder().build()))
        c.jumpToTimestamp(3_723_999)
        assertEquals("当前视频暂时无法定位", c.state.value.player.toastMessage)
        assertEquals(listOf(0L, 9000L), decoder.seeks)
    }

    @Test fun manualPauseTenMsBeforeStopNeverPlaysFromStaleSnapshot() = withPlayback { controller, decoder ->
        controller.togglePlayPause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        assertTrue(controller.state.value.player.isPlaying)
        controller.onStop()
        assertFalse(decoder.play)
        controller.onStart()
        assertEquals(1, decoder.pauses)
        assertEquals(0, decoder.plays)
    }

    @Test fun immediateForegroundResumesAutomaticPauseExactlyOnce() = withPlayback { controller, decoder ->
        controller.onStop()
        controller.onStop()
        assertFalse(decoder.play)
        assertTrue(controller.state.value.player.isPlaying)
        controller.onStart()
        controller.onStart()
        assertTrue(decoder.play)
        assertEquals(1, decoder.pauses)
        assertEquals(1, decoder.plays)
    }

    @Test fun endedNeverSeeksOrRestartsEvenIfEndArrivesWhilePaused() = withPlayback { controller, decoder ->
        decoder.state = Player.STATE_ENDED
        controller.onStop()
        controller.onStart()
        assertEquals(0, decoder.pauses)
        decoder.state = Player.STATE_BUFFERING
        controller.onStop()
        assertEquals(1, decoder.pauses)
        decoder.state = Player.STATE_ENDED
        controller.onStart()
        assertEquals(0, decoder.plays)
        assertTrue(decoder.seeks.isEmpty())
    }

    @Test fun singleLoopSeeksToZeroAndResumesDecoderOnlyOnce() = withPlayback { c, decoder ->
        c.setPlaybackLoopMode(PlaybackLoopMode.SINGLE_LOOP)
        runBlocking { checkNotNull(c.media).load(info, 80) }
        decoder.play = false
        decoder.state = Player.STATE_ENDED
        repeat(2) { checkNotNull(decoder.listener).onPlaybackStateChanged(decoder.state) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0L), decoder.seeks)
        assertEquals(1, decoder.plays)
        assertTrue(decoder.play)
    }

    @Test fun timerPausesLiveDecoderAndPreventsBackgroundResume() {
        for (background in listOf(false, true)) withPlayback { c, decoder ->
            c.setSleepTimer(SleepTimerOption.MIN_15)
            if (background) c.onStop()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(15))
            shadowOf(Looper.getMainLooper()).idle()
            if (background) c.onStart()
            assertEquals(SleepTimerOption.OFF, c.state.value.player.sleepTimerOption)
            assertFalse(decoder.play)
            assertEquals(1, decoder.pauses)
            assertEquals(0, decoder.plays)
        }
    }

    @Test fun loadThatStartsBufferingInBackgroundPausesBeforeFirstFrame() = withPlayback { controller, decoder ->
        decoder.state = Player.STATE_IDLE
        controller.onStop()
        assertEquals(0, decoder.pauses)
        decoder.state = Player.STATE_BUFFERING
        checkNotNull(decoder.listener).onEvents(decoder.player, Player.Events(FlagSet.Builder().build()))
        assertFalse(decoder.play)
        assertEquals(1, decoder.pauses)
        controller.onStart()
        assertTrue(decoder.play)
        assertEquals(1, decoder.plays)
    }

    @Test fun idleAndClosedPlayersCannotResume() = withPlayback { controller, decoder ->
        val media = checkNotNull(controller.media)
        controller.onStop()
        decoder.state = Player.STATE_IDLE
        controller.onStart()
        assertFalse(decoder.play)
        decoder.play = true
        assertFalse(media.isActivelyPlaying())
        decoder.state = Player.STATE_READY
        controller.onStop()
        controller.closePlayer()
        controller.onStart()
        media.pause()
        media.resume()
        assertFalse(media.isActivelyPlaying())
        assertEquals(0, decoder.plays)
    }

    @Test fun successfulSwapReleasesOldAndRetainsOriginalVideoSize() = runTest {
        val old = Decoder()
        val next = Decoder()
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        try {
            media.load(info, 80, switching = true)
            assertEquals(1, old.releases)
            assertEquals(0, next.releases)
            assertTrue(next.play)
            assertNotNull(next.listener)
            assertEquals(7680, media.videoSize.value.width)
        } finally {
            media.release()
            media.release()
        }
        assertEquals(1, next.releases)
    }

    @Test fun oldDecoderFrameCannotConfirmNewDecoderUsingTheSameStageSurface() = runTest {
        val old = Decoder().apply { reportPlaying = true }
        val next = Decoder().apply { reportPlaying = true }
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        val texture = SurfaceTexture(0)
        val target = Surface(texture)
        val event = AnalyticsListener.EventTime(
            0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0,
        )
        try {
            media.attachSurface(target)
            val staleListener = checkNotNull(old.analytics)
            val generation = media.cinemaVideo(target).generation
            media.load(info, 80, switching = true)
            assertSame(target, next.target)
            assertNull(old.analytics)
            assertNotEquals(generation, media.cinemaVideo(target).generation)
            staleListener.onRenderedFirstFrame(event, target, SystemClock.elapsedRealtime())
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, media.cinemaVideo(target).status)
            checkNotNull(next.analytics).onRenderedFirstFrame(event, target, SystemClock.elapsedRealtime())
            assertEquals(CinemaVideoStatus.VideoReady, media.cinemaVideo(target).status)
        } finally {
            media.release()
            target.release()
            texture.release()
        }
    }

    @Test fun rejectedBindingReleasesCandidateAndRestoresOldDecoder() = runTest {
        val old = Decoder()
        val next = Decoder().apply { rejectBinding = true }
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        try {
            media.load(info, 80, switching = true)
            assertEquals(1, next.releases)
            assertEquals(0, old.releases)
            assertEquals(1, old.binds)
            assertEquals(1, old.prepares)
            assertTrue(old.play)
            assertNotNull(old.listener)
        } finally {
            media.release()
        }
        assertEquals(1, old.releases)
    }

    @Test fun failedStageBindingRestoresPreviousTargetAndIgnoresStaleDetach() {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        val texture = SurfaceTexture(0)
        val first = Surface(texture)
        val replacement = Surface(texture)
        try {
            media.attachSurface(first)
            decoder.rejectBinding = true
            assertThrows(IllegalStateException::class.java) { media.attachSurface(replacement) }
            decoder.rejectBinding = false
            media.detachSurface(replacement)
            assertSame(first, decoder.target)
            media.detachSurface(first)
            media.detachSurface(first)
            assertNull(decoder.target)
            assertEquals(1, decoder.binds)
        } finally {
            media.release()
            first.release()
            replacement.release()
            texture.release()
        }
    }

    @Test fun releaseWhileBufferingCancelsLoadAndDiscardsCandidate() = runTest {
        val old = Decoder()
        val next = Decoder().apply { state = Player.STATE_BUFFERING }
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        val loading = launch(start = CoroutineStart.UNDISPATCHED) { media.load(info, 80, switching = true) }
        assertEquals(1, next.prepares)
        media.release()
        loading.join()
        assertTrue(loading.isCancelled)
        assertTrue(runCatching { media.load(info, 80, switching = true) }.exceptionOrNull() is CancellationException)
        assertEquals(1, old.releases)
        assertEquals(1, next.releases)
        assertEquals(0, old.prepares)
    }

    private fun codecs(qn: Int = 80) = info.copy(currentQn = qn, videoStreams = listOf(
        info.videoStreams.single().copy(id = qn, codecs = "hev1.1"),
        DashStream(qn, "https://example.org/avc", codecs = "avc1.640032"),
        DashStream(qn, "https://example.org/av1", codecs = "av01.0"),
    ))

    private fun affectedSd() = info.copy(currentQn = 32, videoStreams = listOf(
        info.videoStreams.single().copy(id = 32, codecs = "hvc1.1", codecId = 12),
        DashStream(32, "https://example.org/bad", codecs = "avc1.640033", codecId = 7),
    ), fallbackMp4Url = "https://example.org/progressive")

    @Test fun x86ChapterFailureSkipsBadAvcAndDoesNotPoisonSubsequentOpens() = runTest {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false, x86Emulator = true) {}
        try {
            val sd = affectedSd()
            media.load(sd, 32)
            assertEquals("HEVC", media.playback.value.formatStats.videoCodec)
            decoder.position = 34_567L
            decoder.listener!!.onPlayerError(ExoPlaybackException.createForRenderer(
                IllegalStateException(), "Video", 0, Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
                C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("MP4", media.playback.value.formatStats.streamType)
            assertEquals(34_567L, decoder.starts.last())
            assertFalse(StreamKey(sd.bvid, sd.cid, 32) in media.avcFallbacks)
            repeat(3) {
                media.stop()
                media.load(sd, 32, 34_567L)
                assertEquals("HEVC", media.playback.value.formatStats.videoCodec)
            }
        } finally {
            media.release()
        }
    }

    @Test fun x86WithoutMp4OrMirrorsRebuildsHevcOnlyOnceOnDecodingFailure() = runTest {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false, x86Emulator = true) {}
        try {
            val sd = affectedSd()
            media.load(sd.copy(videoStreams = sd.videoStreams.map { it.copy(backupUrls = emptyList()) },
                fallbackMp4Url = null), 32)
            val failure = PlaybackException("video", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
            repeat(2) {
                decoder.listener!!.onPlayerError(failure)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("HEVC", media.playback.value.formatStats.videoCodec)
                assertEquals(listOf(0L, 125L), decoder.starts)
            }
            assertEquals(1, decoder.stops)
            assertNotNull(media.playback.value.error)
        } finally {
            media.release()
        }
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun prepareAndSeekWaitSevenSecondsUntilPositionPassesTheTarget() = runTest {
        val decoder = Decoder().apply { position = 1_000; buffered = 8_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(info, 80, startMs = 1_000)
            advance(6_999)
            assertEquals(1, decoder.prepares)
            advance(1)
            assertEquals(2, decoder.prepares)

            media.seekTo(4_000)
            advance(5_000) // The decoder still reports the pre-seek position.
            assertEquals(2, decoder.prepares)
            decoder.position = 4_000
            advance(250)
            advance(6_999)
            assertEquals(2, decoder.prepares)
            advance(1)
            assertEquals(3, decoder.prepares)
        } finally {
            media.release()
        }
    }

    @Test fun firstFrameAndRealProgressEachStartANewRunningStallWindow() = runTest {
        val decoder = Decoder().apply { position = 5_000; buffered = 8_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(info, 80, startMs = 5_000)
            advance(5_000)
            decoder.listener!!.onRenderedFirstFrame()
            advance(4_499)
            assertEquals(1, decoder.prepares)
            advance(1)
            assertEquals(2, decoder.prepares)

            media.seekTo(4_000)
            advance(5_000) // A stale position above the backward seek target is not progress.
            assertEquals(2, decoder.prepares)
            decoder.position = 4_001
            advance(250)
            advance(4_499)
            assertEquals(2, decoder.prepares)
            advance(1)
            assertEquals(3, decoder.prepares)
        } finally {
            media.release()
        }
    }

    @Test fun silentStallSkipsMirrorsThenRebuildsOnceAtSamePosition() = runTest {
        val decoder = Decoder().apply { position = 5_000; buffered = 71_000; duration = 90_000; reportPlaying = true }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false, x86Emulator = true) {}
        try {
            media.load(affectedSd(), 32)
            advance(4_490)
            assertEquals(1, decoder.prepares)
            advance(100)
            assertEquals("MP4", media.playback.value.formatStats.streamType)
            assertEquals(0, decoder.stops)
            advance(15_000)
            assertEquals(1, decoder.stops)
            assertEquals(listOf(0L, 5_000L, 5_000L), decoder.starts)
            assertTrue(decoder.play)
        } finally {
            media.release()
        }
    }

    @Test fun bufferingWithExactlyThreeSecondsCanSwitchTwiceThenOffersRetryAfterSixSeconds() = runTest {
        val decoder = Decoder().apply { state = Player.STATE_BUFFERING; buffered = position + 3_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(codecs(120).copy(fallbackMp4Url = "https://example.org/video.mp4"), 120)
            advance(4_500)
            assertEquals("H.264", media.playback.value.formatStats.videoCodec)
            advance(7_000)
            assertEquals("AV1", media.playback.value.formatStats.videoCodec)
            decoder.listener!!.onRenderedFirstFrame()
            advance(5_999)
            assertNull(media.playback.value.error)
            advance(1)
            assertEquals("播放卡住，请点击重试或切换清晰度", media.playback.value.error)
            assertEquals(3, decoder.prepares)
            media.toggle()
            assertNull(media.playback.value.error)
            assertEquals(4, decoder.prepares)
            assertEquals(125L, decoder.starts.last())
            advance(7_000)
            assertEquals(5, decoder.prepares)
            media.load(info.copy(videoStreams = emptyList(), fallbackMp4Url = "https://example.org/video.mp4"), 80)
            advance(15_000)
            assertEquals(7, decoder.prepares)
            assertEquals(1, decoder.stops)
        } finally {
            media.release()
        }
    }

    @Test fun finalRebuildGetsSevenSecondsAndRetryRestoresBudgetAtLivePosition() = runTest {
        val decoder = Decoder().apply { buffered = position + 4_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            assertFalse(media.retryFromCurrentPosition())
            media.load(info.copy(videoStreams = emptyList(), fallbackMp4Url = "https://example.org/video.mp4"), 80)
            advance(4_500)
            assertEquals(1, decoder.stops)
            advance(6_999)
            assertNull(media.playback.value.error)
            advance(1)
            assertNotNull(media.playback.value.error)
            decoder.position = 321 // Ahead of the last published sample.
            media.pause()
            assertTrue(media.retryFromCurrentPosition())
            assertEquals(321L, decoder.starts.last())
            assertTrue(decoder.play)
            assertNull(media.playback.value.error)
            advance(7_000)
            assertEquals(2, decoder.stops)
            media.stop()
            assertFalse(media.retryFromCurrentPosition())
        } finally {
            media.release()
        }
    }

    @Test fun onlyWatchdogErrorsClearOnForwardProgressOrSeek() = runTest {
        val decoder = Decoder().apply { buffered = position + 4_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(info.copy(videoStreams = emptyList(), fallbackMp4Url = "https://example.org/video.mp4"), 80)
            advance(11_500)
            assertNotNull(media.playback.value.error)
            decoder.position--
            advance(250)
            assertNotNull(media.playback.value.error)
            decoder.position += 2
            advance(250)
            assertNull(media.playback.value.error)
            advance(6_000)
            assertNotNull(media.playback.value.error)
            media.seekTo(50)
            assertNull(media.playback.value.error)
            advance(7_000)
            assertNotNull(media.playback.value.error)
            decoder.listener!!.onPlayerError(PlaybackException("source", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            advance(250)
            val failure = media.playback.value.error
            assertTrue(failure.orEmpty().startsWith("播放失败"))
            decoder.position++
            advance(250)
            media.seekTo(0)
            assertEquals(failure, media.playback.value.error)
        } finally {
            media.release()
        }
    }

    @Test fun exhaustedDecoderRequiresContinuousStallAndRetryAllowsAnotherRebuild() = runTest {
        val decoder = Decoder().apply { buffered = position + 3_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(info.copy(videoStreams = emptyList(), fallbackMp4Url = "https://example.org/video.mp4"), 80)
            advance(4_500)
            assertEquals(1, decoder.stops)
            decoder.listener!!.onRenderedFirstFrame()
            advance(5_750)
            media.setInteracting(true)
            advance(6_000)
            media.setInteracting(false)
            advance(5_750)
            decoder.buffered--
            advance(6_000)
            assertNull(media.playback.value.error)
            decoder.buffered++
            advance(250)
            advance(5_999)
            assertNull(media.playback.value.error)
            advance(1)
            assertEquals("播放卡住，请点击重试或切换清晰度", media.playback.value.error)
            media.pause()
            media.toggle()
            assertTrue(decoder.play)
            assertNull(media.playback.value.error)
            assertEquals(listOf(0L, 125L, 125L), decoder.starts)
            advance(7_000)
            assertEquals(2, decoder.stops)
        } finally {
            media.release()
        }
    }

    @Test fun pauseHoldSeekProgressLowBufferSuppressionErrorsAndEndBreakTheStallWindow() = runTest {
        val decoder = Decoder().apply { buffered = 8_000 }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        try {
            media.load(info, 80)
            advance(4_250)
            media.pause()
            advance(6_000)
            media.resume()
            advance(4_250)
            media.setInteracting(true)
            advance(6_000)
            media.setInteracting(false)
            advance(4_250)
            media.seekTo(decoder.position)
            advance(4_250)
            decoder.position++
            advance(4_250)
            decoder.buffered = decoder.position + 2_999
            decoder.state = Player.STATE_BUFFERING
            advance(6_000)
            decoder.buffered = 8_000
            advance(4_250)
            decoder.suppressed = true
            advance(6_000)
            decoder.suppressed = false
            decoder.failure = ExoPlaybackException.createForSource(IOException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            advance(6_000)
            decoder.failure = null
            decoder.state = Player.STATE_ENDED
            advance(6_000)
            decoder.state = Player.STATE_IDLE
            advance(6_000)
            assertEquals(1, decoder.prepares)
            decoder.state = Player.STATE_READY
            advance(5_000)
            assertEquals(2, decoder.prepares)
        } finally {
            media.release()
        }
    }

    @Test fun nestedExtractorFailureSkipsHevcMirrorsAndRemembersOnlyThisPartAndQuality() = runTest {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        fun codec() = media.playback.value.formatStats.videoCodec
        try {
            media.load(codecs(120), 120)
            assertEquals("HEVC", codec())
            decoder.play = false
            decoder.listener!!.onPlayerError(PlaybackException("extractor",
                IllegalStateException(IndexOutOfBoundsException()), PlaybackException.ERROR_CODE_UNSPECIFIED))
            shadowOf(Looper.getMainLooper()).idle()
            // First the same picture through Media3, then another codec.
            assertEquals("HEVC", codec())
            assertEquals(125L, decoder.starts.last())
            assertNull(media.playback.value.error)
            decoder.listener!!.onPlayerError(PlaybackException("extractor",
                IllegalStateException(IndexOutOfBoundsException()), PlaybackException.ERROR_CODE_UNSPECIFIED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("H.264", codec())
            assertEquals(125L, decoder.starts.last())
            assertFalse(decoder.play)
            assertNull(media.playback.value.error)
            media.stop()
            media.load(codecs(120).copy(cid = 2), 120)
            assertEquals("HEVC", codec())
            media.load(codecs(120).copy(bvid = "other"), 120)
            assertEquals("HEVC", codec())
            media.load(codecs(125), 125)
            assertEquals("HEVC", codec())
            media.load(codecs(120), 120)
            assertEquals("H.264", codec())
            decoder.listener!!.onPlayerError(PlaybackException("avc", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("HEVC", codec())
            media.load(codecs(120), 120)
            assertEquals("HEVC", codec())
        } finally {
            media.release()
        }
    }

    @Test fun aacFallbackDoesNotRevisitBrokenVideoCodec() = runTest {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        val streams = codecs(120).copy(audioStreams = listOf(
            DashStream(30251, "https://example.org/flac", codecs = "flac"),
            DashStream(30280, "https://example.org/aac", codecs = "mp4a.40.2"),
        ))
        try {
            media.load(streams, 120, preferHiResAudio = true)
            val malformed = PlaybackException("video", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
            decoder.listener!!.onPlayerError(malformed)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("HEVC", media.playback.value.formatStats.videoCodec)
            assertEquals("Hi-Res FLAC", media.playback.value.formatStats.audioCodec)
            decoder.listener!!.onPlayerError(malformed)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("H.264", media.playback.value.formatStats.videoCodec)
            assertEquals("Hi-Res FLAC", media.playback.value.formatStats.audioCodec)
            decoder.listener!!.onPlayerError(ExoPlaybackException.createForRenderer(
                IllegalStateException(), "Audio", 1, Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build(),
                C.FORMAT_UNSUPPORTED_TYPE, false, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("H.264", media.playback.value.formatStats.videoCodec)
            assertEquals("AAC", media.playback.value.formatStats.audioCodec)
        } finally {
            media.release()
        }
    }

    @Test fun ordinaryInitialPlayAndResumeAvoidHevcWhilePremiumNetworkErrorsKeepCdnOrder() = runTest {
        val decoder = Decoder()
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        fun codec() = media.playback.value.formatStats.videoCodec
        try {
            media.load(codecs(), 80)
            assertEquals("H.264", codec())
            media.load(codecs(), 80, startMs = 3000)
            assertEquals(3000L, decoder.starts.last())
            assertEquals("H.264", codec())
            media.load(codecs(), 80, switching = true)
            assertEquals("H.264", codec())
            media.load(codecs(120), 120)
            assertEquals("HEVC", codec())
            decoder.listener!!.onPlayerError(PlaybackException("network", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("HEVC", codec())
            media.load(codecs(120), 120)
            assertEquals("HEVC", codec())
        } finally {
            media.release()
        }
    }

    @Test fun failedWarmDecoderFallsBackAtLivePositionAndRemembersAcrossWindows() = runTest {
        val old = Decoder()
        val next = Decoder().apply {
            state = Player.STATE_IDLE
            failure = ExoPlaybackException.createForRenderer(IllegalStateException(), "Video", 0,
                Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
                C.FORMAT_UNSUPPORTED_TYPE, false, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        }
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        try {
            assertEquals(120, media.load(codecs(120), 120, switching = true))
            assertEquals(1, next.releases)
            assertEquals(125L, old.starts.single())
            assertEquals("H.264", media.playback.value.formatStats.videoCodec)
        } finally {
            media.release()
        }
        val reopened = BiliMediaPlayerController(cookies, { Decoder().player }, false) {}
        try {
            reopened.avcFallbacks = media.avcFallbacks
            reopened.load(codecs(120), 120, startMs = 500)
            assertEquals("H.264", reopened.playback.value.formatStats.videoCodec)
        } finally {
            reopened.release()
        }
    }

    @Test fun retryAndEndArePostedAndStopInvalidatesPendingCallbacks() = runTest {
        val old = Decoder()
        var ended = 0
        var created = 0
        val media = BiliMediaPlayerController(cookies, { created++; old.player }, false) { ended++ }
        val main = shadowOf(Looper.getMainLooper())
        val error = PlaybackException("offline", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        try {
            val listener = checkNotNull(old.listener)
            listener.onPlayerError(error)
            media.load(info, 80, switching = true)
            assertEquals(1, created)
            listener.onPlayerError(error)
            assertEquals(1, old.prepares)
            main.idle()
            assertEquals(2, old.prepares)
            old.state = Player.STATE_ENDED
            listener.onPlaybackStateChanged(old.state)
            assertEquals(0, ended)
            main.idle()
            assertEquals(1, ended)
            listener.onPlaybackStateChanged(old.state)
            listener.onPlayerError(error)
            media.stop()
            listener.onPlayerError(error)
            main.idle()
            assertEquals(1, ended)
            assertNull(media.playback.value.error)
            assertEquals(2, old.prepares)
        } finally {
            media.release()
        }
    }

    @Test fun panelNeedsBothDecodedAndConsumedFramesAndDiscardsStaleViewsAndSources() {
        val decoder = Decoder().apply { reportPlaying = true }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        val first = SurfaceTexture(0)
        val second = SurfaceTexture(1)
        val event = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)
        val detached = mutableListOf<Surface>()
        val view = CinemaPanelView(
            RuntimeEnvironment.getApplication(), media::attachSurface, media::cinemaPanelUpdated,
            detached = {
                assertTrue(it.isValid)
                detached += it
                media.detachSurface(it)
            },
            failed = { throw it },
        )
        fun frame(surface: Surface) {
            checkNotNull(decoder.analytics).onRenderedFirstFrame(event, surface, SystemClock.elapsedRealtime())
        }
        fun sample(surface: Surface) = media.cinemaVideo(surface, requirePanelFrame = true).status
        try {
            view.onSurfaceTextureAvailable(first, 2560, 1440)
            assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, decoder.rateStrategy)
            val original = checkNotNull(decoder.target)
            frame(original)
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, sample(original))
            view.onSurfaceTextureUpdated(first)
            assertEquals(CinemaVideoStatus.VideoReady, sample(original))
            media.stop()
            view.onSurfaceTextureUpdated(first)
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, sample(original))
            assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, decoder.rateStrategy)
            frame(original)
            assertEquals(CinemaVideoStatus.VideoReady, sample(original))
            view.onSurfaceTextureAvailable(second, 2560, 1440)
            val replacement = checkNotNull(decoder.target)
            assertFalse(original.isValid)
            view.onSurfaceTextureDestroyed(first)
            view.onSurfaceTextureUpdated(first)
            media.cinemaPanelUpdated(original)
            frame(replacement)
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, sample(replacement))
            view.onSurfaceTextureUpdated(second)
            assertEquals(CinemaVideoStatus.VideoReady, sample(replacement))
            assertTrue(view.onSurfaceTextureDestroyed(second))
            view.release()
            assertEquals(listOf(original, replacement), detached)
            assertEquals(CinemaVideoStatus.Detached, sample(replacement))
            assertFalse(replacement.isValid)
            assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS, decoder.rateStrategy)
        } finally {
            view.release()
            media.release()
            first.release()
            second.release()
        }
    }

    @Test fun cinemaFramesMatchDecoderSurfaceAndPartEvenWhenAHandleIsReused() {
        val decoder = Decoder().apply { reportPlaying = true }
        val media = BiliMediaPlayerController(cookies, { decoder.player }, false) {}
        val texture = SurfaceTexture(0)
        val first = Surface(texture)
        val second = Surface(texture)
        val event = AnalyticsListener.EventTime(
            0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0,
        )
        try {
            media.attachSurface(first)
            val old = checkNotNull(decoder.analytics)
            val firstBinding = media.cinemaVideo(first)
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, firstBinding.status)
            old.onRenderedFirstFrame(event, second, SystemClock.elapsedRealtime())
            assertEquals(firstBinding, media.cinemaVideo(first))
            old.onRenderedFirstFrame(event, first, SystemClock.elapsedRealtime())
            assertEquals(CinemaVideoStatus.VideoReady, media.cinemaVideo(first).status)
            media.attachSurface(second)
            val beforePart = checkNotNull(decoder.analytics)
            val secondBinding = media.cinemaVideo(second)
            assertNotEquals(firstBinding.generation, secondBinding.generation)
            assertEquals(CinemaVideoStatus.Detached, media.cinemaVideo(first).status)
            media.stop()
            val part = checkNotNull(decoder.analytics)
            assertNotEquals(secondBinding.generation, media.cinemaVideo(second).generation)
            beforePart.onRenderedFirstFrame(event, second, SystemClock.elapsedRealtime())
            part.onRenderedFirstFrame(event, second, -1)
            assertEquals(CinemaVideoStatus.PlayingWithoutFrame, media.cinemaVideo(second).status)
            decoder.play = false
            val paused = media.cinemaVideo(second)
            assertEquals(CinemaVideoStatus.Waiting, paused.status)
            assertEquals(Player.STATE_READY, paused.playerState)
            assertFalse(paused.playing)
            decoder.play = true
            decoder.state = Player.STATE_BUFFERING
            val buffering = media.cinemaVideo(second)
            assertEquals(CinemaVideoStatus.Waiting, buffering.status)
            assertEquals(Player.STATE_BUFFERING, buffering.playerState)
            assertFalse(buffering.playing)
            part.onRenderedFirstFrame(event, second, SystemClock.elapsedRealtime())
            assertEquals(CinemaVideoStatus.VideoReady, media.cinemaVideo(second).status)
            media.detachSurface(second)
            assertNull(decoder.analytics)
            assertFalse(media.ownsSurface(second))
        } finally {
            media.release()
            second.release()
            first.release()
            texture.release()
        }
    }

    @Test fun openingKeepsWindowAndDuplicateEntryExplainsHowToCancelAndFinishingDefersRelease() {
        val decoder = Decoder()
        lateinit var stage: CinemaStageHost
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val controller = BiliSpaceController(
            context = RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended -> BiliMediaPlayerController(store, { decoder.player }, false, ended) },
            stageFactory = { _, sc, finished ->
                CinemaStageHost(sc, finished, { awaitCancellation() }, {}).also { stage = it }
            },
        ) { BiliApiClient(it, offline) }
        val owner = Any()
        controller.launchCreated(owner)
        try {
            controller.openVideo(VideoCard("BVtest", title = "clip", coverUrl = "", authorName = ""))
            controller.enterCinemaStage()
            val pending = checkNotNull(stage.current)
            controller.enterCinemaStage()
            assertSame(pending, stage.current)
            val state = controller.state.value.player
            assertTrue(state.cinemaSessionActive)
            assertFalse(state.theaterStageActive)
            assertTrue(state.toastMessage.orEmpty().contains("取消"))
            controller.launchFinished(owner)
            assertEquals(0, decoder.releases)
            controller.backLayers.dispatcher.onBackPressed()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(controller.hasCinemaSession)
            assertEquals(1, decoder.releases)
        } finally {
            controller.closePlayer()
        }
    }

    @Test fun finishingMinimizedLaunchActivityCannotKillCinemaOrReleaseDecoderOnReturn() {
        val decoder = Decoder()
        lateinit var host: CinemaStageHost
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val controller = BiliSpaceController(
            context = RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended -> BiliMediaPlayerController(store, { decoder.player }, false, ended) },
            stageFactory = { _, scope, finished ->
                CinemaStageHost(scope, finished, { CinemaOpenResult.Allowed }, {
                    checkNotNull(host.current).onDisposed()
                }).also { host = it }
            },
        ) { BiliApiClient(it, offline) }
        val launchOwner = Any()
        val stageOwner = Any()
        controller.launchCreated(launchOwner)
        try {
            controller.openVideo(VideoCard("BVstage", title = "test", coverUrl = "", authorName = ""))
            val player = controller.media
            controller.enterCinemaStage()
            val session = checkNotNull(host.current)
            controller.claimCinemaSession(session.requestId, false, stageOwner)
            shadowOf(Looper.getMainLooper()).idle()
            controller.prepareCinemaWindows(session, stageOwner) { _, _ -> true }
            session.onSceneReady { CinemaVideoSample(CinemaVideoStatus.VideoReady) }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.cinemaWindowsHidden.value)
            controller.launchFinished(launchOwner)
            assertTrue(controller.hasCinemaSession)
            controller.exitCinemaStage()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(controller.cinemaWindowsHidden.value)
            assertFalse(controller.hasCinemaSession)
            assertSame(player, controller.media)
            assertEquals(0, decoder.releases)
        } finally {
            controller.closePlayer()
        }
    }

    @Test fun closePlayerWhileInCinemaStageDetachesPanelsBeforeReleasingMediaAndClosingStage() {
        val events = mutableListOf<String>()
        val decoder = Decoder().apply { reportPlaying = true }
        val trackedPlayer = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
            if (method.name == "release") events.add("mediaRelease")
            method.invoke(decoder.player, *(args ?: emptyArray()))
        } as ExoPlayer
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        lateinit var stageHost: dev.lethewind.bilispace.cinema.CinemaStageHost
        val controller = BiliSpaceController(
            context = RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended -> BiliMediaPlayerController(store, { trackedPlayer }, false, ended) },
            stageFactory = { _, sc, finished ->
                dev.lethewind.bilispace.cinema.CinemaStageHost(
                    scope = sc,
                    finished = finished,
                    open = { events.add("openStage:${it.mixed}"); CinemaOpenResult.Allowed },
                    close = {
                        events.add("closeStage")
                        checkNotNull(stageHost.current).onDisposed()
                    },
                ).also { stageHost = it }
            },
        ) { BiliApiClient(it, offline) }
        try {
            controller.openVideo(VideoCard("BVstage", title = "cinema", coverUrl = "", authorName = ""))
            assertTrue(controller.state.value.player.isOpen)
            assertTrue(controller.state.value.player.inMainWindow)

            controller.enterCinemaStage()
            val session = checkNotNull(stageHost.current)
            assertSame(session, controller.claimCinemaSession(session.requestId, false, Any()))
            session.retirePanels = {
                events.add("retirePanels")
                session.onPanelsDetached()
            }
            session.onSceneReady { CinemaVideoSample(CinemaVideoStatus.VideoReady) }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.state.value.player.theaterStageActive)

            // Directly click "返回列表" (closePlayer) without exiting full-screen cinema first.
            controller.closePlayer()
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(controller.state.value.player.isOpen)
            assertFalse(controller.state.value.player.theaterStageActive)
            assertNull(controller.state.value.player.toastMessage)
            assertEquals(listOf("openStage:false", "retirePanels", "closeStage", "mediaRelease"), events)
        } finally {
            controller.closePlayer()
        }
    }

    @Test fun launchActivityStoppingWhileCinemaStageIsForegroundDoesNotPauseOrLockControls() {
        val decoder = Decoder().apply { reportPlaying = true }
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val controller = BiliSpaceController(
            context = RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended -> BiliMediaPlayerController(store, { decoder.player }, false, ended) },
        ) { BiliApiClient(it, offline) }
        try {
            val launchToken = Any()
            val stageToken = Any()
            controller.onForegroundTokenStarted(launchToken)
            controller.openVideo(VideoCard("BVstage", title = "cinema", coverUrl = "", authorName = ""))
            assertTrue(decoder.play)

            // Entering StageStyle.Full starts the Stage token and stops LaunchActivity.
            controller.onForegroundTokenStarted(stageToken)
            controller.onForegroundTokenStopped(launchToken)
            assertTrue("Playback must continue uninterrupted in 3D Stage", decoder.play)
            assertEquals(0, decoder.pauses)

            // Controls (play/pause) inside 3D Stage must remain responsive.
            controller.togglePlayPause()
            assertFalse(decoder.play)
            controller.togglePlayPause()
            assertTrue(decoder.play)

            // Backgrounding the whole app (Stage stops too) pauses and later resumes cleanly.
            controller.onForegroundTokenStopped(stageToken)
            assertFalse(decoder.play)
            controller.onForegroundTokenStarted(stageToken)
            assertTrue(decoder.play)
        } finally {
            controller.closePlayer()
        }
    }

    @Test fun openVideoWhileInCinemaStageKeepsStageActiveWithoutExiting() {
        val events = mutableListOf<String>()
        val decoders = mutableListOf<Decoder>()
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        lateinit var stageHost: dev.lethewind.bilispace.cinema.CinemaStageHost
        val controller = BiliSpaceController(
            context = RuntimeEnvironment.getApplication(),
            mediaFactory = { _, store, ended ->
                val d = Decoder().apply { reportPlaying = true }.also(decoders::add)
                BiliMediaPlayerController(store, { d.player }, false, ended)
            },
            stageFactory = { _, sc, finished ->
                dev.lethewind.bilispace.cinema.CinemaStageHost(
                    scope = sc,
                    finished = finished,
                    open = { events.add("openStage:${it.mixed}"); CinemaOpenResult.Allowed },
                    close = {
                        events.add("closeStage")
                        checkNotNull(stageHost.current).onDisposed()
                    },
                ).also { stageHost = it }
            },
        ) { BiliApiClient(it, offline) }
        try {
            controller.openVideo(VideoCard("BVep1", title = "ep1", coverUrl = "", authorName = ""))
            controller.enterCinemaStage()
            val session = checkNotNull(stageHost.current)
            assertSame(session, controller.claimCinemaSession(session.requestId, false, Any()))
            session.onSceneReady { CinemaVideoSample(CinemaVideoStatus.VideoReady) }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.state.value.player.theaterStageActive)

            // Auto-playing next episode keeps the 3D Cinema Stage open and replaces media cleanly.
            val firstMedia = controller.media
            controller.openVideo(VideoCard("BVep2", title = "ep2", coverUrl = "", authorName = ""))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Stage must stay active across episode switch", controller.state.value.player.cinemaSessionActive)
            assertFalse("The new engine still owes its first frame", controller.state.value.player.theaterStageActive)
            assertNotSame(firstMedia, controller.media)
            assertEquals(1, decoders.first().releases)
            assertEquals(listOf("openStage:false"), events)

            // Explicit exit closes the Stage cleanly afterwards.
            controller.exitCinemaStage()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(controller.state.value.player.theaterStageActive)
            assertEquals(listOf("openStage:false", "closeStage"), events)
        } finally {
            controller.closePlayer()
        }
    }

    @Test fun warmSwitchWithUnknownCandidateSizeRetainsPreviousVideoSize() = runTest {
        val old = Decoder().apply { size = VideoSize(1080, 1920) }
        val next = Decoder().apply { size = VideoSize.UNKNOWN }
        val players = listOf(old, next).iterator()
        val media = BiliMediaPlayerController(cookies, { players.next().player }, true) {}
        try {
            checkNotNull(old.listener).onVideoSizeChanged(VideoSize(1080, 1920))
            assertEquals(VideoSize(1080, 1920), media.videoSize.value)
            media.load(info, 80, switching = true)
            assertEquals(
                "Unknown 0x0 candidate size must not clobber portrait aspect ratio during warm switch",
                VideoSize(1080, 1920),
                media.videoSize.value,
            )
        } finally {
            media.release()
        }
    }
}
