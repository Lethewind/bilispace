package dev.lethewind.bilispace.cinema

import android.graphics.PorterDuff
import com.pico.spatial.core.ecs.Entity
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.ui.DanmakuEngine

/**
 * Fallback: the whole danmaku canvas on one concentric cylinder, redrawn every frame with the
 * same drawing code as the flat panel.
 */
internal class RouteASurfaceDanmakuLayer(
    auditorium: Entity,
    private val controller: ArcDanmakuController,
    mounted: () -> Boolean,
    unlit: Boolean,
) : ArcDanmakuLayer {
    private var configured = controller.screen
    private var handle = ArcDanmakuJni.nativeRouteACreate(
        WIDTH, HEIGHT, ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M,
        ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG, configured.aspect, configured.scale, ArcDanmakuJni.IPD_M,
        ArcDanmakuJni.BASE_CLEARANCE_M, configured.minDistance,
    ).also { check(it != 0L) }
    private val layer = try {
        ArcDanmakuJni.nativeRouteASetTransparentFallback(handle, unlit)
        ArcStreamLayer(
            auditorium, "arcdanmaku-route-a", WIDTH, HEIGHT,
            ArcDanmakuJni.ROUTE_A_VERTS, ArcDanmakuJni.ROUTE_A_INDICES,
            { v, i -> ArcDanmakuJni.nativeRouteACopyMesh(handle, v, i) }, mounted,
            unlit = unlit, probeAlpha = !unlit && !configured.protectedContent,
        )
    } catch (e: Throwable) {
        ArcDanmakuJni.nativeRouteADestroy(handle)
        throw e
    }
    private val noIds = LongArray(1)
    private val noInts = IntArray(1)
    private val noFloats = FloatArray(6)
    private val noBytes = ByteArray(2)

    override var visible by layer::visible

    override fun render(engine: DanmakuEngine, settings: DanmakuSettings) {
        val screen = controller.screen
        if (screen != configured) {
            ArcDanmakuJni.nativeRouteASetConfig(
                handle, ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M,
                ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG, screen.aspect, screen.scale, ArcDanmakuJni.IPD_M,
                ArcDanmakuJni.BASE_CLEARANCE_M, screen.minDistance)
            configured = screen
        }
        // No native items: the step only moves the cylinder to the envelope's safe radius.
        ArcDanmakuJni.nativeRouteAStep(
            handle, controller.envelope, controller.envelopeInts, 0, noIds, noInts, noInts, noFloats,
            noBytes, noBytes, noInts, noInts, null)
        check(ArcDanmakuJni.nativeRouteACopyMesh(handle, layer.vertices, null))
        layer.uploadVertices()
        layer.draw { canvas ->
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
            val margin = ArcDanmakuController.U_MARGIN
            canvas.translate(margin * WIDTH, margin * HEIGHT)
            canvas.scale(
                ArcDanmakuController.U_COVERAGE * WIDTH / engine.viewport.width.coerceAtLeast(1),
                ArcDanmakuController.V_COVERAGE * HEIGHT / engine.viewport.height.coerceAtLeast(1))
            engine.draw(canvas, settings)
        }
    }

    override fun close() {
        layer.close()
        if (handle != 0L) ArcDanmakuJni.nativeRouteADestroy(handle)
        handle = 0L
    }

    private companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080
    }
}
