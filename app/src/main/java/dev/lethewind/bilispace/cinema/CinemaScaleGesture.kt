package dev.lethewind.bilispace.cinema

import android.os.SystemClock
import androidx.compose.runtime.*
import dev.lethewind.bilispace.state.diagnostic
import kotlin.math.abs
import kotlin.math.roundToInt

internal val cinemaScaleRange = 0.75f..1.45f

/** The size the seat was laid out for. */
internal const val CINEMA_COMFORT_SCALE = 1f
/** Net change below this is hand tremor, both when starting a pinch and when releasing it. */
private const val PINCH_DEAD_ZONE = .05f - 1e-6f
/** Smaller steps than this are not visible on the screen, but would redraw it every frame. */
private const val PREVIEW_STEP = .002f

internal const val CINEMA_PANEL_METERS_PER_DP = .00125f

internal data class PanelPose(val x: Float = 0f, val y: Float = 0f, val yaw: Float = 0f)

internal enum class PanelHandle { MOVE, ROTATE }

/** Only the in-flight size lives here. Dropping it reveals the last committed size. */
internal class CinemaScaleGesture(private val now: () -> Long = SystemClock::elapsedRealtime) {
    var adjusting by mutableStateOf(false)
        private set
    var preview by mutableStateOf<Float?>(null)
        private set
    var savedPercent by mutableStateOf<Int?>(null)
        private set
    var panel by mutableStateOf(PanelPose())
        private set
    private var originalPanel = PanelPose()
    private var handle: PanelHandle? = null
    private var rotationSamples = 0
    private var start = 1f
    private var accumulated = 1f
    private var scaling = false
    private var ignoreTapsUntil = 0L

    fun setAdjustmentMode(enabled: Boolean) {
        cancel()
        finishPanel(commit = false)
        adjusting = enabled
    }

    fun begin(scale: Float) {
        if (!adjusting || preview != null || handle != null || !scale.isFinite()) return
        savedPercent = null
        start = scale.coerceIn(cinemaScaleRange)
        accumulated = start
        scaling = false
        preview = start
    }

    fun adjust(factor: Float) {
        if (preview == null || !factor.isFinite() || factor <= 0f) return
        // Check motion before clamping: an older 75% preference must survive a stationary pinch.
        accumulated *= factor
        if (!scaling && abs(accumulated / start - 1f) < PINCH_DEAD_ZONE) return
        scaling = true
        // An older preference outside 80..140% must not jump inwards while the hands move outwards.
        val low = minOf(start, .8f)
        val high = maxOf(start, 1.4f)
        accumulated = accumulated.coerceIn(low, high)
        val shown = preview ?: return
        if (abs(accumulated - shown) >= PREVIEW_STEP || accumulated == low || accumulated == high) preview = accumulated
    }

    fun cancel() {
        if (preview == null) return
        preview = null
        ignoreTapsUntil = now() + 300
    }

    fun finish(save: (Float) -> Unit) {
        val value = preview ?: return
        cancel()
        if (!scaling || abs(value / start - 1f) < PINCH_DEAD_ZONE) return
        val scale = (value * 5f).roundToInt().coerceIn(4, 7) / 5f
        if (scale == start) return
        save(scale)
        savedPercent = (scale * 100).roundToInt()
    }

    fun clearHint() { savedPercent = null }

    fun beginPanel(target: PanelHandle) {
        if (!adjusting || preview != null || handle != null) return
        originalPanel = panel
        rotationSamples = 0
        handle = target
    }

    fun movePanel(dxDp: Float, dyDp: Float) {
        if (handle != PanelHandle.MOVE || !dxDp.isFinite() || !dyDp.isFinite()) return
        panel = panel.copy(
            x = (panel.x + dxDp * CINEMA_PANEL_METERS_PER_DP).coerceIn(-.4f, .4f),
            y = (panel.y - dyDp * CINEMA_PANEL_METERS_PER_DP).coerceIn(-.25f, .25f),
        )
    }

    fun rotatePanel(degrees: Float, axisY: Float = 1f) {
        if (handle != PanelHandle.ROTATE) return
        // Quaternion decomposition carries direction in the axis. Project each delta onto Y.
        val signedDegrees = degrees * axisY
        if (!signedDegrees.isFinite() || signedDegrees == 0f) return
        val previousYaw = panel.yaw
        val nextYaw = (previousYaw + signedDegrees).coerceIn(-25f, 25f)
        panel = panel.copy(yaw = nextYaw)
        rotationSamples++
        if (rotationSamples <= 2) {
            diagnostic(
                "cinema rotate degree=$degrees axisY=$axisY signed=$signedDegrees " +
                    "previousYaw=$previousYaw nextYaw=$nextYaw",
            )
        }
    }

    fun finishPanel(commit: Boolean, target: PanelHandle? = handle) {
        if (handle == null || target != handle) return
        val previousYaw = panel.yaw
        if (!commit) panel = originalPanel
        else if (abs(panel.yaw) <= 3f) panel = panel.copy(yaw = 0f)
        if (handle == PanelHandle.ROTATE) {
            val action = if (commit) "commit" else "cancel"
            diagnostic("cinema rotate $action samples=$rotationSamples previousYaw=$previousYaw nextYaw=${panel.yaw}")
        }
        handle = null
        ignoreTapsUntil = now() + 300
    }

    fun nudge(degrees: Float) {
        if (adjusting && canTap() && degrees.isFinite()) {
            panel = panel.copy(yaw = (panel.yaw + degrees).coerceIn(-25f, 25f))
        }
    }

    fun centerPanel() {
        cancel()
        finishPanel(commit = false)
        panel = PanelPose()
    }

    /** Default size and panel pose. Repeating it writes nothing; the caller recentres the seat itself. */
    fun resetToComfort(currentScale: Float, save: (Float) -> Unit) {
        centerPanel()
        if (currentScale == CINEMA_COMFORT_SCALE) return
        save(CINEMA_COMFORT_SCALE)
        savedPercent = (CINEMA_COMFORT_SCALE * 100).roundToInt()
    }

    fun canTap() = preview == null && handle == null && now() >= ignoreTapsUntil
}
