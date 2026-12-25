package dev.lethewind.bilispace

import android.app.Application
import dev.lethewind.bilispace.api.HighEnergyCurve
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HighEnergyCurveTest {
    private fun pbp(body: String) = HighEnergyCurve.fromPbp(JSONObject(body))

    private fun samples(values: List<Number>) =
        pbp("""{"events":{"default":[${values.joinToString()}]}}""")

    private fun danmaku(durationMs: Long, vararg times: Long) = HighEnergyCurve.fromDanmaku(
        times.mapIndexed { index, time ->
            DanmakuItem(index.toLong(), time, DanmakuMode.SCROLL, 25, 0xffffff, "弹幕")
        },
        durationMs,
    )

    private fun assertNormalized(curve: List<Float>) {
        assertEquals(64, curve.size)
        assertTrue(curve.all { it.isFinite() && it in 0f..1f })
        assertEquals(1f, curve.max(), 0f)
    }

    @Test fun missingMalformedOrSilentPbpAllowsFallback() {
        for (body in listOf(
            "{}",
            """{"events":[]}""",
            """{"events":{"other":[5]}}""",
            """{"events":{"default":{}}}""",
            """{"events":{"default":[]}}""",
            """{"events":{"default":[0,-1,null,{},"bad","NaN","Infinity"]}}""",
        )) {
            assertTrue(body, pbp(body).isEmpty())
        }
    }

    @Test fun shortArraysFillTheTimelineAndKeepInvalidSlots() {
        assertEquals(List(64) { 1f }, samples(listOf(2)))
        val curve = pbp("""{"events":{"default":[0,null,"bad",2.5]}}""")
        assertNormalized(curve)
        assertEquals(0f, curve[44], 0f)
        assertTrue(curve[47] in 0.01f..0.99f)
        assertEquals(1f, curve.last(), 0f)
    }

    @Test fun downsamplingAveragesBothHalvesOfEachBucket() {
        val values = List(64) { it + 1 }.flatMap {
            if (it % 2 == 0) listOf(0, it) else listOf(it, 0)
        }
        val curve = samples(values)
        assertNormalized(curve)
        assertEquals(samples(List(64) { it + 1 }), curve)
        assertTrue(curve.zipWithNext().all { (a, b) -> a < b })
    }

    @Test fun unevenSampleBoundariesPreserveSymmetry() {
        val curve = samples(listOf(0, 1, 0))
        assertNormalized(curve)
        assertEquals(curve, curve.reversed())
        assertEquals(0f, curve.first(), 0f)
        assertEquals(1f, curve[32], 0f)
    }

    @Test fun isolatedSpikeCannotFlattenSustainedActivity() {
        val curve = samples(List(64) { if (it == 32) 1e100 else 5.0 })
        assertNormalized(curve)
        assertTrue(curve.first() > 0.5f)
        assertTrue(curve[29] < curve[30] && curve[30] < curve[31] && curve[31] < curve[32])
        assertEquals(curve[31], curve[33], 0f)
    }

    @Test fun emptyOrOutOfRangeDanmakuAndUnknownDurationReturnEmpty() {
        assertTrue(danmaku(100).isEmpty())
        assertTrue(danmaku(0, 0).isEmpty())
        assertTrue(danmaku(-1, 0).isEmpty())
        assertTrue(danmaku(100, -1, 101).isEmpty())
    }

    @Test fun startAndExactEndAreIncludedAndOutsideTimesAreIgnored() {
        val curve = danmaku(1, 1, -1, 0, 2)
        assertNormalized(curve)
        assertEquals(curve, danmaku(1, 0, 1))
        assertEquals(1f, curve.first(), 0f)
        assertEquals(1f, curve.last(), 0f)
        assertEquals(0f, curve[32], 0f)
    }

    @Test fun repeatedDanmakuIncreaseDensityAndSmoothIntoAdjacentBuckets() {
        val curve = danmaku(6400, 3200, 800, 3299)
        assertNormalized(curve)
        assertEquals(0.5f, curve[8], 0.0001f)
        assertEquals(1f, curve[32], 0f)
        assertTrue(curve[31] > curve[30] && curve[30] > 0f)
        assertEquals(curve[31], curve[33], 0f)
        assertEquals(0f, curve[29], 0f)
    }

    @Test fun singleEventNearLongLimitDoesNotOverflowOrDisappear() {
        val curve = danmaku(Long.MAX_VALUE, Long.MAX_VALUE - 1)
        assertNormalized(curve)
        assertEquals(1f, curve.last(), 0f)
        assertEquals(0f, curve.first(), 0f)
    }
}
