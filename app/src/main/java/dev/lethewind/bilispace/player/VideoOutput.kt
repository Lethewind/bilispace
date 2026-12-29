@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.content.Context
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import dev.lethewind.bilispace.cinema.CinemaVideoSample
import dev.lethewind.bilispace.cinema.CinemaVideoStatus
import dev.lethewind.bilispace.model.VideoAspectMode
import dev.lethewind.bilispace.state.diagnostic
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** The Stage borrows the decoder output. Window recomposition must not steal it back. */
internal class VideoOutput {
    private var window: CinemaView? = null
    private var stage: Surface? = null
    private var binding: Binding? = null
    private var mode = VideoAspectMode.FIT
    private var size = VideoSize.UNKNOWN

    fun setAspectMode(mode: VideoAspectMode) {
        this.mode = mode
        window?.updateAspectRatio(size, mode)
    }

    fun updateSize(size: VideoSize) {
        this.size = size
        window?.updateAspectRatio(size, mode)
    }

    private companion object {
        val generation = AtomicLong()
    }

    // Each listener captures a specific output epoch, including same-Surface decoder/part changes.
    private inner class Binding(
        val player: Player,
        val surface: Surface,
        val windowRateStrategy: Int?,
    ) : AnalyticsListener {
        val id = generation.incrementAndGet()
        val started = SystemClock.elapsedRealtime()
        var rendered = false
        var consumed = false

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (binding !== this || output !== surface || stage !== surface || renderTimeMs < started) {
                diagnostic("cinema first frame stale outputGeneration=$id")
                return
            }
            if (!rendered) {
                rendered = true
                diagnostic("cinema first frame matched outputGeneration=$id elapsedMs=${renderTimeMs - started}")
            }
        }
    }

    fun forget(player: Player) {
        val old = binding ?: return
        if (old.player !== player) return
        binding = null
        val decoder = player as? ExoPlayer ?: return
        decoder.removeAnalyticsListener(old)
        old.windowRateStrategy?.let(decoder::setVideoChangeFrameRateStrategy)
    }

    fun beginSource(player: Player) {
        val target = stage ?: return
        val decoder = player as? ExoPlayer
        val previous = binding
        val strategy = if (previous?.player === player) {
            decoder?.removeAnalyticsListener(previous)
            previous.windowRateStrategy
        } else {
            previous?.let { forget(it.player) }
            decoder?.videoChangeFrameRateStrategy
        }
        val next = Binding(player, target, strategy)
        binding = next
        // B3110's Stage buffer producer rejects Surface.setFrameRate (-38).
        decoder?.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        decoder?.addAnalyticsListener(next)
        diagnostic("cinema output armed outputGeneration=${next.id}")
    }

    fun owns(player: Player, surface: Surface): Boolean =
        stage === surface && binding?.player === player && binding?.surface === surface

    fun panelUpdated(player: Player, surface: Surface) {
        val current = binding ?: return
        if (current.consumed || !owns(player, surface)) return
        current.consumed = true
        diagnostic("cinema panel frame consumed outputGeneration=${current.id} " +
            "elapsedMs=${SystemClock.elapsedRealtime() - current.started}")
    }

    fun sample(player: Player, surface: Surface, requirePanelFrame: Boolean): CinemaVideoSample {
        val current = binding
        if (current == null || !owns(player, surface)) return CinemaVideoSample(CinemaVideoStatus.Detached)
        val state = player.playbackState
        val playing = player.isPlaying
        val status = when {
            current.rendered && (!requirePanelFrame || current.consumed) -> CinemaVideoStatus.VideoReady
            state == Player.STATE_READY && playing -> CinemaVideoStatus.PlayingWithoutFrame
            else -> CinemaVideoStatus.Waiting
        }
        return CinemaVideoSample(status, current.id, state, playing)
    }

    fun bind(player: Player) {
        val target = stage
        if (target == null) {
            player.setVideoTextureView(window?.texture)
            return
        }
        val start = SystemClock.elapsedRealtime()
        diagnostic("cinema player surface attach begin mainThread=${Looper.myLooper() == Looper.getMainLooper()}")
        try {
            beginSource(player)
            player.setVideoSurface(target)
        } catch (e: RuntimeException) {
            forget(player)
            throw e
        }
        diagnostic("cinema player output attached outputGeneration=${binding?.id} " +
            "elapsedMs=${SystemClock.elapsedRealtime() - start}")
    }

    fun attach(player: Player, view: CinemaView) {
        if (window === view) return
        window = view
        updateSize(player.videoSize)
        diagnostic("cinema window attach borrowed=${stage != null}")
        if (stage == null) bind(player)
    }

    fun detach(player: Player, view: CinemaView) {
        if (window !== view) return
        window = null
        diagnostic("cinema window detach borrowed=${stage != null}")
        if (stage == null) player.clearVideoTextureView(view.texture)
    }

    fun attachSurface(player: Player, surface: Surface) {
        if (owns(player, surface)) return
        val previous = stage
        stage = surface
        try {
            bind(player)
        } catch (e: RuntimeException) {
            stage = previous
            runCatching { bind(player) }.onFailure(e::addSuppressed)
            throw e
        }
    }

    fun detachSurface(player: Player, surface: Surface) {
        if (stage !== surface) return
        stage = null
        try {
            bind(player)
        } finally {
            forget(player)
        }
        diagnostic("cinema window restored attached=${window != null}")
    }

    fun clear(player: Player) {
        stage = null
        window = null
        try {
            player.clearVideoSurface()
        } finally {
            forget(player)
        }
    }
}

// Pure TextureView inside AspectRatioFrameLayout — avoids PlayerView's internal SurfaceView
// competing for BufferQueue slots on PICO Spatial Compose windows.
internal class CinemaView(context: Context) : FrameLayout(context) {
    private var forcedRatio = 0f
    private val aspectFrame = AspectRatioFrameLayout(context).apply {
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        setAspectRatio(16f / 9f)
    }
    val texture = TextureView(context)

    init {
        setBackgroundColor(Color.BLACK)
        aspectFrame.addView(
            texture,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        addView(
            aspectFrame,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
    }

    fun updateAspectRatio(size: VideoSize, mode: VideoAspectMode) {
        forcedRatio = when (mode) {
            VideoAspectMode.RATIO_16_9 -> 16f / 9f
            VideoAspectMode.RATIO_21_9 -> 21f / 9f
            else -> 0f
        }
        aspectFrame.resizeMode = when (mode) {
            VideoAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            VideoAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
        aspectFrame.setAspectRatio(
            when {
                forcedRatio > 0 -> forcedRatio
                size.width > 0 && size.height > 0 -> size.width * size.pixelWidthHeightRatio / size.height
                else -> 16f / 9f
            },
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Media3 FILL stretches to the supplied bounds and ignores its target ratio when measuring.
        if (forcedRatio <= 0f) return
        val width = minOf(measuredWidth, (measuredHeight * forcedRatio).roundToInt())
        val height = minOf(measuredHeight, (measuredWidth / forcedRatio).roundToInt())
        aspectFrame.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }
}

// Scrubbing commits only on release. Observe the whole gesture before children
// consume it, including a stationary hold outside the bar and pointer cancellation.
internal fun Modifier.observePlaybackPress(engine: BiliMediaPlayerController?): Modifier {
    if (engine == null) return this
    return pointerInput(engine) {
        var pressed = false
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val down = event.changes.any { it.pressed }
                    if (down != pressed) {
                        pressed = down
                        engine.setInteracting(down)
                    }
                }
            }
        } finally {
            if (pressed) engine.setInteracting(false)
        }
    }
}

@Composable
fun BiliVideoSurface(controller: BiliMediaPlayerController, modifier: Modifier = Modifier) {
    key(controller) {
        AndroidView(
            factory = ::CinemaView,
            modifier = modifier,
            onRelease = controller::detach,
            update = controller::attach,
        )
    }
}
