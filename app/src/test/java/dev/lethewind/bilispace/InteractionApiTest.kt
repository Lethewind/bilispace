package dev.lethewind.bilispace

import android.app.Application
import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InteractionApiTest {
    private val cookies = BiliCookieStore(mapOf("buvid3" to "dev", "SESSDATA" to "fake", "bili_jct" to "token")) {}
    private val requests = mutableListOf<Request>()
    private var timeout = 0L
    private var respond: (Request) -> String = { """{"code":0}""" }
    private val api = BiliApiClient(cookies, OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        requests.add(req)
        timeout = chain.call().timeout().timeoutNanos()
        val body = if (req.url.encodedPath.endsWith("/nav")) {
            """{"code":0,"data":{"wbi_img":{"img_url":"${"a".repeat(32)}","sub_url":"${"b".repeat(32)}"}}}"""
        } else respond(req)
        Response.Builder().code(200).message("OK").request(req).protocol(Protocol.HTTP_1_1)
            .body(body.toResponseBody()).build()
    }.build())

    private fun form(path: String): Map<String, String> {
        val req = requests.last()
        assertEquals("/x/$path", req.url.encodedPath)
        assertEquals("POST", req.method)
        val body = req.body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("token", fields["csrf"])
        return fields - "csrf"
    }

    @Test fun pbpUsesAnonymousThreeSecondCallAndFailsClosed() = runBlocking {
        respond = { """{"events":{"default":[0,2]}}""" }
        val curve = api.fetchHighEnergyGraph("BV 1", 987)
        assertEquals(64, curve.size)
        assertEquals(1f, curve.last())
        val request = requests.single()
        assertEquals("https://bvc.bilivideo.com/pbp/data?bvid=BV%201&cid=987", request.url.toString())
        assertNull(request.withBiliHeaders(cookies).header("Cookie"))
        assertEquals(TimeUnit.SECONDS.toNanos(3), timeout)
        for (body in listOf("", "bad json", """{"events":{"default":[]}}""")) {
            respond = { body }
            assertTrue(api.fetchHighEnergyGraph("BV", 1).isEmpty())
        }
        respond = { throw IOException() }
        assertTrue(api.fetchHighEnergyGraph("BV", 1).isEmpty())
    }

    @Test fun danmakuSendsExactFormAndDoesNotRetryFailures() = runBlocking {
        for ((mode, code) in DanmakuMode.entries.zip(listOf("1", "4", "5"))) {
            api.postDanmaku(19, -10, "  好啊  ", mode, 0xff123456.toInt())
            val fields = form("v2/dm/post")
            assertEquals(mapOf("oid" to "19", "type" to "1", "msg" to "好啊", "progress" to "0",
                "mode" to code, "fontsize" to "25", "pool" to "0", "color" to "1193046"), fields - "rnd")
            assertEquals(0L, fields.getValue("rnd").toLong() % 1000)
        }
        respond = { throw IOException() }
        assertTrue(runCatching { api.postDanmaku(19, 25, "x", DanmakuMode.TOP, 1) }.exceptionOrNull() is IOException)
        assertEquals("25", form("v2/dm/post")["progress"])
        assertEquals(4, requests.size)
        cookies.logout()
        assertTrue(runCatching { api.likeComment(1, 2, true) }.exceptionOrNull() is BiliApiException)
        assertEquals(4, requests.size)
    }

    @Test fun signedCommentsAndReplyPagesParseVotesPinsAndEndMarkers() = runBlocking {
        respond = { """{"code":0,"data":{"cursor":{"next":42,"is_end":false},
            "top":{"upper":{"rpid":7,"action":1,"replies":[{"rpid":8,"action":1}]}},
            "replies":[{"rpid":7},{"rpid":9,"action":2}]}}""" }
        val first = api.fetchCommentsPage(19)
        val url = requests.last().url
        assertEquals("/x/v2/reply/wbi/main", url.encodedPath)
        assertEquals(listOf("19", "1", "3", "0"), listOf("oid", "type", "mode", "next").map(url::queryParameter))
        assertNotNull(url.queryParameter("w_rid"))
        assertEquals(42, first.nextCursor)
        assertFalse(first.isEnd)
        assertEquals(listOf(7L, 9L), first.items.map { it.rpid })
        assertTrue(first.items.first().run { isPinned && isLiked && topReplies.single().isLiked })
        assertFalse(first.items.last().isLiked)
        respond = { """{"code":0,"data":{"cursor":{"next":43,"is_end":true}}}""" }
        assertTrue(api.fetchCommentsPage(19, 42, CommentSortMode.LATEST).isEnd)
        assertEquals("2", requests.last().url.queryParameter("mode"))
        assertEquals("42", requests.last().url.queryParameter("next"))
        respond = { """{"code":0,"data":{"page":{"num":2,"size":10,"count":21},"replies":[{"rpid":1}]}}""" }
        val page = api.fetchCommentReplies(19, 7, 2)
        assertEquals(3, page.nextPage)
        assertTrue(page.hasMore)
        val replies = requests.last().url
        assertEquals("/x/v2/reply/reply", replies.encodedPath)
        assertEquals(listOf("19", "1", "7", "2", "10"),
            listOf("oid", "type", "root", "pn", "ps").map(replies::queryParameter))
        respond = { """{"code":0,"data":{"page":{"count":21},"replies":[{"rpid":1}]}}""" }
        assertFalse(api.fetchCommentReplies(19, 7, 3).hasMore)
    }

    @Test fun commentWritesDistinguishRootAndReply() = runBlocking {
        val base = mapOf("oid" to "19", "type" to "1")
        for (like in listOf(true, false)) {
            api.likeComment(19, 8, like)
            assertEquals(base + mapOf("rpid" to "8", "action" to if (like) "1" else "0"), form("v2/reply/action"))
        }
        assertNull(api.postComment(19, "  abc "))
        assertEquals(base + ("message" to "abc"), form("v2/reply/add"))
        respond = { """{"code":0,"data":{"reply":{"rpid":77,"content":{"message":"收到"}}}}""" }
        assertEquals("收到", api.postComment(19, " 收到 ", 7)?.message)
        assertEquals(base + mapOf("message" to "收到", "parent" to "7", "root" to "7"), form("v2/reply/add"))
    }

    @Test fun folderMembershipAndOnlyNonEmptyDeltasAreSent() = runBlocking {
        respond = { """{"code":0,"data":{"list":[{"id":0},{"id":7,"fav_state":1,"media_count":3,"title":"A"},
            {"id":8,"fav_state":2},{"id":8}]}}""" }
        assertEquals(listOf(FavoriteFolderOption(7, "A", 3, true), FavoriteFolderOption(8, "", membershipKnown = false)),
            api.fetchFavoritePickerFolders(19, 42))
        val url = requests.last().url
        assertEquals("/x/v3/fav/folder/created/list-all", url.encodedPath)
        assertEquals(listOf("42", "19", "2"), listOf("up_mid", "rid", "type").map(url::queryParameter))
        val path = "v3/fav/resource/deal"
        val base = mapOf("rid" to "19", "type" to "2")
        api.updateVideoFavorites(19, listOf(8, 9), listOf(7))
        assertEquals(base + mapOf("add_media_ids" to "8,9", "del_media_ids" to "7"), form(path))
        api.updateVideoFavorites(19, emptyList(), listOf(8))
        assertEquals(base + ("del_media_ids" to "8"), form(path))
        api.updateVideoFavorites(19, listOf(8), emptyList())
        assertEquals(base + ("add_media_ids" to "8"), form(path))
        api.updateVideoFavorites(19, emptyList(), emptyList())
        assertEquals(4, requests.size)
    }
}
