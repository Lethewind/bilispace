package dev.lethewind.bilispace.ui

import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class CanvasZone { BACK, PLAY, FORWARD }

internal fun doubleTapZone(fraction: Float) = when {
    fraction < 1f / 3 -> CanvasZone.BACK
    fraction >= 2f / 3 -> CanvasZone.FORWARD
    else -> CanvasZone.PLAY
}

internal fun CanvasZone.seekTarget(start: Long, duration: Long): Long? {
    if (duration <= 0 || this == CanvasZone.PLAY) return null
    return (start + if (this == CanvasZone.BACK) -10_000 else 10_000).coerceIn(0L, duration)
}

internal enum class DragAxis { PENDING, SEEK, BRIGHTNESS, VOLUME, REJECTED }

internal class PlayerGestureRouter(
    private val startX: Float,
    private val width: Int,
    private val height: Int,
    private val slop: Float,
    val startMs: Long,
    private val duration: Long,
    private val brightness: Float,
    private val volume: Float?,
) {
    var axis = DragAxis.PENDING
        private set
    var targetMs: Long? = null
        private set
    var level: Float? = null
        private set
    private var finished = false
    private var releaseCancelsSeek = false

    // dx/dy are always measured from the first contact, even when crossing a region boundary.
    fun move(dx: Float, dy: Float) {
        if (finished || axis == DragAxis.REJECTED) return
        if (!dx.isFinite() || !dy.isFinite() || width <= 0 || height <= 0) {
            finish(cancelled = true)
            axis = DragAxis.REJECTED
            return
        }
        if (axis == DragAxis.PENDING) {
            val x = abs(dx)
            val y = abs(dy)
            axis = when {
                maxOf(x, y) <= slop -> return
                x >= y * 1.5f -> if (duration > 0) DragAxis.SEEK else DragAxis.REJECTED
                y >= x * 1.5f -> when {
                    startX < width * .3f -> DragAxis.BRIGHTNESS
                    startX >= width * .7f -> DragAxis.VOLUME
                    else -> DragAxis.REJECTED
                }
                maxOf(x, y) > slop * 2 -> DragAxis.REJECTED
                else -> return
            }
        }
        when (axis) {
            DragAxis.SEEK -> {
                // Keep the preview and horizontal lock until release. Sliding back down re-arms it.
                releaseCancelsSeek = dy <= -4f * slop
                targetMs = (startMs + dx.toDouble() / width * minOf(duration, 120_000L))
                    .coerceIn(0.0, duration.toDouble()).toLong()
            }
            DragAxis.VOLUME, DragAxis.BRIGHTNESS ->
                level = initialLevel()?.let { (it - dy / (.7f * height)).coerceIn(0f, 1f) }
            else -> Unit
        }
    }

    private fun initialLevel() = if (axis == DragAxis.BRIGHTNESS) brightness else volume

    fun finish(cancelled: Boolean): Long? {
        if (finished) return null
        finished = true
        if (cancelled || releaseCancelsSeek) {
            if (level != null) level = initialLevel()
            targetMs = null
        }
        return targetMs?.takeIf { abs(it - startMs) >= 1_000 }
    }
}

internal fun dimAlpha(brightness: Float) = .45f * (1f - brightness.coerceIn(0f, 1f))

internal data class VolumeRange(val min: Int, val max: Int) {
    fun fraction(index: Int) = (index.coerceIn(min, max) - min).toFloat() / (max - min)
    fun index(fraction: Float) = min + ((max - min) * fraction.coerceIn(0f, 1f)).roundToInt()
}

internal enum class LikeAction { LIKE, TRIPLE }

internal class LikeHold(private val downMs: Long) {
    private var done = false
    fun progress(nowMs: Long) = ((nowMs - downMs) / HOLD_MS.toFloat()).coerceIn(0f, 1f)

    fun advance(nowMs: Long, released: Boolean = false, cancelled: Boolean = false): LikeAction? {
        if (done) return null
        val elapsed = nowMs - downMs
        done = cancelled || released || elapsed >= HOLD_MS
        return when {
            cancelled -> null
            elapsed >= HOLD_MS -> LikeAction.TRIPLE
            released && elapsed < 350L -> LikeAction.LIKE
            else -> null // An abandoned hold must not toggle like.
        }
    }

    companion object { const val HOLD_MS = 700L }
}
