package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.api.BiliCookies
import org.junit.Assert.*
import org.junit.Test

class BiliCookieStoreTest {
    @Test fun roundTripPreservesEncodedValuesAndLogoutKeepsDevices() {
        var persisted = emptyMap<String, String>()
        val store = BiliCookieStore(persisted) { persisted = it }
        store.save(listOf(
            "buvid4=4; Path=/", "buvid3=3", "SESSDATA=a%2Cb==; HttpOnly; Secure; Domain=.bilibili.com",
            "bili_jct=test", "DedeUserID=12", "DedeUserID__ckMd5=md", "junk=ignored",
        ))
        val restored = BiliCookieStore(persisted) { persisted = it }
        assertEquals("buvid3=3; buvid4=4; SESSDATA=a%2Cb==; bili_jct=test; DedeUserID=12; DedeUserID__ckMd5=md",
            restored.header())
        assertEquals("test", restored.csrf)
        assertEquals("buvid3=3; buvid4=4", restored.header(true))
        restored.logout()
        assertEquals("buvid3=3; buvid4=4", BiliCookies.header(persisted))
        assertEquals("", restored.csrf)
    }

    @Test fun updatesAndExpiresIndividualValues() {
        val before = mapOf("SESSDATA" to "old", "bili_jct" to "a", "buvid3" to "3")
        val after = BiliCookies.merge(before, listOf(
            "SESSDATA=expired; Max-Age=0", "bili_jct=b", "bili_jct=c", "buvid3=; Path=/",
            "buvid4=old; Expires=Wed, 09 Jun 2021 10:18:14 GMT",
        ))
        assertEquals(mapOf("bili_jct" to "c"), after)
        assertEquals("old", before["SESSDATA"])
    }

    @Test fun invalidOrUnrelatedHeadersAreDiscarded() {
        val headers = listOf("no equals", "SESSDATA=a; Domain=example.org", "bili_jct=test\r\nX: bad")
        assertTrue(BiliCookies.merge(emptyMap(), headers).isEmpty())
        assertEquals("", BiliCookies.header(mapOf("SESSDATA" to "a; injected=b")))
    }
}
