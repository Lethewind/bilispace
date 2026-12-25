package dev.lethewind.bilispace.ui

import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import org.junit.Assert.assertEquals
import org.junit.Test

class V12DanmakuFunctionsTest {
    private fun item(id: Long, timeMs: Long, text: String) =
        DanmakuItem(id, timeMs, DanmakuMode.SCROLL, 25, 0xFFFFFF, text)

    private val sorted = listOf(
        item(4L, 1_000L, "开场"),
        item(2L, 3_000L, "铺垫"),
        item(1L, 7_000L, "高能"),
        item(3L, 8_000L, "结尾"),
    )

    @Test fun blockedKeywordsExcludeMatchingCommentsEvenWhenTheyMatchTheQuery() {
        val kept = item(1L, 1_000L, "高能预警")
        val items = listOf(kept, item(2L, 2_000L, "高能剧透"), item(3L, 3_000L, "高能SPAM！"))

        assertEquals(listOf(kept), filterAndSortDanmaku(items, listOf("剧透", " spam ", "  "), "高能"))
    }

    @Test fun queryTrimsWhitespaceAndMatchesSubstringsIgnoringCase() {
        val match = item(1L, 1_000L, "这里的BGM真好听")
        val items = listOf(match, item(2L, 2_000L, "画面真好看"))

        assertEquals(listOf(match), filterAndSortDanmaku(items, emptyList(), "  bGm  "))
    }

    @Test fun blankQueryReturnsAllCommentsInAscendingTimeOrder() {
        val items = listOf(sorted[2], sorted[0], sorted[3], sorted[1])

        assertEquals(sorted, filterAndSortDanmaku(items, emptyList(), "   "))
    }

    private val rows = danmakuRows(sorted)

    @Test fun duplicateAndZeroIdsKeepUniqueKeysAcrossSearches() {
        val same = item(0L, 1_000L, "BGM")
        val base = danmakuRows(listOf(same.copy(text = "开场"), same, same,
            item(7L, 2_000L, "音乐"), item(7L, 2_000L, "BGM")))
        assertEquals(base.size, base.map { it.key }.distinct().size)
        assertEquals(listOf(base[1], base[2], base[4]), base.matchingDanmaku(" bgm "))
        assertEquals(base, base.matchingDanmaku("  "))
    }

    @Test fun emptyListHasNoNearestIndex() {
        assertEquals(-1, nearestDanmakuIndex(emptyList(), 1_000L))
    }

    @Test fun positionsAtOrBeyondTheEndsSelectTheFirstOrLastIndex() {
        assertEquals(0, nearestDanmakuIndex(rows, 0L))
        assertEquals(0, nearestDanmakuIndex(rows, 1_000L))
        assertEquals(3, nearestDanmakuIndex(rows, 8_000L))
        assertEquals(3, nearestDanmakuIndex(rows, 9_000L))
    }

    @Test fun middlePositionsSelectTheExactMatchOrCloserNeighbor() {
        assertEquals(1, nearestDanmakuIndex(rows, 3_000L))
        assertEquals(1, nearestDanmakuIndex(rows, 4_999L))
        assertEquals(2, nearestDanmakuIndex(rows, 5_001L))
    }

    @Test fun equalDistancesSelectTheEarlierTime() {
        assertEquals(1, nearestDanmakuIndex(rows, 5_000L))
    }
}
