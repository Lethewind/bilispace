package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.FollowedUploader
import dev.lethewind.bilispace.model.VideoSeason
import dev.lethewind.bilispace.model.VideoSeasonEpisode
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class V08ApiTest {
    private val cookies = BiliCookieStore(mapOf("bili_jct" to "test-token")) {}
    private val requests = mutableListOf<Request>()
    private var response = """{"code":0}"""
    private val api = BiliApiClient(cookies, OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(response.toResponseBody()).build()
    }.build())

    @Test fun detailUsesOneRequestAndKeepsFirstEpisodePerBvidInSectionOrder() = runBlocking {
        response = """{"code":0,"data":{"bvid":"BV2","title":"视频","cid":12,
            "ugc_season":{"id":9000000001,"title":"合集","sections":[
                {"episodes":[{"bvid":"BV2","aid":9000000002,"cid":12,"title":"第一集",
                    "arc":{"title":"原题","pic":"//img/one","duration":60}},{"bvid":" "}]},
                {"episodes":[{"bvid":"BV2","title":"重复"},{"bvid":"BV1","aid":3,"cid":13,"title":"",
                    "arc":{"title":"第二集","pic":"http://img/two","duration":120}}]}
            ]}}}"""
        val detail = api.fetchVideoDetail("BV2")
        assertEquals("/x/web-interface/view", requests.single().url.encodedPath)
        assertEquals(VideoSeason(9_000_000_001L, "合集", listOf(
            VideoSeasonEpisode("BV2", 9_000_000_002L, 12, "第一集", "https://img/one", 60),
            VideoSeasonEpisode("BV1", 3, 13, "第二集", "https://img/two", 120),
        )), detail.season)
    }

    @Test fun detailRequiresSeasonTitleAndAtLeastOneValidEpisode() {
        for (season in listOf(
            "null",
            """{"title":"  ","sections":[{"episodes":[{"bvid":"BV1"}]}]}""",
            """{"title":"合集","sections":[]}""",
            """{"title":"合集","sections":[{"episodes":[{},{"bvid":""},{"bvid":" "}]}]}""",
        )) {
            val data = BiliApiParser.data(
                """{"code":0,"data":{"bvid":"BV1","title":"视频","cid":1,"ugc_season":$season}}"""
            )
            assertNull(season, BiliApiParser.detail(data.obj()).season)
        }
    }

    @Test fun followingsParsesProfilesAndRequestsDefaultAndExplicitPages() = runBlocking {
        response = """{"code":0,"data":{"list":[
            {"mid":"9000000001","uname":"甲","face":"//img/a","sign":"签名","official_verify":{"desc":"认证"}},
            {"mid":0},{"mid":42,"uname":"乙","face":"http://img/b"}
        ]}}"""
        assertEquals(listOf(
            FollowedUploader(9_000_000_001L, "甲", "https://img/a", "签名", "认证"),
            FollowedUploader(42, "乙", "https://img/b"),
        ), api.fetchFollowings(8_000_000_001L))
        response = """{"code":0,"data":{"list":[]}}"""
        assertTrue(api.fetchFollowings(8_000_000_001L, page = 3).isEmpty())
        assertEquals(2, requests.size)
        for ((request, page) in requests.zip(listOf("1", "3"))) {
            assertEquals("GET", request.method)
            assertEquals("/x/relation/followings", request.url.encodedPath)
            assertEquals(mapOf("vmid" to "8000000001", "pn" to page, "ps" to "30", "order" to "desc"),
                request.url.queryParameterNames.associateWith(request.url::queryParameter))
        }
    }

    @Test fun libraryDeletesSendSeparateCsrfForms() = runBlocking {
        api.removeFromWatchLater(9_000_000_001L)
        api.clearWatchedFromWatchLater()
        api.removeHistoryItem(9_000_000_002L)
        api.clearWatchLater()
        assertEquals(4, requests.size)
        assertEquals("POST", requests[3].method)
        assertEquals("/x/v2/history/toview/clear", requests[3].url.encodedPath)
        val form = requests[3].body as FormBody
        assertEquals(1, form.size)
        assertEquals("csrf", form.name(0))
        assertEquals("test-token", form.value(0))
        assertForm(requests[0], "toview/del", "aid" to "9000000001")
        assertForm(requests[1], "toview/del", "viewed" to "true")
        assertForm(requests[2], "delete", "kid" to "archive_9000000002")
    }

    @Test fun followsParseBothCategoriesAndSeasonResultMapsToEpisodePlayUrl() = runBlocking {
        response = """{"code":0,"data":{"list":[
            {"season_id":10,"season_type":1,"title":"番剧","progress":"看到第 3 话"},
            {"season_id":11,"season_type":4,"title":"国创","cover":"//img/a",
             "progress":{"last_ep_id":7,"last_time":24},"new_ep":{"index_show":"更新至 6"}},
            {"season_id":11,"title":"重复"},{"season_id":12,"season_type":2,"title":"电影"},{}
        ]}}"""
        val rows = api.fetchFollowedSeasons(42, 2)
        assertEquals(listOf("番剧", "国创"), rows.map { it.category })
        assertEquals("看到第 3 话", rows.first().progress)
        val row = rows.last()
        assertEquals("更新至 6", row.update)
        assertEquals(7L, row.episodeId)
        assertEquals(24, row.positionSec)
        val url = requests.single().url
        assertEquals("/x/space/bangumi/follow/list", url.encodedPath)
        assertEquals(mapOf("vmid" to "42", "pn" to "2", "type" to "1", "ps" to "30"),
            url.queryParameterNames.associateWith(url::queryParameter))
        response = """{"code":0,"result":{"season_id":11,"episodes":[
            {"id":8,"bvid":"BVep","aid":33,"cid":44,"duration":90000,"title":"8","long_title":"新的一集"},
            {"id":9,"cid":0},{"id":8,"bvid":"BVep","aid":33,"cid":44}],
            "user_status":{"progress":{"last_ep_id":8,"last_time":35}}}}"""
        val season = api.fetchSeason(row)
        assertEquals("/pgc/view/web/season", requests.last().url.encodedPath)
        assertEquals("11", requests.last().url.queryParameter("season_id"))
        assertEquals(35, season.follow?.positionSec)
        assertEquals(VideoSeasonEpisode("BVep", 33, 44, "8 · 新的一集", "https://img/a", 90, 8), season.episodes.single())
        response = """{"code":0,"result":{"quality":80,"durl":[{"url":"https://example.org/movie"}]}}"""
        assertNotNull(api.fetchPlayUrl("BVep", 44, 80, 8).fallbackMp4Url)
        assertEquals("/pgc/player/web/playurl", requests.last().url.encodedPath)
        assertEquals("8", requests.last().url.queryParameter("ep_id"))
        api.reportEpisodeHeartbeat(33, 44, 35, 8, row)
        val form = requests.last().body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("11", fields["sid"])
        assertEquals("8", fields["epid"])
        assertEquals("4", fields["sub_type"])
        for (result in listOf("""{"season_id":10}""", """{"episodes":[{"cid":0}]}""")) {
            response = """{"code":0,"result":$result}"""
            assertTrue(runCatching { api.fetchSeason(row) }.exceptionOrNull() is BiliApiException)
        }
    }

    @Test fun historySearchSendsKeywordAndPageAndPreservesArchivePart() = runBlocking {
        response = """{"code":0,"data":{"page":{"count":60},"list":[
            {"title":"视频","history":{"business":"archive","oid":55,"bvid":"BV1","cid":77},"progress":43},
            {"title":"其他","history":{"business":"live","bvid":"BV2"}}]}}"""
        val result = api.searchHistory("视频 & UP", 2)
        val url = requests.single().url
        assertEquals("/x/web-interface/history/search", url.encodedPath)
        assertEquals("视频 & UP", url.queryParameter("keyword"))
        assertEquals("2", url.queryParameter("pn"))
        assertEquals("30", url.queryParameter("ps"))
        assertFalse(result.hasMore)
        assertEquals(77L, result.items.single().cid)
        assertEquals(43, result.items.single().progressSec)
        assertTrue(api.searchHistory("视频", 1).hasMore)
        response = response.replace("\"list\"", "\"result\"")
        assertEquals(result, api.searchHistory("视频", 2))
    }

    @Test fun invisibleHistoryPageAdvancesOnceAndRepeatedCursorStops() = runBlocking {
        response = """{"code":0,"data":{"list":[{"history":{"business":"live"}}],
            "cursor":{"max":12,"view_at":23}}}"""
        assertEquals(HistoryPage(emptyList(), 0, 0), api.fetchHistory())
        assertEquals(listOf("0", "12"), requests.map { it.url.queryParameter("max") })
        assertEquals("23", requests.last().url.queryParameter("view_at"))
    }

    private fun assertForm(request: Request, path: String, field: Pair<String, String>) {
        assertEquals("POST", request.method)
        assertEquals("https://api.bilibili.com/x/v2/history/$path", request.url.toString())
        val form = request.body as FormBody
        assertEquals(2, form.size)
        assertEquals(mapOf("csrf" to "test-token", field),
            (0 until form.size).associate { form.name(it) to form.value(it) })
    }

    @Test fun libraryDeletesRejectMissingCsrfBeforeSending() = runBlocking {
        cookies.logout()
        val failures = listOf(
            runCatching { api.removeFromWatchLater(1) },
            runCatching { api.clearWatchedFromWatchLater() },
            runCatching { api.removeHistoryItem(2) },
            runCatching { api.clearWatchLater() },
        )
        failures.forEach { assertEquals(-101, (it.exceptionOrNull() as BiliApiException).code) }
        assertTrue(requests.isEmpty())
    }
}
