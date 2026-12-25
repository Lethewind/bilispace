package dev.lethewind.bilispace.model

import kotlinx.serialization.Serializable

@Serializable
data class LocalHistoryEntry(
    val bvid: String,
    val title: String,
    val coverUrl: String,
    val authorName: String,
    val durationSec: Int,
    val positionMs: Long,
    val watchedAtMs: Long,
    val cid: Long = 0,
) {
    fun matches(query: String): Boolean {
        val keyword = query.trim()
        return title.contains(keyword, ignoreCase = true) || authorName.contains(keyword, ignoreCase = true) ||
            bvid.contains(keyword, ignoreCase = true)
    }

    // Keep the per-part resume store authoritative, including its end-of-video guard.
    fun toVideoCard() = VideoCard(bvid, cid = cid, title = title, coverUrl = coverUrl,
        authorName = authorName, durationSec = durationSec)
}
