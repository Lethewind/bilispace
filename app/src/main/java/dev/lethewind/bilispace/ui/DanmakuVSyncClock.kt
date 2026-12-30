package dev.lethewind.bilispace.ui

import android.view.Display

/**
 * Frame gate that follows the display. A fixed 16 ms gate dropped every second frame on a
 * 90 Hz headset; three quarters of the refresh period tolerates callback jitter instead.
 */
internal class DanmakuVSyncClock(refreshHz: Float = DEFAULT_REFRESH_HZ) {
    var periodNanos = refreshPeriodNanos(refreshHz)
        private set
    private var previous = 0L
    private var initialized = false

    fun shouldRender(nowNanos: Long, display: Display?): Boolean =
        shouldRender(nowNanos, display?.refreshRate ?: DEFAULT_REFRESH_HZ)

    fun shouldRender(nowNanos: Long, refreshHz: Float): Boolean {
        val period = refreshPeriodNanos(refreshHz)
        if (period != periodNanos) {
            periodNanos = period
            initialized = false
        }
        return shouldRender(nowNanos)
    }

    fun shouldRender(nowNanos: Long): Boolean {
        val last = previous
        if (!initialized || nowNanos < last) {
            initialized = true
            previous = nowNanos
            return true
        }
        val elapsed = nowNanos - last
        if (elapsed < periodNanos * 3 / 4) return false
        // Stay phase locked while on time; resynchronise after a stall.
        previous = if (elapsed < periodNanos * 3 / 2 && last <= Long.MAX_VALUE - periodNanos) {
            last + periodNanos
        } else nowNanos
        return true
    }

    companion object {
        const val DEFAULT_REFRESH_HZ = 90f

        fun refreshPeriodNanos(refreshHz: Float): Long {
            val hz = if (refreshHz.isFinite() && refreshHz in 30f..480f) refreshHz else DEFAULT_REFRESH_HZ
            return (1_000_000_000.0 / hz + 0.5).toLong()
        }
    }
}
