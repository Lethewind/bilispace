package dev.lethewind.bilispace.cinema

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.unit.IntSize
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.model.SpatialDanmakuMode
import dev.lethewind.bilispace.ui.DanmakuVSyncClock
import dev.lethewind.bilispace.ui.DanmakuEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sin

/**
 * Real Android text rendering, plus geometry and fail-closed checks against the host build of the
 * native sources. One class so the native library is loaded by a single class loader.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class ArcDanmakuJniTest {
    private fun requireHost() = assumeTrue(System.getProperty("bilispace.testArcJni") == "true")

    private fun screen(
        scale: Float = 1f, minDistance: Float = 0.85f,
        mode: Video3dMode = Video3dMode.SIDE_BY_SIDE, protected: Boolean = false,
    ) = ArcScreen(DEFAULT_ASPECT, scale, minDistance, mode, protected)

    private fun engine(vararg lines: String) = DanmakuEngine().apply {
        viewport = IntSize(2560, 1080)
        setSource(lines.mapIndexed { i, text -> DanmakuItem(i + 1L, 0, DanmakuMode.TOP, 25, 0xFFFFFF, text) })
        onPositionReported(0, 0)
        clock.anchor(0, 0)
        step(0, DanmakuSettings(), 2f, 1f)
    }

    private fun pixels(text: String): IntArray {
        val atlas = ArcDanmakuAtlas(256, 64)
        atlas.slot(1, text, 44f, 255, -1, 0x99000000.toInt(), false)!!
        val bitmap = Bitmap.createBitmap(256, 64, Bitmap.Config.ARGB_8888)
        atlas.draw(Canvas(bitmap))
        return IntArray(256 * 64).also { bitmap.getPixels(it, 0, 256, 0, 0, 256, 64) }
    }

    @Test fun fallbackOrderAndTransparentMargin() {
        assertEquals(ArcPath.RIBBONS, ArcPath.first(DanmakuSettings().spatialMode))
        assertEquals(ArcPath.SURFACE, ArcPath.first(SpatialDanmakuMode.CONCENTRIC))
        assertEquals(ArcPath.PANEL, ArcPath.first(SpatialDanmakuMode.FLAT))
        assertEquals(ArcPath.SURFACE, ArcPath.RIBBONS.fallback())
        assertEquals(ArcPath.UNLIT, ArcPath.SURFACE.fallback())
        assertEquals(ArcPath.PANEL, ArcPath.UNLIT.fallback())
        assertFalse(suspectAlpha(0))
        assertTrue(suspectAlpha(0xFF000000.toInt()))
        assertTrue(suspectAlpha(0x00220000))
    }

    @Test fun eglFailureAndSecureWindowsDenyReadbackBeforePixelCopy() {
        val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
        assertEquals(-1L, guardedSource(null, 1) { error("unknown flags") })
        assertEquals(-1L, guardedSource(secure, 1) { error("secure window") })
        assertEquals(-1L, guardedSource(0, -1) { error("protected media") })
        assertEquals(-1L, guardedSource(0, 1) { false })
        assertEquals(1L, guardedSource(0, 1) { true })
    }

    @Test fun revokedOrInvalidStereoResetsAnAlreadyPushedRibbonInOneVsync() {
        requireHost()
        val engine = engine("复位")
        val (left, right) = stereoPair()
        val atlas = ArcDanmakuAtlas(512, 128)
        val vertices = ArcDanmakuJni.allocateNativeByteBuffer(90 * 1024)
        val indices = ArcDanmakuJni.allocateNativeByteBuffer(30 * 1024)
        val settings = DanmakuSettings()
        ArcDanmakuController(screen()).use { core ->
            val handle = ArcDanmakuJni.nativeRouteBCreate(
                -4.8f, 4.6f, 14f, DEFAULT_ASPECT, 1f, 0.064f, 0.08f, 0.85f)
            try {
                assertTrue(ArcDanmakuJni.nativeRouteBCopyBuffers(handle, vertices, indices))
                assertEquals(2879, indices.getInt(indices.capacity() - 4))
                fun frame(): Float {
                    core.stepRouteB(handle, engine, settings, atlas, vertices)
                    assertEquals(1, core.count)
                    val x = vertices.getFloat(0)
                    val z = vertices.getFloat(8)
                    return kotlin.math.hypot(x, z - (radius(1f) - 4.8f))
                }
                for (fault in 0..2) {
                    core.setScreen(screen())
                    core.analyse(left, right, 1f / 15)
                    assertTrue(frame() < core.baselineRadius - .5f)
                    when (fault) {
                        0 -> core.setScreen(screen(protected = true))
                        1 -> core.analyse(left, ByteArray(1), 1f / 15)
                        2 -> core.holdBaseline()
                    }
                    assertEquals(core.baselineRadius, frame(), 1e-4f)
                    for (q in 7..10) assertEquals(-4.72f, core.envelope[q], 1e-5f)
                }
            } finally {
                ArcDanmakuJni.nativeRouteBDestroy(handle)
            }
        }
    }

    @Test fun routeAScaleSweepAndUnlitFlipUseActualMeshVertices() {
        requireHost()
        val vertices = ArcDanmakuJni.allocateNativeByteBuffer(130 * 32)
        val indices = ArcDanmakuJni.allocateNativeByteBuffer(384 * 4)
        val ids = LongArray(1)
        val ints = IntArray(1)
        val floats = FloatArray(6)
        val bytes = ByteArray(2)
        val jni = ArcDanmakuJni
        val handle = jni.nativeRouteACreate(1920, 1080, -4.8f, 4.6f, 14f, DEFAULT_ASPECT, 1f, .064f, .08f, .85f)
        try {
            ArcDanmakuController(screen()).use { core ->
                for (scalePercent in 100..145) {
                    val scale = scalePercent / 100f
                    val video = CurvedScreenMesh(DEFAULT_ASPECT, scale)
                    core.setScreen(screen(scale))
                    jni.nativeRouteASetConfig(handle, -4.8f, 4.6f, 14f, DEFAULT_ASPECT, scale, .064f, .08f, .85f)
                    for (unlit in listOf(false, true)) {
                        jni.nativeRouteASetTransparentFallback(handle, unlit)
                        jni.nativeRouteAStep(handle, core.envelope, core.envelopeInts, 0,
                            ids, ints, ints, floats, bytes, bytes, ints, ints, null)
                        assertTrue(jni.nativeRouteACopyMesh(handle, vertices, indices))
                        assertEquals(if (unlit) 0f else 1f, vertices.getFloat(28), 0f)
                        assertEquals(if (unlit) 1f else 0f, vertices.getFloat(60), 0f)
                        for (i in 0 until 130) {
                            val expected = -4.8f + video.positions[i * 3 + 2] + .08f * video.normals[i * 3 + 2]
                            assertEquals(expected, vertices.getFloat(i * 32 + 8), .015f)
                        }
                    }
                }
            }
        } finally {
            jni.nativeRouteADestroy(handle)
        }
    }

    @Test fun nativeAndOverlayClocksDeliverEvery72And90HzCallback() {
        requireHost()
        for (hz in listOf(72, 90)) {
            val clock = DanmakuVSyncClock(hz.toFloat())
            val handle = ArcDanmakuJni.nativeVsyncCreate()
            try {
                val period = DanmakuVSyncClock.refreshPeriodNanos(hz.toFloat())
                repeat(hz * 10) { i ->
                    val tick = period * i + if (i % 2 == 0) 0L else period / 5
                    assertTrue(clock.shouldRender(tick))
                    assertTrue(ArcDanmakuJni.nativeVsyncShouldRender(handle, tick, hz.toFloat()))
                }
            } finally {
                ArcDanmakuJni.nativeVsyncDestroy(handle)
            }
        }
    }

    @Test fun adversarialStereoNeverPushesAnyQuadrant() {
        requireHost()
        val (a, b) = stereoPair()
        val left = ByteArray(a.size)
        val right = ByteArray(a.size)
        for (mode in listOf(Video3dMode.SIDE_BY_SIDE, Video3dMode.TOP_AND_DOWN)) {
            ArcDanmakuController(screen(mode = mode)).use { core ->
                for (pattern in 0..4) {
                    core.holdBaseline()
                    for (i in a.indices) {
                        val x = i % 160
                        val y = i / 160
                        val subtitle = y >= 77
                        val logo = y < 9 && (x < 13 || x >= 147)
                        val visible = when (pattern) {
                            0 -> subtitle
                            1 -> logo
                            2 -> subtitle || logo
                            3 -> false
                            else -> x in 20..22 && y in 22..24
                        }
                        val background = if (pattern == 3) (i % 5).toByte() else 96.toByte()
                        left[i] = if (visible) a[i] else background
                        right[i] = if (visible) b[i] else background
                    }
                    repeat(15) {
                        core.analyse(left, right, 1f / 15)
                        assertEquals(1, core.envelopeInts[1])
                        for (q in 7..10) assertEquals(-4.72f, core.envelope[q], 1e-5f)
                    }
                }
            }
        }
    }

    @Test fun chineseIsDrawnWithRealOutlinedGlyphs() {
        val eternity = pixels("永")
        val country = pixels("国")
        assertTrue(eternity.count { it == -1 } > 40)
        assertTrue("dark outline", eternity.any { it ushr 24 > 100 && (it and 0xFFFFFF) == 0 })
        assertEquals(0, eternity.last())
        // Missing fonts would draw the same tofu box for every character.
        assertFalse(eternity.contentEquals(country))
    }

    @Test fun unchangedLinesNeverRedrawAndRetiredSlotsAreReused() {
        val atlas = ArcDanmakuAtlas(512, 128)
        fun show(id: Long) = atlas.slot(id, "弹幕", 44f, 255, -1, 0, false)
        atlas.beginFrame()
        val first = show(1)!!
        atlas.draw(Canvas(Bitmap.createBitmap(512, 128, Bitmap.Config.ARGB_8888)))
        repeat(90) {
            atlas.beginFrame()
            assertSame(first, show(1))
            atlas.sweep()
        }
        assertFalse(atlas.dirty)
        repeat(20) { atlas.beginFrame(); atlas.sweep() }
        assertEquals(0, atlas.size)
        atlas.beginFrame()
        val next = show(2)!!
        assertEquals(first.left to first.row, next.left to next.row)
        assertTrue(atlas.dirty)
        var id = 3L
        while (show(id) != null) id++
        assertTrue("full atlas drops instead of overlapping", atlas.size < 16)
    }

    @Test fun controlsStayInFrontOfTheNearestPushedLine() {
        for (scale in listOf(0.75f, 1f, 1.45f)) for (aspect in listOf(9f / 16f, DEFAULT_ASPECT, 2.39f)) {
            for (yaw in listOf(-0.5f, 0f, 0.5f)) {
                val controls = computeCinemaControlsPose(scale, aspect, yaw)
                val distance = arcDanmakuMinDistance(controls, scale, aspect, yaw / 2f)
                val effective = scale * minOf(1f, aspect / DEFAULT_ASPECT)
                val edge = CINEMA_SCREEN_Z + CINEMA_SCREEN_BASE_SAGITTA_M * effective +
                    (-CINEMA_SCREEN_Z - distance) * kotlin.math.cos(CINEMA_CURVE_HALF_ANGLE_RAD).toFloat()
                val depth = controlsDepth(controls, computeCinemaDanmakuLayout(scale, aspect), yaw / 2f)
                assertTrue("scale=$scale aspect=$aspect yaw=$yaw edge=$edge", edge < depth)
                assertTrue(distance in 0.85f..4.72f)
            }
        }
    }

    private fun radius(scale: Float) = (4.6 * scale / (2 * sin(CINEMA_CURVE_HALF_ANGLE_RAD))).toFloat()

    /** A textured near plane with crossed disparity across the whole frame. */
    private fun stereoPair(): Pair<ByteArray, ByteArray> {
        val random = java.util.Random(7)
        val left = ByteArray(160 * 90).also(random::nextBytes)
        val right = ByteArray(left.size) { left[it / 160 * 160 + (it % 160 + 6) % 160] }
        return left to right
    }

    @Test fun baselineStaysEightCentimetresAheadAtEveryScreenSize() {
        requireHost()
        for (scale in listOf(0.75f, 1f, 1.45f)) {
            ArcDanmakuController(screen(scale)).use {
                assertEquals(radius(scale) - 0.08f, it.envelope[2], 1e-3f)
                for (q in 11..14) assertEquals(radius(scale) - 0.08f, it.envelope[q], 1e-3f)
            }
        }
    }

    @Test fun protectedAndMonoContentNeverLeaveTheBaseline() {
        requireHost()
        val (left, right) = stereoPair()
        for (locked in listOf(screen(protected = true), screen(mode = Video3dMode.MONO))) {
            ArcDanmakuController(locked).use {
                val before = it.envelope.copyOf()
                repeat(30) { _ -> it.analyse(left, right, 1f / 15) }
                assertTrue(!it.analyses)
                assertTrue(before.contentEquals(it.envelope))
            }
        }
        ArcDanmakuController(screen()).use {
            repeat(30) { _ -> it.analyse(left, right, 1f / 15) }
            it.setScreen(screen(protected = true))
            assertEquals(radius(1f) - 0.08f, it.envelope[2], 1e-3f)
        }
    }

    @Test fun pausedSizeChangeRedrawsTheSameChineseRibbonOnTheNextFrame() {
        requireHost()
        val engine = engine("日本为什么能")
        val atlas = ArcDanmakuAtlas(512, 128)
        val canvas = Canvas(Bitmap.createBitmap(atlas.width, atlas.height, Bitmap.Config.ARGB_8888))
        val vertices = ArcDanmakuJni.allocateNativeByteBuffer(ArcDanmakuJni.ROUTE_B_VERTEX_BYTES)
        ArcDanmakuController(screen()).use { core ->
            val handle = ArcDanmakuJni.nativeRouteBCreate(
                -4.8f, 4.6f, 14f, DEFAULT_ASPECT, 1f, 0.064f, 0.08f, 0.85f)
            try {
                fun frame(scale: Float): Float {
                    val settings = DanmakuSettings(fontScale = scale)
                    // Deliver just the settings to the curve. No engine or video tick is needed.
                    core.stepRouteB(handle, engine, settings, atlas, vertices)
                    assertEquals(0L, engine.currentDisplayMs)
                    assertEquals(1L, engine.activeItems.single().id)
                    assertEquals(1, core.count)
                    assertEquals(1, atlas.size)
                    assertTrue(atlas.dirty)
                    atlas.draw(canvas)
                    val height = vertices.getFloat(4) - vertices.getFloat(ArcDanmakuJni.VERTEX_STRIDE_BYTES + 4)
                    core.stepRouteB(handle, engine, settings, atlas, vertices)
                    assertFalse("The unchanged frame must reuse the texture", atlas.dirty)
                    return kotlin.math.abs(height)
                }
                val small = frame(.8f)
                val medium = frame(1f)
                val large = frame(1.25f)
                assertTrue(small > 0f && small < medium && medium < large)
                assertEquals(small, frame(.8f), 1e-5f)
            } finally {
                ArcDanmakuJni.nativeRouteBDestroy(handle)
            }
        }
    }

    @Test fun ribbonsSampleTheirAtlasSlotAndStayBehindTheControls() {
        requireHost()
        val engine = engine("中文弹幕前景避让")
        val controls = computeCinemaControlsPose(1f, DEFAULT_ASPECT)
        val minDistance = arcDanmakuMinDistance(controls, 1f, DEFAULT_ASPECT, 0f)
        val atlas = ArcDanmakuAtlas()
        ArcDanmakuController(screen(minDistance = minDistance)).use { core ->
            val handle = ArcDanmakuJni.nativeRouteBCreate(
                -4.8f, 4.6f, 14f, DEFAULT_ASPECT, 1f, 0.064f, 0.08f, minDistance)
            try {
                // Force the most aggressive push any footage could ask for.
                for (q in 11..14) core.envelope[q] = 0.5f
                val vertices = ArcDanmakuJni.allocateNativeByteBuffer(ArcDanmakuJni.ROUTE_B_VERTEX_BYTES)
                repeat(400) { core.stepRouteB(handle, engine, DanmakuSettings(), atlas, vertices) }
                assertEquals(1, core.count)
                var nearest = -100f
                for (vertex in 0 until ArcDanmakuJni.ROUTE_B_VERTS_PER_ITEM) {
                    val at = vertex * ArcDanmakuJni.VERTEX_STRIDE_BYTES
                    nearest = maxOf(nearest, vertices.getFloat(at + 8))
                    assertTrue(vertices.getFloat(at + 24) in 0f..1f)
                    // Bottom-origin: the top edge of the first row is v = 1.
                    val v = vertices.getFloat(at + 28)
                    assertEquals(if (vertex % 2 == 0) 1f else 1f - 64f / atlas.height, v, 1e-5f)
                }
                assertTrue("nearest=$nearest", nearest < controls.positionZ)
                assertTrue("push must happen", nearest > -4.6f)
            } finally {
                ArcDanmakuJni.nativeRouteBDestroy(handle)
            }
        }
    }
}
