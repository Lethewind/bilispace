package dev.lethewind.bilispace.api

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

private const val MAX_CLIENTS = 8
private const val IO_TIMEOUT_MS = 3_000L
private const val POLL_MS = 15_000L
internal const val QR_SESSION_MS = 180_000L

private fun nowMs() = System.nanoTime() / 1_000_000

internal class WifiSubnet(val address: Inet4Address, private val prefix: Int) {
    init { require(prefix in 1..32) }

    fun contains(peer: InetAddress): Boolean {
        if (peer !is Inet4Address) return false
        fun bits(ip: Inet4Address) = ByteBuffer.wrap(ip.address).int ushr (32 - prefix)
        return bits(peer) == bits(address)
    }
}

private fun wifiSubnet(context: Context): WifiSubnet {
    val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    val network = checkNotNull(manager.activeNetwork) { "请先连接 Wi-Fi" }
    val caps = checkNotNull(manager.getNetworkCapabilities(network))
    check(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) { "请使用 Wi-Fi 直连" }
    return manager.getLinkProperties(network)?.linkAddresses?.firstNotNullOfOrNull { link ->
        val ip = link.address as? Inet4Address ?: return@firstNotNullOfOrNull null
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isMulticastAddress ||
            link.prefixLength !in 1..32) null else WifiSubnet(ip, link.prefixLength)
    } ?: error("当前 Wi-Fi 没有可用的 IPv4 地址")
}

/** One QR login per instance. Call start on an IO dispatcher. */
class LanLoginCompanionServer internal constructor(
    private val clockMs: () -> Long = ::nowMs,
    private val subnet: () -> WifiSubnet,
) : Closeable {
    constructor(context: Context) : this(subnet = { wifiSubnet(context) })

    private var worker: Thread? = null
    private var selector: Selector? = null
    @Volatile private var retired = false
    @Volatile private var success = false
    @Volatile private var closed = false

    @Synchronized
    fun start(qrUrl: String): String {
        check(worker == null && !closed && !retired)
        val wifi = subnet()
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val path = "/s/" + nonce.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val page = loginPageResponse(qrUrl)
        val server = ServerSocketChannel.open()
        try {
            server.configureBlocking(false)
            val port = bind(server, wifi.address)
            val host = "${wifi.address.hostAddress}:$port"
            val loop = Selector.open()
            selector = loop
            server.register(loop, SelectionKey.OP_ACCEPT)
            worker = thread(name = "LanLogin", isDaemon = true) {
                serve(server, loop, wifi, host, path, page)
            }
            return "http://$host$path"
        } catch (e: Exception) {
            server.release()
            selector?.release()
            throw e
        }
    }

    private fun bind(server: ServerSocketChannel, address: Inet4Address): Int {
        repeat(16) {
            val port = Random.nextInt(49152, 65536)
            try {
                server.bind(InetSocketAddress(address, port), MAX_CLIENTS)
                return port
            } catch (_: BindException) {
                // Another listener may own this port.
            }
        }
        throw IOException("无法在 Wi-Fi 上启动登录服务")
    }

    // Stop admitting requests while account validation finishes. Existing long polls
    // receive success only after the credentials have been committed.
    fun retire() {
        retired = true
    }

    @Synchronized
    fun markSuccess() {
        if (closed) return
        retire()
        success = true
        selector?.wakeup()
    }

    @Synchronized
    override fun close() {
        retire()
        closed = true
        selector?.wakeup()
        worker?.join()
        worker = null
        selector = null
    }

    // A single owner keeps all socket IO non-blocking, including the last success write.
    private fun serve(
        server: ServerSocketChannel, loop: Selector, wifi: WifiSubnet, host: String, path: String, page: ByteArray,
    ) {
        val clients = mutableListOf<LoginClient>()
        val expires = clockMs() + QR_SESSION_MS
        try {
            while (true) {
                loop.select(250)
                loop.selectedKeys().clear()
                val now = clockMs()
                val stopping = closed || now >= expires
                val loggedIn = success
                if (!stopping) server.accept()?.let { socket ->
                    try {
                        if (clients.size >= MAX_CLIENTS || !wifi.contains(socket.socket().inetAddress)) {
                            socket.release()
                        } else {
                            clients.add(LoginClient(socket, loop, now))
                        }
                    } catch (_: IOException) {
                        socket.release()
                    }
                }
                clients.removeAll { client ->
                    val keep = try {
                        client.advance(now, host, path, if (retired) null else page, loggedIn, stopping)
                    } catch (_: IOException) {
                        false
                    }
                    if (!keep) client.close()
                    !keep
                }
                if (stopping) break
            }
        } catch (_: IOException) {
            // The network may disappear while the login dialog is open.
        } finally {
            server.release()
            clients.forEach { it.close() }
            loop.release()
        }
    }
}

private fun Closeable.release() {
    try { close() } catch (_: IOException) { }
}

private class LoginClient(private val socket: SocketChannel, loop: Selector, opened: Long) : Closeable {
    private val key = socket.configureBlocking(false).register(loop, SelectionKey.OP_READ)
    private val request = ByteBuffer.allocate(8192)
    private var deadline = opened + IO_TIMEOUT_MS
    private var sendingPage = false
    private var polling = false
    private var output: ByteBuffer? = null

    override fun close() = socket.release()

    // Return false to drop this connection. Only one request per socket is accepted.
    fun advance(now: Long, host: String, path: String, page: ByteArray?, success: Boolean, stopping: Boolean): Boolean {
        if (sendingPage && page == null) return false
        if (stopping && !(polling && success)) return false
        if (now >= deadline && (!polling || output != null)) return false
        if (output == null && !polling) {
            if (socket.read(request) < 0) return false
            val size = request.position()
            if (size < 4 || request.getInt(size - 4) != 0x0d0a0d0a) return request.hasRemaining()
            val route = route(host) ?: return false
            output = ByteBuffer.wrap(when {
                page != null && route == "GET $path" -> {
                    sendingPage = true
                    page
                }
                page != null && route == "GET $path/status" -> {
                    polling = true
                    statusHeaders
                }
                else -> response("text/plain", "Not Found", "404 Not Found")
            })
            key.interestOps(SelectionKey.OP_WRITE)
        }
        output?.let {
            socket.write(it)
            if (it.hasRemaining()) return true
            if (!polling) return false
            output = null
            deadline = now + POLL_MS
            key.interestOps(SelectionKey.OP_READ)
        }
        if (!success && now < deadline) {
            request.clear()
            return socket.read(request) == 0
        }

        polling = false
        deadline = now + IO_TIMEOUT_MS
        val result = ByteBuffer.wrap(if (success) successBody else waitingBody)
        socket.write(result)
        if (!result.hasRemaining()) return false
        output = result
        key.interestOps(SelectionKey.OP_WRITE)
        return true
    }

    private fun route(host: String): String? {
        val lines = String(request.array(), 0, request.position(), Charsets.US_ASCII).split("\r\n")
        val hosts = lines.filter { it.startsWith("Host:", ignoreCase = true) }
        if (hosts.singleOrNull()?.substringAfter(':')?.trim() != host) return null
        val line = lines.first()
        if (!line.endsWith(" HTTP/1.1") && !line.endsWith(" HTTP/1.0")) return null
        return line.substringBeforeLast(' ')
    }
}

// Equal-length bodies let the browser receive headers before the long poll completes.
private val successBody = """{"status":"success"}""".toByteArray()
private val waitingBody = """{"status":"waiting"}""".toByteArray()
private val statusHeaders = headers("application/json", successBody.size, "200 OK")

private fun headers(type: String, length: Int, status: String) = (
    "HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: $length\r\n" +
        "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
        "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
        "Content-Security-Policy: default-src 'none'; img-src data:; style-src 'unsafe-inline'; " +
        "script-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'\r\n\r\n"
    ).toByteArray()

private fun response(type: String, body: String, status: String = "200 OK"): ByteArray {
    val bytes = body.toByteArray()
    return headers(type, bytes.size, status) + bytes
}

internal fun loginPageResponse(qrUrl: String): ByteArray {
    val url = qrUrl.takeIf { it.length <= 1024 && it.all { c -> c in '!'..'~' } }
        ?.let { runCatching { URI(it) }.getOrNull() }
    require(url != null && url.scheme == "https" && url.host == "passport.bilibili.com" &&
        url.rawUserInfo == null && url.port in listOf(-1, 443)) { "无效的登录链接" }
    val href = qrUrl.replace("&", "&amp;").replace("'", "&#39;").replace("\"", "&quot;")
    val png = Base64.getEncoder().encodeToString(qrPng(qrUrl))
    return response("text/html", """
        <!doctype html>
        <html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>哔哩空间 · 手机登录</title>
        <style>
          body{margin:0;background:#101626;color:#f5f7ff;font:16px/1.6 system-ui,sans-serif;text-align:center}
          main{max-width:24rem;margin:auto;padding:5vh 24px}
          h1{font-size:1.5rem}p{color:#c4d1e8}img{width:min(78vw,320px);border-radius:16px}
          a{display:block;margin:20px auto;padding:13px;background:#ff91b5;color:#25101b;
            font-weight:bold;border-radius:28px;text-decoration:none}#state{color:#83e0ff}
        </style></head><body><main>
        <h1>登录哔哩空间</h1>
        <div id="login">
          <img alt="哔哩哔哩登录二维码" src="data:image/png;base64,$png">
          <p>长按保存二维码，打开哔哩哔哩「扫一扫」，从相册选择图片并确认登录。</p>
          <a href="$href" target="_blank" rel="noopener noreferrer">打开哔哩哔哩登录页</a>
          <small>仅为自己的头显确认登录，请勿分享此页面或二维码。</small>
        </div>
        <p id="state" role="status">等待手机确认…</p>
        </main><script>
          const state = document.getElementById('state');
          async function poll() {
            try {
              const res = await fetch(location.pathname + '/status', {cache:'no-store', credentials:'omit'});
              if (!res.ok) throw Error();
              if ((await res.json()).status === 'success') {
                document.getElementById('login').remove();
                state.textContent = '登录成功，请返回头显。';
                return;
              }
              poll();
            } catch {
              document.getElementById('login').remove();
              state.textContent = '连接已结束，请在头显中查看登录结果或刷新二维码。';
            }
          }
          poll();
        </script></body></html>
    """.trimIndent())
}

// Grayscale PNG with one unfiltered scanline per row. No Bitmap or desktop imaging runtime.
private fun qrPng(value: String): ByteArray {
    val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 640, 640, mapOf(EncodeHintType.MARGIN to 4))
    val compressed = ByteArrayOutputStream()
    DeflaterOutputStream(compressed).use { stream ->
        val row = ByteArray(matrix.width + 1)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) row[x + 1] = if (matrix[x, y]) 0 else -1
            stream.write(row)
        }
    }

    val bytes = ByteArrayOutputStream()
    val png = DataOutputStream(bytes)
    fun chunk(type: String, data: ByteArray) {
        png.writeInt(data.size)
        val content = type.toByteArray() + data
        png.write(content)
        png.writeInt(CRC32().apply { update(content) }.value.toInt())
    }
    png.writeLong(0x89504E470D0A1A0AuL.toLong())
    val header = ByteBuffer.allocate(13).putInt(matrix.width).putInt(matrix.height).put(8).array()
    chunk("IHDR", header)
    chunk("IDAT", compressed.toByteArray())
    chunk("IEND", byteArrayOf())
    return bytes.toByteArray()
}
