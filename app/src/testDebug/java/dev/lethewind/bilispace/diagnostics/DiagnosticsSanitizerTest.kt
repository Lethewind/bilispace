package dev.lethewind.bilispace.diagnostics

import dev.lethewind.bilispace.loopbackV4
import dev.lethewind.bilispace.testIpv4
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsSanitizerTest {
    private val clean = { text: String -> DiagnosticsSanitizer.clean(text, 2_000) }
    private val lanHost = checkNotNull(testIpv4(192, 168, 31, 77).hostAddress)
    private val mockJwt = listOf("eyJheader", "eyJpayload", "fakeSignature").joinToString(".")

    @Test fun everyCredentialShapeIsRemoved() {
        val secret = "s3cr3tV4lue"
        val keys = listOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "access_key", "refresh_token",
            "accessKey", "access_token", "refreshToken", "ac_time_value", "csrf", "sid", "buvid3", "qrcode_key", "sessdata")
        for (key in keys) {
            for (text in listOf(
                "$key=$secret; path=/", "$key: $secret", "$key = '$secret'", "a=1&$key=$secret&b=2", "$key%3D$secret",
                "{\"$key\":\"$secret\"}", "{\\\"$key\\\":\\\"$secret\\\"}", "{$key=$secret, x=1}",
                "Cookie(name=$key, value=$secret)", "{\"name\":\"$key\",\"value\":\"$secret\"}",
            )) {
                assertFalse("$text -> ${clean(text)}", clean(text).contains(secret))
            }
        }
    }

    @Test fun headersLoseTheirWholeLineButKeepTheNext() {
        for (header in listOf("Cookie", "cookie", "Set-Cookie", "Authorization", "Proxy-Authorization", "rawCookieHeader")) {
            val out = clean("$header: Bearer one two=three; four=five\nnext line")
            assertFalse(out, listOf("one", "two", "three", "four", "five").any(out::contains))
            assertTrue(out, out.endsWith("\nnext line"))
        }
        assertFalse(clean("sent bearer abc.def-ghi").contains("abc"))
    }

    @Test fun commaInsideSessdataDoesNotLeakTheTail() {
        val value = listOf("1a2b3c4d", "0".repeat(10), "ef567*c1").joinToString(",")
        for (text in listOf("SESSDATA=$value", value, value.replace(",", "%2C"), "x ${value.replace(",", "%252C")} y")) {
            val out = clean(text)
            assertFalse(out, out.contains("1a2b3c4d") || out.contains("ef567"))
        }
    }

    @Test fun urlsLoseQueryAndUserButKeepThePath() {
        assertEquals("GET https://api.bilibili.com/x/player?*** failed",
            clean("GET https://api.bilibili.com/x/player?deadline=1&upsig=abc&mid=42 failed"))
        val login = clean(URI("https", "user:pass", "host.test", -1, "/a", null, "token=zzz").toString())
        assertFalse(login, listOf("user", "pass", "zzz").any(login::contains))
    }

    @Test fun addressesAreRemovedAndVersionsStay() {
        val ipv4 = listOf(testIpv4(10, 1, 2, 3), testIpv4(172, 16, 0, 9), loopbackV4, testIpv4(169, 254, 1, 1))
        val ipv6 = listOf(
            listOf("fe80", "", "1ff", "fe23", "4567", "890a").joinToString(":"),
            listOf("fd00", "1", "2", "3", "4", "5", "6", "7").joinToString(":"),
            listOf("", "", "1").joinToString(":"),
        )
        for (ip in ipv4.map { checkNotNull(it.hostAddress) } + lanHost + ipv6) {
            for (text in listOf(ip, "failed to connect to /$ip", "host=$ip.")) assertFalse(text, clean(text).contains(ip))
        }
        assertFalse(clean("http://$lanHost:8080/login").contains("192.168"))
        assertEquals("version 1.0.1 at 12:30:45", clean("version 1.0.1 at 12:30:45"))
    }

    @Test fun bareHexAndJwtAreRemoved() {
        assertEquals("token ***", clean("token " + "0123456789abcdef".repeat(2)))
        assertEquals("***", clean(mockJwt))
    }

    @Test fun ordinaryDiagnosticsAreUntouchedAndCleaningIsIdempotent() {
        for (text in listOf("DASH qn=80 codecId=12", "playback stall positionMs=1200 aheadMs=4000 codec=HEVC attempt=1 rebuild=true",
            "at dev.lethewind.bilispace.api.BiliCookieStore.load(BiliCookieStore.kt:42)", "网络连接失败，请重试")) {
            assertEquals(text, clean(text))
        }
        val dirty = "Cookie: SESSDATA=a; bili_jct=b\nhttps://h.test/p?k=v $lanHost access_key=zz"
        assertEquals(clean(dirty), clean(clean(dirty)))
    }

    @Test fun lengthIsBoundedWithoutExposingACutValue() {
        val out = DiagnosticsSanitizer.clean("x".repeat(15) + "SESSDATA=" + "q".repeat(500), 20)
        assertEquals(20, out.length)
        assertFalse(out.contains("q"))
        assertEquals("", DiagnosticsSanitizer.clean(null))
        assertEquals("", DiagnosticsSanitizer.clean("secret", 0))
    }

    @Test fun hyphenatedCredentialKeysAreRemoved() {
        val secret = "s3cr3tHyphenVal"
        val keys = listOf(
            "x-bili-csrf", "x-bili-csrf-token", "access-token", "refresh-token", "api-key",
            "x-api-key", "access-key", "bili-jct", "bili-ticket", "csrf-token", "qrcode-key", "ac-time-value",
        )
        for (key in keys) {
            for (text in listOf(
                "$key=$secret&ok=1",
                "$key: $secret",
                "${key.uppercase()}: $secret",
                "{\"$key\":\"$secret\"}",
                "$key%3D$secret",
                "Cookie(name=$key, value=$secret)",
                "{\"name\":\"$key\",\"value\":\"$secret\"}",
            )) {
                assertFalse("$text -> ${clean(text)}", clean(text).contains(secret))
            }
        }
    }

    @Test fun shrinkingEarlierRuleNeverExposesBoundaryCutTokenOrIp() {
        val bareHex = "0123456789abcdef".repeat(2)
        val longUrl = "https://api.bilibili.com/x/player?" + "a=1&".repeat(45) // 214 chars > 2 * limit (100)
        val hexOut = DiagnosticsSanitizer.clean("$longUrl $bareHex", 100)
        assertEquals("https://api.bilibili.com/x/player?*** ***", hexOut)
        assertFalse(hexOut, hexOut.contains("01234567"))

        val ipOut = DiagnosticsSanitizer.clean("$longUrl $lanHost", 100)
        assertEquals("https://api.bilibili.com/x/player?*** ***", ipOut)
        assertFalse(ipOut, ipOut.contains("192."))

        val jwtOut = DiagnosticsSanitizer.clean("$longUrl $mockJwt", 100)
        assertEquals("https://api.bilibili.com/x/player?*** ***", jwtOut)
        assertFalse(jwtOut, jwtOut.contains("eyJheader"))

        val cookieHeader = "Cookie: " + "k=v; ".repeat(40)
        val cookieOut = DiagnosticsSanitizer.clean("$cookieHeader\n$lanHost $bareHex", 100)
        assertEquals("Cookie: ***\n*** ***", cookieOut)
        assertFalse(cookieOut, cookieOut.contains("192.168") || cookieOut.contains("012345"))

        val directCut = DiagnosticsSanitizer.clean("x".repeat(28) + " " + bareHex, 32)
        assertEquals("x".repeat(28) + " ***", directCut)
    }
}
