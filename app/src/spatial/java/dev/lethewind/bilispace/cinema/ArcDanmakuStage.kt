package dev.lethewind.bilispace.cinema

import android.view.Surface
import com.pico.spatial.core.ecs.Entity
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.SpatialDanmakuMode
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.ui.DanmakuEngine

internal enum class ArcPath {
    RIBBONS, SURFACE, UNLIT, PANEL;

    fun fallback() = when (this) {
        RIBBONS -> SURFACE
        SURFACE -> UNLIT
        UNLIT, PANEL -> PANEL
    }

    companion object {
        fun first(mode: SpatialDanmakuMode) = when (mode) {
            SpatialDanmakuMode.RIBBONS -> RIBBONS
            SpatialDanmakuMode.CONCENTRIC -> SURFACE
            SpatialDanmakuMode.FLAT -> PANEL
        }
    }
}

/** One active renderer. Errors degrade locally without changing the user's stored choice. */
internal class ArcDanmakuStage(
    private val auditorium: Entity,
    private val mounted: () -> Boolean,
) : AutoCloseable {
    private var controller: ArcDanmakuController? = null
    private var layer: ArcDanmakuLayer? = null
    private var tap: ArcVideoTap? = null
    private var failedSource = -1L
    private val avoidance = ArcAvoidanceLog { diagnostic(it) }
    private var requested = SpatialDanmakuMode.FLAT
    private var route = ArcPath.PANEL
    private var closed = false

    private fun releaseLayer() {
        runCatching { layer?.close() }.onFailure { diagnostic("cinema arc danmaku release failed") }
        layer = null
    }

    private fun abandon(e: Throwable) {
        diagnostic("cinema arc danmaku unavailable route=$route", e)
        releaseLayer()
        route = route.fallback()
    }

    private fun stopAnalysis() {
        val old = tap ?: return
        tap = null
        old.close()
        controller?.holdBaseline()
    }

    private fun analyse(core: ArcDanmakuController, video: Surface?, sourceId: Long, now: Long) {
        val current = tap
        if (current != null && (current.source !== video || current.sourceId != sourceId ||
                current.mode != core.screen.mode || !core.analyses)) stopAnalysis()
        if (!core.analyses || video == null || sourceId < 0L || sourceId == failedSource) return
        // Readback failure must never take the mesh or its VSync loop down with it.
        runCatching {
            val reader = tap ?: ArcVideoTap(video, core.screen.mode, sourceId).also { tap = it }
            reader.poll(now, core)
        }.onFailure {
            failedSource = sourceId
            stopAnalysis()
            core.holdBaseline()
            diagnostic("cinema stereo readback disabled", it)
        }
    }

    /** Returns true while a curved renderer owns the text. The panel keeps handling wake input. */
    fun render(
        engine: DanmakuEngine, settings: DanmakuSettings, screen: ArcScreen,
        video: Surface?, sourceId: Long, nowNanos: Long, periodNanos: Long,
    ): Boolean {
        if (closed) return false
        if (requested != settings.spatialMode) {
            releaseLayer()
            requested = settings.spatialMode
            route = ArcPath.first(requested)
        }
        while (route != ArcPath.PANEL) {
            try {
                val core = controller?.also { it.setScreen(screen) }
                    ?: ArcDanmakuController(screen).also { controller = it }
                core.frameSeconds = periodNanos / 1e9f
                val output = layer ?: when (route) {
                    ArcPath.RIBBONS -> RouteBSpatialDanmakuLayer(auditorium, core, mounted)
                    ArcPath.SURFACE, ArcPath.UNLIT ->
                        RouteASurfaceDanmakuLayer(auditorium, core, mounted, route == ArcPath.UNLIT)
                    ArcPath.PANEL -> return false
                }.also {
                    layer = it
                    diagnostic("cinema arc danmaku ready route=$route")
                }
                analyse(core, video, sourceId, nowNanos)
                output.render(engine, settings)
                if (core.analyses) avoidance.report(
                    nowNanos, screen, core.baselineRadius, core.envelope, core.envelopeInts, settings.protectPicture)
                output.visible = true
                return true
            } catch (e: Exception) {
                abandon(e)
            } catch (e: LinkageError) {
                abandon(e)
            }
        }
        stopAnalysis()
        return false
    }

    fun hide() {
        stopAnalysis()
        runCatching { layer?.visible = false }.onFailure { diagnostic("cinema arc danmaku hide failed") }
    }

    override fun close() {
        closed = true
        stopAnalysis()
        releaseLayer()
        controller?.close()
        controller = null
    }
}
