package dev.lethewind.bilispace.player

import dev.lethewind.bilispace.api.subtitleAt
import dev.lethewind.bilispace.model.*

/** A new timeline per part. A seek can publish an old position before the decoder catches up. */
internal class PlaybackTimeline {
    var cues = emptyList<SubtitleCue>()
    var segments = emptyList<SponsorSegment>()
    private var lastSkip: SponsorSegment? = null

    fun text(positionMs: Long, enabled: Boolean) = if (enabled) cues.subtitleAt(positionMs) else ""

    fun skip(positionMs: Long, durationMs: Long, enabled: Boolean): SponsorSegment? {
        val hit = segments.firstOrNull { positionMs >= it.fromMs && positionMs < it.toMs && it.toMs <= durationMs }
        if (hit == null) lastSkip = null
        if (!enabled || hit == lastSkip) return null
        lastSkip = hit
        return hit
    }
}
