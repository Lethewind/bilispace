@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaParser
import android.net.Uri
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaParserExtractorAdapter
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.api.DashStreamSelector
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.model.PlaybackStats
import dev.lethewind.bilispace.model.VideoAspectMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayerRecoveryAndSourceTest {

    private class FakeDecoder {
        var listener: Player.Listener? = null
        var position = 0L
        var duration = 120_000L
        var buffered = 0L
        var play = false
        var parameters = PlaybackParameters.DEFAULT
        var volume = 1f
        var surface: Surface? = null
        var currentItem: MediaItem? = null
        var videoFormat: Format? = null
        var audioFormat: Format? = null
        var videoSize = VideoSize(1920, 1080)
        var state = Player.STATE_READY
        var seekable = true
        var playerError: ExoPlaybackException? = null
        var prepares = 0
        var stops = 0
        var releases = 0
        var clearItems = 0
        val urls = mutableListOf<String>()
        val sources = mutableListOf<MediaSource>()
        val seeks = mutableListOf<Long>()

        val player: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            check(releases == 0) { "Call after release: ${method.name}" }
            when (method.name) {
                "getVideoChangeFrameRateStrategy" -> 0
                "setVideoChangeFrameRateStrategy", "addAnalyticsListener", "removeAnalyticsListener" -> Unit
                "addListener" -> listener = args.single() as Player.Listener
                "removeListener" -> listener = null
                "setMediaSource" -> {
                    val source = args[0] as MediaSource
                    sources += source
                    urls += source.mediaItem.localConfiguration!!.uri.toString()
                    position = args[1] as Long
                }
                "prepare" -> prepares++
                "stop" -> stops++
                "clearMediaItems" -> clearItems++
                "getCurrentPosition" -> position
                "getDuration" -> duration
                "getBufferedPosition" -> buffered
                "getPlaybackState" -> state
                "getPlayWhenReady", "isPlaying" -> play
                "setPlayWhenReady" -> play = args.single() as Boolean
                "play" -> play = true
                "pause" -> play = false
                "seekTo" -> {
                    val target = args.single() as Long
                    seeks += target
                    position = target
                }
                "getPlaybackParameters" -> parameters
                "setPlaybackParameters" -> parameters = args.single() as PlaybackParameters
                "setPlaybackSpeed" -> parameters = PlaybackParameters(args.single() as Float)
                "setVolume" -> volume = args.single() as Float
                "setVideoSurface" -> surface = args.single() as Surface
                "clearVideoSurface" -> surface = null
                "setVideoTextureView", "clearVideoTextureView" -> surface = null
                "getCurrentMediaItem" -> currentItem
                "getVideoFormat" -> videoFormat
                "getAudioFormat" -> audioFormat
                "getVideoSize" -> videoSize
                "getPlayerError" -> playerError
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "isCurrentMediaItemSeekable" -> seekable
                "release" -> releases++
                else -> error("Unexpected operation ${method.name}")
            }
        } as ExoPlayer

        fun emitError(error: PlaybackException) {
            checkNotNull(listener).onPlayerError(error)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val cookies = BiliCookieStore(emptyMap()) {}
    private val createdControllers = mutableListOf<BiliMediaPlayerController>()

    @After
    fun tearDown() {
        createdControllers.forEach(BiliMediaPlayerController::release)
        createdControllers.clear()
    }

    private fun controller(
        decoders: MutableList<FakeDecoder>,
        allowWarmSwitch: Boolean = true,
        factory: () -> FakeDecoder = { FakeDecoder() },
        onEnded: () -> Unit = {},
    ): BiliMediaPlayerController = BiliMediaPlayerController(
        cookies = cookies,
        createPlayer = { factory().also(decoders::add).player },
        allowWarmSwitch = allowWarmSwitch,
        x86Emulator = false,
        onEnded = onEnded,
    ).also(createdControllers::add)

    @Test fun readbackRequiresClearItemAndDecoderAndReadyPlayer() {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders)
        val decoder = decoders.single()
        assertEquals(-1L, media.readableVideoSource())
        val clear = MediaItem.fromUri("file:///clear.mp4")
        decoder.currentItem = clear
        assertEquals(-1L, media.readableVideoSource())
        decoder.videoFormat = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        assertTrue(media.readableVideoSource() >= 0)
        decoder.currentItem = clear.buildUpon().setDrmConfiguration(
            MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).build()
        ).build()
        assertEquals(-1L, media.readableVideoSource())
        decoder.currentItem = clear
        decoder.videoFormat = Format.Builder().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()
        assertEquals(-1L, media.readableVideoSource())
        decoder.videoFormat = Format.Builder().build()
        decoder.state = Player.STATE_BUFFERING
        assertEquals(-1L, media.readableVideoSource())
    }

    private fun httpStatusError(code: Int): PlaybackException {
        val spec = DataSpec.Builder().setUri(Uri.parse("https://cdn.example.org/video.m4s")).build()
        val cause = HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            IOException("HTTP $code"),
            emptyMap(),
            spec,
            ByteArray(0),
        )
        return ExoPlaybackException.createForSource(cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    private fun flushError(): ExoPlaybackException {
        val failure = IllegalStateException("MediaCodec.flush failed").apply {
            stackTrace = arrayOf(
                StackTraceElement("android.media.MediaCodec", "flush", "MediaCodec.java", 2350),
                StackTraceElement(
                    "androidx.media3.exoplayer.video.MediaCodecVideoRenderer",
                    "onPositionReset",
                    "MediaCodecVideoRenderer.java",
                    814,
                ),
            )
        }
        return ExoPlaybackException.createForUnexpected(failure, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
    }

    // -------------------------------------------------------------------------
    // 1. StreamSourceBuilder: DASH / MP4 assembly, CDN ordering & deduplication
    // -------------------------------------------------------------------------

    @Test
    fun normalizeCandidateUrlsPreservesPrimaryThenBackupsAndDeduplicatesBlanks() {
        val result = normalizeCandidateUrls(
            primary = "  https://cdn1.example.org/v.m4s  ",
            backups = listOf(
                "",
                "   ",
                "https://cdn1.example.org/v.m4s",
                "https://cdn2.example.org/v.m4s",
                "  https://cdn2.example.org/v.m4s ",
                "https://cdn3.example.org/v.m4s",
            ),
        )
        assertEquals(
            listOf(
                "https://cdn1.example.org/v.m4s",
                "https://cdn2.example.org/v.m4s",
                "https://cdn3.example.org/v.m4s",
            ),
            result,
        )
    }

    @Test
    fun first4kPrepareUsesPlatformForVideoAndMedia3ForAudio() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders)
        val video = DashStream(120, "https://example.org/4k", codecs = "hev1.1", width = 3840, height = 2160)
        val audio = DashStream(30280, "https://example.org/aac", codecs = "mp4a.40.2")
        val info = PlayStreamInfo("BV4k", 1L, 120, emptyList(), listOf(video), listOf(audio))
        assertEquals(120, media.load(info, 120))
        val decoder = decoders.single()
        val tracks = ReflectionHelpers.getField<Array<MediaSource>>(decoder.sources.single(), "mediaSources")
        assertEquals(listOf(video.baseUrl, audio.baseUrl), tracks.map { it.mediaItem.localConfiguration!!.uri.toString() })
        assertTrue(usesPlatformParser(tracks[0]))
        assertFalse(usesPlatformParser(tracks[1]))
        assertEquals(1, decoder.prepares)
        assertEquals("3840×2160", media.playback.value.formatStats.resolution)
        assertNull(media.playback.value.error)
    }

    // Inspect what reached ExoPlayer, including the separate audio extractor on merged sources.
    private fun usesPlatformParser(source: MediaSource) =
        ReflectionHelpers.getField<Any>(source, "progressiveMediaExtractorFactory") is MediaParserExtractorAdapter.Factory

    @Test
    fun hevcNetworkFailureKeepsTheParserAndMovesToTheNextMirror() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders)
        val video = DashStream(120, "https://example.org/4k", listOf("https://example.org/backup"), codecId = 12)
        media.load(PlayStreamInfo("BV4k", 1L, 120, emptyList(), listOf(video), emptyList()), 120)
        val decoder = decoders.single()
        decoder.emitError(ExoPlaybackException.createForSource(IOException("network"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals(listOf(video.baseUrl, video.backupUrls.single()), decoder.urls)
        assertTrue(decoder.sources.all(::usesPlatformParser))
    }

    @Test
    fun warmHevcParserFailureRetriesTheSameUrlBeforeSwitchingTracks() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders, factory = {
            FakeDecoder().apply {
                if (decoders.size == 1) {
                    playerError = ExoPlaybackException.createForSource(
                        IOException("parser"), PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
                }
            }
        })
        val low = DashStream(80, "https://example.org/hd", codecId = 7)
        val high = DashStream(120, "https://example.org/4k", codecId = 12)
        val info = PlayStreamInfo("BV4k", 1L, 80, emptyList(), listOf(low, high), emptyList())
        media.load(info, 80)
        media.pause()
        media.load(info, 120, switching = true)
        assertEquals(listOf(low.baseUrl, high.baseUrl, high.baseUrl), decoders.map { it.urls.single() })
        assertEquals(listOf(false, true, false), decoders.map { usesPlatformParser(it.sources.single()) })
        assertEquals(1, decoders[1].releases)
        assertNull(media.playback.value.error)
        decoders.last().emitError(PlaybackException("extractor", IndexOutOfBoundsException(),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals(1, decoders.last().prepares)
        assertNotNull(media.playback.value.error)
    }

    @Test
    fun streamSourceBuilderAssemblesDashAndMp4WithDeduplicatedCdnOrder() {
        val builder = StreamSourceBuilder(cookies)
        val info = PlayStreamInfo(
            bvid = "BV1test",
            cid = 101L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(
                DashStream(
                    id = 80,
                    baseUrl = " https://v1.example.org/avc ",
                    backupUrls = listOf(
                        "https://v1.example.org/avc",
                        "",
                        "https://v2.example.org/avc",
                        "https://v2.example.org/avc",
                    ),
                    codecs = "avc1.640032",
                    bandwidth = 6_000_000,
                ),
            ),
            audioStreams = listOf(
                DashStream(
                    id = 30251,
                    baseUrl = "https://a1.example.org/flac",
                    backupUrls = listOf("https://a1.example.org/flac", "https://a2.example.org/flac"),
                    codecs = "flac",
                    bandwidth = 1_200_000,
                ),
                DashStream(
                    id = 30280,
                    baseUrl = "https://a1.example.org/aac",
                    backupUrls = emptyList(),
                    codecs = "mp4a.40.2",
                    bandwidth = 192_000,
                ),
            ),
            fallbackMp4Url = "  https://mp4.example.org/fallback.mp4 ",
        )

        val plan = builder.buildPlan(
            info = info,
            qn = 80,
            startMs = 0L,
            switching = false,
            preferHevc = false,
            preferHiResAudio = true,
            x86Emulator = false,
            avcFallbacks = AvcFallbacks(),
        )

        assertEquals(80, plan.quality)
        assertEquals(StreamKey("BV1test", 101L, 80), plan.streamKey)
        // Primary DASH pairs first (rotated primary/backup CDNs), then mixed pairs, then AAC fallback, then MP4.
        assertEquals("https://v1.example.org/avc", plan.sources[0].urls.video)
        assertEquals("https://a1.example.org/flac", plan.sources[0].urls.audio)
        assertFalse(plan.sources[0].fallbackAudio)
        assertEquals("https://v2.example.org/avc", plan.sources[1].urls.video)
        assertEquals("https://a2.example.org/flac", plan.sources[1].urls.audio)
        assertTrue(plan.sources.map { it.urls }.distinct().size == plan.sources.size)

        val aacSources = plan.sources.filter { it.fallbackAudio }
        assertEquals(2, aacSources.size)
        assertTrue(aacSources.all { it.urls.audio == "https://a1.example.org/aac" })

        val mp4Source = plan.sources.last()
        assertEquals("https://mp4.example.org/fallback.mp4", mp4Source.urls.video)
        assertNull(mp4Source.urls.audio)
        assertNull(mp4Source.videoTrack)
        assertNull(mp4Source.audioTrack)

        assertTrue(builder.createMediaSource(plan.sources.first().urls) is MergingMediaSource)
        assertTrue(builder.createMediaSource(mp4Source.urls) is ProgressiveMediaSource)
    }

    @Test
    fun streamSourceBuilderHandlesMp4OnlyAndRejectsEmptySources() {
        val builder = StreamSourceBuilder(cookies)
        val mp4Only = PlayStreamInfo(
            bvid = "BVmp4",
            cid = 202L,
            currentQn = 64,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(64, "   ", listOf(" "))),
            audioStreams = emptyList(),
            fallbackMp4Url = "https://mp4.example.org/only.mp4",
        )
        val plan = builder.buildPlan(
            mp4Only, 64, 0L, false, preferHevc = true, preferHiResAudio = false,
            x86Emulator = false, avcFallbacks = AvcFallbacks(),
        )
        assertEquals(1, plan.sources.size)
        assertEquals("https://mp4.example.org/only.mp4", plan.sources.single().urls.video)
        assertNull(plan.streamKey)
        assertTrue(builder.createMediaSource(plan.sources.single().urls) is ProgressiveMediaSource)

        assertThrows(IllegalArgumentException::class.java) {
            builder.buildPlan(
                mp4Only.copy(fallbackMp4Url = "  "), 64, 0L, false,
                preferHevc = true, preferHiResAudio = false, x86Emulator = false, avcFallbacks = AvcFallbacks(),
            )
        }
    }

    @Test
    fun avcFallbacksEnforcesLruCapacityOf32() {
        val cache = AvcFallbacks()
        for (i in 1..33) {
            cache.remember(StreamKey("BV$i", i.toLong(), 120))
        }
        assertFalse(StreamKey("BV1", 1L, 120) in cache)
        assertTrue(StreamKey("BV2", 2L, 120) in cache)
        assertTrue(StreamKey("BV33", 33L, 120) in cache)
        cache.forget(StreamKey("BV33", 33L, 120))
        assertFalse(StreamKey("BV33", 33L, 120) in cache)
    }

    // -------------------------------------------------------------------------
    // 2. Recovery: HTTP 403/410 refresh, re-entry guard, budget circuit-breaker
    // -------------------------------------------------------------------------

    @Test
    fun http403TriesBackupCdnThenRefreshesStreamAndBreaksAtBudgetLimit() {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders, allowWarmSwitch = false)
        var refreshCalls = 0
        media.streamRefresher = { req ->
            refreshCalls++
            assertEquals("BV403", req.bvid)
            assertEquals(77L, req.cid)
            assertEquals(403, req.httpStatus)
            PlayStreamInfo(
                bvid = req.bvid,
                cid = req.cid,
                currentQn = req.quality,
                availableQualities = emptyList(),
                videoStreams = listOf(DashStream(req.quality, "https://cdn.example.org/fresh-$refreshCalls")),
                audioStreams = emptyList(),
            )
        }

        val initial = PlayStreamInfo(
            bvid = "BV403",
            cid = 77L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(
                DashStream(80, "https://cdn.example.org/old-1", listOf("https://cdn.example.org/old-2")),
            ),
            audioStreams = emptyList(),
        )
        runBlocking { media.load(initial, 80) }
        val decoder = decoders.single()
        decoder.position = 42_000L

        // First 403 falls back to backup CDN without refreshing yet.
        decoder.emitError(httpStatusError(403))
        assertEquals(0, refreshCalls)
        assertEquals(listOf("https://cdn.example.org/old-1", "https://cdn.example.org/old-2"), decoder.urls)
        assertNull(media.playback.value.error)

        // Second 403 exhausts CDN backups -> triggers 1st refresh and resumes at live position.
        decoder.emitError(httpStatusError(403))
        assertEquals(1, refreshCalls)
        assertEquals("https://cdn.example.org/fresh-1", decoder.urls.last())
        assertEquals(42_000L, decoder.position)
        assertNull(media.playback.value.error)

        // Third 403 triggers 2nd (final) refresh.
        decoder.emitError(httpStatusError(403))
        assertEquals(2, refreshCalls)
        assertEquals("https://cdn.example.org/fresh-2", decoder.urls.last())
        assertNull(media.playback.value.error)

        // Fourth 403 exceeds maxUrlRefreshes=2 -> circuit breaker reports failure and stops refreshing.
        decoder.emitError(httpStatusError(403))
        assertEquals(2, refreshCalls)
        assertEquals("播放失败 (ERROR_CODE_IO_BAD_HTTP_STATUS)", media.playback.value.error)

        // Manual retry resets refresh budget cleanly.
        assertTrue(media.retryFromCurrentPosition())
        assertNull(media.playback.value.error)
        decoder.emitError(httpStatusError(403))
        assertEquals(3, refreshCalls)
        assertEquals("https://cdn.example.org/fresh-3", decoder.urls.last())
    }

    @Test
    fun concurrent403ErrorsWhileRefreshInFlightDoNotReenterRefresher() {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders, allowWarmSwitch = false)
        val pendingRefresh = CompletableDeferred<PlayStreamInfo?>()
        var refreshCalls = 0
        media.streamRefresher = {
            refreshCalls++
            pendingRefresh.await()
        }

        val info = PlayStreamInfo(
            bvid = "BVreentry",
            cid = 88L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/expired")),
            audioStreams = emptyList(),
        )
        runBlocking { media.load(info, 80) }
        val decoder = decoders.single()

        // Emit three 403 errors while the first refresh is suspended.
        repeat(3) { decoder.emitError(httpStatusError(403)) }
        assertEquals(1, refreshCalls)
        assertNull(media.playback.value.error)

        pendingRefresh.complete(
            info.copy(videoStreams = listOf(DashStream(80, "https://cdn.example.org/refreshed"))),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, refreshCalls)
        assertEquals(listOf("https://cdn.example.org/expired", "https://cdn.example.org/refreshed"), decoder.urls)
        assertNull(media.playback.value.error)
    }

    @Test
    fun coordinatorEnforcesErrorSwitchCapAndDistinguishesHttpStatuses() {
        assertEquals(403, httpStatusError(403).httpStatusCode())
        assertTrue(httpStatusError(403).isExpiredOrForbiddenHttpError())
        assertTrue(httpStatusError(410).isExpiredOrForbiddenHttpError())
        assertFalse(httpStatusError(404).isExpiredOrForbiddenHttpError())
        assertFalse(httpStatusError(500).isExpiredOrForbiddenHttpError())

        val coordinator = PlayerRecoveryCoordinator(maxErrorSwitches = 2)
        val sources = (1..5).map { idx ->
            PlaybackSource(DashStreamSelector.Source("https://cdn.example.org/$idx"), null, null, false)
        }
        coordinator.commitPlan(
            plan = BuiltStreamPlan(80, StreamKey("BVcap", 1L, 80), sources, null),
            requestMeta = null,
            resetBudget = true,
        )
        val networkError = PlaybackException("io", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        val fallbacks = AvcFallbacks()

        val first = coordinator.decideErrorRecovery(networkError, fallbacks, hasRefresher = false)
        assertEquals(ErrorRecoveryAction.SwitchSource(1), first)
        coordinator.selectSource(1)

        val second = coordinator.decideErrorRecovery(networkError, fallbacks, hasRefresher = false)
        assertEquals(ErrorRecoveryAction.SwitchSource(2), second)
        coordinator.selectSource(2)

        // Third switch hits maxErrorSwitches=2 circuit breaker even though more mirrors remain.
        val third = coordinator.decideErrorRecovery(networkError, fallbacks, hasRefresher = false)
        assertTrue(third is ErrorRecoveryAction.Fail)
    }

    private fun plan(id: Long = 1L) = BuiltStreamPlan(120, StreamKey("BV4k", id, 120), listOf("hvc1.1", "hvc1.1", "avc1.640033")
        .mapIndexed { i, codec ->
            PlaybackSource(DashStreamSelector.Source("https://cdn.example.org/$i"),
                DashStream(120, "https://cdn.example.org/$i", codecs = codec), null, false)
        }, null)

    @Test
    fun platformParserErrorsRetryMedia3OnceOnTheSame4kPairThenSkipBrokenMirrors() {
        val hevc = DashStream(120, "https://example.org/4k", listOf("https://example.org/backup"), codecId = 12)
        val info = PlayStreamInfo("BV4k", 1L, 120, emptyList(),
            listOf(hevc, DashStream(120, "https://example.org/avc", codecId = 7)),
            listOf(DashStream(30251, "https://example.org/flac", codecs = "flac"),
                DashStream(30280, "https://example.org/aac", codecs = "mp4a.40.2")))
        val plan = StreamSourceBuilder(cookies).buildPlan(info, 120, 0, false, true, true, false, AvcFallbacks())
        val original = plan.sources.first()
        assertTrue(original.urls.usePlatformVideoParser)
        for (cause in listOf(Shadow.newInstanceOf(MediaParser.ParsingException::class.java),
            Shadow.newInstanceOf(MediaParser.UnrecognizedInputFormatException::class.java))) {
            val avc = AvcFallbacks()
            val coordinator = PlayerRecoveryCoordinator()
            coordinator.commitPlan(plan, null, resetBudget = true)
            val error = ExoPlaybackException.createForSource(IOException(cause), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            assertEquals(ErrorRecoveryAction.SwitchSource(0), coordinator.decideErrorRecovery(error, avc, false))
            assertEquals(original.urls.copy(usePlatformVideoParser = false), coordinator.currentSource!!.urls)
            assertTrue(coordinator.sources.none { it.urls.usePlatformVideoParser })
            assertEquals(original.videoTrack, coordinator.currentSource!!.videoTrack)
            coordinator.commitPlan(plan, null, resetBudget = false)
            assertFalse(coordinator.currentSource!!.urls.usePlatformVideoParser)
            val vps = PlaybackException("loader", IndexOutOfBoundsException(), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            assertEquals(ErrorRecoveryAction.SwitchSource(0), coordinator.decideErrorRecovery(vps, avc, false))
            assertEquals(listOf(7, 7), coordinator.sources.map { it.videoTrack!!.codecId })
            assertTrue(checkNotNull(plan.streamKey) in avc)
        }
    }

    @Test
    fun emptyVpsListRetriesTheSameHevcStreamWithTheSystemParserAndRemembersIt() {
        val coordinator = PlayerRecoveryCoordinator()
        val avc = AvcFallbacks()
        val crash = PlaybackException("loader", IllegalStateException(
            IndexOutOfBoundsException("index (0) must be less than size (0)")), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        coordinator.commitPlan(plan(), null, resetBudget = true)
        assertEquals(ErrorRecoveryAction.SwitchSource(0), coordinator.decideErrorRecovery(crash, avc, false))
        assertEquals("https://cdn.example.org/0", coordinator.currentSource!!.urls.video)
        assertEquals(listOf(true, true, false), coordinator.sources.map { it.urls.usePlatformVideoParser })
        // The next open of this part skips the crash. Another part is not affected.
        coordinator.commitPlan(plan(2), null, resetBudget = true)
        assertFalse(coordinator.currentSource!!.urls.usePlatformVideoParser)
        coordinator.commitPlan(plan(), null, resetBudget = true)
        assertTrue(coordinator.currentSource!!.urls.usePlatformVideoParser)
        // If the system parser fails as well, move on to AVC instead of looping.
        assertEquals(ErrorRecoveryAction.SwitchSource(0), coordinator.decideErrorRecovery(crash, avc, false))
        assertEquals("avc1.640033", coordinator.currentSource!!.videoTrack!!.codecs)
    }

    /** 1.5.0 log: frozen at 2402 ms for 45.9 s while the buffer crept up to 3398 ms. */
    @Test
    fun tricklingMirrorIsLeftAfterFifteenSecondsButAHealthyRebufferIsNot() {
        fun switchedAt(bufferedPerSecond: Long, last: Boolean = false): Int? {
            val decoder = FakeDecoder().apply { state = Player.STATE_BUFFERING; play = true }
            val coordinator = PlayerRecoveryCoordinator()
            coordinator.commitPlan(plan(), null, resetBudget = true)
            if (last) coordinator.selectSource(2)
            for (second in 0..40) {
                val sample = Playback(positionMs = 2402, bufferedMs = 2402 + second * bufferedPerSecond, buffering = true)
                val decision = coordinator.evaluateStall(sample, decoder.player, 1_000L + second * 1_000L, true, AvcFallbacks())
                if (decision is StallDecision.SwitchSource) return second
                assertEquals(StallDecision.None, decision)
                if (sample.bufferedMs - 2402 >= 2_900) return null
            }
            return null
        }
        assertEquals(15, switchedAt(75))
        assertNull(switchedAt(700))
        assertNull("Nothing better to switch to", switchedAt(70, last = true))
    }

    @Test
    fun failedRefreshReleasesInFlightFlagAndReportsPlaybackError() {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders, allowWarmSwitch = false)
        media.streamRefresher = { throw IOException("refresh network down") }
        val info = PlayStreamInfo(
            bvid = "BVfail",
            cid = 9L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/old")),
            audioStreams = emptyList(),
        )
        runBlocking { media.load(info, 80) }
        decoders.single().emitError(httpStatusError(403))
        assertEquals("播放失败 (ERROR_CODE_IO_BAD_HTTP_STATUS)", media.playback.value.error)
    }

    // -------------------------------------------------------------------------
    // 3. Fast stream switching generation isolation & independent budget reset
    // -------------------------------------------------------------------------

    @Test
    fun fastVideoSwitchDropsPendingOldStreamCallbacksAndResetsRecoveryBudget() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        var endedCount = 0
        val media = controller(decoders, allowWarmSwitch = false) { endedCount++ }
        val videoA = PlayStreamInfo(
            bvid = "BV_A",
            cid = 1L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/a1", listOf("https://cdn.example.org/a2"))),
            audioStreams = emptyList(),
        )
        val videoB = PlayStreamInfo(
            bvid = "BV_B",
            cid = 2L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/b1")),
            audioStreams = emptyList(),
        )

        media.load(videoA, 80)
        val firstDecoder = decoders.single()
        // Exhaust codec flush budget on video A.
        firstDecoder.emitError(flushError())
        assertEquals(2, decoders.size)
        val secondDecoder = decoders.last()

        // Queue stale error & ended callbacks on video A without draining Main looper yet.
        secondDecoder.state = Player.STATE_ENDED
        checkNotNull(secondDecoder.listener).onPlaybackStateChanged(Player.STATE_ENDED)
        checkNotNull(secondDecoder.listener).onPlayerError(
            PlaybackException("stale", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED),
        )

        // Rapidly switch to video B before queued callbacks execute.
        secondDecoder.state = Player.STATE_READY
        media.load(videoB, 80, switching = false)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, endedCount)
        assertNull(media.playback.value.error)
        assertEquals("https://cdn.example.org/b1", secondDecoder.urls.last())

        // Video B starts with a completely fresh decoder rebuild budget.
        secondDecoder.emitError(flushError())
        assertEquals(3, decoders.size)
        assertEquals(listOf("https://cdn.example.org/b1"), decoders.last().urls)
        assertNull(media.playback.value.error)
    }

    @Test
    fun staleInFlight403RefreshFromPreviousStreamIsDiscardedAfterStreamSwitch() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        val media = controller(decoders, allowWarmSwitch = false)
        val oldRefreshGate = CompletableDeferred<PlayStreamInfo?>()
        media.streamRefresher = { req ->
            if (req.bvid == "BV_OLD") oldRefreshGate.await() else null
        }

        val oldStream = PlayStreamInfo(
            bvid = "BV_OLD",
            cid = 10L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/old-expired")),
            audioStreams = emptyList(),
        )
        val newStream = PlayStreamInfo(
            bvid = "BV_NEW",
            cid = 20L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/new-active")),
            audioStreams = emptyList(),
        )

        media.load(oldStream, 80)
        val decoder = decoders.single()
        decoder.emitError(httpStatusError(403))

        // Switch to new stream while old 403 refresh is still suspended.
        media.load(newStream, 80, switching = false)
        assertEquals("https://cdn.example.org/new-active", decoder.urls.last())

        // Now complete the stale refresh with an old-stream URL -> must be ignored.
        oldRefreshGate.complete(
            oldStream.copy(videoStreams = listOf(DashStream(80, "https://cdn.example.org/stale-refreshed"))),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            listOf("https://cdn.example.org/old-expired", "https://cdn.example.org/new-active"),
            decoder.urls,
        )
        assertNull(media.playback.value.error)
    }

    @Test
    fun rapidConsecutiveQualitySwitchesCancelEarlierWarmSwitchAndReleaseCandidate() = runTest {
        val decoders = mutableListOf<FakeDecoder>()
        var nextDecoderFactory: () -> FakeDecoder = { FakeDecoder() }
        val media = controller(decoders, allowWarmSwitch = true, factory = { nextDecoderFactory() })

        val base = PlayStreamInfo(
            bvid = "BVswitch",
            cid = 3L,
            currentQn = 64,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(64, "https://cdn.example.org/q64")),
            audioStreams = emptyList(),
        )
        media.load(base, 64)

        val candidate720 = FakeDecoder().apply { state = Player.STATE_BUFFERING }
        val candidate1080 = FakeDecoder().apply { state = Player.STATE_READY }
        nextDecoderFactory = { candidate720 }

        val firstSwitch = launch(start = CoroutineStart.UNDISPATCHED) {
            media.load(
                base.copy(currentQn = 80, videoStreams = listOf(DashStream(80, "https://cdn.example.org/q80"))),
                80,
                switching = true,
            )
        }
        assertEquals(1, candidate720.prepares)

        nextDecoderFactory = { candidate1080 }
        val resolvedQn = media.load(
            base.copy(currentQn = 112, videoStreams = listOf(DashStream(112, "https://cdn.example.org/q112"))),
            112,
            switching = true,
        )
        firstSwitch.join()

        assertEquals(112, resolvedQn)
        assertTrue(firstSwitch.isCancelled)
        assertEquals(1, candidate720.releases)
        assertEquals(0, candidate1080.releases)
        assertEquals(listOf("https://cdn.example.org/q112"), candidate1080.urls)
    }

    @Test
    fun residualCallbacksFromReplacedDecoderAreIgnored() {
        val decoders = mutableListOf<FakeDecoder>()
        var endedCount = 0
        val media = controller(decoders, allowWarmSwitch = false) { endedCount++ }
        val info = PlayStreamInfo(
            bvid = "BVstale",
            cid = 5L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/main", listOf("https://cdn.example.org/bak"))),
            audioStreams = emptyList(),
        )
        runBlocking { media.load(info, 80) }
        val oldDecoder = decoders.single()
        val oldListener = checkNotNull(oldDecoder.listener)

        // Trigger flush rebuild to replace oldDecoder with newDecoder.
        oldDecoder.emitError(flushError())
        assertEquals(2, decoders.size)
        val activeDecoder = decoders.last()
        val preparesBefore = activeDecoder.prepares

        // Simulate rogue/residual callbacks arriving on the old listener after replacement.
        oldListener.onVideoSizeChanged(VideoSize(320, 240))
        oldListener.onPlaybackStateChanged(Player.STATE_ENDED)
        oldListener.onPlayerError(PlaybackException("rogue", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, endedCount)
        assertEquals(preparesBefore, activeDecoder.prepares)
        assertEquals(VideoSize.UNKNOWN, media.videoSize.value)
        assertNull(media.playback.value.error)
    }

    // -------------------------------------------------------------------------
    // 4. PlaybackStatsCollector boundaries & post-release silent safety
    // -------------------------------------------------------------------------

    @Test
    fun statsCollectorCachesImmutableFormatsHandlesUnsetTimesAndClearsCleanly() {
        val collector = PlaybackStatsCollector()
        val decoder = FakeDecoder().apply {
            position = -500L
            duration = C.TIME_UNSET
            buffered = -100L
            play = true
            state = Player.STATE_BUFFERING
            seekable = false
        }
        val videoStream = DashStream(
            id = 80,
            baseUrl = "https://cdn.example.org/v",
            codecs = "hvc1.1",
            width = 1920,
            height = 1080,
            frameRate = "60000/1001",
            bandwidth = 7_500_000,
        )
        val audioStream = DashStream(30280, "https://cdn.example.org/a", codecs = "mp4a.40.2")
        val source = PlaybackSource(
            urls = DashStreamSelector.Source(videoStream.baseUrl, audioStream.baseUrl),
            videoTrack = videoStream,
            audioTrack = audioStream,
            fallbackAudio = false,
        )

        val snap1 = collector.collect(decoder.player, source, error = null)
        assertEquals(0L, snap1.positionMs)
        assertEquals(0L, snap1.durationMs)
        assertEquals(0L, snap1.bufferedMs)
        assertTrue(snap1.playing)
        assertTrue(snap1.buffering)
        assertFalse(snap1.canSeek)
        assertEquals(
            PlaybackStats("1920×1080", "59.94fps", "HEVC", "7.5 Mbps", "AAC", "DASH"),
            snap1.formatStats,
        )

        // Same source & format references return the exact cached PlaybackStats instance.
        val snap2 = collector.collect(decoder.player, source, error = null)
        assertSame(snap1.formatStats, snap2.formatStats)

        // Updating decoder Format invalidates cache; NaN/0 values fall back to track metadata.
        decoder.videoFormat = Format.Builder()
            .setWidth(Format.NO_VALUE)
            .setHeight(Format.NO_VALUE)
            .setFrameRate(Float.NaN)
            .setAverageBitrate(Format.NO_VALUE)
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .build()
        val snap3 = collector.collect(decoder.player, source, error = "err")
        assertNotSame(snap1.formatStats, snap3.formatStats)
        assertEquals("AV1", snap3.formatStats.videoCodec)
        assertEquals("1920×1080", snap3.formatStats.resolution)
        assertEquals("59.94fps", snap3.formatStats.fps)
        assertEquals("err", snap3.error)

        // Clear resets cache and null source produces empty stats.
        collector.clear()
        val snapEmpty = collector.collect(decoder.player, source = null, error = null)
        assertEquals(PlaybackStats(), snapEmpty.formatStats)
    }

    @Test
    fun releaseCancelsPendingWorkAndMakesAllSubsequentCallsAndCallbacksSilent() {
        val decoders = mutableListOf<FakeDecoder>()
        var endedCount = 0
        val media = controller(decoders, allowWarmSwitch = false) { endedCount++ }
        val refreshGate = CompletableDeferred<PlayStreamInfo?>()
        media.streamRefresher = { refreshGate.await() }

        val info = PlayStreamInfo(
            bvid = "BVrel",
            cid = 12L,
            currentQn = 80,
            availableQualities = emptyList(),
            videoStreams = listOf(DashStream(80, "https://cdn.example.org/v1")),
            audioStreams = emptyList(),
        )
        runBlocking { media.load(info, 80) }
        val decoder = decoders.single()
        val capturedListener = checkNotNull(decoder.listener)

        // Start an in-flight 403 refresh and also queue an ended callback.
        decoder.emitError(httpStatusError(403))
        decoder.state = Player.STATE_ENDED
        capturedListener.onPlaybackStateChanged(Player.STATE_ENDED)

        val view = CinemaView(RuntimeEnvironment.getApplication())
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            media.attach(view)
            media.attachSurface(surface)

            media.release()
            assertEquals(1, decoder.releases)
            assertNull(decoder.listener)

            // Complete the stale refresh and drain Main looper after release.
            refreshGate.complete(info)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, endedCount)

            // Residual callbacks on old listener must be silent and never touch the released ExoPlayer.
            capturedListener.onEvents(decoder.player, Player.Events(androidx.media3.common.FlagSet.Builder().build()))
            capturedListener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            capturedListener.onPlaybackStateChanged(Player.STATE_ENDED)
            capturedListener.onRenderedFirstFrame()
            capturedListener.onVideoSizeChanged(VideoSize(640, 360))
            capturedListener.onPlayerError(httpStatusError(403))
            shadowOf(Looper.getMainLooper()).idle()

            // Every control API call after release must be a silent no-op (zero calls to released ExoPlayer).
            media.pause()
            media.resume()
            media.toggle()
            media.seekTo(5_000L)
            media.seekRelative(1_000L)
            media.rewind()
            media.forward()
            media.setSpeed(2f)
            media.setTemporarySpeed(1.5f, 1f)
            media.setMuted(true)
            media.setAspectMode(VideoAspectMode.FILL)
            media.setInteracting(true)
            media.stop()
            media.attach(view)
            media.detach(view)
            media.detachSurface(surface)
            assertFalse(media.retryFromCurrentPosition())
            assertFalse(media.isActivelyPlaying())
            media.release()
            assertEquals(1, decoder.releases)
            assertEquals(0, endedCount)
        } finally {
            surface.release()
            texture.release()
        }
    }
}
