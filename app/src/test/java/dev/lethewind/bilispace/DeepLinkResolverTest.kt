package dev.lethewind.bilispace

import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

// Retain OkHttp's cancellation flag, but deliver every response in memory.
internal class FakeDeepLinkCall(
    request: Request,
    private val onEnqueue: FakeDeepLinkCall.() -> Unit = {},
) : Call by shortLinkClient.newCall(request) {
    private lateinit var callback: Callback

    override fun execute(): Response = error("Unexpected synchronous request")

    override fun enqueue(responseCallback: Callback) {
        callback = responseCallback
        onEnqueue()
    }

    fun respond(code: Int, vararg locations: String) {
        val response = Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("Offline").body("".toResponseBody())
        locations.forEach { response.addHeader("Location", it) }
        callback.onResponse(this, response.build())
    }

    fun failRequest() = callback.onFailure(this, IOException("Offline"))
}

class DeepLinkResolverTest {
    private val bvid = "BV1xx411c7mD"
    private val video = "https://www.bilibili.com/video/$bvid"
    private val short = "https://b23.tv/test"
    private val local = DeepLinkResolver { error("Unexpected network request") }

    @Test fun directLinksAndEncodedArgumentsNeedNoHttp() = runTest {
        for (link in listOf(
            "bilispace://play?bvid=$bvid",
            "bilispace://play?from=share&bvid=BV%31xx411c7mD",
            "bilispace://play?url=$video",
            "bilispace://play?url=https%3A%2F%2Fm.bilibili.com%2Fvideo%2F$bvid%3Fp%3D2%26from%3Dshare",
            "$video/?p=1#play",
            "https://m.bilibili.com/video/$bvid",
        )) assertEquals(link, bvid, local.resolve(link)?.bvid)
    }

    @Test fun rejectsAmbiguousMalformedAndUnsupportedLinksBeforeAnyRequest() = runTest {
        for (link in listOf(
            null, "", bvid, "bilispace://play", "bilispace://play?url=%xx",
            "bilispace://other?bvid=$bvid", "bilispace://play/other?bvid=$bvid",
            "bilispace://play?bvid=$bvid&url=$short", "bilispace://play?url=$short&url=$video",
            "bilispace://play?bvid=$bvid&%62vid=$bvid", "bilispace://play?url=bilispace://play?bvid=$bvid",
            "bilispace://play?url=https%253A%252F%252Fb23.tv%252Ftest",
            "bilispace://play?url=http://b23.tv/test", "bilispace://play?bvid=BV2xx411c7mD",
            "$video/extra", "${video}x", "https://www.bilibili.com/?bvid=$bvid",
            "https://bilibili.com/video/$bvid", "https://b23.tv/", "https://b23.tv/%2Ftest",
            "https://b23.tv:8080/test", "https://user@b23.tv/test", "https://b23.tv.invalid/test",
            "http://b23.tv/test", "https://b23.tv/" + "a".repeat(4096),
        )) assertNull(link, local.resolve(link))
    }

    @Test fun shortLinksUseOnlyAnonymousBoundedRequestsAndStopAtVideo() = runTest {
        assertSame(CookieJar.NO_COOKIES, shortLinkClient.cookieJar)
        assertTrue(shortLinkClient.interceptors.isEmpty() && shortLinkClient.networkInterceptors.isEmpty())
        assertFalse(shortLinkClient.followRedirects)
        assertFalse(shortLinkClient.followSslRedirects)
        assertFalse(shortLinkClient.retryOnConnectionFailure)
        assertTrue(shortLinkClient.callTimeoutMillis in 1..3_000)
        val requests = mutableListOf<String>()
        val resolver = DeepLinkResolver { request ->
            requests += request.url.toString()
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            FakeDeepLinkCall(request) {
                when (request.url.encodedPath) {
                    "/first" -> respond(301, "/second?source=discard")
                    "/second" -> respond(307, "https://b23.tv/third#fragment")
                    "/third" -> respond(308, "https://m.bilibili.com/video/$bvid/?p=2")
                    else -> error("Unexpected request")
                }
            }
        }
        assertEquals(VideoLink(bvid, page = 2), resolver.resolve("bilispace://play?url=https%3A%2F%2Fb23.tv%2Ffirst%3Ffrom%3Dshare"))
        assertEquals(listOf("first", "second", "third").map { "https://b23.tv/$it" }, requests)
    }

    @Test fun everyRedirectIsCheckedBeforeFollowingOrAcceptingAVideo() = runTest {
        for (location in listOf(
            "http://b23.tv/next", "http://www.bilibili.com/video/$bvid", "https://b23.tv.invalid/next",
            "https://b23.tv@other.invalid/next", "https://@b23.tv/next", "https://b23.tv:444/next",
            "//other.invalid/video/$bvid", "https://www.bilibili.com.invalid/video/$bvid",
            "https://user@m.bilibili.com/video/$bvid", "https://www.bilibili.com:444/video/$bvid",
            "bilispace://play?bvid=$bvid", "$video/extra", "https://b23.tv/%", "",
        )) {
            val requests = mutableListOf<String>()
            val resolver = DeepLinkResolver { request ->
                requests += request.url.encodedPath
                FakeDeepLinkCall(request) { respond(302, if (requests.size == 1) "/intermediate" else location) }
            }
            assertNull(location, resolver.resolve(short))
            assertEquals(location, listOf("/test", "/intermediate"), requests)
        }
    }

    @Test fun rejectsMissingOrMultipleLocationsNonRedirectsAndIoFailures() = runTest {
        val responses = listOf<FakeDeepLinkCall.() -> Unit>(
            { respond(302) }, { respond(302, video, short) }, { respond(200, video) },
            { respond(404, video) }, { failRequest() },
        )
        for (response in responses) {
            val resolver = DeepLinkResolver { FakeDeepLinkCall(it, response) }
            assertNull(resolver.resolve(short))
        }
    }

    @Test fun repeatedTargetsAndLongChainsAreBounded() = runTest {
        var count = 0
        val loop = DeepLinkResolver { request ->
            count++
            FakeDeepLinkCall(request) { respond(302, "$short?count=$count") }
        }
        assertNull(loop.resolve(short))
        assertEquals(1, count)
        count = 0
        val chain = DeepLinkResolver { request ->
            count++
            FakeDeepLinkCall(request) { respond(303, "/hop$count") }
        }
        assertNull(chain.resolve(short))
        assertEquals(4, count)
    }

    @Test fun overallDeadlineCancelsAStalledCall() = runTest {
        lateinit var stalled: FakeDeepLinkCall
        val resolver = DeepLinkResolver { FakeDeepLinkCall(it).also { call -> stalled = call } }
        assertNull(resolver.resolve(short))
        assertTrue(stalled.isCanceled())
    }
}
