package dev.lethewind.bilispace.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTimestampGuardTest {
    /** 2^32 + 29 in the 1.5.0 log: position 29 arrived after a larger one and counted as a wrap. */
    @Test fun stepBackAfterASourceSwitchIsRefusedUntilTheDeviceCatchesUp() {
        val guard = AudioTimestampGuard(48_000)
        assertTrue(guard.accept(960, 960))
        assertFalse(guard.accept(29, 5_760))
        assertFalse(guard.accept(900, 6_000))
        assertTrue(guard.accept(6_240, 6_240))
        assertTrue(guard.accept(6_240, 6_300))
        assertEquals(2, guard.rejected)
    }

    @Test fun strayHighSampleDoesNotLockOutLaterOnes() {
        val guard = AudioTimestampGuard(48_000)
        assertFalse(guard.accept(34_000_000, 480))
        assertTrue(guard.accept(500, 520))
    }

    @Test fun realThirtyTwoBitWrapStillReachesMedia3() {
        val guard = AudioTimestampGuard(48_000)
        assertTrue(guard.accept((1L shl 32) - 100, -90))
        assertTrue(guard.accept(400, 420))
        assertEquals(0, guard.rejected)
    }
}
