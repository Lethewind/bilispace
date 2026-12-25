package dev.lethewind.bilispace

import dev.lethewind.bilispace.state.PlaybackResumeEntry
import dev.lethewind.bilispace.state.PlaybackResumeStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.*
import org.junit.Test

class PlaybackResumeStoreTest {
    private var persisted: String? = null
    private var now = 1_700_000_000_000L

    private fun store() = PlaybackResumeStore({ persisted }, { persisted = it }, { now })

    @Test fun roundTripPreservesLongValues() {
        val store = store()
        val entry = PlaybackResumeEntry("BV1", 3_000_000_000L, 4_000_000_000L, 5_000_000_000L, now)
        assertNull(store.get(entry.bvid, entry.cid))
        store.save(entry.bvid, entry.cid, entry.positionMs, entry.durationMs)
        assertEquals(entry, store.get(entry.bvid, entry.cid))
        assertEquals(entry, store().get(entry.bvid, entry.cid))
    }

    @Test fun updateRefreshesRecencyButReadDoesNotPreventEviction() {
        val store = store()
        for (cid in 1L..200L) {
            now++
            store.save("BV1", cid, 1_000L, 60_000L)
        }
        now++
        store.save("BV1", 1L, 20_000L, 90_000L)
        val updated = PlaybackResumeEntry("BV1", 1L, 20_000L, 90_000L, now)
        val restored = store()
        assertEquals(updated, restored.get("BV1", 1L))
        assertNotNull(restored.get("BV1", 2L))
        now++
        restored.save("BV1", 201L, 5_000L, 60_000L)
        assertNull(restored.get("BV1", 2L))
        assertEquals(200, Json.parseToJsonElement(persisted!!).jsonArray.size)
        val reloaded = store()
        assertEquals(updated, reloaded.get("BV1", 1L))
        assertNull(reloaded.get("BV1", 2L))
        for (cid in 3L..201L) assertNotNull(reloaded.get("BV1", cid))
    }

    @Test fun savesInSameMillisecondRetainTheMostRecentTwoHundred() {
        val store = store()
        for (cid in 1L..201L) store.save("BV1", cid, 10_000L, 60_000L)
        val restored = store()
        assertNull(restored.get("BV1", 1L))
        assertNotNull(restored.get("BV1", 2L))
        assertNotNull(restored.get("BV1", 201L))
    }

    @Test fun removeOnlyAffectsMatchingVideoAndPart() {
        val store = store()
        store.save("BV1", 1L, 10_000L, 60_000L)
        store.save("BV1", 2L, 20_000L, 60_000L)
        store.save("BV2", 1L, 30_000L, 60_000L)
        store.remove("BV1", 1L)
        store.remove("BV1", 1L)
        assertNull(store.get("BV1", 1L))
        val restored = store()
        assertNull(restored.get("BV1", 1L))
        assertEquals(20_000L, restored.get("BV1", 2L)?.positionMs)
        assertEquals(30_000L, restored.get("BV2", 1L)?.positionMs)
    }

    @Test fun exactlyFifteenSecondsRemainingIsKeptOneMillisecondLaterIsCleared() {
        val store = store()
        store.save("BV1", 1L, 45_000L, 60_000L)
        assertEquals(45_000L, store().get("BV1", 1L)?.positionMs)
        store.save("BV1", 1L, 45_001L, 60_000L)
        assertNull(store.get("BV1", 1L))
        assertNull(store().get("BV1", 1L))
    }

    @Test fun malformedInputIsRecoverableOnNextSave() {
        for (input in listOf("[{", "{}", "null")) {
            persisted = input
            val store = store()
            assertNull(store.get("BV1", 1L))
            store.save("BV1", 1L, 1_000L, 60_000L)
            assertEquals(1_000L, store().get("BV1", 1L)?.positionMs)
        }
    }

    @Test fun damagedRowsDoNotHideValidRowsAndNewestDuplicateWins() {
        persisted = """
            [
                {"bvid":"BV1","cid":1,"positionMs":1000,"durationMs":60000,"updatedAtMs":1},
                {"bvid":"BV1","cid":2,"positionMs":"bad","durationMs":60000,"updatedAtMs":2},
                {"bvid":"BV1","cid":3,"durationMs":60000,"updatedAtMs":3},
                {"bvid":"BV1","cid":4,"positionMs":45001,"durationMs":60000,"updatedAtMs":4},
                {"bvid":"BV1","cid":1,"positionMs":5000,"durationMs":60000,"updatedAtMs":5,"extra":true}
            ]
        """.trimIndent()
        val store = store()
        assertEquals(5_000L, store.get("BV1", 1L)?.positionMs)
        for (cid in 2L..4L) assertNull(store.get("BV1", cid))
        store.remove("BV1", 1L)
        assertNull(store().get("BV1", 1L))
    }
}
