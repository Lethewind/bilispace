package dev.lethewind.bilispace

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.PlaybackResumeStore
import dev.lethewind.bilispace.ui.BiliImageCache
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

// An in-memory response can otherwise resume the caller inline, before a second click
// or a pending-state assertion. Start mock I/O on the next Robolectric main-loop turn.
internal fun deferredMockDispatcher(): Dispatcher {
    val main = Handler(Looper.getMainLooper())
    val workers = Dispatcher().executorService
    return Dispatcher(object : ExecutorService by workers {
        override fun execute(command: Runnable) {
            main.post { workers.execute(command) }
        }
    })
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowseNavigationTest {
    private var signedIn = false
    private var response: (HttpUrl) -> String? = { null }
    private val calls = ConcurrentHashMap<String, Int>()
    private val http = OkHttpClient.Builder().dispatcher(deferredMockDispatcher()).addInterceptor { chain ->
        val request = chain.request()
        val endpoint = request.url.pathSegments.last()
        val number = calls.merge(endpoint, 1, Int::plus)
        val card = """[{"title":"clip","bvid":"BV$endpoint$number"}]"""
        val data = when (endpoint) {
            "nav" -> """{"isLogin":$signedIn,"mid":42,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}"""
            "view" -> """{"title":"clip","bvid":"BVrcmd1","aid":18,"cid":23,"owner":{"mid":99}}"""
            "list-all" -> """{"list":[{"id":7,"is_default":true,"fav_state":0}]}"""
            "relation" -> if (calls["triple"] != null) """{"like":true,"coin":1,"favorite":true}"""
                else """{"like":false,"coin":0,"favorite":false,"attention":false}"""
            "rcmd" -> """{"item":$card}"""
            "all" -> """{"items":$card}"""
            "search" -> """{"list":{"vlist":$card}}"""
            "type" -> """{"result":$card}"""
            else -> """{"list":$card}"""
        }
        val body = response(request.url) ?: if (endpoint == "popular" && number == 2) """{"code":-1}""" else """{"code":0,"data":$data}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "Timed out, requests $calls" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun controller() = BiliSpaceController(RuntimeEnvironment.getApplication()) { BiliApiClient(it, http) }
        .also { c -> await { c.state.value.recommendItems.isNotEmpty() } }

    @Test fun aspectPersistsButStatsOverlayEndsWithTheWindow() {
        val c = controller()
        c.setVideoAspectMode(VideoAspectMode.RATIO_21_9)
        val restored = controller()
        fun player() = restored.state.value.player
        assertEquals(VideoAspectMode.RATIO_21_9, player().videoAspectMode)
        restored.openVideo(restored.state.value.recommendItems.first())
        try {
            assertEquals(VideoAspectMode.RATIO_21_9, player().videoAspectMode)
            assertFalse(player().statsOverlayVisible)
            restored.windowActions.toggleStatsOverlay()
            assertTrue(player().statsOverlayVisible)
            restored.toggleStatsOverlay()
            assertFalse(player().statsOverlayVisible)
            restored.toggleStatsOverlay()
        } finally {
            restored.closePlayer()
        }
        assertFalse(player().statsOverlayVisible)
        assertEquals(PlaybackStats(), player().playbackStats)
        assertEquals(VideoAspectMode.RATIO_21_9, player().videoAspectMode)
    }

    @Test fun bvidJumpCancelsStaleTagsAndTagSearchReturnsToBrowse() {
        val first = "BV1xx411c7mD"
        val second = "BV1Ab0123456"
        val release = CountDownLatch(1)
        response = { url ->
            val id = url.queryParameter("bvid")
            when (url.pathSegments.last()) {
                "view" -> """{"code":0,"data":{"title":"clip","bvid":"$id","aid":18,"cid":23}}"""
                "tag" -> if (id == first) {
                    release.await(5, TimeUnit.SECONDS)
                    """{"code":0,"data":[{"tag_name":"旧标签"}]}"""
                } else """{"code":0,"data":[{"tag_name":"现场"}]}"""
                else -> null
            }
        }
        val c = controller()
        fun player() = c.state.value.player
        try {
            for (invalid in listOf("", "bv1xx411c7mD", "BV2xx411c7mD", "BV1xx411c7m", "BV1xx411c7mDx", "BV1xx411c7m-")) {
                c.openVideoByBvid(invalid)
                assertFalse(player().isOpen)
            }
            c.windowActions.openVideoByBvid("  $first  ")
            await { calls["tag"] == 1 && calls["playurl"] != null }
            assertEquals(first, player().detail?.bvid)
            val oldCall = http.dispatcher.runningCalls().single { it.request().url.pathSegments.last() == "tag" }
            c.openVideoByBvid(first)
            assertEquals("已在播放该视频", player().toastMessage)
            assertEquals(1, calls["view"])
            c.openVideoByBvid(second)
            assertTrue(oldCall.isCanceled())
            await { player().detail?.tags == listOf("现场") }
            release.countDown()
            await { oldCall !in http.dispatcher.runningCalls() }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(second, player().detail?.bvid)
            assertEquals(listOf("现场"), player().detail?.tags)
            c.searchTag("  ")
            assertTrue(player().isOpen)
            c.windowActions.searchTag(" 现场 ")
            assertFalse(player().isOpen)
            assertEquals(MainNavTab.SEARCH, c.state.value.activeTab)
            assertEquals("现场", c.state.value.searchQuery)
            assertTrue(c.state.value.searchSubmitted)
            await { c.state.value.searchResults.isNotEmpty() }
        } finally {
            release.countDown()
            c.closePlayer()
        }
    }

    @Test fun playbackPreferencesAndResumeEntriesSurviveRecreationIndependently() {
        val context = RuntimeEnvironment.getApplication()
        val c = controller()
        c.updateSettings { it.copy(autoPlayRelated = false, resumePlaybackEnabled = false,
            danmakuSettings = DanmakuSettings(showTop = false, showBottom = false,
                showColor = false, blockKeywords = listOf("剧透"))) }
        PlaybackResumeStore(context).save("BV1", 7L, 12_345L, 80_000L)
        assertEquals(c.state.value.settings, controller().state.value.settings)
        assertEquals(12_345L, PlaybackResumeStore(context).get("BV1", 7L)?.positionMs)
    }

    @Test fun dynamicFilterKeepsFullOrderCursorAndAllUploaderChips() {
        signedIn = true
        fun row(mid: Int, id: String) = """{"modules":{
            "module_author":{"mid":$mid,"name":"up$mid","face":"//face/$mid"},
            "module_dynamic":{"major":{"archive":{"title":"clip","bvid":"$id"}}}}}"""
        response = { url ->
            if (url.pathSegments.last() != "all") null
            else if (url.queryParameter("offset") == "next") {
                """{"code":0, "data":{"items":[${row(2, "b")},${row(1, "d")},${row(3, "e")}], "has_more":false}}"""
            } else """{"code":0, "data":{"items":[${row(1, "a")},${row(2, "b")},${row(1, "c")}], "offset":"next"}}"""
        }
        val c = controller()
        fun ids() = c.state.value.dynamicItems.map { it.bvid }
        c.selectMainTab(MainNavTab.DYNAMIC)
        await { !c.state.value.dynamicLoading }
        val all = c.state.value.dynamicItems
        assertEquals(listOf("a", "b", "c"), ids())
        assertEquals(DynamicUploaderChip(1, "up1", "https://face/1"), c.state.value.dynamicUploaders.first())
        c.selectDynamicUploader(2L)
        assertEquals(listOf("b"), ids())
        c.selectDynamicUploader(null)
        assertSame(all, c.state.value.dynamicItems)
        c.selectDynamicUploader(1L)
        c.loadMoreCurrentTab()
        await { !c.state.value.dynamicLoading }
        assertEquals(listOf("a", "c", "d"), ids())
        assertEquals(listOf(1L, 2L, 3L), c.state.value.dynamicUploaders.map { it.mid })
        c.selectDynamicUploader(null)
        assertEquals(listOf("a", "b", "c", "d", "e"), ids())
        c.loadMoreCurrentTab()
        assertEquals(2, calls["all"])
        c.logout()
        assertTrue(c.state.value.dynamicUploaders.isEmpty())
        c.selectDynamicUploader(null)
        assertTrue(ids().isEmpty())
    }

    @Test fun foldersCacheItemsAndPaginationIncludingEmptyFolders() {
        signedIn = true
        response = { url ->
            when (url.encodedPath) {
                "/x/v3/fav/folder/created/list-all" -> if (url.queryParameter("up_mid") == "42") {
                    """{"code":0,"data":{"list":[{"id":1,"title":"长视频","media_count":7},
                        {"id":2},{"id":3},{"id":3},{"id":0},null]}}"""
                } else null
                "/x/v3/fav/resource/list" -> {
                    val id = url.queryParameter("media_id")
                    val page = url.queryParameter("pn")
                    if (id == "3") """{"code":0,"data":{"medias":null}}"""
                    else """{"code":0,"data":{"medias":[{"type":2,"title":"clip","bvid":"BV$id-$page"},
                        {"type":12,"title":"audio","bvid":"bad"}]}}"""
                }
                else -> null
            }
        }
        val c = controller()
        fun videos(): List<String> {
            await { !c.state.value.libraryLoading }
            return c.state.value.favItems.map { it.bvid }
        }
        c.selectLibrarySubTab(LibrarySubTab.FAVORITES)
        assertEquals(listOf("BV1-1"), videos())
        assertEquals(3, c.state.value.favoriteFolders.size)
        assertEquals(FavoriteFolder(1, "长视频", 7), c.state.value.favoriteFolders.first())
        c.loadMoreCurrentTab()
        assertEquals(listOf("BV1-1", "BV1-2"), videos())
        c.selectFavoriteFolder(2)
        assertEquals(listOf("BV2-1"), videos())
        assertEquals(2L, c.state.value.selectedFavoriteFolderId)
        c.selectFavFolder(3)
        assertTrue(videos().isEmpty())
        c.selectFavoriteFolder(1)
        assertEquals(listOf("BV1-1", "BV1-2"), videos())
        c.loadMoreCurrentTab()
        assertEquals(listOf("BV1-1", "BV1-2", "BV1-3"), videos())
        c.selectFavoriteFolder(3)
        assertTrue(videos().isEmpty())
        c.selectFavoriteFolder(2)
        assertEquals(listOf("BV2-1"), videos())
        assertEquals(1, calls["list-all"])
        assertEquals(5, calls["list"])
        c.refreshCurrentTab()
        assertEquals(listOf("BV2-1"), videos())
        assertEquals(2, calls["list-all"])
        assertEquals(6, calls["list"])
    }

    @Test fun metadataWithoutSubtitlesAndDanmakuRefilterWithoutRefetch() {
        response = { url ->
            when (url.encodedPath) {
                "/x/player/wbi/v2" -> """{"code":0,"data":{"view_points":[{"from":0,"to":30,"content":"开场"}]}}"""
                "/23.xml" -> """<i><d p="1,1,25,16777215">keep</d><d p="2,1,25,255">blue</d></i>"""
                else -> null
            }
        }
        val c = controller()
        c.updateSettings { it.copy(subtitlesEnabled = false, danmakuSettings = DanmakuSettings(showColor = false)) }
        c.openVideo(c.state.value.recommendItems.first())
        try {
            await { c.state.value.player.run { chapters.isNotEmpty() && danmakuList.isNotEmpty() } }
            assertEquals("开场", c.state.value.player.chapters.single().title)
            assertEquals("keep", c.state.value.player.danmakuList.single().text)
            c.updateDanmakuSettings { it.copy(showColor = true, blockKeywords = listOf("KEEP")) }
            assertEquals("blue", c.state.value.player.danmakuList.single().text)
            c.updateDanmakuSettings { DanmakuSettings() }
            assertEquals(2, c.state.value.player.danmakuList.size)
            c.toggleSubtitles()
            assertEquals(1, calls["23.xml"])
            assertEquals(1, calls["v2"])
        } finally {
            c.closePlayer()
        }
    }

    @Test fun returnFromVideoSettingsAndUploaderKeepsRecommendation() {
        val c = controller()
        val original = c.state.value.recommendItems
        c.openVideo(original.single())
        try {
            assertTrue(c.state.value.player.isOpen)
        } finally {
            c.closePlayer()
        }
        c.selectMainTab(MainNavTab.RECOMMEND)
        c.openSettings()
        assertTrue(c.state.value.settingsOpen)
        c.closeSettings()
        assertFalse(c.state.value.settingsOpen)
        c.openSettings()
        c.selectMainTab(MainNavTab.RECOMMEND)
        assertFalse(c.state.value.settingsOpen)
        c.openUpSpace(42)
        await { !c.state.value.upSpaceLoading }
        c.closeUpSpace()
        await { !c.state.value.recommendLoading }
        assertSame(original, c.state.value.recommendItems)
        assertEquals(1, calls["rcmd"])
    }

    private fun signedInPlayer(): BiliSpaceController {
        signedIn = true
        BiliCookieStore(RuntimeEnvironment.getApplication()).save(listOf("SESSDATA=test", "bili_jct=example"))
        val c = controller()
        await { c.state.value.watchLaterCount == 1 }
        c.openVideo(c.state.value.recommendItems.single())
        await { c.state.value.player.detail != null }
        return c
    }

    @Test fun independentActionsStartTogetherAndRepeatedLikesCoalesceUntilCompletion() {
        val c = signedInPlayer()
        try {
            await { c.state.value.player.defaultFavorite != null }
            c.toggleLike()
            c.toggleLike()
            c.giveCoin()
            c.toggleFavorite()
            c.toggleFollowUp()
            await { c.state.value.player.detail!!.run { isLiked && isCoined && isFavorited && isFollowing } }
            for (endpoint in listOf("like", "add", "deal", "modify")) assertEquals(1, calls[endpoint])
            c.toggleLike()
            await { !c.state.value.player.detail!!.isLiked }
            assertEquals(2, calls["like"])
        } finally {
            c.closePlayer()
        }
    }

    @Test fun tripleAndWatchLaterUpdateLocallyAndLogoutClearsAccountState() {
        val c = signedInPlayer()
        try {
            assertFalse(c.state.value.player.isInWatchLater)
            c.tripleAction()
            c.addToWatchLater()
            await { c.state.value.player.run { isInWatchLater && detail!!.run { isLiked && isCoined && isFavorited } } }
            c.addToWatchLater()
            assertEquals(1, calls["triple"])
            assertEquals(1, calls["add"])
            assertEquals(2, c.state.value.watchLaterCount)
            assertEquals("BVrcmd1", c.state.value.watchLaterItems.first().bvid)
            c.closePlayer()
            c.openVideo(c.state.value.recommendItems.single())
            await { c.state.value.player.detail != null }
            assertTrue(c.state.value.player.isInWatchLater)
            c.logout()
            assertNull(c.state.value.user)
            assertEquals(0, c.state.value.watchLaterCount)
            assertFalse(c.state.value.player.isInWatchLater)
            assertEquals("", BiliCookieStore(RuntimeEnvironment.getApplication()).csrf)
        } finally {
            c.closePlayer()
        }
    }

    @Test fun guestsNeverRequestAccountTabsEvenOnRefreshOrAppend() {
        val c = controller()
        c.selectMainTab(MainNavTab.POPULAR)
        await { !c.state.value.popularLoading }
        c.refreshCurrentTab()
        await { !c.state.value.popularLoading }
        assertNotNull(c.state.value.errorBanner)
        c.selectMainTab(MainNavTab.DYNAMIC)
        c.refreshCurrentTab()
        c.loadMoreCurrentTab()
        assertFalse(c.state.value.dynamicLoading)
        assertNull(c.state.value.errorBanner)
        for (tab in LibrarySubTab.entries) {
            c.selectLibrarySubTab(tab)
            c.refreshCurrentTab()
            c.loadMoreCurrentTab()
            assertFalse(c.state.value.libraryLoading)
            assertNull(c.state.value.errorBanner)
        }
        for (endpoint in listOf("all", "cursor", "toview", "list-all")) assertNull(calls[endpoint])
    }

    @Test fun repeatNavigationDoesNotRefetchAndOnlyRefreshReplacesTop() {
        signedIn = true
        val c = controller()
        repeat(3) {
            c.selectMainTab(MainNavTab.POPULAR)
            c.selectMainTab(MainNavTab.POPULAR)
            await { !c.state.value.popularLoading }
            c.selectMainTab(MainNavTab.DYNAMIC)
            await { !c.state.value.dynamicLoading }
            c.selectMainTab(MainNavTab.RECOMMEND)
            await { !c.state.value.recommendLoading }
        }
        assertEquals(1, calls["popular"])
        assertEquals(1, calls["all"])
        assertEquals(1, calls["rcmd"])
        c.loadMoreCurrentTab()
        await { !c.state.value.recommendLoading }
        assertEquals(listOf("BVrcmd1", "BVrcmd2"), c.state.value.recommendItems.map { it.bvid })
        c.refreshCurrentTab()
        await { !c.state.value.recommendLoading }
        assertEquals(3, calls["rcmd"])
        assertEquals("BVrcmd3", c.state.value.recommendItems.single().bvid)
    }

    @Test fun categoryChangeReloadsPopularButRepeatedSelectionAndReturnKeepBothLists() {
        val c = controller()
        val original = c.state.value.recommendItems
        c.selectCategory(VideoCategory.TECH)
        await { !c.state.value.popularLoading }
        c.selectMainTab(MainNavTab.RECOMMEND)
        c.selectCategory(VideoCategory.TECH)
        await { !c.state.value.popularLoading }
        assertEquals(1, calls["v2"])
        c.selectCategory(VideoCategory.MUSIC)
        await { !c.state.value.popularLoading }
        assertEquals(2, calls["v2"])
        assertSame(original, c.state.value.recommendItems)
    }

    @Test fun cinemaSettingsReachCurrentPlayerAndFreshController() {
        val c = controller()
        c.updateSettings { it.copy(alwaysShowPlayerControls = true) }
        c.setCinemaEnvironment(CinemaEnvironment.STARFIELD)
        c.setCinemaScreenScale(1.25f)
        c.setVideo3dMode(Video3dMode.SIDE_BY_SIDE)
        val current = c.state.value.player
        assertEquals(CinemaEnvironment.STARFIELD, current.cinemaEnvironment)
        assertEquals(1.25f, current.cinemaScreenScale)
        assertEquals(Video3dMode.SIDE_BY_SIDE, current.video3dMode)
        val restored = controller()
        assertEquals(c.state.value.settings, restored.state.value.settings)
        restored.openVideo(restored.state.value.recommendItems.first())
        try {
            val player = restored.state.value.player
            assertEquals(Video3dMode.MONO, player.video3dMode)
            assertEquals(1.25f, player.cinemaScreenScale)
            assertEquals(CinemaEnvironment.STARFIELD, player.cinemaEnvironment)
        } finally {
            restored.closePlayer()
        }
    }

    @Test fun failedRefreshDoesNotTurnAppendIntoReplacement() {
        val c = controller()
        c.selectMainTab(MainNavTab.POPULAR)
        await { !c.state.value.popularLoading }
        c.refreshCurrentTab()
        await { !c.state.value.popularLoading }
        assertNotNull(c.state.value.errorBanner)
        c.loadMoreCurrentTab()
        await { !c.state.value.popularLoading }
        assertEquals(listOf("BVpopular1", "BVpopular3"), c.state.value.popularItems.map { it.bvid })
    }

    @Test fun searchAndLibraryKeepSeparateCaches() {
        signedIn = true
        val c = controller()
        c.submitSearch("电影")
        await { !c.state.value.searchLoading }
        c.selectLibrarySubTab(LibrarySubTab.HISTORY)
        await { !c.state.value.libraryLoading }
        c.selectLibrarySubTab(LibrarySubTab.WATCH_LATER)
        await { !c.state.value.libraryLoading }
        c.selectLibrarySubTab(LibrarySubTab.HISTORY)
        await { !c.state.value.libraryLoading }
        c.selectMainTab(MainNavTab.SEARCH)
        await { !c.state.value.searchLoading }
        assertEquals(1, calls["type"])
        assertEquals(1, calls["cursor"])
        c.selectSearchOrder(SearchOrder.CLICK)
        await { !c.state.value.searchLoading }
        assertEquals(2, calls["type"])
    }

    @Test fun historyIsLocalBoundedRecentAndIndependentOfLoginAndSettings() {
        val c = controller()
        assertTrue(c.state.value.settings.highEnergyBarEnabled)
        c.updateSettings { it.copy(highEnergyBarEnabled = false) }
        repeat(18) { c.submitSearch(" 词$it ") }
        c.submitSearch("词5")
        c.submitSearch("  ")
        val expected = (listOf("词5") + (17 downTo 2).map { "词$it" }).distinct()
        assertEquals(expected, c.state.value.searchHistory)
        await { !c.state.value.searchLoading }
        val restored = controller()
        assertFalse(restored.state.value.settings.highEnergyBarEnabled)
        assertEquals(expected, restored.state.value.searchHistory)
        restored.removeSearchHistory(" 词5 ")
        restored.logout()
        assertEquals(expected.drop(1), restored.state.value.searchHistory)
        val next = controller()
        assertEquals(expected.drop(1), next.state.value.searchHistory)
        next.clearSearchHistory()
        next.updateSettings { it.copy(highEnergyBarEnabled = true) }
        val empty = controller()
        assertTrue(empty.state.value.settings.highEnergyBarEnabled)
        assertTrue(empty.state.value.searchHistory.isEmpty())
    }

    @Test fun guestInteractionsAreRejectedAndPickerOpensLogin() {
        val c = controller()
        c.openVideo(c.state.value.recommendItems.single())
        try {
            await { c.state.value.player.detail != null }
            c.sendDanmaku("hello")
            assertEquals("请先登录再发弹幕", c.state.value.player.toastMessage)
            c.postComment("hello")
            assertTrue(c.state.value.player.toastMessage!!.contains("登录"))
            c.toggleCommentLike(7)
            assertTrue(c.state.value.player.toastMessage!!.contains("登录"))
            c.openFavoritePicker()
            assertTrue(c.state.value.qrLogin.visible)
            assertFalse(c.state.value.player.favoritePickerVisible)
            for (path in listOf("post", "add", "action", "list-all")) assertNull(calls[path])
        } finally {
            c.closePlayer()
        }
    }

    private val parts = """{"code":0,"data":{"title":"clip","bvid":"BVrcmd1","aid":18,
        "pages":[{"cid":23,"duration":64},{"cid":24,"duration":64}]}}"""

    @Test fun sendBeforeXmlRetainsSelfAndDensityFallsBackOnlyForMissingPbp() {
        val releaseXml = CountDownLatch(1)
        response = { url ->
            when (url.pathSegments.last()) {
                "view" -> parts
                "data" -> if (url.queryParameter("cid") == "23") "" else """{"events":{"default":[2,0]}}"""
                "23.xml" -> {
                    releaseXml.await(5, TimeUnit.SECONDS)
                    """<i><d p="32,1,25,1">a</d><d p="32,1,25,1">b</d></i>"""
                }
                "24.xml" -> """<i><d p="60,1,25,1">c</d></i>"""
                "post" -> if (calls["post"] == 2) """{"code":-1,"message":"发送失败"}""" else null
                else -> null
            }
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        try {
            c.sendDanmaku("  ")
            assertTrue(player().toastMessage!!.contains("空"))
            c.sendDanmaku("字".repeat(101))
            assertTrue(player().toastMessage!!.contains("100"))
            assertNull(calls["post"])
            val position = c.playbackPositionMs.value
            c.sendDanmaku(" 好 ", DanmakuMode.TOP, 0xff123456.toInt())
            c.sendDanmaku("重复")
            assertTrue(player().danmakuSending)
            await { !player().danmakuSending }
            assertEquals("弹幕已发送", player().toastMessage)
            val self = player().danmakuList.single()
            assertTrue(self.id < 0)
            assertEquals(DanmakuItem(self.id, position, DanmakuMode.TOP, 25, 0x123456, "好", true), self)
            assertEquals(1, calls["post"])
            releaseXml.countDown()
            await { player().highEnergyCurve.size == 64 }
            assertEquals(1f, player().highEnergyCurve[32])
            assertEquals(self, player().danmakuList.first())
            assertEquals(3, player().danmakuList.size)
            c.updateDanmakuSettings { it.copy(showTop = false) }
            assertFalse(player().danmakuList.any { it.isSelf })
            c.updateDanmakuSettings { it.copy(showTop = true) }
            c.sendDanmaku("失败")
            await { !player().danmakuSending }
            assertEquals("发送失败", player().toastMessage)
            assertEquals(3, player().danmakuList.size)
            c.selectPart(1)
            assertTrue(player().highEnergyCurve.isEmpty())
            await { player().highEnergyCurve.size == 64 && player().danmakuList.isNotEmpty() }
            assertEquals("c", player().danmakuList.single().text)
            assertEquals(1f, player().highEnergyCurve.first())
            assertEquals(0f, player().highEnergyCurve.last())
        } finally {
            releaseXml.countDown()
            c.closePlayer()
        }
    }

    @Test fun switchingPartsCancelsOldGraphAndDoesNotGatePlaybackRequests() {
        val release = CountDownLatch(1)
        response = { url ->
            when (url.pathSegments.last()) {
                "view" -> parts
                "data" -> if (url.queryParameter("cid") == "23") {
                    release.await(5, TimeUnit.SECONDS)
                    """{"events":{"default":[2,0]}}"""
                } else """{"events":{"default":[0,2]}}"""
                else -> null
            }
        }
        val c = signedInPlayer()
        try {
            await { calls["playurl"] != null && calls["data"] != null }
            val old = http.dispatcher.runningCalls().single { it.request().url.host == "bvc.bilivideo.com" }
            c.selectPart(1)
            assertTrue(old.isCanceled())
            release.countDown()
            await { c.state.value.player.highEnergyCurve.size == 64 }
            assertEquals(1f, c.state.value.player.highEnergyCurve.last())
        } finally {
            release.countDown()
            c.closePlayer()
        }
    }

    private fun comments(url: HttpUrl): String? = when (url.pathSegments.last()) {
        "main" -> when {
            url.queryParameter("mode") == "2" -> """{"code":0,"data":{"replies":[{"rpid":55}]}}"""
            url.queryParameter("next") == "8" -> """{"code":0,"data":{"cursor":{"is_end":true},
                "replies":[{"rpid":2},{"rpid":3}]}}"""
            else -> """{"code":0,"data":{"cursor":{"next":8},"top":{"upper":{"rpid":1}},
                "replies":[{"rpid":2,"like":4,"rcount":2,"replies":[{"rpid":9,"like":1,"action":1}]}]}}"""
        }
        "reply" -> if (url.queryParameter("pn") == "1") {
            """{"code":0,"data":{"page":{"num":1,"count":11},"replies":[{"rpid":9,"like":4,"action":1}]}}"""
        } else """{"code":0,"data":{"page":{"num":2,"count":11},"replies":[{"rpid":9},{"rpid":10}]}}"""
        "add" -> """{"code":0,"data":{"reply":{"rpid":${100 + calls.getValue("add")},"content":{"message":"发评"}}}}"""
        else -> null
    }

    @Test fun pagesDeduplicateAndResetOnSortCloseAndVideoReplacement() {
        response = ::comments
        val c = signedInPlayer()
        fun player() = c.state.value.player
        try {
            await { !player().commentsLoading }
            assertTrue(player().commentsHasMore)
            c.setCommentSortMode(CommentSortMode.HOT)
            repeat(2) { c.loadMoreComments() }
            assertTrue(player().commentsLoadingMore)
            await { !player().commentsLoadingMore }
            assertEquals(listOf(1L, 2L, 3L), player().comments.map { it.rpid })
            assertFalse(player().commentsHasMore)
            assertEquals(2, calls["main"])
            c.openCommentThread(player().comments[1])
            await { player().activeCommentThread?.loading == false }
            assertTrue(player().activeCommentThread!!.hasMore)
            repeat(2) { c.loadMoreCommentReplies() }
            await { player().activeCommentThread?.loading == false }
            val thread = player().activeCommentThread!!
            assertEquals(2, thread.page)
            assertFalse(thread.hasMore)
            assertEquals(listOf(9L, 10L), thread.replies.map { it.rpid })
            assertEquals(2, calls["reply"])
            c.setCommentSortMode(CommentSortMode.LATEST)
            assertNull(player().activeCommentThread)
            assertTrue(player().comments.isEmpty())
            await { !player().commentsLoading }
            assertEquals(55L, player().comments.single().rpid)
            c.openCommentThread(player().comments.single())
            c.closeCommentThread()
            assertNull(player().activeCommentThread)
            c.openCommentThread(player().comments.single())
            c.openVideo(c.state.value.recommendItems.single())
            assertNull(player().activeCommentThread)
            await { player().detail != null && !player().commentsLoading }
            assertEquals(CommentSortMode.HOT, player().commentSortMode)
            assertEquals(listOf(1L, 2L), player().comments.map { it.rpid })
            c.openCommentThread(player().comments.last())
        } finally {
            c.closePlayer()
        }
        assertNull(player().activeCommentThread)
        assertFalse(player().commentsHasMore)
    }

    @Test fun optimisticRollbackDoesNotUndoConcurrentPostsOrPagination() {
        val release = CountDownLatch(1)
        response = { url ->
            if (url.pathSegments.last() == "action" && calls["action"] == 1) {
                release.await(5, TimeUnit.SECONDS)
                """{"code":-1,"message":"点赞失败"}"""
            } else comments(url)
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        fun root() = player().comments.single { it.rpid == 2L }
        fun thread() = player().activeCommentThread!!
        fun votes() = listOf(root().topReplies, thread().root.topReplies, thread().replies)
            .map { list -> list.single { it.rpid == 9L } }
        try {
            await { !player().commentsLoading }
            c.openCommentThread(root())
            await { !thread().loading }
            c.postComment(" ")
            assertFalse(player().commentSending)
            assertNull(calls["add"])
            repeat(2) { c.toggleCommentLike(9) }
            assertTrue(votes().none { it.isLiked })
            assertEquals(listOf(0L, 0L, 3L), votes().map { it.likeCount })
            c.loadMoreComments()
            repeat(2) { c.postComment(" 发评 ", 2) }
            assertTrue(player().commentSending)
            await { !player().commentSending && !player().commentsLoadingMore }
            assertEquals(101L, thread().replies.first().rpid)
            assertEquals(3, root().subReplyCount)
            assertEquals(root(), thread().root)
            release.countDown()
            await { player().toastMessage == "点赞失败" }
            assertEquals(1, calls["action"])
            assertTrue(votes().all { it.isLiked })
            assertEquals(listOf(1L, 1L, 4L), votes().map { it.likeCount })
            assertEquals(3, thread().root.subReplyCount)
            assertEquals(101L, thread().replies.first().rpid)
            c.toggleCommentLike(2)
            assertTrue(root().isLiked && root().likeCount == 5L)
            assertEquals(root(), thread().root)
            c.postComment("发评")
            await { !player().commentSending && calls["action"] == 2 }
            assertEquals(listOf(1L, 102L, 2L, 3L), player().comments.map { it.rpid })
            assertEquals("评论已发送", player().toastMessage)
        } finally {
            release.countDown()
            c.closePlayer()
        }
    }

    @Test fun favoritePickerSkipsUnchangedRetriesFailureAndRefreshesCachedFolder() {
        response = { url ->
            when (url.pathSegments.last()) {
                "list-all" -> """{"code":0,"data":{"list":[{"id":7,"fav_state":1,"media_count":3},{"id":8}]}}"""
                "list" -> """{"code":0,"data":{"medias":[{"bvid":"BV${calls["list"]}","title":"item"}]}}"""
                "deal" -> if (calls["deal"] == 1) """{"code":-1,"message":"保存失败"}""" else null
                else -> null
            }
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        fun open() {
            c.openFavoritePicker()
            assertTrue(player().favoritePickerVisible && player().favoritePickerLoading)
            await { !player().favoritePickerLoading }
        }
        try {
            c.selectFavFolder(7)
            await { !c.state.value.libraryLoading }
            val old = c.state.value.favItems.single().bvid
            c.openFavoritePicker()
            c.dismissFavoritePicker()
            assertFalse(player().favoritePickerVisible)
            open()
            c.saveFavoriteSelection(setOf(7))
            assertFalse(player().favoritePickerVisible)
            assertNull(calls["deal"])
            open()
            c.saveFavoriteSelection(setOf(8))
            await { !player().favoritePickerLoading }
            assertTrue(player().favoritePickerVisible)
            assertEquals("保存失败", player().toastMessage)
            repeat(2) { c.saveFavoriteSelection(setOf(8)) }
            await { !player().favoritePickerVisible && !c.state.value.libraryLoading }
            assertEquals(2, calls["deal"])
            assertTrue(player().detail!!.isFavorited)
            assertEquals(listOf(false, true), player().favoritePickerFolders.map { it.containsVideo })
            assertNotEquals(old, c.state.value.favItems.single().bvid)
            open()
            c.saveFavoriteSelection(emptySet())
            await { !player().favoritePickerVisible && !c.state.value.libraryLoading }
            assertFalse(player().detail!!.isFavorited)
            assertFalse(player().favoritePickerFolders.any { it.containsVideo })
        } finally {
            c.closePlayer()
        }
    }

    @Test fun sortingCancelsOldPageAndPostingDuringFirstLoadKeepsPinsFirst() {
        val hot = CountDownLatch(1)
        val latest = CountDownLatch(1)
        response = { url ->
            when {
                url.pathSegments.last() != "main" -> comments(url)
                url.queryParameter("mode") == "3" -> {
                    hot.await(5, TimeUnit.SECONDS)
                    """{"code":0,"data":{"replies":[{"rpid":99}]}}"""
                }
                else -> {
                    latest.await(5, TimeUnit.SECONDS)
                    """{"code":0,"data":{"top":{"upper":{"rpid":1}},"replies":[{"rpid":55}]}}"""
                }
            }
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        try {
            await { calls["main"] == 1 }
            val old = http.dispatcher.runningCalls().single { it.request().url.pathSegments.last() == "main" }
            c.setCommentSortMode(CommentSortMode.LATEST)
            assertTrue(old.isCanceled())
            hot.countDown()
            c.postComment("发评")
            await { !player().commentSending }
            assertEquals(101L, player().comments.single().rpid)
            latest.countDown()
            await { !player().commentsLoading }
            assertEquals(listOf(1L, 101L, 55L), player().comments.map { it.rpid })
        } finally {
            hot.countDown()
            latest.countDown()
            c.closePlayer()
        }
    }

    @Test fun emptyCommentsAndRelatedVideosCanBeRequestedAgain() {
        val empty = """{"code":0,"data":{"cursor":{"is_end":true},"replies":[]}}"""
        response = { url ->
            when (url.pathSegments.last()) {
                "main" -> if (calls["main"] == 1) empty else comments(url)
                "related" -> when (calls["related"]) {
                    1, 2 -> """{"code":-1}"""
                    3 -> """{"code":0,"data":[]}"""
                    else -> """{"code":0,"data":[{"title":"clip","bvid":"BVrelated"}]}"""
                }
                else -> null
            }
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        try {
            await { !player().commentsLoading && calls["related"] == 1 }
            assertTrue(player().comments.isEmpty())
            assertFalse(player().commentsHasMore)
            c.retryComments()
            assertTrue(player().commentsLoading)
            await { !player().commentsLoading }
            assertEquals(listOf(1L, 2L), player().comments.map { it.rpid })
            assertEquals(2, calls["main"])

            for ((request, message) in listOf(2 to "相关推荐加载失败", 3 to "暂无相关推荐")) {
                c.dismissToast()
                repeat(2) { c.windowActions.retryRelated() }
                await { player().toastMessage == message }
                assertEquals("Repeated taps share one request", request, calls["related"])
                assertTrue(player().relatedVideos.isEmpty())
            }
            c.retryRelated()
            await { player().relatedVideos.map { it.bvid } == listOf("BVrelated") }
        } finally {
            c.closePlayer()
        }
        c.retryRelated()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, calls["related"])
    }

    @Test fun failedPagesKeepCursorAndThreadAndCanRetry() {
        response = { url ->
            when (url.pathSegments.last()) {
                "main" -> if (calls["main"] == 2) """{"code":-1}""" else comments(url)
                "reply" -> if (calls["reply"] == 2) """{"code":-1}""" else comments(url)
                "add" -> """{"code":-1,"message":"请重试"}"""
                else -> null
            }
        }
        val c = signedInPlayer()
        fun player() = c.state.value.player
        fun thread() = player().activeCommentThread!!
        try {
            await { !player().commentsLoading }
            c.loadMoreComments()
            await { !player().commentsLoadingMore }
            assertTrue(player().commentsHasMore)
            assertEquals(2, player().comments.size)
            c.loadMoreComments()
            await { !player().commentsLoadingMore }
            assertEquals(3, player().comments.size)
            c.openCommentThread(player().comments[1])
            await { !thread().loading }
            c.loadMoreCommentReplies()
            await { !thread().loading }
            assertEquals(1, thread().page)
            assertTrue(thread().hasMore)
            c.loadMoreCommentReplies()
            await { !thread().loading }
            assertEquals(2, thread().page)
            c.postComment("发评", 2)
            await { !player().commentSending }
            assertEquals("请重试", player().toastMessage)
            assertEquals(2, thread().root.subReplyCount)
            assertEquals(2, thread().replies.size)
        } finally {
            c.closePlayer()
        }
    }

    @Test fun followingsDeduplicateRetryAndResetOnAccountChangeAndLogout() {
        signedIn = true
        response = { url ->
            when (url.pathSegments.last()) {
                "nav" -> if (calls["nav"] == 1) null else """{"code":0,"data":{"isLogin":true,"mid":84}}"""
                "followings" -> {
                    val ids = when {
                        url.queryParameter("vmid") == "84" -> listOf(8)
                        url.queryParameter("pn") == "1" -> listOf(1, 2, 1)
                        url.queryParameter("pn") == "2" -> listOf(2, 3)
                        else -> emptyList()
                    }
                    val list = ids.joinToString { """{"mid":$it,"uname":"UP$it"}""" }
                    if (calls["followings"] == 2) """{"code":-1}"""
                    else """{"code":0,"data":{"list":[$list]}}"""
                }
                else -> null
            }
        }
        val c = controller()
        fun ids(): List<Long> {
            await { !c.state.value.libraryLoading }
            return c.state.value.followingUploaders.map { it.mid }
        }
        c.selectLibrarySubTab(LibrarySubTab.FOLLOWINGS)
        assertEquals(listOf(1L, 2L), ids())
        repeat(2) { c.loadMoreCurrentTab() }
        assertEquals(listOf(1L, 2L), ids())
        assertNotNull(c.state.value.errorBanner)
        c.loadMoreCurrentTab()
        assertEquals(listOf(1L, 2L, 3L), ids())
        repeat(2) {
            c.loadMoreCurrentTab()
            assertEquals(listOf(1L, 2L, 3L), ids())
        }
        assertEquals(4, calls["followings"])
        c.selectMainTab(MainNavTab.RECOMMEND)
        c.openQrLogin()
        c.completeWebLoginFromCookies("SESSDATA=second; bili_jct=example")
        await { c.state.value.user?.mid == 84L }
        assertTrue(ids().isEmpty())
        c.selectLibrarySubTab(LibrarySubTab.FOLLOWINGS)
        assertEquals(listOf(8L), ids())
        c.logout()
        assertTrue(ids().isEmpty())
    }

    @Test fun watchLaterToggleCoalescesWithListActionsAndFailuresKeepMembership() {
        response = { url ->
            if (url.pathSegments.last() == "del" && calls["del"] == 1) """{"code":-1,"message":"移除失败"}"""
            else null
        }
        val c = signedInPlayer()
        try {
            repeat(2) { c.toggleWatchLater() }
            await { c.state.value.player.isInWatchLater }
            assertEquals(1, calls["add"])
            assertEquals(2, c.state.value.watchLaterCount)
            c.toggleWatchLater()
            c.removeFromWatchLater(18, "BVrcmd1")
            await { c.state.value.player.toastMessage == "移除失败" }
            assertEquals(1, calls["del"])
            assertTrue(c.state.value.player.isInWatchLater)
            assertEquals(2, c.state.value.watchLaterCount)
            repeat(2) { c.windowActions.addToWatchLater() }
            await { !c.state.value.player.isInWatchLater }
            assertEquals(2, calls["del"])
            assertEquals(1, c.state.value.watchLaterCount)
            c.addToWatchLater()
            await { c.state.value.player.isInWatchLater }
            c.removeFromWatchLater(18)
            await { !c.state.value.player.isInWatchLater }
            assertEquals(1, c.state.value.watchLaterItems.size)
            assertEquals("已移出稍后再看", c.state.value.player.toastMessage)
        } finally {
            c.closePlayer()
        }
    }

    @Test fun clearingWatchedReconcilesServerProgressAndDeletingHistoryLeavesOtherItemsAlone() {
        val finished = """{"bvid":"BVrcmd1","aid":18,"title":"done","progress":-1}"""
        val remaining = """{"bvid":"BVother","aid":19,"title":"keep","progress":0}"""
        response = { url ->
            val list = when (url.pathSegments.last()) {
                "toview" -> if (calls["toview"] == 1) finished else remaining
                "cursor" -> "$finished,$remaining"
                else -> null
            }
            list?.let { """{"code":0,"data":{"list":[$it]}}""" }
        }
        val c = signedInPlayer()
        try {
            assertTrue(c.state.value.player.isInWatchLater)
            repeat(2) { c.clearWatchedFromWatchLater() }
            await { !c.state.value.player.isInWatchLater }
            assertEquals(1, calls["del"])
            assertEquals(2, calls["toview"])
            assertEquals("BVother", c.state.value.watchLaterItems.single().bvid)
            assertEquals(1, c.state.value.watchLaterCount)
            c.selectLibrarySubTab(LibrarySubTab.HISTORY)
            await { c.state.value.historyItems.size == 2 }
            repeat(2) { c.removeHistoryItem(18, "BVrcmd1") }
            await { c.state.value.historyItems.size == 1 }
            assertEquals(1, calls["delete"])
            assertEquals("BVother", c.state.value.historyItems.single().bvid)
            assertEquals("已删除该条历史记录", c.state.value.player.toastMessage)
        } finally {
            c.closePlayer()
        }
    }

    @Test fun guestLibraryWritesOnlyPromptForLogin() {
        val c = controller()
        try {
            c.openVideo(c.state.value.recommendItems.single())
            await { c.state.value.player.detail != null }
            for (write in listOf(c::toggleWatchLater, c::clearWatchedFromWatchLater,
                { c.removeFromWatchLater(18) }, { c.removeHistoryItem(18) })) {
                val sequence = c.state.value.player.toastSequence
                write()
                assertEquals("请先登录", c.state.value.player.toastMessage)
                assertEquals(sequence + 1, c.state.value.player.toastSequence)
            }
            for (endpoint in listOf("add", "del", "delete")) assertNull(calls[endpoint])
        } finally {
            c.closePlayer()
        }
    }

    @Test fun loopOrderPersistsAcrossControllersAndSleepTimerOnlyLivesInOpenPlayer() {
        val c = controller()
        c.setSleepTimer(SleepTimerOption.MIN_15)
        assertEquals(SleepTimerOption.OFF, c.state.value.player.sleepTimerOption)
        c.openVideo(c.state.value.recommendItems.first())
        try {
            for (mode in listOf(PlaybackLoopMode.SINGLE_LOOP, PlaybackLoopMode.PAUSE_AFTER, PlaybackLoopMode.AUTO_NEXT)) {
                c.cyclePlaybackLoopMode()
                assertEquals(mode, c.state.value.settings.playbackLoopMode)
                assertEquals(mode, c.state.value.player.playbackLoopMode)
                assertTrue(c.state.value.player.toastMessage.orEmpty().contains(mode.label))
            }
            c.setPlaybackLoopMode(PlaybackLoopMode.SINGLE_LOOP)
            c.setSleepTimer(SleepTimerOption.MIN_30)
            c.openVideo(c.state.value.recommendItems.first())
            assertEquals(1800, c.state.value.player.sleepTimerRemainingSec)
        } finally {
            c.closePlayer()
        }
        assertNull(c.state.value.player.sleepTimerRemainingSec)
        assertEquals(SleepTimerOption.OFF, c.state.value.player.sleepTimerOption)
        val restored = controller()
        assertEquals(PlaybackLoopMode.SINGLE_LOOP, restored.state.value.settings.playbackLoopMode)
        restored.openVideo(restored.state.value.recommendItems.first())
        try {
            assertEquals(PlaybackLoopMode.SINGLE_LOOP, restored.state.value.player.playbackLoopMode)
            assertEquals(SleepTimerOption.OFF, restored.state.value.player.sleepTimerOption)
        } finally {
            restored.closePlayer()
        }
    }

    @Test fun refreshCurrentTabTriggersFailedImageRetries() {
        val c = controller()
        val before = BiliImageCache.retryVersion()
        c.refreshCurrentTab()
        assertTrue(BiliImageCache.retryVersion() > before)
    }
}
