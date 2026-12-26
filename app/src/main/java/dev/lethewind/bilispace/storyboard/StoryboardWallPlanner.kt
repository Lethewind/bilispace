package dev.lethewind.bilispace.storyboard

import dev.lethewind.bilispace.model.VideoChapter

enum class StoryboardSource(val label: String) { CHAPTER("章节"), HIGH_ENERGY("高能"), EVEN("") }

/** A card stands for the stretch from [timeMs] up to the next card. */
data class StoryboardMoment(
    val timeMs: Long,
    val source: StoryboardSource,
    val chapterTitle: String = "",
)

/** A card on the wall, with the search hit that lights it up. */
data class StoryboardCard(
    val moment: StoryboardMoment,
    val hit: SearchHit? = null,
    /** Further hits inside the same stretch. */
    val moreHits: Int = 0,
) {
    /** A lit card jumps to the start of the sentence, any other to its own moment. */
    val targetMs: Long get() = hit?.timeMs ?: moment.timeMs
}

object StoryboardWallPlanner {
    const val MIN_FRAMES = 24
    const val MAX_FRAMES = 40
    /** Without thumbnails the cards are mostly text, so fewer of them. */
    const val MIN_PLAIN = 12
    const val MAX_PLAIN = 24
    /** Very short videos get fewer cards, not copies of the same picture. */
    private const val MIN_SPACING_MS = 2_000L
    private const val PEAK_THRESHOLD = 0.6f
    /** Hits closer than this are one place when only hits are shown. */
    private const val HIT_MERGE_MS = 8_000L
    const val MAX_HIT_CARDS = 80

    fun cardCount(durationMs: Long, hasFrames: Boolean): Int {
        if (durationMs <= 0) return 0
        val wanted = if (hasFrames) (durationMs / 90_000L).toInt().coerceIn(MIN_FRAMES, MAX_FRAMES)
        else (durationMs / 150_000L).toInt().coerceIn(MIN_PLAIN, MAX_PLAIN)
        return minOf(wanted.toLong(), (durationMs / MIN_SPACING_MS).coerceAtLeast(1)).toInt()
    }

    /**
     * The opening, then chapter starts, then the strongest energy peaks; the rest of the cards halve the
     * widest remaining gaps so that no part of the video goes missing. Sorted by time.
     */
    fun plan(
        durationMs: Long,
        chapters: List<VideoChapter>,
        energy: List<Float>,
        hasFrames: Boolean,
    ): List<StoryboardMoment> {
        val count = cardCount(durationMs, hasFrames)
        if (count == 0) return emptyList()
        val spacing = (durationMs / (count * 3L)).coerceAtLeast(1_000L)
        val chosen = sortedMapOf(0L to StoryboardSource.EVEN)
        fun free(time: Long) = time in 0 until durationMs && chosen.keys.none { kotlin.math.abs(it - time) < spacing }

        val starts = chapters.map { it.fromSec * 1_000L }.filter { it in 0 until durationMs }.distinct().sorted()
        if (0L in starts) chosen[0L] = StoryboardSource.CHAPTER
        val later = starts.filter { it > 0 }
        val room = count - 1
        // More chapters than cards: keep an even selection across the whole video.
        val kept = if (later.size <= room) later else List(room) { later[it * later.size / room] }
        for (time in kept) if (free(time)) chosen[time] = StoryboardSource.CHAPTER

        var peaksLeft = minOf(count / 4, count - chosen.size)
        for (time in peakTimes(energy, durationMs)) {
            if (peaksLeft <= 0) break
            if (!free(time)) continue
            chosen[time] = StoryboardSource.HIGH_ENERGY
            peaksLeft--
        }

        while (chosen.size < count) {
            val times = chosen.keys.toList()
            var from = 0L
            var width = 0L
            for (i in times.indices) {
                val end = times.getOrElse(i + 1) { durationMs }
                if (end - times[i] > width) {
                    from = times[i]
                    width = end - times[i]
                }
            }
            if (width < 2) break
            chosen[from + width / 2] = StoryboardSource.EVEN
        }

        val sorted = chapters.sortedBy { it.fromSec }
        return chosen.map { (time, source) ->
            StoryboardMoment(time, source, sorted.lastOrNull { it.fromSec * 1_000L <= time }?.title.orEmpty())
        }
    }

    /** Local maxima of the curve, strongest first. The curve spans the whole video in equal buckets. */
    private fun peakTimes(energy: List<Float>, durationMs: Long): List<Long> {
        if (energy.size < 4) return emptyList()
        return energy.indices.filter { i ->
            val value = energy[i]
            value >= PEAK_THRESHOLD && value > energy.getOrElse(i - 1) { 0f } && value >= energy.getOrElse(i + 1) { 0f }
        }.sortedByDescending { energy[it] }
            .map { (durationMs.toDouble() * it / energy.size).toLong() }
    }

    fun momentIndexAt(moments: List<StoryboardMoment>, timeMs: Long): Int =
        moments.indexOfLast { it.timeMs <= timeMs }.coerceAtLeast(0)

    /** The whole wall: every moment, lit when a hit falls inside its stretch. */
    fun cards(moments: List<StoryboardMoment>, hits: List<SearchHit>): List<StoryboardCard> {
        if (moments.isEmpty()) return emptyList()
        val byCard = hits.groupBy { momentIndexAt(moments, it.timeMs) }
        return moments.mapIndexed { index, moment ->
            val inside = byCard[index].orEmpty()
            StoryboardCard(moment, inside.best(), (distinctPlaces(inside).size - 1).coerceAtLeast(0))
        }
    }

    /** Only the hits: one card for each place, at the sentence itself. */
    fun hitCards(moments: List<StoryboardMoment>, hits: List<SearchHit>): List<StoryboardCard> {
        if (moments.isEmpty()) return emptyList()
        var places = distinctPlaces(hits).mapNotNull { it.best() }
        if (places.size > MAX_HIT_CARDS) {
            places = places.sortedByDescending { it.score }.take(MAX_HIT_CARDS).sortedBy { it.timeMs }
        }
        return places.map { hit ->
            val moment = moments[momentIndexAt(moments, hit.timeMs)]
            StoryboardCard(StoryboardMoment(hit.timeMs, moment.source, moment.chapterTitle), hit)
        }
    }

    private fun distinctPlaces(hits: List<SearchHit>): List<List<SearchHit>> {
        val places = mutableListOf<MutableList<SearchHit>>()
        for (hit in hits.sortedBy { it.timeMs }) {
            val last = places.lastOrNull()
            if (last != null && hit.timeMs - last.first().timeMs < HIT_MERGE_MS) last += hit
            else places += mutableListOf(hit)
        }
        return places
    }

    /** Highest score; a spoken sentence beats a chapter title; then the earliest. */
    private fun List<SearchHit>.best(): SearchHit? =
        minWithOrNull(compareByDescending<SearchHit> { it.score }.thenBy { it.fromChapter }.thenBy { it.timeMs })
}
