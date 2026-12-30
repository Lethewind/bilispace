package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.ui.DanmakuEngine
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** The screen the curved layers wrap around. [minDistance] keeps them behind the controls. */
internal data class ArcScreen(
    val aspect: Float,
    val scale: Float,
    val minDistance: Float,
    val mode: Video3dMode,
    val protectedContent: Boolean = false,
)

/**
 * Owns the native disparity state and the reusable JNI arrays, and turns the engine's flying lines
 * into Route B's curved ribbons. Holds no SDK objects, so it runs against the host JNI build.
 */
internal class ArcDanmakuController(initial: ArcScreen) : AutoCloseable {
    var screen = initial
        private set
    private var disparity = 0L
    private var resetRibbons = true
    var frameSeconds = 1f / 90f
    val envelope = FloatArray(20)
    val envelopeInts = IntArray(3)

    private val ids = LongArray(MAX)
    private val tracks = IntArray(MAX)
    private val colors = IntArray(MAX)
    private val floats = FloatArray(MAX * 6)
    private val modes = ByteArray(MAX * 2)
    private val noText = ByteArray(1)
    private val noTextOffsets = IntArray(MAX)
    private val noTextLengths = IntArray(MAX)
    private val slots = arrayOfNulls<ArcDanmakuAtlas.Slot>(MAX)
    private val rawStart = FloatArray(MAX)
    private val rawEnd = FloatArray(MAX)
    var count = 0
        private set
    private var viewWidth = 1f
    private var viewHeight = 1f
    private var atlas: ArcDanmakuAtlas? = null

    private val collect = DanmakuEngine.ActiveVisitor { item, textSize, _, x, baseline, track, alpha, fill, stroke ->
        val target = atlas ?: return@ActiveVisitor
        if (count == MAX) return@ActiveVisitor
        val slot = target.slot(item.id, item.text, textSize, alpha, fill, stroke, item.isSelf)
            ?: return@ActiveVisitor
        // View pixels per atlas pixel: the quad is the whole slot, so glyphs never stretch.
        val k = textSize / ArcDanmakuAtlas.EM
        val i = count++
        slots[i] = slot
        ids[i] = item.id
        tracks[i] = track
        colors[i] = fill
        val left = (x - ArcDanmakuAtlas.PAD * k) / viewWidth
        val width = slot.width * k / viewWidth
        floats[i * 6] = 1f
        floats[i * 6 + 1] = left
        floats[i * 6 + 2] = (baseline - ArcDanmakuAtlas.BASELINE * k) / viewHeight
        floats[i * 6 + 3] = width
        floats[i * 6 + 4] = ArcDanmakuAtlas.ROW_HEIGHT * k / viewHeight
        floats[i * 6 + 5] = 0f
        rawStart[i] = U_MARGIN + left * U_COVERAGE
        rawEnd[i] = U_MARGIN + (left + width) * U_COVERAGE
        modes[i * 2] = when (item.mode) {
            DanmakuMode.SCROLL -> ArcDanmakuJni.DM_SCROLL
            DanmakuMode.TOP -> ArcDanmakuJni.DM_TOP
            DanmakuMode.BOTTOM -> ArcDanmakuJni.DM_BOTTOM
        }.toByte()
        modes[i * 2 + 1] = if (item.isSelf) 1 else 0
    }

    init {
        disparity = ArcDanmakuJni.nativeDisparityCreate(
            ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M, ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG,
            initial.aspect, initial.scale, ArcDanmakuJni.IPD_M, ArcDanmakuJni.BASE_CLEARANCE_M, initial.minDistance,
        )
        check(disparity != 0L)
        holdBaseline()
    }

    /** Only mono-free, unprotected stereo may move lines off the concentric baseline. */
    val analyses get() = !screen.protectedContent && screen.mode != Video3dMode.MONO

    fun setScreen(next: ArcScreen) {
        if (next == screen || disparity == 0L) return
        screen = next
        ArcDanmakuJni.nativeDisparitySetConfig(
            disparity, ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M,
            ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG, next.aspect, next.scale, ArcDanmakuJni.IPD_M,
            ArcDanmakuJni.BASE_CLEARANCE_M, next.minDistance,
        )
        holdBaseline()
    }

    /** Radius of the resting cylinder, 8 cm in front of the screen. */
    val baselineRadius: Float
        get() {
            val width = ArcDanmakuJni.SCREEN_BASE_WIDTH_M * screen.scale *
                min(1f, screen.aspect / ArcDanmakuJni.DEFAULT_ASPECT)
            return width / (2f * sin(Math.toRadians(ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG.toDouble())).toFloat()) -
                ArcDanmakuJni.BASE_CLEARANCE_M
        }

    /** Fail closed: every line on one cylinder 8 cm in front of the screen, at its current size. */
    fun holdBaseline() {
        resetRibbons = true
        if (disparity != 0L) ArcDanmakuJni.nativeDisparityReset(disparity)
        envelope.fill(0f)
        envelopeInts.fill(0)
        val radius = baselineRadius
        val z = ArcDanmakuJni.SCREEN_Z_M + ArcDanmakuJni.BASE_CLEARANCE_M
        envelope[1] = z
        envelope[2] = radius
        for (q in 0 until 4) {
            envelope[7 + q] = z
            envelope[11 + q] = radius
        }
    }

    /** One decoded stereo pair, already scaled to 160x90 per eye. */
    fun analyse(left: ByteArray, right: ByteArray, dtSec: Float) {
        if (!analyses || disparity == 0L) return
        val layout = if (screen.mode == Video3dMode.SIDE_BY_SIDE) ArcDanmakuJni.STEREO_SBS
            else ArcDanmakuJni.STEREO_TAB
        if (!ArcDanmakuJni.nativeDisparityStep(disparity, left, right, layout, dtSec, envelope, envelopeInts)) {
            holdBaseline()
        }
    }

    /** Route B: step the native ribbons for the engine's lines and point their UVs at [target]. */
    fun stepRouteB(
        handle: Long, engine: DanmakuEngine, settings: DanmakuSettings,
        target: ArcDanmakuAtlas, vertices: ByteBuffer,
    ) {
        atlas = target
        viewWidth = engine.viewport.width.toFloat().coerceAtLeast(1f)
        viewHeight = engine.viewport.height.toFloat().coerceAtLeast(1f)
        count = 0
        // Updated sizes invalidate the affected atlas slots and resize their ribbons in this frame.
        engine.ensureTextLayout(settings)
        target.beginFrame()
        engine.forEachVisible(settings, collect)
        target.sweep()
        if (resetRibbons) {
            ArcDanmakuJni.nativeRouteBResetDepth(handle)
            resetRibbons = false
        }
        ArcDanmakuJni.nativeRouteBSetDt(handle, frameSeconds)
        val used = ArcDanmakuJni.nativeRouteBStep(
            handle, envelope, envelopeInts, count, ids, tracks, colors, floats, modes,
            noText, noTextOffsets, noTextLengths, null,
        )
        check(used == count * ArcDanmakuJni.ROUTE_B_VERTS_PER_ITEM)
        check(ArcDanmakuJni.nativeRouteBCopyBuffers(handle, vertices, null))
        mapUvs(vertices, target)
    }

    /**
     * The native ribbon is clipped to the screen's arc, so sample only the matching part of the
     * line. The stream surface is bottom-origin, as for the video mesh.
     */
    private fun mapUvs(vertices: ByteBuffer, target: ArcDanmakuAtlas) {
        for (i in 0 until count) {
            val slot = checkNotNull(slots[i])
            val start = rawStart[i].coerceIn(0f, 1f)
            val end = rawEnd[i].coerceIn(start, 1f)
            val span = rawEnd[i] - rawStart[i]
            if (abs(span) < 1e-6f) continue
            val top = 1f - slot.top.toFloat() / target.height
            val bottom = 1f - (slot.top + ArcDanmakuAtlas.ROW_HEIGHT).toFloat() / target.height
            for (segment in 0..SEGMENTS) {
                val at = start + (end - start) * segment / SEGMENTS
                val u = (slot.left + (at - rawStart[i]) / span * slot.width) / target.width
                val offset = (i * ArcDanmakuJni.ROUTE_B_VERTS_PER_ITEM + segment * 2) *
                    ArcDanmakuJni.VERTEX_STRIDE_BYTES + UV_OFFSET
                vertices.putFloat(offset, u)
                vertices.putFloat(offset + 4, top)
                vertices.putFloat(offset + ArcDanmakuJni.VERTEX_STRIDE_BYTES, u)
                vertices.putFloat(offset + ArcDanmakuJni.VERTEX_STRIDE_BYTES + 4, bottom)
            }
        }
    }

    override fun close() {
        if (disparity == 0L) return
        ArcDanmakuJni.nativeDisparityDestroy(disparity)
        disparity = 0L
    }

    companion object {
        private const val MAX = ArcDanmakuJni.ROUTE_B_MAX_DANMAKU
        private const val SEGMENTS = 8
        private const val UV_OFFSET = 24
        /** `ARC_DANMAKU_*` in the native ABI. */
        const val U_MARGIN = 0.03f
        const val U_COVERAGE = 0.94f
        const val V_COVERAGE = 0.76f
    }
}
