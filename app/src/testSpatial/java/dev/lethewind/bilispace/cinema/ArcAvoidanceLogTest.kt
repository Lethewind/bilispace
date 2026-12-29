package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.model.Video3dMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArcAvoidanceLogTest {
    @Test fun reportsMeasuredPushEveryThreeSecondsAndSoonerOnlyWhenItChanges() {
        val lines = mutableListOf<String>()
        val log = ArcAvoidanceLog { lines += it }
        val screen = ArcScreen(DEFAULT_ASPECT, 1f, 3.1f, Video3dMode.SIDE_BY_SIDE)
        val envelope = FloatArray(20).also { it[1] = -4.72f; it.fill(9.4f, 11, 15) }
        // Ten seconds at 90 Hz. The foreground arrives after four.
        for (frame in 0 until 900) {
            if (frame == 360) { envelope[0] = 6.2f; envelope[1] = -3.9f; envelope[12] = 8.58f }
            log.report(frame * 11_111_111L, screen, 9.4f, envelope, intArrayOf(420, 0, 0), true)
        }
        assertEquals(4, lines.size)
        assertTrue(lines[0], "pushing=false" in lines[0] && "pushCm=0/0/0/0" in lines[0])
        assertTrue(lines[2], "mode=SIDE_BY_SIDE protect=true pushing=true disparityPx=6.2 safeZ=-3.90m pushCm=0/82/0/0 limit=3.10m fgPx=420" in lines[2])
    }
}
