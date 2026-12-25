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
        assertEquals(3, requests.size)
        assertForm(requests[0], "toview/del", "aid" to "9000000001")
        assertForm(requests[1], "toview/del", "viewed" to "true")
        assertForm(requests[2], "delete", "kid" to "archive_9000000002")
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
        )
        failures.forEach { assertEquals(-101, (it.exceptionOrNull() as BiliApiException).code) }
        assertTrue(requests.isEmpty())
    }
}
