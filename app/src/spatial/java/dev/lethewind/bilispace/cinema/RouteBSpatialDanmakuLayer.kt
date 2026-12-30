package dev.lethewind.bilispace.cinema

import com.pico.spatial.core.ecs.Entity
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.ui.DanmakuEngine

/** A curved renderer for the engine's flying lines. */
internal interface ArcDanmakuLayer : AutoCloseable {
    var visible: Boolean
    fun render(engine: DanmakuEngine, settings: DanmakuSettings)
}

private fun nativeScreen(create: (ArcScreen) -> Long, screen: ArcScreen) = create(screen).also { check(it != 0L) }

/** Primary: one ribbon per line, so foreground avoidance only moves the lines that overlap it. */
internal class RouteBSpatialDanmakuLayer(
    auditorium: Entity,
    private val controller: ArcDanmakuController,
    mounted: () -> Boolean,
) : ArcDanmakuLayer {
    private val atlas = ArcDanmakuAtlas()
    private val drawAtlas = atlas::draw
    private var configured = controller.screen
    private var handle = nativeScreen({
        ArcDanmakuJni.nativeRouteBCreate(
            ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M, ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG,
            it.aspect, it.scale, ArcDanmakuJni.IPD_M, ArcDanmakuJni.BASE_CLEARANCE_M, it.minDistance)
    }, configured)
    private val layer = try {
        ArcStreamLayer(
            auditorium, "arcdanmaku-route-b", atlas.width, atlas.height,
            ArcDanmakuJni.ROUTE_B_MAX_VERTS, ArcDanmakuJni.ROUTE_B_MAX_INDICES,
            { v, i -> ArcDanmakuJni.nativeRouteBCopyBuffers(handle, v, i) }, mounted,
        )
    } catch (e: Throwable) {
        ArcDanmakuJni.nativeRouteBDestroy(handle)
        throw e
    }

    override var visible by layer::visible

    override fun render(engine: DanmakuEngine, settings: DanmakuSettings) {
        val screen = controller.screen
        if (screen != configured) {
            ArcDanmakuJni.nativeRouteBSetConfig(
                handle, ArcDanmakuJni.SCREEN_Z_M, ArcDanmakuJni.SCREEN_BASE_WIDTH_M,
                ArcDanmakuJni.SCREEN_HALF_ANGLE_DEG, screen.aspect, screen.scale, ArcDanmakuJni.IPD_M,
                ArcDanmakuJni.BASE_CLEARANCE_M, screen.minDistance)
            configured = screen
        }
        controller.stepRouteB(handle, engine, settings, atlas, layer.vertices)
        if (atlas.dirty) layer.draw(drawAtlas)
        layer.uploadVertices()
    }

    override fun close() {
        layer.close()
        if (handle != 0L) ArcDanmakuJni.nativeRouteBDestroy(handle)
        handle = 0L
    }
}
