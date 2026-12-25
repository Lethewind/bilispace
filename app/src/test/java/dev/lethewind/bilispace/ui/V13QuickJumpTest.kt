package dev.lethewind.bilispace.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class V13QuickJumpTest {
    @Test fun nonPositiveDurationAlwaysReturnsZero() {
        for (duration in listOf(0L, -1L, Long.MIN_VALUE)) {
            assertEquals(0L, quickJumpPercentTargetMs(duration, 90))
        }
    }

    @Test fun clampsPercentAtBothEnds() {
        for (percent in listOf(Int.MIN_VALUE, -1, 0)) {
            assertEquals(0L, quickJumpPercentTargetMs(600_000L, percent))
        }
        for (percent in listOf(100, 101, Int.MAX_VALUE)) {
            assertEquals(600_000L, quickJumpPercentTargetMs(600_000L, percent))
        }
    }

    @Test fun presetsTruncateFractionalMilliseconds() {
        assertEquals(
            listOf(0L, 150_000L, 300_001L, 450_002L, 540_002L),
            listOf(0, 25, 50, 75, 90).map { quickJumpPercentTargetMs(600_003L, it) },
        )
    }

    @Test fun multiplicationCannotOverflowEvenAtLongLimit() {
        assertEquals(1L shl 62, quickJumpPercentTargetMs(Long.MAX_VALUE, 50))
        assertEquals(Long.MAX_VALUE, quickJumpPercentTargetMs(Long.MAX_VALUE, 100))
        assertEquals(900_000_000_000_000_000L, quickJumpPercentTargetMs(1_000_000_000_000_000_000L, 90))
    }
}
