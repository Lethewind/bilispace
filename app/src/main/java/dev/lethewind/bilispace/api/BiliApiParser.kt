package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.*

class BiliApiException(val code: Int, message: String) : Exception(message)

internal fun JsonElement?.obj() = this as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonElement?.array() = this as? JsonArray ?: JsonArray(emptyList())
internal fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.s(vararg names: String) = names.firstNotNullOfOrNull {
    get(it).str().takeIf(String::isNotBlank)
}.orEmpty()

internal fun JsonObject.n(vararg names: String): Long {
    val v = s(*names)
    return v.toLongOrNull() ?: when (v.lastOrNull()) {
        '万' -> (v.dropLast(1).toDoubleOrNull()?.times(10000))?.toLong()
        '亿' -> (v.dropLast(1).toDoubleOrNull()?.times(100000000))?.toLong()
        else -> null
    } ?: 0L
}

internal fun JsonObject.flag(key: String) = s(key) in listOf("1", "true")
internal fun String.https() = when {
    startsWith("//") -> "https:$this"
    startsWith("http://") -> "https://" + removePrefix("http://")
    else -> this
}

internal data class PlayerMetadata(
    val chapters: List<VideoChapter> = emptyList(),
    val lastPlayTimeMs: Long = 0L,
    val subtitleUrls: List<okhttp3.HttpUrl> = emptyList(),
)

data class CommentPage(val items: List<CommentItem>, val nextCursor: Int, val isEnd: Boolean)
data class CommentReplyPage(val items: List<CommentItem>, val nextPage: Int, val hasMore: Boolean)

internal object BiliApiParser {
    private val emphasis = Regex("""</?em(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)

    fun data(body: String, allowGuest: Boolean = false): JsonElement {
        val root = Json.parseToJsonElement(body).obj()
        val code = root.s("code").toIntOrNull() ?: throw BiliApiException(-1, "响应格式异常")
        if (code != 0 && !(allowGuest && code == -101)) {
            throw BiliApiException(code, root.s("message", "msg").ifBlank { "请求失败 ($code)" })
        }
        return root["data"]?.takeUnless { it == JsonNull } ?: root["result"] ?: JsonNull
    }

    fun user(data: JsonObject): UserProfile? {
        if (!data.flag("isLogin") || data.n("mid") <= 0) return null
        val vip = data["vip"].obj()
        return UserProfile(
            data.n("mid"), data.s("uname"), data.s("face").https(),
            data["level_info"].obj().n("current_level").toInt(),
            vip["label"].obj().s("text").ifBlank { data["vip_label"].obj().s("text") },
            data.flag("vipStatus") || vip.flag("status"), data.s("money").toDoubleOrNull() ?: 0.0,
        )
    }

    fun playerMetadata(data: JsonObject, cid: Long): PlayerMetadata {
        val chapters = data["view_points"].array().mapNotNull {
            val point = it.obj()
            val from = point.s("from").toIntOrNull() ?: return@mapNotNull null
            val to = point.s("to").toIntOrNull() ?: return@mapNotNull null
            val title = point.s("content").trim()
            if (from < 0 || to <= from || title.isEmpty()) return@mapNotNull null
            VideoChapter(title, from, to, point.s("img_url", "cover", "cover_url").https())
        }.distinctBy { it.fromSec }.sortedBy { it.fromSec }
        // History is video-wide. Never carry a different part's position into this one.
        val lastCid = data.n("last_play_cid")
        val lastMs = if (lastCid > 0 && lastCid != cid) 0L else data.n("last_play_time").coerceAtLeast(0)
        return PlayerMetadata(chapters, lastMs, subtitleTracks(data))
    }

    fun upProfile(mid: Long, data: JsonObject): UpSpaceProfile? {
        val card = data["card"].obj()
        val name = card.s("name").ifBlank { return null }
        if ("mid" in card && card.n("mid") != mid) return null
        return UpSpaceProfile(
            mid, name, card.s("face").https(), card.s("sign"),
            followerCount = data.n("follower").coerceAtLeast(0),
            archiveCount = data.n("archive_count").coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            isFollowing = data.flag("following"),
        )
    }

    fun followings(data: JsonObject) = data["list"].array().mapNotNull {
        val row = it.obj()
        val mid = row.n("mid")
        if (mid <= 0) null else FollowedUploader(
            mid, row.s("uname"), row.s("face").https(), row.s("sign"), row["official_verify"].obj().s("desc"),
        )
    }

    fun favoriteFolders(data: JsonObject) = data["list"].array().mapNotNull {
        val row = it.obj()
        val id = row.n("id")
        if (id <= 0) null else FavoriteFolder(id, row.s("title"), row.n("media_count").toInt().coerceAtLeast(0))
    }.distinctBy { it.id }

    fun favoritePickerFolders(data: JsonObject) = data["list"].array().mapNotNull {
        val row = it.obj()
        val id = row.n("id")
        if (id <= 0) null else FavoriteFolderOption(
            id, row.s("title"), row.n("media_count").toInt().coerceAtLeast(0), row.flag("fav_state"),
            isDefault = row.flag("is_default") || ("is_default" !in row && row.s("title") == "默认收藏夹"),
            membershipKnown = row.s("fav_state") in setOf("1", "0", "true", "false"),
        )
    }.distinctBy { it.id }

    fun favoriteFolderItems(data: JsonObject) = data["medias"].array().mapNotNull {
        val row = it.obj()
        if (row.s("type") in listOf("", "2")) card(row) else null
    }

    fun cards(items: JsonElement?) = items.array().mapNotNull { card(it.obj()) }

    fun tags(data: JsonElement): List<String> = data.array().asSequence().mapNotNull {
        val name = it.obj()["tag_name"] as? JsonPrimitive
        name?.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotEmpty)
    }.distinct().take(12).toList()

    fun card(row: JsonObject): VideoCard? {
        if (row.s("goto") !in setOf("", "av", "video") || row.flag("is_ad") ||
            row["ad_info"] is JsonObject || row["business_info"] is JsonObject
        ) return null
        // "type" is endpoint-specific. History uses numeric types unrelated to favorite resources.
        if (row["upper"] != null && row.s("type") !in setOf("", "2")) return null
        val modules = row["modules"].obj()
        val major = modules["module_dynamic"].obj()["major"].obj()
        val v = if (modules.isEmpty()) row else major["archive"].obj()
        val history = v["history"].obj()
        if (history.s("business") !in setOf("", "archive")) return null
        val bvid = v.s("bvid", "bv_id").ifBlank { history.s("bvid") }
        if (bvid.isBlank() || v.s("title").isBlank()) return null
        val owner = (v["owner"] ?: v["upper"] ?: modules["module_author"]).obj()
        val stat = (v["stat"] ?: v["cnt_info"]).obj()
        val duration = v.s("duration", "duration_text", "length").split(':').fold(0) { acc, part ->
            acc * 60 + (part.toIntOrNull() ?: 0)
        }
        return VideoCard(
            bvid = bvid, aid = v.n("aid", "id").takeIf { it > 0 } ?: history.n("oid"),
            cid = v.n("cid").takeIf { it > 0 } ?: history.n("cid"),
            title = v.s("title").replace(emphasis, "").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&"),
            coverUrl = v.s("pic", "cover").https(),
            authorName = owner.s("name").ifBlank { v.s("author", "author_name") },
            authorFaceUrl = owner.s("face").ifBlank { v.s("upic", "author_face") }.https(),
            authorMid = owner.n("mid").takeIf { it > 0 } ?: v.n("mid", "author_mid"),
            durationSec = duration,
            playCount = if (stat.isEmpty()) v.n("play") else stat.n("view", "play"),
            danmakuCount = if (stat.isEmpty()) v.n("video_review") else stat.n("danmaku", "dm"),
            pubDateSec = v.n("pubdate", "pubtime", "created").takeIf { it > 0 } ?: owner.n("pub_ts"),
            badgeText = v["badge"].obj().s("text").ifBlank { v["rcmd_reason"].obj().s("content") },
            watched = v.n("progress") < 0 || duration > 0 && v.n("progress") >= duration,
            progressSec = v.n("progress").coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    fun detail(v: JsonObject): VideoDetail {
        val card = card(v) ?: throw BiliApiException(-1, "视频已失效")
        val stat = v["stat"].obj()
        val parts = v["pages"].array().mapIndexedNotNull { index, element ->
            val part = element.obj()
            if (part.n("cid") <= 0L) null else VideoPart(
                part.n("cid"), part.n("page").toInt().takeIf { it > 0 } ?: index + 1,
                part.s("part").ifBlank { card.title }, part.n("duration").toInt(),
            )
        }.ifEmpty {
            if (card.cid <= 0L) throw BiliApiException(-1, "找不到可播放分集")
            listOf(VideoPart(card.cid, 1, card.title, card.durationSec))
        }
        return VideoDetail(
            card.bvid, card.aid, card.title, v.s("desc"), card.coverUrl, card.authorName,
            card.authorFaceUrl, card.authorMid, card.pubDateSec, card.playCount, card.danmakuCount,
            stat.n("like"), stat.n("coin"), stat.n("favorite"), stat.n("share"), parts,
            v.flag("is_liked"), v.flag("is_coined"), v.flag("is_favorited"),
            season = season(v["ugc_season"].obj()),
            coinLimit = if (v.n("copyright") == 1L) 2 else 1,
        )
    }

    private fun season(data: JsonObject): VideoSeason? {
        val title = data.s("title").ifBlank { return null }
        val episodes = data["sections"].array().asSequence()
            .flatMap { it.obj()["episodes"].array() }
            .mapNotNull {
                val episode = it.obj()
                val bvid = episode.s("bvid").ifBlank { return@mapNotNull null }
                val arc = episode["arc"].obj()
                VideoSeasonEpisode(
                    bvid, episode.n("aid"), episode.n("cid"), episode.s("title").ifBlank { arc.s("title") },
                    arc.s("pic").https(), arc.n("duration").toInt(),
                )
            }.distinctBy { it.bvid }.toList()
        return if (episodes.isEmpty()) null else VideoSeason(data.n("id"), title, episodes)
    }

    private fun tracks(value: JsonElement?, defaultCodec: String = ""): List<DashStream> {
        val items = if (value is JsonObject) listOf(value) else value.array()
        return items.mapNotNull { track(it.obj(), defaultCodec) }
    }

    private fun track(t: JsonObject, defaultCodec: String): DashStream? {
        val urls = (listOf(t.s("baseUrl", "base_url")) +
            (t["backupUrl"] ?: t["backup_url"]).array().map { it.str() })
            .map { it.https() }.filter { it.startsWith("https://") }.distinct()
        return if (urls.isEmpty()) null else DashStream(
            t.n("id").toInt(), urls.first(), urls.drop(1), t.n("bandwidth"),
            t.s("mimeType", "mime_type"), t.s("codecs").ifBlank { defaultCodec },
            t.n("width").toInt(), t.n("height").toInt(),
            t.s("frameRate", "frame_rate"), t.n("codecid", "codec_id").toInt(),
        )
    }

    fun streams(data: JsonObject, bvid: String, cid: Long): PlayStreamInfo {
        val dash = data["dash"].obj()
        val videos = tracks(dash["video"])
        val audio = tracks(dash["audio"]) +
            tracks(dash["dolby"].obj()["audio"], "ec-3") +
            tracks(dash["flac"].obj()["audio"], "flac")
        val formats = data["support_formats"].array().map { it.obj() }.associateBy { it.n("quality").toInt() }
        val labels = data["accept_description"].array()
        val labelsByQuality = buildMap<Int, String> {
            data["accept_quality"].array().forEachIndexed { index, value ->
                val id = value.str().toIntOrNull() ?: return@forEachIndexed
                if (get(id).isNullOrBlank()) put(id, labels.getOrNull(index).str())
            }
        }
        val qn = data.n("quality").toInt()
        val options = (labelsByQuality.keys + formats.keys + videos.map { it.id } + qn).filter { it > 0 }
            .map { id ->
                val format = formats[id].obj()
                QualityOption(
                    id, format.s("new_description", "display_desc", "description")
                        .ifBlank { labelsByQuality[id].orEmpty() }.ifBlank { "画质 $id" },
                    format.flag("need_login"), format.flag("need_vip"),
                )
            }
        val mp4 = data["durl"].array().firstOrNull().obj().s("url").https().takeIf { it.startsWith("https://") }
        return PlayStreamInfo(bvid, cid, qn, options, videos, audio, mp4)
    }

    fun comments(data: JsonObject): List<CommentItem> {
        val pinned = data["top"].obj()["upper"].obj()
        return (listOfNotNull(comment(pinned, pinned = true)) +
            data["replies"].array().mapNotNull { comment(it.obj()) }).distinctBy { it.rpid }
    }

    fun commentPage(data: JsonObject): CommentPage {
        val cursor = data["cursor"].obj()
        val next = cursor.n("next").toInt()
        return CommentPage(comments(data), next, cursor.flag("is_end") || next <= 0)
    }

    fun commentReplyPage(data: JsonObject, requestedPage: Int = 1): CommentReplyPage {
        val page = data["page"].obj()
        val number = page.n("num").toInt().takeIf { it > 0 } ?: requestedPage
        val size = page.n("size").takeIf { it > 0 } ?: 10L
        val items = data["replies"].array().mapNotNull { comment(it.obj()) }.distinctBy { it.rpid }
        val more = if ("count" in page) number * size < page.n("count") else items.size >= size
        return CommentReplyPage(items, number + 1, items.isNotEmpty() && more)
    }

    fun postedComment(data: JsonObject) = comment(data["reply"].obj())

    private fun comment(row: JsonObject, pinned: Boolean = false, nested: Boolean = false): CommentItem? {
        if (row.n("rpid") <= 0) return null
        val member = row["member"].obj()
        return CommentItem(
            row.n("rpid"), member.s("uname"), member.s("avatar").https(),
            member["level_info"].obj().n("current_level").toInt(), row["content"].obj().s("message"),
            row.n("like"), row.n("ctime"), row.n("rcount", "count").toInt(),
            if (nested) emptyList() else row["replies"].array().mapNotNull { comment(it.obj(), nested = true) },
            row["up_action"].obj().flag("like"), pinned, isLiked = row.n("action") == 1L,
        )
    }
}

internal fun suggestions(body: String) = Json.parseToJsonElement(body).obj()["result"].obj()["tag"]
    .array().map { it.obj().s("value").trim() }.filter(String::isNotEmpty).distinct().take(10)

data class ArchiveRelation(
    val liked: Boolean = false,
    val coined: Boolean = false,
    val favorited: Boolean = false,
    val following: Boolean = false,
    val coinsGiven: Int = if (coined) 1 else 0,
) {
    fun applyTo(detail: VideoDetail) = detail.copy(
        isLiked = liked, isCoined = coined, coinsGiven = coinsGiven, isFavorited = favorited, isFollowing = following,
    )
}

internal fun relation(data: JsonObject) = ArchiveRelation(
    data.flag("like"), data.n("coin") > 0 || data.flag("coin"), data.flag("favorite"), data.flag("attention"),
    coinsGiven = if (data.flag("coin")) 1 else data.n("coin").coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
)
