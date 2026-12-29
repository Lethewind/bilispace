package dev.lethewind.bilispace.cinema

import android.view.Surface
import com.pico.spatial.core.ecs.Entity
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.ui.DanmakuEngine

/**
 * The curved danmaku of one Stage. Route B first, Route A if B cannot be built or fails, and
 * finally nothing, which hands drawing back to the flat panel. Native and SDK failures, including
 * a missing library, never reach the video.
 */
internal class ArcDanmakuStage(
    private val auditorium: Entity,
    private val mounted: () -> Boolean,
) : AutoCloseable {
    private var controller: ArcDanmakuController? = null
    private var layer: ArcDanmakuLayer? = null
    private val tap = ArcVideoTap()
    private val avoidance = ArcAvoidanceLog { diagnostic(it) }
    private var route = 0

    private fun abandon(name: String, e: Throwable) {
        diagnostic("cinema $name unavailable route=$route", e)
        runCatching { layer?.close() }.onFailure { diagnostic("cinema arc danmaku release failed") }
        layer = null
        route++
    }

    /** Returns true when the lines were drawn on the curve. */
    fun render(
        engine: DanmakuEngine, settings: DanmakuSettings, screen: ArcScreen,
        video: Surface?, nowNanos: Long,
    ): Boolean {
        while (route < 2) {
            try {
                val core = controller?.also { it.setScreen(screen) }
                    ?: ArcDanmakuController(screen).also { controller = it }
                val output = layer ?: (if (route == 0) RouteBSpatialDanmakuLayer(auditorium, core, mounted)
                    else RouteASurfaceDanmakuLayer(auditorium, core, mounted)).also {
                    layer = it
                    diagnostic("cinema arc danmaku ready route=${if (route == 0) "B" else "A"}")
                }
                if (core.analyses && video != null) tap.poll(video, screen.mode, nowNanos, core::analyse)
                output.render(engine, settings)
                if (core.analyses) avoidance.report(
                    nowNanos, screen, core.baselineRadius, core.envelope, core.envelopeInts, settings.protectPicture)
                output.visible = true
                return true
            } catch (e: Exception) {
                abandon("arc danmaku", e)
            } catch (e: LinkageError) {
                abandon("arc danmaku library", e)
                route = 2
            }
        }
        return false
    }

    fun hide() {
        runCatching { layer?.visible = false }.onFailure { diagnostic("cinema arc danmaku hide failed") }
    }

    override fun close() {
        route = 2
        tap.close()
        runCatching { layer?.close() }.onFailure { diagnostic("cinema arc danmaku release failed") }
        layer = null
        controller?.close()
        controller = null
    }
}
