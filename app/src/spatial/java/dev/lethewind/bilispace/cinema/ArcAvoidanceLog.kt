package dev.lethewind.bilispace.cinema

import java.util.Locale

/**
 * One readable line about foreground avoidance every three seconds, or a second after it starts or
 * stops pushing. Distances are what the lines really use, so a device log can prove the clearance.
 */
internal class ArcAvoidanceLog(private val write: (String) -> Unit) {
    private var lastNanos = Long.MIN_VALUE
    private var wasPushing = false

    fun report(nowNanos: Long, screen: ArcScreen, baselineRadius: Float, envelope: FloatArray, ints: IntArray, protect: Boolean) {
        var most = 0f
        for (q in 0 until 4) most = maxOf(most, baselineRadius - envelope[11 + q])
        val pushing = most > 0.01f
        val first = lastNanos == Long.MIN_VALUE
        val elapsed = if (first) 0L else nowNanos - lastNanos
        if (!first && elapsed < PERIOD_NANOS && (pushing == wasPushing || elapsed < CHANGE_NANOS)) return
        lastNanos = nowNanos
        wasPushing = pushing
        val push = (0 until 4).joinToString("/") { "%.0f".format(Locale.US, (baselineRadius - envelope[11 + it]) * 100) }
        write(String.format(Locale.US,
            "arc danmaku avoidance mode=%s protect=%b pushing=%b disparityPx=%.1f safeZ=%.2fm pushCm=%s limit=%.2fm fgPx=%d suppressed=%b",
            screen.mode, protect, pushing, envelope[0], envelope[1], push, screen.minDistance, ints[0], ints[1] != 0))
    }

    private companion object {
        const val PERIOD_NANOS = 3_000_000_000L
        const val CHANGE_NANOS = 1_000_000_000L
    }
}
