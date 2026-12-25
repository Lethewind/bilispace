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

    @Test fun highRefreshScreensSkipTicksUnder16ms() {
        assertTrue(shouldRenderDanmaku(null, 0))
        assertFalse(shouldRenderDanmaku(0, 15_999_999))
        assertTrue(shouldRenderDanmaku(0, 16_000_000))
        for (hz in listOf(60, 90, 120)) {
            var last: Long? = null
            val count = (0 until hz).count {
                val now = it * 1_000_000_000L / hz
                shouldRenderDanmaku(last, now).also { render -> if (render) last = now }
            }
            assertEquals(if (hz == 90) 45 else 60, count)
        }
    }
}
