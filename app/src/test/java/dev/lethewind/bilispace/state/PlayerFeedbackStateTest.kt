package dev.lethewind.bilispace.state

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.deferredMockDispatcher
import dev.lethewind.bilispace.model.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackIntentTest : PlaybackControllerFixture() {
    @Test fun rebufferingIsStillPlayingAndAPausedSeekIsNot() {
        start()
        decoder.sample(5_000)
        assertTrue(ui.isPlaying && ui.playbackActive)
        decoder.state = Player.STATE_BUFFERING
        decoder.sample(5_000)
        assertFalse(ui.isPlaying)
        assertTrue("The button must keep offering pause", ui.playbackActive)
        // It really pauses, instead of the "play" it used to show.
        controller.togglePlayPause()
        assertFalse(decoder.play)
        decoder.sample(5_000)
        assertFalse(ui.playbackActive)
        assertTrue(ui.isBuffering)
    }

    @Test fun theNextVideoKeepsTheOpenPanelButAFreshPlayerStartsWithout() {
        start()
        controller.toggleCompanion(CompanionTab.PARTS)
        controller.openVideo(card.copy(bvid = "BVepisode"))
        assertTrue(ui.companionOpen)
        assertEquals(CompanionTab.PARTS, ui.companionTab)
        assertNull(ui.activeCommentThread)
        controller.closePlayer()
        controller.openVideo(card)
        assertFalse(ui.companionOpen)
    }
}

/** State the player shows right after an action, against a scripted server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayerFeedbackStateTest {
    private var signedIn = false
    private var response: (HttpUrl) -> String? = { null }
    private val calls = ConcurrentHashMap<String, Int>()
    private val http = OkHttpClient.Builder().dispatcher(deferredMockDispatcher()).addInterceptor { chain ->
        val url = chain.request().url
        val endpoint = url.pathSegments.last()
        calls.merge(endpoint, 1, Int::plus)
        val body = response(url) ?: when (endpoint) {
            "nav" -> """{"code":0,"data":{"isLogin":$signedIn,"mid":42,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}}"""
            "rcmd" -> """{"code":0,"data":{"item":[{"title":"clip","bvid":"BVone"}]}}"""
            "view" -> """{"code":0,"data":{"title":"clip","bvid":"BVone","aid":18,"cid":23,"owner":{"mid":99},
                "stat":{"like":10,"coin":20,"favorite":30}}}"""
            "list-all" -> """{"code":0,"data":{"list":[{"id":7,"is_default":true,"fav_state":${if (calls["deal"] == 1) 1 else 0}}]}}"""
            "relation" -> if (calls["triple"] != null) """{"code":0,"data":{"like":true,"coin":1,"favorite":true}}"""
                else """{"code":0,"data":{"like":false,"coin":0,"favorite":false,"attention":false}}"""
            else -> """{"code":0,"data":{}}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "Timed out, requests $calls" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun fresh() = BiliSpaceController(RuntimeEnvironment.getApplication()) { BiliApiClient(it, http) }

    private fun watching(verify: (BiliSpaceController, () -> PlayerUiState) -> Unit) {
        val c = fresh()
        await { c.state.value.recommendItems.isNotEmpty() }
        c.openVideo(c.state.value.recommendItems.single())
        try {
            await { c.state.value.player.detail != null && calls["v2"] != null }
            verify(c) { c.state.value.player }
        } finally {
            c.closePlayer()
        }
    }

    private fun signIn() {
        signedIn = true
        BiliCookieStore(RuntimeEnvironment.getApplication()).save(listOf("SESSDATA=test", "bili_jct=example"))
    }

    @Test fun aColdStartIsLoadingUntilTheFirstFeedArrives() {
        val c = fresh()
        assertTrue("Empty and idle would read as no recommendations", c.state.value.recommendLoading)
        await { c.state.value.recommendItems.isNotEmpty() }
        await { !c.state.value.recommendLoading }
    }

    @Test fun leavingBeforeTheFirstFeedStillLoadsItLater() {
        val c = fresh()
        c.selectMainTab(MainNavTab.POPULAR)
        await { !c.state.value.recommendLoading }
        assertNull(calls["rcmd"])
        c.selectMainTab(MainNavTab.RECOMMEND)
        await { c.state.value.recommendItems.isNotEmpty() }
    }

    @Test fun subtitlesCanBeSwitchedBackOnFromThePlayer() {
        response = { url ->
            when {
                url.pathSegments.last() == "v2" ->
                    """{"code":0,"data":{"subtitle":{"subtitles":[{"lan":"ai-zh","subtitle_url":"//i.hdslb.com/cue"}]}}}"""
                url.pathSegments.last() == "cue" -> """{"body":[{"from":0,"to":9,"content":"你好"}]}"""
                else -> null
            }
        }
        // The previous video was left with subtitles off.
        val before = fresh()
        await { before.state.value.recommendItems.isNotEmpty() }
        before.toggleSubtitles()
        watching { c, player ->
            assertFalse(player().subtitlesEnabled)
            await { player().subtitleAvailable }
            assertNull("The text itself is fetched on demand", calls["cue"])
            c.toggleSubtitles()
            await { player().subtitleText == "你好" }
            assertTrue(player().subtitleAvailable)
        }
    }

    @Test fun videosWithoutTracksStillSaySo() = watching { _, player ->
        await { !player().danmakuLoading }
        assertFalse(player().subtitleAvailable)
    }

    @Test fun failedDanmakuCanBeRequestedAgain() {
        response = { url ->
            when (url.pathSegments.last()) {
                "view" -> """{"code":0,"data":{"title":"clip","bvid":"BVone","aid":18,"cid":23,"duration":120,"owner":{"mid":99},"stat":{"like":10,"coin":20,"favorite":30}}}"""
                "23.xml" -> if (calls["23.xml"]!! < 3) throw java.io.IOException("offline")
                    else """<i><d p="1.5,1,25,16777215,0,0,a,7">云海</d></i>"""
                else -> null
            }
        }
        watching { c, player ->
            await { !player().danmakuLoading }
            assertTrue(player().danmakuList.isEmpty())
            c.dismissToast()
            repeat(2) { c.retryDanmaku() }
            assertTrue(player().danmakuLoading)
            await { !player().danmakuLoading }
            assertEquals("弹幕加载失败", player().toastMessage)
            assertEquals("Repeated taps share one request", 2, calls["23.xml"])
            c.retryDanmaku()
            await { player().danmakuList.map { it.text } == listOf("云海") && player().highEnergyCurve.isNotEmpty() }
        }
    }

    @Test fun tripleReadsBackOnceAndDoesNotDuplicateOverlappingWrites() {
        signIn()
        response = { url ->
            if (url.pathSegments.last() == "relation" && calls["triple"] != null) {
                """{"code":0,"data":{"like":true,"coin":0,"favorite":true}}"""
            } else null
        }
        watching { c, player ->
            c.tripleAction()
            c.tripleAction()
            c.giveCoin()
            c.toggleLike()
            await { player().toastMessage == "已同步互动状态" }
            val detail = requireNotNull(player().detail)
            assertTrue(detail.isLiked)
            assertFalse(detail.isCoined)
            assertTrue(detail.isFavorited)
            assertEquals(listOf(11L, 20L, 31L), listOf(detail.likeCount, detail.coinCount, detail.favoriteCount))
            c.tripleAction()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, calls["triple"])
            assertEquals(2, calls["relation"])
            assertNull(calls["add"])
            assertNull(calls["like"])
        }
    }

    @Test fun failedTripleNeedsAnotherExplicitPressAfterLockExpires() {
        signIn()
        response = { url ->
            if (url.pathSegments.last() == "triple" && calls["triple"] == 1)
                """{"code":-1,"message":"三连失败"}""" else null
        }
        watching { c, player ->
            c.tripleAction()
            await { player().toastMessage == "三连失败" }
            assertFalse(player().detail!!.isCoined)
            c.tripleAction()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            assertEquals(1, calls["triple"])
            c.tripleAction()
            await { player().detail!!.isCoined }
            assertEquals(2, calls["triple"])
        }
    }

    @Test fun switchingPartsDuringRelationLoadInvalidatesConfirmedTriple() {
        signIn()
        val gate = CountDownLatch(1)
        response = { url -> when (url.pathSegments.last()) {
            "view" -> """{"code":0,"data":{"bvid":"BVone","title":"clip","aid":18,"pages":[{"cid":23},{"cid":24}]}}"""
            "relation" -> {
                gate.await(5, TimeUnit.SECONDS)
                """{"code":0,"data":{"like":true,"coin":0}}"""
            }
            else -> null
        } }
        watching { c, player ->
            try {
                await { calls["relation"] == 1 }
                c.tripleAction()
                c.selectPart(1)
                assertEquals(1, player().currentPartIndex)
            } finally {
                gate.countDown()
            }
            await { player().detail!!.isLiked }
            assertNull(calls["triple"])
        }
    }

    @Test fun countsFollowTheirIcons() {
        signIn()
        watching { c, player ->
            await { player().defaultFavorite != null }
            c.toggleFavorite()
            await { player().detail!!.isFavorited }
            assertEquals(31L, player().detail!!.favoriteCount)
            c.tripleAction()
            await { player().detail!!.isLiked }
            val detail = player().detail!!
            assertEquals("Already saved, so only the other two move", listOf(11L, 21L, 31L),
                listOf(detail.likeCount, detail.coinCount, detail.favoriteCount))
            c.toggleFavorite()
            await { !player().detail!!.isFavorited }
            assertEquals(30L, player().detail!!.favoriteCount)
        }
    }

    @Test fun onlyAcceptedMessagesAreCountedAsSent() {
        response = { if (it.pathSegments.last() in setOf("post", "add")) """{"code":-1,"message":"发送失败"}""" else null }
        watching { c, player ->
            c.sendDanmaku("未登录")
            c.postComment("未登录")
            assertEquals(0 to 0, player().danmakuSent to player().commentsSent)
        }
        signIn()
        calls.clear()
        watching { c, player ->
            await { !player().commentsLoading }
            c.sendDanmaku("失败")
            await { !player().danmakuSending }
            c.postComment("失败")
            await { !player().commentSending }
            assertEquals("发送失败", player().toastMessage)
            assertEquals(0 to 0, player().danmakuSent to player().commentsSent)
            response = { null }
            c.sendDanmaku("成功")
            await { !player().danmakuSending }
            c.postComment("成功")
            await { !player().commentSending }
            assertEquals(1 to 1, player().danmakuSent to player().commentsSent)
        }
    }

    @Test fun switchingAutoSkipSaysWhichWayItWent() = watching { c, player ->
        c.toggleSponsorBlock()
        assertFalse(player().sponsorBlockEnabled)
        assertEquals("已关闭自动跳过恰饭", player().toastMessage)
        c.toggleSponsorBlock()
        assertEquals("已开启自动跳过恰饭", player().toastMessage)
    }

    @Test fun relatedVideosAreLoadingUntilAnswered() {
        val release = CountDownLatch(1)
        response = { if (it.pathSegments.last() == "related") { release.await(8, TimeUnit.SECONDS); null } else null }
        try {
            watching { _, player ->
                await { calls["related"] != null }
                assertTrue("Not answered yet, so not empty yet", player().relatedLoading)
                release.countDown()
                await { !player().relatedLoading }
                assertTrue(player().relatedVideos.isEmpty())
            }
        } finally {
            release.countDown()
        }
    }
}
