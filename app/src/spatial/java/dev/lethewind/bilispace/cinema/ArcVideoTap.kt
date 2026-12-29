package dev.lethewind.bilispace.cinema

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.Surface
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.state.diagnostic
import java.util.concurrent.atomic.AtomicInteger

/**
 * 15 Hz low-resolution copy of the decoder's last frame for disparity analysis. Read-only and
 * optional: any refusal (protected buffers, unsupported surface) leaves the baseline in place.
 */
internal class ArcVideoTap : AutoCloseable {
    private val state = AtomicInteger(IDLE)
    private var thread: HandlerThread? = null
    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)
    private var mode = Video3dMode.MONO
    private var requestedNanos = 0L
    private var consumedNanos = 0L
    private var failures = 0
    private var reported = false
    val left = ByteArray(ArcDanmakuJni.ANALYZE_PIXELS)
    val right = ByteArray(ArcDanmakuJni.ANALYZE_PIXELS)

    /** Hands a finished pair to [consume], then asks for the next one when due. */
    fun poll(source: Surface, next: Video3dMode, nowNanos: Long, consume: (ByteArray, ByteArray, Float) -> Unit) {
        if (state.get() == READY) {
            val dt = if (consumedNanos == 0L) PERIOD_NANOS else nowNanos - consumedNanos
            consumedNanos = nowNanos
            if (mode == next) consume(left, right, (dt / 1e9f).coerceIn(0.001f, 0.2f))
            state.set(IDLE)
        }
        if (failures >= MAX_FAILURES || !source.isValid || nowNanos - requestedNanos < PERIOD_NANOS ||
            !state.compareAndSet(IDLE, COPYING)
        ) return
        requestedNanos = nowNanos
        mode = next
        val width = if (next == Video3dMode.SIDE_BY_SIDE) ArcDanmakuJni.ANALYZE_W * 2 else ArcDanmakuJni.ANALYZE_W
        val height = if (next == Video3dMode.TOP_AND_DOWN) ArcDanmakuJni.ANALYZE_H * 2 else ArcDanmakuJni.ANALYZE_H
        try {
            val target = bitmap?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    bitmap = it
                    pixels = IntArray(width * height)
                }
            val worker = thread ?: HandlerThread("arc-video-tap").also { it.start(); thread = it }
            PixelCopy.request(source, target, { result -> finished(result, target) }, Handler(worker.looper))
        } catch (e: Exception) {
            failures = MAX_FAILURES
            state.set(IDLE)
            diagnostic("arc danmaku video tap unavailable", e)
        }
    }

    private fun finished(result: Int, source: Bitmap) {
        if (result != PixelCopy.SUCCESS) {
            if (++failures == MAX_FAILURES) diagnostic("arc danmaku video tap stopped result=$result")
            state.set(IDLE)
            return
        }
        failures = 0
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val sbs = source.width > ArcDanmakuJni.ANALYZE_W
        for (y in 0 until ArcDanmakuJni.ANALYZE_H) {
            for (x in 0 until ArcDanmakuJni.ANALYZE_W) {
                val at = y * ArcDanmakuJni.ANALYZE_W + x
                left[at] = luma(pixels[y * source.width + x])
                right[at] = luma(
                    if (sbs) pixels[y * source.width + ArcDanmakuJni.ANALYZE_W + x]
                    else pixels[(ArcDanmakuJni.ANALYZE_H + y) * source.width + x])
            }
        }
        if (!reported) {
            reported = true
            diagnostic("arc danmaku video tap delivering")
        }
        state.set(READY)
    }

    private fun luma(argb: Int): Byte =
        ((77 * (argb shr 16 and 0xFF) + 150 * (argb shr 8 and 0xFF) + 29 * (argb and 0xFF) + 128) shr 8).toByte()

    override fun close() {
        thread?.quitSafely()
        thread = null
        failures = MAX_FAILURES
    }

    private companion object {
        const val IDLE = 0
        const val COPYING = 1
        const val READY = 2
        const val PERIOD_NANOS = 66_000_000L
        const val MAX_FAILURES = 30
    }
}
