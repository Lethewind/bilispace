package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.*
import dev.lethewind.bilispace.model.Video3dMode
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class CinemaComfortTest {
    private val bad = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)

    private fun adjusting() = CinemaScaleGesture { 0L }.apply { setAdjustmentMode(true) }

    @Test fun scaleAndAspectFallBackOrClamp() {
        for (value in bad) {
            assertEquals(1f, safeCinemaScale(value), 0f)
            assertEquals(DEFAULT_ASPECT, safeCinemaAspect(value), 0f)
        }
        assertEquals(.75f, safeCinemaScale(Float.MIN_VALUE), 0f)
        assertEquals(1.45f, safeCinemaScale(Float.MAX_VALUE), 0f)
        assertEquals(.4f, safeCinemaAspect(Float.MIN_VALUE), 0f)
        assertEquals(4f, safeCinemaAspect(Float.MAX_VALUE), 0f)
        assertEquals(1.2f, safeCinemaScale(1.2f), 0f)
        assertEquals(4f, screenAspect(10_000, 10, 1f, Video3dMode.MONO), 0f)
        assertEquals(.4f, screenAspect(10, 10_000, 1f, Video3dMode.MONO), 0f)
        assertEquals(DEFAULT_ASPECT, screenAspect(1920, 1080, Float.NaN, Video3dMode.MONO), 0f)
    }

    @Test fun everyPlacementStaysFiniteForAnyInput() {
        val inputs = bad + listOf(Float.MIN_VALUE, Float.MAX_VALUE, .75f, 1f, 1.45f)
        for (scale in inputs) for (aspect in inputs) {
            val mesh = CurvedScreenMesh(aspect, scale)
            assertTrue(mesh.height > 0f && mesh.height.isFinite())
            assertTrue(mesh.positions.all(Float::isFinite) && mesh.normals.all(Float::isFinite))
            val danmaku = computeCinemaDanmakuLayout(scale, aspect)
            assertTrue(danmaku.scaleX.isFinite() && danmaku.positionY.isFinite())
            for (yaw in listOf(0f, .4f, Float.NaN, Float.POSITIVE_INFINITY)) {
                val controls = computeCinemaControlsPose(scale, aspect, yaw)
                assertTrue(controls.positionY.isFinite() && controls.pitchHalfRad.isFinite())
                assertTrue(arcDanmakuMinDistance(controls, scale, aspect, yaw) in .85f..4.8f)
                assertTrue(controlsDepth(controls, danmaku, yaw).isFinite())
            }
        }
    }

    @Test fun legacySizeDoesNotJumpInwardsWhenHandsMoveOutwards() {
        for ((start, factor) in listOf(1.45f to 1.06f, .75f to .94f)) {
            val gesture = adjusting()
            gesture.begin(start)
            gesture.adjust(factor)
            assertEquals(start, gesture.preview)
            gesture.finish { fail("size did not change") }
        }
    }

    @Test fun returningToTheStartIsNotSaved() {
        val gesture = adjusting()
        gesture.begin(1.13f)
        gesture.adjust(1.2f)
        gesture.adjust(1 / 1.19f)
        gesture.finish { fail("net movement is only tremor") }
        assertNull(gesture.savedPercent)
    }

    @Test fun tremorDoesNotRedrawButSlowMovementIsNeverLost() {
        val gesture = adjusting()
        gesture.begin(1f)
        gesture.adjust(1.1f)
        val shown = gesture.preview
        repeat(20) { gesture.adjust(1.0005f); gesture.adjust(1 / 1.0005f) }
        assertEquals(shown, gesture.preview)
        repeat(100) { gesture.adjust(1.0005f) }
        assertEquals(1.1f * 1.0513f, gesture.preview!!, .003f)
    }

    @Test fun comfortResetIsIdempotentAndDropsTheGestureInFlight() {
        val gesture = adjusting()
        gesture.beginPanel(PanelHandle.MOVE)
        gesture.movePanel(100f, 100f)
        gesture.finishPanel(true)
        gesture.begin(1.4f)
        gesture.adjust(.8f)
        var scale = 1.4f
        val saved = mutableListOf<Float>()
        repeat(3) { gesture.resetToComfort(scale) { saved += it; scale = it } }
        assertEquals(listOf(CINEMA_COMFORT_SCALE), saved)
        assertEquals(PanelPose(), gesture.panel)
        assertNull(gesture.preview)
        assertTrue(gesture.adjusting)
        gesture.finish { fail("late release after reset") }
    }

    @Test fun trackingGlitchesNeverReachTheSeat() {
        for (far in listOf(101f, -1e6f, Float.MAX_VALUE)) {
            assertNull(cinemaAnchorPose(far, 1.6f, 0f, 0f, 0f, 0f, 1f))
            assertNull(cinemaAnchorPose(0f, far, 0f, 0f, 0f, 0f, 1f))
            assertNull(cinemaAnchorPose(0f, 1.6f, far, 0f, 0f, 0f, 1f))
        }
        // Looking straight up, the heading is noise and must not spin the room.
        val half = sqrt(.5f)
        for (noise in listOf(1e-4f, -1e-4f)) {
            assertEquals(0f, cinemaAnchorPose(0f, 1.6f, 0f, half, noise, 0f, half)!!.halfYaw, 0f)
        }
        val pose = cinemaAnchorPose(1f, 1.6f, 2f, 0f, .3f, 0f, 1f)
        assertEquals(pose, cinemaAnchorPose(1f, 1.6f, 2f, 0f, .3f, 0f, 1f))
    }
}
