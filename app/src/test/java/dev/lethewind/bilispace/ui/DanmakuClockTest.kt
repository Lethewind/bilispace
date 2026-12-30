package dev.lethewind.bilispace.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuClockTest {
    @Test fun speedChangesPauseAndSeekPreservePosition() {
        val clock = DanmakuClock()
        clock.anchor(10_000, 0)
        clock.setPlayback(true, 0.5f, 0)
        assertEquals(10_500L, clock.currentPosition(1_000_000_000))
        clock.setPlayback(true, 2f, 1_000_000_000)
        assertEquals(10_500L, clock.currentPosition(1_000_000_000))
        assertEquals(12_500L, clock.currentPosition(2_000_000_000))
        clock.setPlayback(false, 2f, 2_000_000_000)
        assertEquals(12_500L, clock.currentPosition(3_000_000_000))
        clock.anchor(100, 3_000_000_000)
        clock.setPlayback(true, 2f, 4_000_000_000)
        assertEquals(100L, clock.currentPosition(3_999_999_999))
        assertEquals(101L, clock.currentPosition(4_000_500_000))
    }

    @Test fun everyRefreshRateRendersEveryVsync() {
        for (hz in listOf(60, 72, 90, 120)) {
            val clock = DanmakuVSyncClock(hz.toFloat())
            assertEquals(hz, (0 until hz).count { clock.shouldRender(it * 1_000_000_000L / hz) })
        }
    }

    @Test fun liveChangesBetween72And90HzResyncOnTheFirstTick() {
        val clock = DanmakuVSyncClock()
        var now = 0L
        for (hz in listOf(72, 90, 72, 90)) {
            val period = DanmakuVSyncClock.refreshPeriodNanos(hz.toFloat())
            repeat(hz * 10) { i ->
                now += period
                val tick = now + (if (i % 2 == 0) 0L else period / 5)
                assertTrue(clock.shouldRender(tick, hz.toFloat()))
                assertFalse(clock.shouldRender(tick + period / 4, hz.toFloat()))
                assertEquals(period, clock.periodNanos)
            }
        }
    }

    @Test fun jitterStallAndClockResetNeverHalveTheRate() {
        val period = DanmakuVSyncClock.refreshPeriodNanos(90f)
        val clock = DanmakuVSyncClock(90f)
        assertEquals(90, (0 until 90).count { clock.shouldRender(it * period + if (it % 2 == 0) 0 else period / 5) })
        assertTrue(clock.shouldRender(500 * period))
        assertFalse(clock.shouldRender(500 * period + period / 2))
        assertTrue(clock.shouldRender(0))
        assertEquals(period, DanmakuVSyncClock.refreshPeriodNanos(Float.NaN))
    }
}
