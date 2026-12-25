package dev.lethewind.bilispace.ui

import dev.lethewind.bilispace.model.VideoCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class V11FilterTest {
    @Test fun shareUrlOmitsUnnecessaryParametersAndTruncatesSeconds() {
        val base = "https://www.bilibili.com/video/BV1abc"
        fun url(page: Int, total: Int, include: Boolean, ms: Long) =
            buildBiliShareUrl("BV1abc", page, total, include, ms)
        assertEquals(base, url(1, 1, true, -1))
        assertEquals(base, url(2, 1, true, 999))
        assertEquals(base, url(1, 3, false, 1000))
        assertEquals("$base?t=1", url(1, 2, true, 1000))
        assertEquals("$base?p=2", url(2, 3, true, 999))
        assertEquals("$base?p=3", url(3, 3, false, 5500))
        assertEquals("$base?p=2&t=5", url(2, 3, true, 5999))
        assertEquals("$base?t=9223372036854775", url(0, 0, true, Long.MAX_VALUE))
    }

    @Test fun episodeOrderKeepsSourceIndicesAndDisplayedNumbers() {
        val titles = listOf("Lake", "SEA", "sea", "Hills", "Sea breeze")
        fun indices(q: String, reverse: Boolean) = filteredEpisodeIndices(titles, q, reverse) { it }
        assertEquals(listOf(1, 2, 4), indices(" sea ", false))
        assertEquals(listOf(4, 2, 1), indices("SeA", true))
        assertEquals(listOf(3), indices("4", true))
        assertEquals(listOf(4, 3, 2, 1, 0), indices("", true))
        assertEquals(listOf(2), filteredEpisodeIndices(titles, "p7", true, { "P${it + 5}" }) { it })
        assertEquals(emptyList<Int>(), indices("missing", false))
    }

    @Test fun localFilterMatchesTitleOrAuthorWithoutChangingOrder() {
        val cards = listOf(
            VideoCard("a", title = "Sky", authorName = "River", coverUrl = ""),
            VideoCard("b", title = "山海", authorName = "Sky Studio", coverUrl = ""),
            VideoCard("c", title = "星河", authorName = "星野", coverUrl = ""),
        )
        assertSame(cards, filterLibraryVideos(cards, " "))
        assertEquals(cards.take(2), filterLibraryVideos(cards, " SKY "))
        assertEquals(cards.takeLast(1), filterLibraryVideos(cards, "星"))
        assertEquals(emptyList<VideoCard>(), filterLibraryVideos(cards, "zzz"))
    }
}
