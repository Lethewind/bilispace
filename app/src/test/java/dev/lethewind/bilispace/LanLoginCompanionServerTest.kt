package dev.lethewind.bilispace.api

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.lethewind.bilispace.loopbackV4
import dev.lethewind.bilispace.testIpv4
import java.io.BufferedReader
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanLoginCompanionServerTest {
    private val qr = "https://passport.bilibili.com/h5-app/passport/login/scan?navhide=1&qrcode_key=test'only"
    private fun server() = LanLoginCompanionServer { WifiSubnet(loopbackV4, 8) }

    @Test fun usesActualIpv4PrefixIncludingPartialBytes() {
        val wifi = WifiSubnet(testIpv4(192, 168, 7, 133), 25)
        assertTrue(wifi.contains(testIpv4(192, 168, 7, 254)))
        assertFalse(wifi.contains(testIpv4(192, 168, 7, 127)))
        val loopbackV6 = InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })
        assertFalse(wifi.contains(loopbackV6))
        assertTrue(WifiSubnet(testIpv4(10, 0, 5, 3), 22).contains(testIpv4(10, 0, 7, 5)))
        assertThrows(IllegalArgumentException::class.java) { WifiSubnet(testIpv4(10, 0, 0, 1), 0) }
    }

    @Test fun pngDecodesToOriginalUrlAndLinkIsEscaped() {
        val response = loginPageResponse(qr).decodeToString()
        val html = response.substringAfter("\r\n\r\n")
        assertTrue(response.contains("Content-Length: ${html.toByteArray().size}\r\n"))
        assertTrue(response.contains("Cache-Control: no-store"))
        assertTrue(response.contains("Referrer-Policy: no-referrer"))
        assertTrue(html.contains("navhide=1&amp;qrcode_key=test&#39;only\""))
        assertTrue(html.contains("rel=\"noopener noreferrer\""))
        assertTrue(html.contains("fetch(location.pathname + '/status'"))
        assertFalse(html.contains(qr))
        val data = html.substringAfter("data:image/png;base64,").substringBefore('"')
        val image = ImageIO.read(Base64.getDecoder().decode(data).inputStream())
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        val luminance = RGBLuminanceSource(image.width, image.height, pixels)
        assertEquals(qr, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(luminance))).text)
    }

    @Test fun rejectsUnsafeLinksWithoutEchoingThem() {
        listOf(
            "javascript:alert(1)", "http://passport.bilibili.com/",
            "https://passport.bilibili.com.example.org/", "https://user@passport.bilibili.com/",
            "https://passport.bilibili.com:9443/", "$qr\r\n", "$qr\"><script>", qr + "a".repeat(1024),
        ).forEach { input ->
            val failure = assertThrows(IllegalArgumentException::class.java) { loginPageResponse(input) }
            assertFalse(failure.message.orEmpty().contains(input))
        }
    }

    private fun URI.connect(request: String) = Socket(host, port).apply {
        soTimeout = 2500
        getOutputStream().write(request.toByteArray())
    }

    private fun URI.request(route: String, host: String = authority): String =
        connect("$route HTTP/1.1\r\nHost: $host\r\n\r\n").use {
            it.getInputStream().readBytes().decodeToString()
        }

    @Test fun onlyServesExpectedHostMethodAndResources() {
        server().use { service ->
            val uri = URI(service.start(qr))
            assertEquals(loopbackV4.hostAddress, uri.host)
            assertTrue(uri.port in 49152..65535)
            assertTrue(uri.path.matches(Regex("/s/[0-9a-f]{32}")))
            assertTrue(uri.request("GET ${uri.path}").contains("data:image/png"))
            assertTrue(uri.request("GET ${uri.path}", "other.test").isEmpty())
            val other = server().use { URI(it.start(qr)).path }
            assertFalse(other == uri.path)
            for (route in listOf("POST ${uri.path}", "GET /", "GET /status", "GET $other",
                "GET $other/status", "GET ${uri.path}?x=1")) {
                val response = uri.request(route)
                assertTrue(response.startsWith("HTTP/1.1 404"))
                assertFalse(response.contains("test&#39;only"))
            }
            uri.connect("x".repeat(8192)).use { assertEquals(-1, it.getInputStream().read()) }
            assertThrows(IllegalStateException::class.java) { service.start(qr) }
        }
    }

    private fun URI.poll() = connect("GET $path/status HTTP/1.1\r\nHost: $authority\r\n\r\n")

    private fun Socket.awaitHeaders(): BufferedReader {
        val reader = getInputStream().bufferedReader()
        assertEquals("HTTP/1.1 200 OK", reader.readLine())
        while (reader.readLine().isNotEmpty()) { /* wait for the server to register this poll */ }
        return reader
    }

    @Test fun immediateCloseAfterSuccessCompletesAllWaitingPolls() {
        server().use { service ->
            val uri = URI(service.start(qr))
            uri.poll().use { first ->
                uri.poll().use { second ->
                    val readers = listOf(first.awaitHeaders(), second.awaitHeaders())
                    assertTrue(readers.none { it.ready() })
                    service.markSuccess()
                    service.close()
                    readers.forEach { assertEquals("""{"status":"success"}""", it.readText()) }
                }
            }
        }
    }

    @Test fun retirementAndSuccessRejectBothRoutes() {
        server().use { service ->
            val uri = URI(service.start(qr))
            service.retire()
            assertTrue(uri.request("GET ${uri.path}").startsWith("HTTP/1.1 404"))
            service.markSuccess()
            for (suffix in listOf("", "/status")) {
                assertTrue(uri.request("GET ${uri.path}$suffix").startsWith("HTTP/1.1 404"))
            }
        }
    }

    @Test fun cancellationReleasesWaitingAndIncompleteRequestsWithoutSuccess() {
        server().use { service ->
            val uri = URI(service.start(qr))
            uri.connect("GET / HTTP/1.1\r\n").use { incomplete ->
                uri.poll().use { poll ->
                    val reader = poll.awaitHeaders()
                    service.close()
                    assertEquals("", reader.readText())
                    assertEquals(-1, incomplete.getInputStream().read())
                    assertThrows(java.io.IOException::class.java) { uri.request("GET /") }
                }
            }
        }
    }

    @Test fun idleClientPollAndSessionHaveSeparateDeadlines() {
        val clock = AtomicLong()
        LanLoginCompanionServer(clock::get) { WifiSubnet(loopbackV4, 8) }.use { service ->
            val uri = URI(service.start(qr))
            uri.connect("GET / HTTP/1.1\r\n").use { slow ->
                uri.poll().use { poll ->
                    val reader = poll.awaitHeaders()
                    clock.set(3_000)
                    assertEquals(-1, slow.getInputStream().read())
                    assertFalse(reader.ready())
                    clock.set(15_000)
                    assertEquals("""{"status":"waiting"}""", reader.readText())
                }
            }
            uri.poll().use { poll ->
                val reader = poll.awaitHeaders()
                clock.set(180_000)
                assertEquals("", reader.readText())
            }
        }
    }

    @Test fun capsConcurrentConnectionsAndReclaimsSlots() {
        server().use { service ->
            val uri = URI(service.start(qr))
            val polls = List(8) { uri.poll().also { it.awaitHeaders() } }
            try {
                uri.connect("").use { assertEquals(-1, it.getInputStream().read()) }
                service.markSuccess()
                polls.forEach { it.getInputStream().readBytes() }
                assertTrue(uri.request("GET ${uri.path}/status").startsWith("HTTP/1.1 404"))
            } finally {
                polls.forEach { it.close() }
            }
        }
    }
}
