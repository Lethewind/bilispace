@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.state

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.deferredMockDispatcher
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.player.CinemaView
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FlagshipControllerTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val card = VideoCard("BVclip", 18, title = "clip", coverUrl = "", authorName = "up42", authorMid = 42)
    private val requests = CopyOnWriteArrayList<Request>()
    private val release = CountDownLatch(1)
    private var signedIn = true
    private var response: (HttpUrl) -> String? = { null }
    private val http = OkHttpClient.Builder().dispatcher(deferredMockDispatcher()).addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val url = request.url
        val mid = url.queryParameter("mid")
        fun row(id: String) = """{"title":"clip","bvid":"$id"}"""
        val data = when (url.pathSegments.last()) {
            "nav" -> """{"isLogin":$signedIn,"mid":7,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}"""
            "relation" -> """{"attention":false,"like":false,"coin":0,"favorite":false}"""
            "rcmd" -> """{"item":[${row("BVhome")}]}"""
            "toview" -> """{"list":[${row("BVother")}]}"""
            "card" -> """{"card":{"name":"up$mid","face":"//img","sign":"hi"},"follower":8,"following":false}"""
            "search" -> """{"list":{"vlist":[${row("$mid-${url.queryParameter("pn")}")}]}}"""
            "type" -> """{"result":[${row("${url.queryParameter("duration")}-${url.queryParameter("page")}")}]}"""
            "view" -> """{"bvid":"${url.queryParameter("bvid")}","title":"clip","aid":18,
                "pages":[{"cid":23},{"cid":24}],"owner":{"mid":42,"name":"up42"}}"""
            else -> "{}"
        }
        val body = response(url) ?: """{"code":0,"data":$data}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    private val speeds = mutableListOf<Float>()
    private var playing = true
    private fun decoder() = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader,
        arrayOf(ExoPlayer::class.java)) { _, method, args ->
        when (method.name) {
            "getPlaybackState" -> Player.STATE_READY
            "getVideoSize" -> VideoSize.UNKNOWN
            "getVideoFormat", "getAudioFormat" -> null
            "setMediaSource", "setPlayWhenReady", "prepare" -> Unit
            "getPlayWhenReady", "isPlaying" -> playing
            "getCurrentPosition", "getBufferedPosition", "getDuration" -> 0L
            "isCurrentMediaItemSeekable" -> false
            "setPlaybackSpeed" -> speeds.add(args.single() as Float)
            "addListener", "removeListener", "stop", "clearMediaItems", "setVideoTextureView",
            "clearVideoSurface", "release" -> Unit
            else -> error("Unexpected decoder call ${method.name}")
        }
    } as ExoPlayer

    private lateinit var controller: BiliSpaceController
    private val state get() = controller.state.value

    private fun start() {
        if (signedIn) BiliCookieStore(context).save(listOf("SESSDATA=fixture", "bili_jct=test"))
        controller = BiliSpaceController(context, mediaFactory = { _, cookies, ended ->
            BiliMediaPlayerController(cookies, ::decoder, false, ended)
        }) { BiliApiClient(it, http) }
        await { state.recommendItems.isNotEmpty() && (!signedIn || state.watchLaterCount == 1) }
    }

    private fun calls(endpoint: String) = requests.filter { it.url.pathSegments.last() == endpoint }

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!condition()) {
            check(System.nanoTime() < end) { "Timed out: ${requests.map { it.url.encodedPath }}, ${state.errorBanner}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    @After fun close() {
        release.countDown()
        if (::controller.isInitialized) controller.closePlayer()
    }

    @Test fun changingSpaceAndClosingCancelOldProfilesWithoutBlockingVideos() {
        response = { url ->
            if (url.pathSegments.last() == "card" && url.queryParameter("mid") != "42") {
                release.await(8, TimeUnit.SECONDS)
            }
            null
        }
        start()
        fun blockedProfile(mid: Long): Call {
            controller.openUpSpace(mid, "old")
            assertNull(state.upSpaceProfile)
            await { state.upSpaceItems.firstOrNull()?.bvid == "$mid-1" &&
                calls("card").any { it.url.queryParameter("mid") == mid.toString() } }
            return http.dispatcher.runningCalls().single {
                it.request().url.run { pathSegments.last() == "card" && queryParameter("mid") == mid.toString() }
            }
        }
        val first = blockedProfile(1)
        controller.openUpSpace(42, "new")
        assertTrue(first.isCanceled())
        await { state.upSpaceProfile?.mid == 42L && !state.upSpaceLoading }
        assertEquals("42-1", state.upSpaceItems.single().bvid)
        val last = blockedProfile(3)
        controller.closeUpSpace()
        assertTrue(last.isCanceled())
        release.countDown()
        await { http.dispatcher.runningCalls().isEmpty() }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(state.upSpaceMid)
        assertNull(state.upSpaceProfile)
        assertTrue(state.upSpaceItems.isEmpty())
    }

    @Test fun spaceOrderRestartsPaginationAndPreservesQueryUntilAnotherSpaceOpens() {
        start()
        controller.openUpSpace(42, "up")
        await { !state.upSpaceLoading && state.upSpaceProfile != null }
        controller.searchUpSpace(" hi ")
        await { !state.upSpaceLoading }
        controller.loadMoreCurrentTab()
        await { state.upSpaceItems.size == 2 }
        controller.selectUpSpaceOrder(UpSpaceOrder.STOW)
        await { !state.upSpaceLoading }
        assertEquals("42-1", state.upSpaceItems.single().bvid)
        assertEquals("hi", state.upSpaceQuery)
        assertEquals("hi", calls("search").last().url.queryParameter("keyword"))
        assertEquals("stow", calls("search").last().url.queryParameter("order"))
        controller.selectUpSpaceOrder(UpSpaceOrder.STOW)
        assertFalse(state.upSpaceLoading)
        assertEquals(4, calls("search").size)
        assertEquals(1, calls("card").size)
        controller.openUpSpace(9, "new")
        await { !state.upSpaceLoading && state.upSpaceProfile?.mid == 9L }
        assertEquals(UpSpaceOrder.PUBDATE, state.upSpaceOrder)
        assertEquals("", state.upSpaceQuery)
    }

    @Test fun durationOnlyReloadsSubmittedSearchAndStartsAtFirstPage() {
        start()
        controller.updateSearchQuery("clip")
        controller.selectSearchDuration(SearchDuration.UNDER_10)
        assertFalse(state.searchLoading)
        assertFalse(state.searchSubmitted)
        controller.submitSearch("clip")
        await { !state.searchLoading }
        controller.loadMoreCurrentTab()
        await { state.searchResults.size == 2 }
        controller.selectSearchDuration(SearchDuration.OVER_60)
        await { !state.searchLoading }
        assertEquals("4-1", state.searchResults.single().bvid)
        controller.selectSearchDuration(SearchDuration.OVER_60)
        assertFalse(state.searchLoading)
        assertEquals(listOf("1", "1", "4"), calls("type").map { it.url.queryParameter("duration") })
        assertEquals(listOf("clip"), state.searchHistory)
    }

    @Test fun anonymousActionsExplainLoginAndNeverSendWrites() {
        signedIn = false
        start()
        controller.openUpSpace(42, "up")
        await { state.upSpaceProfile != null }
        controller.toggleFollowUpSpace()
        assertTrue(state.errorBanner.orEmpty().contains("登录"))
        controller.dismissErrorBanner()
        controller.toggleCardWatchLater(card)
        assertTrue(state.errorBanner.orEmpty().contains("登录"))
        assertTrue(requests.none { it.method == "POST" })
    }

    @Test fun followCoalescesAndCommitsProfilePlayerAndListOnlyOnSuccess() {
        response = { url ->
            if (url.pathSegments.last() == "modify" && calls("modify").size == 2)
                """{"code":-1,"message":"取关失败"}""" else null
        }
        start()
        controller.openUpSpace(42, "up")
        controller.openVideo(card)
        await { state.upSpaceProfile != null && state.player.detail != null }
        repeat(2) { controller.toggleFollowUpSpace() }
        await { state.upSpaceProfile?.isFollowing == true }
        assertEquals(1, calls("modify").size)
        assertEquals(9L, state.upSpaceProfile!!.followerCount)
        assertTrue(state.player.detail!!.isFollowing)
        assertEquals(FollowedUploader(42, "up42", "https://img", "hi"), state.followingUploaders.single())
        controller.toggleFollowUpSpace()
        await { state.errorBanner == "取关失败" }
        assertTrue(state.player.detail!!.isFollowing)
        assertEquals(9L, state.upSpaceProfile!!.followerCount)
        assertEquals(1, state.followingUploaders.size)
        controller.toggleFollowUpSpace()
        await { state.followingUploaders.isEmpty() }
        assertEquals(8L, state.upSpaceProfile!!.followerCount)
        assertFalse(state.player.detail!!.isFollowing)
        assertFalse(state.upSpaceProfile!!.isFollowing)
        assertNull(state.errorBanner)
    }

    @Test fun delayedPlayerRelationCannotUndoSpaceUnfollowAtZeroFollowers() {
        response = { url ->
            when (url.pathSegments.last()) {
                "card" -> """{"code":0,"data":{"card":{"name":"up42"},"follower":0,"following":true}}"""
                "relation" -> {
                    release.await(8, TimeUnit.SECONDS)
                    """{"code":0,"data":{"attention":true,"like":true,"coin":0}}"""
                }
                else -> null
            }
        }
        start()
        controller.openUpSpace(42, "up")
        controller.openVideo(card)
        await { state.upSpaceProfile != null && calls("relation").isNotEmpty() }
        controller.toggleFollowUpSpace()
        await { state.upSpaceProfile?.isFollowing == false }
        val form = calls("modify").single().body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("42", fields["fid"])
        assertEquals("2", fields["act"])
        release.countDown()
        await { state.player.detail?.isLiked == true }
        assertFalse(state.player.detail!!.isFollowing)
        assertEquals(0L, state.upSpaceProfile!!.followerCount)
    }

    @Test fun delayedProfileCannotUndoPlayerFollow() {
        response = { url ->
            if (url.pathSegments.last() == "card") release.await(8, TimeUnit.SECONDS)
            null
        }
        start()
        controller.openUpSpace(42, "up")
        controller.openVideo(card)
        await { calls("card").isNotEmpty() && state.player.detail != null }
        controller.toggleFollowUp()
        await { state.player.detail!!.isFollowing }
        release.countDown()
        await { state.upSpaceProfile != null }
        assertTrue(state.upSpaceProfile!!.isFollowing)
        assertEquals(9L, state.upSpaceProfile!!.followerCount)
    }

    @Test fun cardAndPlayerSharePendingWritesAndMembership() {
        response = { url ->
            if (url.encodedPath.endsWith("/toview/del") && calls("del").size == 1)
                """{"code":-1,"message":"移出失败"}""" else null
        }
        start()
        controller.openVideo(card)
        await { state.player.detail != null }
        controller.toggleCardWatchLater(card)
        controller.toggleCardWatchLater(card.copy(aid = 0))
        controller.toggleWatchLater()
        await { state.player.isInWatchLater }
        assertEquals(1, calls("add").size)
        assertEquals(2, state.watchLaterCount)
        assertEquals(card, state.watchLaterItems.first())
        controller.toggleCardWatchLater(card)
        controller.removeFromWatchLater(card.aid)
        await { state.errorBanner == "移出失败" }
        assertTrue(state.player.isInWatchLater)
        assertEquals(2, state.watchLaterCount)
        controller.toggleCardWatchLater(card.copy(aid = 0))
        await { !state.player.isInWatchLater }
        assertEquals(2, calls("del").size)
        assertEquals(1, state.watchLaterCount)
        assertEquals("BVother", state.watchLaterItems.single().bvid)
    }

    @Test fun bvidOnlyCardCanBeRemovedWithoutOpeningThePlayer() {
        start()
        val preview = card.copy(aid = 0)
        controller.toggleCardWatchLater(preview)
        await { state.watchLaterCount == 2 }
        controller.toggleCardWatchLater(preview)
        await { state.watchLaterCount == 1 }
        assertEquals("BVother", state.watchLaterItems.single().bvid)
        val form = calls("del").single().body as FormBody
        assertTrue((0 until form.size).any { form.name(it) == "aid" && form.value(it) == "18" })
    }

    @Test fun temporarySpeedOnlyTouchesActiveDecoderAndResetsOnPartAndVideoChanges() {
        start()
        controller.updateSettings { it.copy(defaultSpeed = 1.25f) }
        controller.setTemporarySpeed(2f)
        assertTrue(speeds.isEmpty())
        controller.openVideo(card)
        await { state.player.detail != null }
        controller.setPlaybackSpeed(1.5f)
        speeds.clear()
        controller.setTemporarySpeed(Float.NaN)
        controller.setTemporarySpeed(Float.POSITIVE_INFINITY)
        playing = false
        controller.setTemporarySpeed(2f)
        assertTrue(speeds.isEmpty())
        playing = true
        controller.setTemporarySpeed(0.1f)
        controller.setTemporarySpeed(5f)
        controller.setTemporarySpeed(2f)
        assertEquals(1.5f, state.player.playbackSpeed)
        playing = false
        controller.setTemporarySpeed(null)
        assertEquals(listOf(0.5f, 3f, 2f, 1.5f), speeds)
        playing = true
        controller.setTemporarySpeed(2f)
        controller.setPlaybackSpeed(1.75f)
        assertEquals(1.75f, speeds.last())
        controller.setTemporarySpeed(2f)
        controller.selectPart(1)
        assertEquals(1.75f, speeds.last())
        controller.setTemporarySpeed(2f)
        controller.openVideo(card.copy(bvid = "BVnext"))
        assertEquals(1.25f, speeds.last())
        controller.setTemporarySpeed(2f)
        controller.closePlayer()
        controller.openVideo(card)
        assertEquals(1.25f, speeds.last())
        assertEquals(1.25f, state.settings.defaultSpeed)
        assertEquals(1.25f, BiliSettingsStore(context).load().defaultSpeed)
    }

    @Test fun resetUpdatesRuntimeAndStorageWithoutLosingAccountResumeOrHistory() {
        response = { url ->
            if (url.pathSegments.last() == "playurl") {
                """{"code":0,"data":{"quality":${url.queryParameter("qn")},"durl":[{"url":"https://example.org/movie"}]}}"""
            } else null
        }
        SearchHistoryStore(context).record("关键词")
        PlaybackResumeStore(context).save("BVresume", 3, 12345, 80000)
        start()
        val user = checkNotNull(state.user)
        val cookies = BiliCookieStore(context).header()
        controller.updateSettings { it.copy(defaultSpeed = 1.5f, defaultQualityQn = 64,
            danmakuSettings = DanmakuSettings(showTop = false, blockKeywords = listOf("剧透")),
            subtitlesEnabled = false, sponsorBlockEnabled = false, videoAspectMode = VideoAspectMode.FILL,
            cinemaEnvironment = CinemaEnvironment.STARFIELD, cinemaScreenScale = 0.9f,
            playbackLoopMode = PlaybackLoopMode.SINGLE_LOOP, autoPlayNextPart = false) }
        controller.openVideo(card)
        await { state.player.streamInfo?.currentQn == 64 }
        val view = CinemaView(context)
        controller.media!!.attach(view)
        val frame = view.getChildAt(0) as AspectRatioFrameLayout
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, frame.resizeMode)
        controller.setTemporarySpeed(2f)
        controller.resetSettingsToDefault()
        val defaults = AppSettings()
        await { state.player.streamInfo?.currentQn == defaults.defaultQualityQn }
        assertEquals(defaults, state.settings)
        assertEquals(defaults, BiliSettingsStore(context).load())
        assertEquals(defaults.defaultSpeed, speeds.last())
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, frame.resizeMode)
        with(state.player) {
            assertTrue(isOpen)
            assertEquals(defaults.defaultSpeed, playbackSpeed)
            assertEquals(defaults.defaultQualityQn, selectedQn)
            assertEquals(defaults.danmakuSettings, danmakuSettings)
            assertEquals(defaults.subtitlesEnabled, subtitlesEnabled)
            assertEquals(defaults.sponsorBlockEnabled, sponsorBlockEnabled)
            assertEquals(defaults.videoAspectMode, videoAspectMode)
            assertEquals(defaults.playbackLoopMode, playbackLoopMode)
            assertEquals(defaults.cinemaEnvironment, cinemaEnvironment)
            assertEquals(defaults.cinemaScreenScale, cinemaScreenScale)
        }
        assertEquals(user, state.user)
        assertEquals(cookies, BiliCookieStore(context).header())
        assertEquals(12345L, PlaybackResumeStore(context).get("BVresume", 3)?.positionMs)
        assertEquals(listOf("关键词"), state.searchHistory)
        assertEquals(state.searchHistory, SearchHistoryStore(context).load())
    }
}
