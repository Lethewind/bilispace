package dev.lethewind.bilispace.cinema

import android.os.SystemClock
import androidx.compose.runtime.*
import kotlin.math.roundToInt

internal val cinemaScaleRange = 0.75f..1.45f

/** Only the in-flight size lives here. Dropping it reveals the last committed size. */
internal class CinemaScaleGesture(private val now: () -> Long = SystemClock::elapsedRealtime) {
    var adjusting by mutableStateOf(false)
        private set
    var preview by mutableStateOf<Float?>(null)
        private set
    var savedPercent by mutableStateOf<Int?>(null)
        private set
    private var start = 1f
    private var ignoreTapsUntil = 0L

    fun setAdjustmentMode(enabled: Boolean) {
        cancel()
        adjusting = enabled
    }

    fun begin(scale: Float) {
        if (!adjusting || preview != null || !scale.isFinite()) return
        savedPercent = null
        start = scale.coerceIn(cinemaScaleRange)
        preview = start
    }

    fun adjust(factor: Float) {
        val current = preview ?: return
        if (factor.isFinite() && factor > 0f) {
            preview = (current * factor).coerceIn(cinemaScaleRange)
        }
    }

    fun cancel() {
        if (preview == null) return
        preview = null
        ignoreTapsUntil = now() + 300
    }

    fun finish(save: (Float) -> Unit) {
        val scale = preview ?: return
        cancel()
        if (scale == start) return
        save(scale)
        savedPercent = (scale * 100).roundToInt()
    }

    fun clearHint() { savedPercent = null }

    fun canTap() = preview == null && now() >= ignoreTapsUntil
}
