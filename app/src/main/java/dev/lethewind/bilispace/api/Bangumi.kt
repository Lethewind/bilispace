package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.JsonObject

internal fun followedSeason(row: JsonObject): FollowedSeason? {
    val id = row.n("season_id")
    val type = row.n("season_type", "type").toInt().takeUnless { it == 0 } ?: 1
    val title = row.s("title").trim()
    if (id <= 0 || type !in setOf(1, 4) || title.isBlank()) return null
    val progress = row["progress"].obj()
    return FollowedSeason(
        id, title, row.s("cover", "square_cover").https(), type,
        update = row["new_ep"].obj().s("index_show", "long_title", "title").ifBlank { row.s("index_show") },
        progress = progress.s("last_ep_index", "index_show").ifBlank { row.s("progress") },
        episodeId = progress.n("last_ep_id", "ep_id").takeIf { it > 0 } ?: row.n("last_ep_id"),
        positionSec = progress.n("last_time", "time").coerceIn(-1, Int.MAX_VALUE.toLong()).toInt(),
    )
}

internal fun bangumiSeason(data: JsonObject, followed: FollowedSeason): VideoSeason {
    if ("season_id" in data && data.n("season_id") != followed.id) throw BiliApiException(-1, "剧集信息不匹配")
    val episodes = data["episodes"].array().mapNotNull {
        val row = it.obj()
        val id = row.n("id", "ep_id")
        val cid = row.n("cid")
        val aid = row.n("aid")
        val bvid = row.s("bvid")
        if (id <= 0 || cid <= 0 || aid <= 0 || bvid.isBlank()) return@mapNotNull null
        val name = listOf(row.s("title", "index"), row.s("long_title", "index_title"))
            .filter(String::isNotBlank).joinToString(" · ").ifBlank { row.s("share_copy") }
        VideoSeasonEpisode(bvid, aid, cid, name.ifBlank { "剧集 $id" },
            row.s("cover").https().ifBlank { followed.cover },
            (row.n("duration") / 1000L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), id)
    }.distinctBy { it.episodeId }
    if (episodes.isEmpty()) throw BiliApiException(-1, "暂无可播放的剧集")
    val progress = data["user_status"].obj()["progress"].obj()
    val lastId = progress.n("last_ep_id", "ep_id")
    val updated = if (!followed.recentCheckpoint() && lastId > 0) followed.copy(
        episodeId = lastId, checkpointMs = 0,
        positionSec = progress.n("last_time", "time").coerceIn(-1, Int.MAX_VALUE.toLong()).toInt(),
    ) else followed
    return VideoSeason(followed.id, data.s("season_title", "title").ifBlank { followed.title }, episodes, updated)
}

internal fun VideoCard.episodeDetail(): VideoDetail = VideoDetail(
    bvid = bvid, aid = aid, title = title, description = "", coverUrl = coverUrl,
    authorName = authorName, authorFaceUrl = "", authorMid = 0, pubDateSec = 0,
    viewCount = 0, danmakuCount = 0, likeCount = 0, coinCount = 0, favoriteCount = 0, shareCount = 0,
    parts = listOf(VideoPart(cid, 1, title, durationSec)), season = pgcSeason,
)
