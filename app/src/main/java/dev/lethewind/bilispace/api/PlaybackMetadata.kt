package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.roundToLong

internal fun videoshot(data: JsonObject): VideoshotInfo? {
    val urls = data["image"].array().map {
        val url = it.str().https()
        if (url.toHttpUrlOrNull()?.isHttps != true) return null
        url
    }
    val timestamps = data["index"].array().map { it.str().toIntOrNull() ?: return null }
    if (timestamps.any { it < 0 } || timestamps.zipWithNext().any { it.first > it.second }) return null
    fun dimension(name: String) = data.s(name).toIntOrNull() ?: 0
    val info = VideoshotInfo(urls, dimension("img_x_len"), dimension("img_y_len"),
        dimension("img_x_size"), dimension("img_y_size"), timestamps)
    return info.takeIf { it.locateFrame(0) != null }
}

internal fun subtitleTracks(data: JsonObject) = data["subtitle"].obj()["subtitles"].array()
    .map { it.obj() }.sortedBy {
        when (it.s("lan")) {
            "zh-CN", "zh-Hans", "zh-Hant", "zh-TW" -> 0
            "ai-zh", "ai-zh-CN" -> 1
            else -> 2
        }
    }.mapNotNull {
        val url = it.s("subtitle_url").https().toHttpUrlOrNull() ?: return@mapNotNull null
        url.takeIf { u -> u.isHttps && (u.host.endsWith(".hdslb.com") || u.host.endsWith(".bilibili.com") ||
            u.host.endsWith(".bilivideo.com") || u.host.endsWith(".biliimg.com")) }
    }.distinct()

private fun JsonElement?.millis() = str().toDoubleOrNull()?.takeIf { it in 0.0..Int.MAX_VALUE.toDouble() }
    ?.let { (it * 1000).roundToLong() }

internal fun subtitleCues(body: String) = Json.parseToJsonElement(body).obj()["body"].array().mapNotNull {
    val row = it.obj()
    val start = row["from"].millis() ?: return@mapNotNull null
    val end = row["to"].millis() ?: return@mapNotNull null
    val text = row.s("content").trim()
    if (text.isEmpty() || end <= start) null else SubtitleCue(start, end, text)
}.sortedBy { it.fromMs }

internal fun List<SubtitleCue>.subtitleAt(positionMs: Long): String {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].fromMs <= positionMs) low = mid + 1 else high = mid
    }
    return getOrNull(low - 1)?.takeIf { positionMs < it.toMs }?.content.orEmpty()
}

internal fun sponsorSegments(body: String, cid: Long) = Json.parseToJsonElement(body).array().mapNotNull {
    val row = it.obj()
    if (row.s("category") !in setOf("sponsor", "intro") || row.s("actionType") !in setOf("", "skip") ||
        row.s("cid", "CID").let { id -> id.isNotEmpty() && id.toLongOrNull() != cid }
    ) return@mapNotNull null
    val segment = row["segment"].array()
    val start = segment.getOrNull(0).millis() ?: return@mapNotNull null
    val end = segment.getOrNull(1).millis() ?: return@mapNotNull null
    if (end <= start) null else SponsorSegment(start, end, row.s("category"))
}.sortedBy { it.fromMs }
