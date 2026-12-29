package dev.lethewind.bilispace.ui

import android.view.Display

/**
 * Frame gate that follows the display. A fixed 16 ms gate dropped every second frame on a
 * 90 Hz headset; three quarters of the refresh period tolerates callback jitter instead.
 */
internal class DanmakuVSyncClock(refreshHz: Float = DEFAULT_REFRESH_HZ) {
    private val periodNanos = refreshPeriodNanos(refreshHz)
    private var previous: Long? = null

    fun shouldRender(nowNanos: Long): Boolean {
        val last = previous
        if (last == null || nowNanos < last) {
            previous = nowNanos
            return true
        }
        val elapsed = nowNanos - last
        if (elapsed < periodNanos * 3 / 4) return false
        // Stay phase locked while on time; resynchronise after a stall.
        previous = if (elapsed < periodNanos * 3 / 2) last + periodNanos else nowNanos
        return true
    }

    companion object {
        const val DEFAULT_REFRESH_HZ = 90f

        fun refreshPeriodNanos(refreshHz: Float): Long {
            val hz = if (refreshHz.isFinite() && refreshHz in 30f..480f) refreshHz else DEFAULT_REFRESH_HZ
            return (1_000_000_000.0 / hz + 0.5).toLong()
        }

        fun forDisplay(display: Display?) =
            DanmakuVSyncClock(display?.mode?.refreshRate ?: DEFAULT_REFRESH_HZ)
    }
}
