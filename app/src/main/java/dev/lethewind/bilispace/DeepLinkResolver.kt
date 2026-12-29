package dev.lethewind.bilispace

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_LINK_LENGTH = 4096
private const val MAX_SHORT_LINK_HOPS = 4
private const val RESOLUTION_TIMEOUT_MS = 8_000L
private val bvidPattern = Regex("BV1[0-9A-Za-z]{9}")
private val videoPath = Regex("/video/(${bvidPattern.pattern})/?")
private val shortPath = Regex("/[0-9A-Za-z_-]+/?")
private val redirectCodes = setOf(301, 302, 303, 307, 308)

// Keep the application's login headers and cookies out of short-link requests.
internal val shortLinkClient by lazy {
    OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()
}

internal data class VideoLink(val bvid: String, val page: Int? = null, val positionMs: Long? = null)

internal class DeepLinkResolver(
    private val newCall: (Request) -> Call = { shortLinkClient.newCall(it) },
) {
    suspend fun resolve(raw: String?): VideoLink? {
        val uri = parseUri(raw) ?: return null
        val target = if (uri.scheme.equals("bilispace", ignoreCase = true)) {
            val (key, value) = playArgument(uri) ?: return null
            if (key == "bvid") return videoLink(uri, value)
            parseUri(value) ?: return null
        } else uri
        return withTimeoutOrNull(RESOLUTION_TIMEOUT_MS) { resolveHttps(target) }
    }

    private fun playArgument(uri: URI): Pair<String, String>? {
        if (uri.rawAuthority != "play" || (uri.rawPath != "" && uri.rawPath != "/")) return null
        val query = uri.rawQuery ?: return null
        // Split before decoding so a nested video's query stays inside the url argument.
        return query.splitToSequence('&').map {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }.singleOrNull { (key, _) -> key == "bvid" || key == "url" }
    }

    private fun videoLink(uri: URI, bvid: String): VideoLink? {
        if (!bvidPattern.matches(bvid)) return null
        val args = uri.rawQuery.orEmpty().split('&').map {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }.filter { it.first == "p" || it.first == "t" }
        val params = args.toMap()
        if (params.size != args.size) return null
        val page = params["p"]?.let { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null }
        val seconds = params["t"]?.let { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
        return VideoLink(bvid, page, seconds?.times(1_000L))
    }

    private suspend fun resolveHttps(start: URI): VideoLink? {
        var target = start
        val visited = mutableSetOf<String>()
        while (target.scheme.equals("https", ignoreCase = true)) {
            val path = target.rawPath ?: return null
            // Check the entire authority on every hop, including user info and the port.
            when (target.rawAuthority?.lowercase()?.removeSuffix(":443")) {
                "www.bilibili.com", "m.bilibili.com" -> return videoLink(target, videoPath.matchEntire(path)?.groupValues?.get(1) ?: return null)
                "b23.tv" -> {
                    if (!shortPath.matches(path) || visited.size >= MAX_SHORT_LINK_HOPS || !visited.add(path)) return null
                    // Only the short code goes on the wire. Never forward query parameters or fragments.
                    val base = URI("https://b23.tv$path")
                    val location = parseUri(redirect(base)) ?: return null
                    target = base.resolve(location)
                }
                else -> return null
            }
        }
        return null
    }

    private fun parseUri(raw: String?): URI? {
        if (raw.isNullOrEmpty() || raw.length > MAX_LINK_LENGTH) return null
        return try {
            URI(raw)
        } catch (_: URISyntaxException) {
            null
        }
    }

    private suspend fun redirect(url: URI): String? = suspendCancellableCoroutine { continuation ->
        val call = newCall(Request.Builder().url(url.toString()).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

            override fun onResponse(call: Call, response: Response) {
                val location = response.use {
                    if (it.code in redirectCodes) it.headers("Location").singleOrNull() else null
                }
                continuation.resume(location)
            }
        })
    }
}
