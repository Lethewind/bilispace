package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class VideoTagsApiTest {
    private val cookies = BiliCookieStore(mapOf("SESSDATA" to "fake", "buvid3" to "device")) {}
    private val requests = mutableListOf<Request>()
    private var timeoutNanos = 0L
    private var status = 200
    private var body: String? = null
    private val api = BiliApiClient(cookies, OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().withBiliHeaders(cookies)
        requests.add(request)
        timeoutNanos = chain.call().timeout().timeoutNanos()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("test")
            .body((body ?: throw IOException("offline")).toResponseBody()).build()
    }.build())

    @Test fun tagsUseAnonymousShortGetAndKeepFirstOccurrence() = runBlocking {
        body = """{"code":0,"data":[{"tag_name":" 音乐 "},{"tag_name":"现场"},
            {"tag_name":"音乐"},{"tag_name":"  "},{"tag_name":"Live House"}]}"""
        assertEquals(listOf("音乐", "现场", "Live House"), api.fetchVideoTags("BV1xx411c7mD"))
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://api.bilibili.com/x/web-interface/view/detail/tag?bvid=BV1xx411c7mD",
            request.url.toString())
        assertNull(request.header("Cookie"))
        assertTrue(timeoutNanos in 1L..TimeUnit.SECONDS.toNanos(3))
    }

    @Test fun tagsIgnoreMalformedRowsAndNonArrayData() {
        val data = BiliApiParser.data("""{"code":0,"data":[null,"文字",{},{"name":"错字段"},
            {"tag_name":null},{"tag_name":7},{"tag_name":false},{"tag_name":[]},{"tag_name":"有效"}]}""")
        assertEquals(listOf("有效"), BiliApiParser.tags(data))
        for (value in listOf("null", "[]", """{"tag_name":"单个对象"}""")) {
            assertTrue(BiliApiParser.tags(BiliApiParser.data("""{"code":0,"data":$value}""")).isEmpty())
        }
    }

    @Test fun tagsLimitAppliesAfterTrimmingAndDeduplication() {
        val rows = (1..14).joinToString(",") { """{"tag_name":" 标签$it "},{"tag_name":"标签$it"}""" }
        val data = BiliApiParser.data("""{"code":0,"data":[{"tag_name":""},$rows]}""")
        assertEquals((1..12).map { "标签$it" }, BiliApiParser.tags(data))
    }

    @Test fun optionalTagsReturnEmptyOnTransportHttpApiAndJsonErrors() = runBlocking {
        assertTrue(api.fetchVideoTags("BV1").isEmpty())
        body = """{"code":0,"data":[{"tag_name":"忽略"}]}"""
        status = 503
        assertTrue(api.fetchVideoTags("BV1").isEmpty())
        status = 200
        body = """{"code":-403,"data":[{"tag_name":"忽略"}]}"""
        assertTrue(api.fetchVideoTags("BV1").isEmpty())
        body = "{"
        assertTrue(api.fetchVideoTags("BV1").isEmpty())
        assertEquals(4, requests.size)
    }
}
