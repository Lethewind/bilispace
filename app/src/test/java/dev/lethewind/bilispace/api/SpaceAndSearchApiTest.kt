package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class SpaceAndSearchApiTest {
    private val cookies = BiliCookieStore(mapOf("SESSDATA" to "fixture", "buvid3" to "3",
        "buvid4" to "4", "b_nut" to "123")) {}
    private val requests = mutableListOf<Request>()
    private var timeout = 0L
    private var body: String? = null
    private val api = BiliApiClient(cookies, OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().withBiliHeaders(cookies)
        requests += request
        timeout = chain.call().timeout().timeoutNanos()
        val json = if (request.url.pathSegments.last() == "nav") {
            """{"code":0,"data":{"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}}"""
        } else body ?: throw IOException("offline")
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(json.toResponseBody()).build()
    }.build())

    @Test fun profileKeepsLoginAndUsesShortTimeout() = runBlocking {
        body = """{"code":0,"data":{"card":{"mid":"42","name":"作者","face":"//i.example/a","sign":"你好"},
            "follower":3000000000,"archive_count":"36","following":true}}"""
        assertEquals(UpSpaceProfile(42, "作者", "https://i.example/a", "你好", 3000000000L, 36, true),
            api.fetchUpProfile(42))
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://api.bilibili.com/x/web-interface/card?mid=42&photo=false", request.url.toString())
        assertEquals("buvid3=3; buvid4=4; b_nut=123; SESSDATA=fixture", request.header("Cookie"))
        assertEquals("https://space.bilibili.com/42/video", request.header("Referer"))
        assertEquals("https://space.bilibili.com", request.header("Origin"))
        assertEquals(USER_AGENT, request.header("User-Agent"))
        assertEquals(TimeUnit.SECONDS.toNanos(3), timeout)
    }

    @Test fun optionalProfileRejectsTransportErrorsBadDataAndMismatchedAuthors() = runBlocking {
        for (invalid in listOf(null, "{", """{"code":-403,"data":{"card":{"name":"ignored"}}}""",
            """{"code":0,"data":{}}""", """{"code":0,"data":{"card":{"name":"other","mid":"1"}}}""")) {
            body = invalid
            assertNull(api.fetchUpProfile(42))
        }
    }

    @Test fun signedRequestsCarryDurationAndSpaceOrderIncludingDefaults() = runBlocking {
        body = """{"code":0,"data":{}}"""
        api.searchVideos("clip")
        assertEquals("0", requests.last().url.queryParameter("duration"))
        for (duration in SearchDuration.entries) {
            api.searchVideos("clip", 2, SearchOrder.CLICK, duration)
            val url = requests.last().url
            assertEquals("/x/web-interface/wbi/search/type", url.encodedPath)
            assertEquals(duration.apiValue.toString(), url.queryParameter("duration"))
            assertEquals("click", url.queryParameter("order"))
            assertEquals("2", url.queryParameter("page"))
            assertNotNull(url.queryParameter("w_rid"))
        }
        api.fetchUpSpace(42)
        assertEquals("pubdate", requests.last().url.queryParameter("order"))
        for (order in UpSpaceOrder.entries) {
            api.fetchUpSpace(42, 3, " 现场 ", order)
            val url = requests.last().url
            assertEquals("/x/space/wbi/arc/search", url.encodedPath)
            assertEquals(order.apiValue, url.queryParameter("order"))
            assertEquals("现场", url.queryParameter("keyword"))
            assertEquals("3", url.queryParameter("pn"))
            assertNotNull(url.queryParameter("w_rid"))
        }
    }
}
