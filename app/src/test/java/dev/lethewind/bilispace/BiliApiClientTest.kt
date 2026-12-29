package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.QrLoginStatus
import dev.lethewind.bilispace.model.SearchOrder
import dev.lethewind.bilispace.model.VideoCategory
import dev.lethewind.bilispace.model.UserProfile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.state.BrowsePager
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class BiliApiClientTest {
    private val cookies = BiliCookieStore(emptyMap()) {}
    private val nav = """{"code":-101,"data":{"isLogin":false,"wbi_img":{
        "img_url":"https://i/7cd084941338484aae1ad9425b84077c.png",
        "sub_url":"https://i/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""

    private fun client(respond: (Request, Response.Builder) -> String): BiliApiClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val builder = Response.Builder().code(200).message("OK").request(request).protocol(Protocol.HTTP_1_1)
            builder.body(respond(request, builder).toResponseBody()).build()
        }.build()
        return BiliApiClient(cookies, http)
    }

    @Test fun bootstrapCachesKeysAndRetriesRejectedSignatureOnce() = runBlocking {
        var navCalls = 0
        var searchCalls = 0
        val api = client { req, _ ->
            when (req.url.encodedPath) {
                "/x/frontend/finger/spi" -> """{"code":0,"data":{"b_3":"dev3","b_4":"dev4"}}"""
                "/x/web-interface/nav" -> { navCalls++; nav }
                "/x/web-interface/wbi/search/type" -> {
                    assertTrue(req.url.encodedQuery!!.contains("keyword=a%20b"))
                    assertEquals(32, req.url.queryParameter("w_rid")!!.length)
                    if (searchCalls++ == 0) """{"code":-403}""" else """{"code":0,"data":{"result":[]}}"""
                }
                else -> error("unexpected path")
            }
        }
        assertNull(api.bootstrapAnonymous())
        assertEquals("buvid3=dev3; buvid4=dev4", cookies.header(true))
        assertTrue(cookies.header().substringAfter("b_nut=").toLong() > 0)
        api.searchVideos("a b!", 1)
        api.searchVideos("a b!", 2)
        assertEquals(2, navCalls)
        assertEquals(3, searchCalls)
    }

    @Test fun qrOnlyCommitsSuccessfulScan() = runBlocking {
        val codes = listOf(86101, 86090, 86038, 0).iterator()
        val api = client { req, response ->
            assertEquals("passport.bilibili.com", req.url.host)
            if (req.url.encodedPath.endsWith("generate")) {
                """{"code":0,"data":{"qrcode_key":"test","url":"https://example.org"}}"""
            } else {
                assertEquals("test", req.url.queryParameter("qrcode_key"))
                response.addHeader("Set-Cookie", "SESSDATA=fake; HttpOnly")
                    .addHeader("Set-Cookie", "bili_jct=csrf-test")
                """{"code":0,"data":{"code":${codes.next()}}}"""
            }
        }
        val key = api.generateQrCode().qrcodeKey
        assertEquals(QrLoginStatus.WAITING_SCAN, api.pollQrCode(key))
        assertEquals(QrLoginStatus.SCANNED_CONFIRM, api.pollQrCode(key))
        assertEquals(QrLoginStatus.EXPIRED, api.pollQrCode(key))
        assertTrue(cookies.header().isEmpty())
        assertEquals(QrLoginStatus.SUCCESS, api.pollQrCode(key))
        assertEquals("csrf-test", cookies.csrf)
    }

    @Test fun favoriteResourcesUseRequestedFolderPageAndSize() = runBlocking {
        val api = client { req, _ ->
            assertEquals("/x/v3/fav/resource/list", req.url.encodedPath)
            assertEquals("9000000001", req.url.queryParameter("media_id"))
            assertEquals("3", req.url.queryParameter("pn"))
            assertEquals("15", req.url.queryParameter("ps"))
            """{"code":0,"data":{"medias":[{"title":"a","bv_id":"BV1","type":2,"upper":{"mid":99}}]}}"""
        }
        val video = api.fetchFavoriteFolderItems(9_000_000_001L, pn = 3, ps = 15).single()
        assertEquals("BV1", video.bvid)
        assertEquals(99L, video.authorMid)
    }

    @Test fun emptyDashRequestsMp4AndPreservesIdentity() = runBlocking {
        val flags = mutableListOf<String>()
        val api = client { req, _ ->
            val url = req.url
            if (url.encodedPath.endsWith("nav")) nav else {
                assertEquals("1", url.queryParameter("fourk"))
                flags.add(url.queryParameter("fnval")!!)
                if (flags.size == 1) """{"code":0,"data":{"dash":null}}"""
                else """{"code":0,"data":{"quality":64,"durl":[{"url":"https://media/movie.mp4"}]}}"""
            }
        }
        val info = api.fetchPlayUrl("BV1", 9, 80)
        assertEquals(listOf("4048", "1"), flags)
        assertEquals(9L, info.cid)
        assertEquals("https://media/movie.mp4", info.fallbackMp4Url)
    }

    @Test fun allActionsRequireCsrfAndUseFormPosts() = runBlocking {
        val paths = mutableListOf<String>()
        val api = client { request, _ ->
            assertEquals("POST", request.method)
            val form = request.body as FormBody
            val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
            assertEquals("token", fields["csrf"])
            paths.add(request.url.encodedPath)
            if (paths.last().endsWith("heartbeat")) assertEquals("15", fields["played_time"])
            """{"code":0}"""
        }
        assertTrue(runCatching { api.giveCoin("BV") }.exceptionOrNull() is BiliApiException)
        cookies.save(listOf("bili_jct=token"))
        api.likeVideo("BV", true)
        api.giveCoin("BV")
        api.tripleVideo("BV")
        api.addToWatchLater("BV")
        api.reportHeartbeat(1, 2, 15)
        assertEquals(5, paths.distinct().size)
    }

    @Test fun headersAreRebuiltOnRedirectAndNeverLeakLoginToMediaHosts() {
        cookies.save(listOf("buvid3=device", "SESSDATA=fake"))
        val request = Request.Builder().url("https://api.bilibili.com").build().withBiliHeaders(cookies)
        assertEquals("buvid3=device; SESSDATA=fake", request.header("Cookie"))
        assertEquals(REFERER, request.header("Referer"))
        assertEquals(USER_AGENT, request.header("User-Agent"))
        fun redirected(to: String) = request.newBuilder().url(to).build().withBiliHeaders(cookies).header("Cookie")
        assertEquals("buvid3=device", redirected("https://cdn.bilivideo.com"))
        assertNull(redirected("https://other.example"))
        assertNull(redirected("http://api.bilibili.com"))
    }

    @Test fun cancelledQrPollCannotRepopulateLoggedOutStore() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = java.util.concurrent.CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(Unit)
            finish.await(3, java.util.concurrent.TimeUnit.SECONDS)
            Response.Builder().code(200).request(chain.request()).message("OK").protocol(Protocol.HTTP_1_1)
                .addHeader("Set-Cookie", "SESSDATA=late").body("""{"code":0,"data":{"code":0}}""".toResponseBody())
                .build()
        }.build()
        val api = BiliApiClient(cookies, http)
        val job = launch { api.pollQrCode("cancel") }
        try {
            withTimeout(3000) { entered.await() }
            job.cancelAndJoin()
            assertTrue(http.dispatcher.runningCalls().single().isCanceled())
        } finally {
            finish.countDown()
        }
        assertTrue(cookies.header().isEmpty())
    }

    @Test fun guestTabsClearStaleErrorsWithoutSchedulingRequests() = runBlocking {
        val api = client { _, _ -> error("guest request") }
        for (tab in listOf(MainNavTab.DYNAMIC, MainNavTab.LIBRARY)) {
            val initial = MainBrowseUiState(activeTab = tab, errorBanner = "-101")
            val state = MutableStateFlow(initial)
            val pager = BrowsePager(this, api, state)
            pager.loadIfEmpty()
            assertEquals(initial.copy(errorBanner = null), state.value)
            for (append in listOf(false, true)) {
                state.value = initial
                pager.load(append)
                assertEquals(initial.copy(errorBanner = null), state.value)
            }
            assertFalse(coroutineContext.job.children.any())
        }
    }

    @Test fun historyCursorAdvancesAndDeduplicatesAcrossPages() = runBlocking {
        val api = client { request, _ ->
            val url = request.url
            assertEquals("/x/web-interface/history/cursor", url.encodedPath)
            when (url.queryParameter("max")) {
                "0" -> """{"code":0,"data":{"list":[{"title":"a","history":{"bvid":"BV1"}}],
                    "cursor":{"max":123,"view_at":77}}}"""
                "123" -> {
                    assertEquals("77", url.queryParameter("view_at"))
                    """{"code":0,"data":{"list":[{"title":"a","history":{"bvid":"BV1"}},
                        {"title":"b","history":{"bvid":"BV2"}}],"cursor":{"max":0}}}"""
                }
                else -> error("unexpected cursor")
            }
        }
        val state = MutableStateFlow(MainBrowseUiState(activeTab = MainNavTab.LIBRARY,
            user = UserProfile(42, "test", "")))
        val pager = BrowsePager(this, api, state)
        pager.load()
        withTimeout(3000) { state.first { !it.libraryLoading } }
        assertEquals("BV1", state.value.historyItems.single().bvid)
        pager.load(append = true)
        withTimeout(3000) { state.first { !it.libraryLoading } }
        assertEquals(listOf("BV1", "BV2"), state.value.historyItems.map { it.bvid })
        pager.load(append = true)
        assertFalse(state.value.libraryLoading)
    }

    @Test fun pagingFailureRetainsItemsAndRetriesSamePage() = runBlocking {
        val pages = mutableListOf<String>()
        val api = client { request, _ ->
            pages.add(request.url.queryParameter("pn")!!)
            when (pages.size) {
                1 -> """{"code":0,"data":{"list":[{"title":"a","bvid":"BV1"}]}}"""
                2 -> """{"code":-1,"message":"稍后重试"}"""
                else -> """{"code":0,"data":{"list":[{"title":"b","bvid":"BV2"}]}}"""
            }
        }
        val state = MutableStateFlow(MainBrowseUiState(activeTab = MainNavTab.POPULAR))
        val pager = BrowsePager(this, api, state)
        repeat(3) { index ->
            pager.load(append = index > 0)
            withTimeout(3000) { state.first { !it.popularLoading } }
            if (index == 1) {
                assertEquals("稍后重试", state.value.errorBanner)
                assertEquals(1, state.value.popularItems.size)
            }
        }
        assertEquals(listOf("1", "2", "2"), pages)
        assertNull(state.value.errorBanner)
        assertEquals(2, state.value.popularItems.size)
    }

    @Test fun nativeSuggestionsPreserveEncodingAndSkipEmptyDuplicates() = runBlocking {
        val api = client { req, _ ->
            assertEquals("s.search.bilibili.com", req.url.host)
            assertEquals("/main/suggest", req.url.encodedPath)
            assertEquals("音乐 & 游戏", req.url.queryParameter("term"))
            assertEquals("v1", req.url.queryParameter("main_ver"))
            """{"result":{"tag":[{"value":"甲"},{"value":" "},{"value":"乙"},{"value":"甲"}]}}"""
        }
        assertTrue(api.fetchSearchSuggestions(" ").isEmpty())
        assertEquals(listOf("甲", "乙"), api.fetchSearchSuggestions("音乐 & 游戏"))
    }

    @Test fun rankingFiltersAdsAndDoesNotAppendTheSameChart() = runBlocking {
        var calls = 0
        val api = client { req, _ ->
            assertEquals("/x/web-interface/ranking/v2", req.url.encodedPath)
            assertEquals("188", req.url.queryParameter("rid"))
            calls++
            """{"code":0,"data":{"list":[{"bvid":"BV1","title":"科技","owner":{"mid":12}},
                {"bvid":"BV2","title":"推广","is_ad":true}]}}"""
        }
        val state = MutableStateFlow(MainBrowseUiState(activeTab = MainNavTab.POPULAR,
            selectedCategory = VideoCategory.TECH))
        val pager = BrowsePager(this, api, state)
        pager.load()
        withTimeout(3000) { state.first { !it.popularLoading } }
        pager.load(true)
        assertEquals(1, calls)
        assertEquals(12L, state.value.popularItems.single().authorMid)
        assertEquals(listOf(0,188,36,4,1,3,181,211), VideoCategory.entries.map { it.rid })
    }

    private fun spaceClient(search: (HttpUrl) -> String) = client { req, _ ->
        when (req.url.encodedPath) {
            "/x/frontend/finger/spi" -> """{"code":0,"data":{"b_3":"dev3","b_4":"dev4"}}"""
            "/x/web-interface/card" -> """{"code":0,"data":{}}"""
            "/x/web-interface/nav" -> nav
            "/x/space/wbi/arc/search" -> search(req.url)
            else -> error("unexpected path")
        }
    }

    @Test fun signedSpacePaginationKeepsOriginalFeedAndParsesLengthAndCreated() = runBlocking {
        val api = spaceClient { url ->
            assertNotNull(url.queryParameter("w_rid"))
            assertEquals("32", url.queryParameter("mid"))
            val page = url.queryParameter("pn")
            """{"code":0,"data":{"list":{"vlist":[{"bvid":"BV$page","title":"视频","mid":32,
                "length":"01:22","author":"示例","created":123}]}}}"""
        }
        val state = MutableStateFlow(MainBrowseUiState(activeTab = MainNavTab.SEARCH, searchQuery = "abc"))
        val pager = BrowsePager(this, api, state)
        pager.openSpace(32, "示例")
        withTimeout(3000) { state.first { !it.upSpaceLoading } }
        pager.load(true)
        withTimeout(3000) { state.first { !it.upSpaceLoading } }
        assertEquals(listOf("BV1", "BV2"), state.value.upSpaceItems.map { it.bvid })
        assertEquals(82, state.value.upSpaceItems.first().durationSec)
        assertEquals(123L, state.value.upSpaceItems.first().pubDateSec)
        pager.closeSpace()
        assertNull(state.value.upSpaceMid)
        assertEquals(MainNavTab.SEARCH, state.value.activeTab)
        assertEquals("abc", state.value.searchQuery)
    }

    @Test fun uploaderSearchScopesSignsPaginatesAndClearsKeyword() = runBlocking {
        val requests = mutableListOf<Pair<String?, String?>>()
        val api = spaceClient { url ->
            assertEquals("42", url.queryParameter("mid"))
            assertNotNull(url.queryParameter("w_rid"))
            requests.add(url.queryParameter("keyword") to url.queryParameter("pn"))
            """{"code":0,"data":{"list":{"vlist":[{"bvid":"BV${requests.size}","title":"片段"}]}}}"""
        }
        val state = MutableStateFlow(MainBrowseUiState(searchQuery = "全站"))
        val pager = BrowsePager(this, api, state)
        suspend fun settle() = withTimeout(3000) { state.first { !it.upSpaceLoading } }
        pager.openSpace(42, "UP")
        settle()
        pager.searchUpSpace("  电影 & 3D  ")
        assertEquals("电影 & 3D", settle().upSpaceQuery)
        pager.load(true)
        assertEquals(listOf("BV2", "BV3"), settle().upSpaceItems.map { it.bvid })
        pager.searchUpSpace("  ")
        assertEquals("BV4", settle().upSpaceItems.single().bvid)
        assertEquals(listOf(null to "1", "电影 & 3D" to "1", "电影 & 3D" to "2", null to "1"), requests)
        pager.searchUpSpace("新词")
        pager.closeSpace()
        assertEquals("", state.value.upSpaceQuery)
        assertEquals("全站", state.value.searchQuery)
        assertNull(state.value.upSpaceMid)
    }

    @Test fun searchUsesAllThreeSignedOrders() = runBlocking {
        val orders = mutableListOf<String>()
        val api = client { req, _ ->
            if (req.url.encodedPath.endsWith("nav")) nav else {
                orders.add(req.url.queryParameter("order")!!)
                assertNotNull(req.url.queryParameter("w_rid"))
                """{"code":0,"data":{"result":[]}}"""
            }
        }
        SearchOrder.entries.forEach { api.searchVideos("video", order = it) }
        assertEquals(listOf("totalrank", "click", "pubdate"), orders)
    }

    @Test fun duplicateCidAndMissingPageNumbersPreserveSourceIndices() = runBlocking {
        val api = client { _, _ -> """{"code":0,"data":{"bvid":"BVpart","aid":42,"title":"分集","pages":[
            {"cid":21,"page":1},{"cid":21},{"cid":0},{"cid":22,"page":0}]}}""" }
        val parts = api.fetchVideoDetail("BVpart").parts
        assertEquals(listOf(21L, 21L, 22L), parts.map { it.cid })
        assertEquals(listOf(1, 2, 4), parts.map { it.page })
    }

    @Test fun queuedHeartbeatCannotUseTheNextLogin() = runBlocking {
        cookies.importWebLogin("SESSDATA=first; bili_jct=first")
        val api = client { request, _ ->
            request.withBiliHeaders(cookies)
            cookies.importWebLogin("SESSDATA=second; bili_jct=second")
            assertThrows(java.io.IOException::class.java) { request.withBiliHeaders(cookies) }
            """{"code":0}"""
        }
        api.reportHeartbeat(1, 2, 3)
    }

    @Test fun archiveRelationAcceptsBooleansAndTwoCoins() = runBlocking {
        val api = client { req, _ ->
            assertEquals("/x/web-interface/archive/relation", req.url.encodedPath)
            val result = if (req.url.queryParameter("bvid") == "BV1")
                """{"like":true,"coin":2,"favorite":1,"attention":"1"}""" else """{"like":false,"coin":0}"""
            """{"code":0,"data":$result}"""
        }
        assertEquals(ArchiveRelation(true, true, true, true, coinsGiven = 2), api.fetchRelation("BV1"))
        assertEquals(ArchiveRelation(), api.fetchRelation("BV2"))
    }

    @Test fun favoritesFollowAndTripleUseCorrectFormIdsWithoutRepeat() = runBlocking {
        cookies.save(listOf("bili_jct=test"))
        val posts = mutableListOf<Pair<String, Map<String, String>>>()
        val api = client { req, _ ->
            if (req.method == "GET") {
                assertEquals("/x/v3/fav/folder/created/list-all", req.url.encodedPath)
                assertEquals("42", req.url.queryParameter("up_mid"))
                """{"code":0,"data":{"list":[{"id":12,"title":"电影"},{"id":99,"title":"默认收藏夹","fav_state":${posts.size}}]}}"""
            } else {
                val form = req.body as FormBody
                val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                assertEquals("test", fields["csrf"])
                posts.add(req.url.encodedPath to fields)
                """{"code":0}"""
            }
        }
        api.toggleDefaultFavorite(101, 42, false)
        api.toggleDefaultFavorite(101, 42, true)
        api.followUp(55, true)
        api.followUp(55, false)
        api.tripleVideo("BV1")
        assertEquals(5, posts.size)
        assertEquals("/x/v3/fav/resource/deal", posts[0].first)
        assertEquals("101", posts[0].second["rid"])
        assertEquals("99", posts[0].second["add_media_ids"])
        assertEquals("99", posts[1].second["del_media_ids"])
        assertEquals("/x/relation/modify", posts[2].first)
        assertEquals("55", posts[2].second["fid"])
        assertEquals("1", posts[2].second["act"])
        assertEquals("2", posts[3].second["act"])
        assertEquals("/x/web-interface/archive/like/triple", posts.last().first)
    }

    @Test fun optionalMetadataFailsClosedAndSendsNoCommunityCookies() = runBlocking {
        cookies.save(listOf("SESSDATA=fake"))
        val api = client { req, _ ->
            if (req.url.host == "bsbsb.top") {
                assertEquals("BV1", req.url.queryParameter("videoID"))
                assertNull(req.withBiliHeaders(cookies).header("Cookie"))
                "not json"
            } else {
                assertEquals("/x/player/videoshot", req.url.encodedPath)
                assertEquals("1", req.url.queryParameter("index"))
                assertEquals("88", req.url.queryParameter("cid"))
                """{"code":-1}"""
            }
        }
        assertNull(api.fetchVideoshot("BV1", 88))
        assertTrue(api.fetchSponsorSegments("BV1", 88).isEmpty())
    }

    @Test fun signedPlayerMetadataFetchesSubtitleJson() = runBlocking {
        val api = client { req, _ ->
            when (req.url.encodedPath) {
                "/x/web-interface/nav" -> nav
                "/x/player/wbi/v2" -> {
                    assertEquals("88", req.url.queryParameter("cid"))
                    assertNotNull(req.url.queryParameter("w_rid"))
                    """{"code":0,"data":{"subtitle":{"subtitles":[{"lan":"ai-zh","subtitle_url":"//i.hdslb.com/cue"}]}}}"""
                }
                "/cue" -> """{"body":[{"from":1,"to":2,"content":"字幕"}]}"""
                else -> error("unexpected request")
            }
        }
        assertEquals("字幕", api.fetchSubtitles("BV1", 88).subtitleAt(1500))
    }

    @Test fun favoriteInCustomFolderOnlyAddsToDefaultWithoutRemovingAny() = runBlocking {
        cookies.save(listOf("bili_jct=test"))
        val api = client { req, _ ->
            if (req.method == "GET") {
                """{"code":0,"data":{"list":[{"id":2,"fav_state":1},{"id":5,"is_default":1,"fav_state":0}]}}"""
            } else {
                val form = req.body as FormBody
                val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                assertEquals("5", fields["add_media_ids"])
                assertNull(fields["del_media_ids"])
                """{"code":0}"""
            }
        }
        assertTrue(api.toggleDefaultFavorite(101, 42, true))
    }
}
