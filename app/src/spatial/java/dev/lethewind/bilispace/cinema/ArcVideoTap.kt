package dev.lethewind.bilispace.cinema

import android.graphics.Bitmap
import android.opengl.EGL14
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.Surface
import android.view.WindowManager
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.state.diagnostic
import java.util.concurrent.atomic.AtomicInteger

internal inline fun guardedSource(flags: Int?, sourceId: Long, eglReady: () -> Boolean): Long {
    if (flags == null || flags and WindowManager.LayoutParams.FLAG_SECURE != 0 || sourceId < 0L) return -1L
    return if (eglReady()) sourceId else -1L
}

internal class ArcReadbackGuard {
    private val configs = IntArray(1)
    private val display by lazy { EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY) }

    // PixelCopy runs on a worker. Check the initialized display, not a thread-local
    // GL context on the Compose callback thread. The SDK owns EGL initialization.
    fun source(flags: Int?, player: BiliMediaPlayerController?, video: Surface?): Long = runCatching {
        if (video?.isValid != true || player == null || !player.ownsSurface(video)) return -1L
        guardedSource(flags, player.readableVideoSource()) {
            display != EGL14.EGL_NO_DISPLAY &&
                EGL14.eglGetConfigs(display, null, 0, 0, configs, 0) && configs[0] > 0
        }
    }.getOrDefault(-1L)
}

/** One outstanding copy per source generation. A retired tap cannot publish into its successor. */
internal class ArcVideoTap(
    val source: Surface, val mode: Video3dMode, val sourceId: Long,
) : AutoCloseable, PixelCopy.OnPixelCopyFinishedListener {
    private val state = AtomicInteger(IDLE)
    private val sbs = mode == Video3dMode.SIDE_BY_SIDE
    private val width = if (sbs) W * 2 else W
    private val bitmap = Bitmap.createBitmap(width, if (sbs) H else H * 2, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(W * H * 2)
    private val left = ByteArray(W * H)
    private val right = ByteArray(W * H)
    private val thread = HandlerThread("arc-video-tap").apply { start() }
    private val handler = Handler(thread.looper)
    private var requested = -1L
    private var consumed = -1L
    private var failures = 0

    fun poll(now: Long, core: ArcDanmakuController) {
        if (failures >= MAX_FAILURES) return
        val age = now - requested
        if (requested >= 0 && age !in 0..TIMEOUT) {
            core.holdBaseline()
            // Never reuse a bitmap still owned by a stalled PixelCopy.
            if (state.compareAndSet(COPYING, CLOSED)) {
                close()
                return
            }
            state.set(IDLE)
            consumed = -1L
        }
        when (state.get()) {
            CLOSED, COPYING -> return
            FAILED -> {
                core.holdBaseline()
                consumed = -1L
                failures++
                state.set(IDLE)
                if (failures >= MAX_FAILURES) {
                    close()
                    return
                }
            }
            READY -> {
                val dt = if (consumed < 0L) PERIOD else now - consumed
                core.analyse(left, right, (dt / 1e9f).coerceIn(0.001f, 0.2f))
                consumed = now
                failures = 0
                state.set(IDLE)
            }
        }
        if (requested >= 0L && age in 0 until PERIOD) return
        requested = now
        state.set(COPYING)
        try {
            PixelCopy.request(source, bitmap, this, handler)
        } catch (e: Exception) {
            core.holdBaseline()
            close()
            diagnostic("arc danmaku video tap unavailable", e)
        }
    }

    override fun onPixelCopyFinished(result: Int) {
        if (state.get() != COPYING) return
        if (result != PixelCopy.SUCCESS) {
            state.compareAndSet(COPYING, FAILED)
            return
        }
        try {
            bitmap.getPixels(pixels, 0, width, 0, 0, width, bitmap.height)
            val offset = if (sbs) W else W * H
            for (y in 0 until H) for (x in 0 until W) {
                val at = y * width + x
                left[y * W + x] = luma(pixels[at])
                right[y * W + x] = luma(pixels[at + offset])
            }
            state.compareAndSet(COPYING, READY)
        } catch (e: Exception) {
            state.compareAndSet(COPYING, FAILED)
        }
    }

    private fun luma(argb: Int): Byte =
        ((77 * (argb shr 16 and 0xFF) + 150 * (argb shr 8 and 0xFF) + 29 * (argb and 0xFF) + 128) shr 8).toByte()

    override fun close() {
        failures = MAX_FAILURES
        state.set(CLOSED)
        thread.quitSafely()
    }

    private companion object {
        const val W = ArcDanmakuJni.ANALYZE_W
        const val H = ArcDanmakuJni.ANALYZE_H
        const val IDLE = 0
        const val COPYING = 1
        const val READY = 2
        const val FAILED = 3
        const val CLOSED = 4
        const val PERIOD = 66_666_667L
        const val TIMEOUT = PERIOD * 3
        const val MAX_FAILURES = 30
    }
}
