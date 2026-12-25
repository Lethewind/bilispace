package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.VideoCard
import org.junit.Assert.*
import org.junit.Test

class LocalHistoryStoreTest {
    private var raw: String? = null
    private var now = 100L
    private fun store() = LocalHistoryStore({ raw }, { raw = it }, { now })
    private val card = VideoCard("BVabc", cid = 10, title = "山谷", authorName = "Alice",
        coverUrl = "cover", durationSec = 45)

    @Test fun periodicWritesUseLastPersistedTimeOrAbsoluteProgressDelta() {
        var writes = 0
        val history = LocalHistoryStore({ null }, { writes++ }, { now })
        assertTrue(history.record(card, 20_000, force = true))
        val initial = history.entries
        now += 5_000
        assertFalse(history.record(card, 25_000, force = false))
        now += 9_999
        assertFalse(history.record(card, 34_999, force = false))
        assertSame(initial, history.entries)
        assertEquals(1, writes)
        now++
        assertTrue(history.record(card, 27_000, force = false))
        assertTrue(history.record(card, 42_000, force = false))
        assertTrue(history.record(card, 27_000, force = false))
        now += 20_000
        assertFalse(history.record(card, 27_000, force = false))
        assertFalse(history.record(card, 27_000, force = true))
        assertEquals(4, writes)
    }

    @Test fun durationDiscoveryWritesImmediatelyThenLiveDriftWaitsForCheckpoint() {
        val history = store()
        history.record(card.copy(durationSec = 0), 1_000)
        now++
        assertTrue(history.record(card, 1_000, force = false))
        assertEquals(45, store().entries.single().durationSec)
        now += 14_999
        assertFalse(history.record(card.copy(durationSec = 60), 10_000, force = false))
        assertEquals(45, store().entries.single().durationSec)
        now++
        assertTrue(history.record(card.copy(durationSec = 61), 11_000, force = false))
        assertEquals(61, store().entries.single().durationSec)
    }

    @Test fun undoRestoresOriginalOrderAndLimitWithoutOverwritingNewerView() {
        val history = store()
        repeat(100) {
            now++
            history.record(card.copy(bvid = "BV$it"), 1_000L + it)
        }
        val deleted = history.entries[40]
        history.delete(deleted.bvid)
        now++
        history.record(card)
        assertTrue(history.restore(deleted))
        val restored = store().entries
        assertEquals(100, restored.size)
        assertEquals(deleted, restored[41])
        assertEquals("BV1", restored.last().bvid)
        assertFalse(history.restore(deleted))
        now++
        history.record(deleted.toVideoCard(), 8_000)
        assertFalse(history.restore(deleted))
        assertEquals(8_000L, store().entries.single { it.bvid == deleted.bvid }.positionMs)
    }

    @Test fun forcePartAndResolvedMetadataChangesBypassThrottle() {
        val history = store()
        history.record(card, 100)
        now++
        assertFalse(history.record(card.copy(cid = 0, title = card.bvid, coverUrl = ""), 101, force = false))
        assertTrue(history.record(card, 101, force = true))
        assertEquals(101L, store().entries.single().positionMs)
        assertTrue(history.record(card.copy(title = "新标题"), 101, force = false))
        assertEquals("新标题", store().entries.single().title)
        assertTrue(history.record(card.copy(title = "新标题", cid = 11), 0, force = false))
        assertEquals(11L, store().entries.single().cid)
        assertTrue(history.delete(card.bvid))
        assertFalse(history.delete(card.bvid))
        assertFalse(history.clear())
        assertTrue(store().entries.isEmpty())
    }

    @Test fun persistsRecentPartMetadataAndFiltersOffline() {
        val history = store()
        history.record(card, 7_500)
        history.record(card.copy(bvid = "BVsecond"))
        assertEquals("BVsecond", history.entries.first().bvid)
        now++
        history.record(card.copy(cid = 11, title = "湖畔", coverUrl = ""), 12_345)
        val saved = store().entries
        assertEquals(listOf("BVabc", "BVsecond"), saved.map { it.bvid })
        val entry = saved.first()
        assertEquals(101L, entry.watchedAtMs)
        assertEquals(12_345L, entry.positionMs)
        assertEquals(card.copy(cid = 11, title = "湖畔"), entry.toVideoCard())
        for (keyword in listOf("湖", "  ALICE ", "bvABC", "")) assertTrue(entry.matches(keyword))
        assertFalse(entry.matches("山谷"))
        history.delete("BVabc")
        assertEquals("BVsecond", store().entries.single().bvid)
        history.clear()
        assertTrue(store().entries.isEmpty())
    }

    @Test fun limitsToNewestHundredAndPreservesProgressOnReopen() {
        val history = store()
        repeat(105) {
            now++
            history.record(card.copy(bvid = "BV$it"), 15_000)
        }
        history.record(card.copy(bvid = "BV5"))
        val saved = store().entries
        assertEquals(100, saved.size)
        assertEquals("BV5", saved.first().bvid)
        assertEquals(15_000L, saved.first().positionMs)
        assertEquals("BV6", saved.last().bvid)
        assertFalse(saved.any { it.bvid == "BV4" })
    }

    @Test fun malformedRowsAreIsolatedAndNewestDuplicateWinsOnRead() {
        raw = "broken"
        val history = store()
        assertTrue(history.entries.isEmpty())
        history.record(card, 4_000)
        val first = raw!!.removeSurrounding("[", "]")
        now++
        history.record(card, 9_000)
        val last = raw!!.removeSurrounding("[", "]")
        raw = "[$first,{},null,$last]"
        assertEquals(9_000L, store().entries.single().positionMs)
    }
}
