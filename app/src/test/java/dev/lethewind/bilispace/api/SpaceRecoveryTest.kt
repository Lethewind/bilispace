package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.state.BrowsePager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SpaceRecoveryTest {
    private val cookies = BiliCookieStore(mapOf("SESSDATA" to "fixture")) {}
    private val requests = CopyOnWriteArrayList<Request>()
    private fun calls(name: String) = requests.filter { it.url.pathSegments.last() == name }
    private var failure: (Request) -> Int = { 0 }

    private val api = BiliApiClient(cookies, OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().withBiliHeaders(cookies)
        requests += request
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
        val endpoint = request.url.pathSegments.last()
        val n = calls(endpoint).size
        val data = when (endpoint) {
            "spi" -> {
                response.addHeader("Set-Cookie", "b_nut=123$n; Path=/; Secure")
                response.addHeader("Set-Cookie", "SESSDATA=ignored")
                """{"b_3":"a$n","b_4":"b$n"}"""
            }
            "nav" -> """{"wbi_img":{"img_url":"${n.toString().repeat(32)}","sub_url":"${"f".repeat(32)}"}}"""
            "card" -> """{"card":{"mid":42,"name":"作者"}}"""
            "search" -> """{"list":{"vlist":[{"bvid":"BV${request.url.queryParameter("pn")}","title":"视频"}]}}"""
            else -> throw java.io.IOException(endpoint)
        }
        val code = failure(request)
        response.code(if (code > 0) code else 200).body("""{"code":$code,"data":$data}""".toResponseBody()).build()
    }.build())

    @Test fun first412RefreshesDeviceAndSignerAndResignsTheSamePage() = runBlocking {
        failure = { if (it.url.pathSegments.last() == "search" && calls("search").size == 1) 412 else 0 }
        assertEquals("BV3", api.fetchUpSpace(42, 3, " 音乐 ").single().bvid)
        assertEquals(listOf("spi", "nav", "search", "spi", "nav", "search"),
            requests.map { it.url.pathSegments.last() })
        val (first, retry) = calls("search")
        assertNotEquals(first.url.queryParameter("w_rid"), retry.url.queryParameter("w_rid"))
        for ((i, request) in listOf(first, retry).withIndex()) {
            val n = i + 1
            assertEquals("buvid3=a$n; buvid4=b$n; b_nut=123$n; SESSDATA=fixture", request.header("Cookie"))
            assertEquals("https://space.bilibili.com/42/video", request.header("Referer"))
            assertEquals("https://space.bilibili.com", request.header("Origin"))
            assertEquals(USER_AGENT, request.header("User-Agent"))
            assertEquals("音乐", request.url.queryParameter("keyword"))
            assertEquals("3", request.url.queryParameter("pn"))
            for (key in listOf("dm_img_list", "dm_img_str", "dm_cover_img_str", "dm_img_inter", "w_rid")) {
                assertFalse(request.url.queryParameter(key).isNullOrBlank())
            }
        }
        val redirect = retry.newBuilder().url("https://example.org/").build().withBiliHeaders(cookies)
        assertNull(redirect.header("Cookie"))
        assertNull(redirect.header("Origin"))
        assertEquals(REFERER, redirect.header("Referer"))
        assertEquals("buvid3=a2; buvid4=b2", cookies.header(true))
    }

    @Test fun parallelCardAndListShareRefreshAndStopAfterOneRetry() = runBlocking {
        failure = { when (it.url.pathSegments.last()) {
            "search" -> -352
            "card" -> if (calls("card").size == 1) -412 else 0
            else -> 0
        } }
        val profile = async { api.fetchUpProfile(42) }
        val error = runCatching { api.fetchUpSpace(42) }.exceptionOrNull()
        assertEquals(-352, (error as BiliApiException).code)
        assertEquals(42L, profile.await()?.mid)
        for (endpoint in listOf("spi", "nav", "search", "card")) assertEquals(endpoint, 2, calls(endpoint).size)
    }

    @Test fun cancellationDuringBackoffNeverReplaysTheRequest() = runBlocking {
        val rejected = CompletableDeferred<Unit>()
        failure = {
            if (it.url.pathSegments.last() == "search") {
                rejected.complete(Unit)
                -412
            } else 0
        }
        val job = launch { api.fetchUpSpace(42) }
        withTimeout(3000) { rejected.await() }
        delay(50)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf("spi", "nav", "search"), requests.map { it.url.pathSegments.last() })
    }

    @Test fun rejectedSignatureAndDeviceErrorShareOneRetryBudget() = runBlocking {
        failure = { if (it.url.pathSegments.last() != "search") 0 else if (calls("search").size == 1) -403 else -412 }
        val error = runCatching { api.fetchUpSpace(42) }.exceptionOrNull()
        assertEquals(-412, (error as BiliApiException).code)
        assertEquals(listOf("spi", "nav", "search", "nav", "search"), requests.map { it.url.pathSegments.last() })
    }

    @Test fun retryAppendSuccessAndCloseClearSpaceErrors() = runBlocking {
        failure = { if (it.url.pathSegments.last() == "search" && calls("search").size in listOf(1, 3, 5)) 500 else 0 }
        val state = MutableStateFlow(MainBrowseUiState())
        val pager = BrowsePager(this, api, state)
        suspend fun settled() = withTimeout(3000) { state.first { !it.upSpaceLoading } }
        pager.openSpace(42, "作者")
        assertNotNull(settled().errorBanner)
        pager.searchUpSpace("")
        assertNull(state.value.errorBanner)
        state.value = state.value.copy(errorBanner = "late error")
        assertNull(settled().errorBanner)
        pager.load(append = true)
        assertNotNull(settled().errorBanner)
        assertEquals("BV1", state.value.upSpaceItems.single().bvid)
        pager.load(append = true)
        assertNull(state.value.errorBanner)
        assertEquals(listOf("BV1", "BV2"), settled().upSpaceItems.map { it.bvid })
        assertNull(state.value.errorBanner)
        pager.load()
        assertNotNull(settled().errorBanner)
        pager.closeSpace()
        assertNull(state.value.errorBanner)
        assertEquals(5, calls("search").size)
    }
}
