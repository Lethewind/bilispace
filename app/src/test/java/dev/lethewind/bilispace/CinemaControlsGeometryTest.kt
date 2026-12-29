package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Everything here is projected through a pinhole camera at the eye, in the anchor's metres. */
class CinemaControlsGeometryTest {
    private class Point(val x: Float, val y: Float, val z: Float)

    /** Vertical NDC of a 90 degree pinhole camera [eyeY] above the anchor, pitched by [pitch]. */
    private fun Point.ndc(eyeY: Float, pitch: Double): Double {
        val up = (y - eyeY).toDouble()
        val forward = -z.toDouble()
        val depth = forward * cos(pitch) + up * sin(pitch)
        assertTrue(depth > 0.1)
        return (up * cos(pitch) - forward * sin(pitch)) / depth / tan(Math.toRadians(45.0))
    }

    /** The same transform CinemaScene applies to its unit mesh and to the flat video panel. */
    private fun screens(scale: Float, aspect: Float): Map<String, List<Point>> {
        val s = scale * minOf(1f, aspect / DEFAULT_ASPECT)
        val mesh = CurvedScreenMesh(DEFAULT_ASPECT, 1f).positions
        val halfWidth = CINEMA_SCREEN_BASE_WIDTH_M * s / 2f
        return mapOf(
            // Side-by-side and over-under films play on this same mesh.
            "curved" to mesh.indices.step(3).map { i ->
                Point(mesh[i] * s, mesh[i + 1] * s * DEFAULT_ASPECT / aspect, CINEMA_SCREEN_Z + mesh[i + 2] * s)
            },
            "flat" to listOf(-halfWidth, halfWidth).map { Point(it, -halfWidth / aspect, CINEMA_SCREEN_Z) },
        )
    }

    private fun bar(
        pose: CinemaControlsPose, depth: Float, yaw: Float, unit: Float = 1f, settingsExpanded: Boolean = false,
    ): List<Point> {
        val tilt = pose.pitchHalfRad * 2f
        val half = CINEMA_CONTROLS_PANEL_WIDTH_DP * CINEMA_PANEL_METERS_PER_DP / 2f * unit
        val bottom = -CINEMA_CONTROLS_HALF_HEIGHT_M * unit
        // Pitch about X, then yaw about Y.
        val tray = if (settingsExpanded) (CINEMA_SETTINGS_HEIGHT_DP + CINEMA_TRAY_GAP_DP) * CINEMA_PANEL_METERS_PER_DP else 0f
        return listOf(bottom + (CINEMA_CONTROLS_BAR_HEIGHT_M + tray) * unit, bottom).flatMap { d ->
            listOf(-half, half).map { x ->
                Point(x * cos(yaw) + d * sin(tilt) * sin(yaw), pose.positionY + d * cos(tilt),
                    depth - x * sin(yaw) + d * sin(tilt) * cos(yaw))
            }
        }
    }

    @Test fun barProjectsStrictlyBelowThePictureForEveryEyeScreenAndYaw() = verifyDeck(settingsExpanded = false)

    @Test fun settingsClearBothPicturesWithinTheSameGazeLimits() = verifyDeck(settingsExpanded = true)

    private fun verifyDeck(settingsExpanded: Boolean) {
        var minGap = Double.POSITIVE_INFINITY
        var projections = 0
        val eyes = mapOf(
            CINEMA_TRACKED_EYE_DROP_M to listOf(0f, -0.08f, -0.15f),
            CINEMA_FALLBACK_EYE_DROP_M to listOf(0f, -0.3f, -0.6f, -0.8f, -0.9f),
        )
        for (scale in listOf(0.75f, 0.8f, 1f, 1.2f, 1.4f, 1.45f)) for (aspect in listOf(16f / 9, 21f / 9, 4f / 3, 9f / 16)) {
            for ((drop, heights) in eyes) for (degrees in listOf(-25, 0, 25)) {
                val yaw = Math.toRadians(degrees.toDouble()).toFloat()
                val pose = computeCinemaControlsPose(scale, aspect, yaw, drop, settingsExpanded)
                val depth = controlsDepth(pose, computeCinemaDanmakuLayout(scale, aspect), yaw / 2f)
                val corners = bar(pose, depth, yaw, settingsExpanded = settingsExpanded)
                for ((kind, screen) in screens(scale, aspect)) for (eye in heights) {
                    val name = "$kind scale=$scale aspect=$aspect yaw=$degrees drop=$drop eye=$eye"
                    for (pitch in listOf(0.0, Math.toRadians(-15.0))) {
                        val picture = screen.minOf { it.ndc(eye, pitch) }
                        val top = corners.maxOf { it.ndc(eye, pitch) }
                        assertTrue("$name pitch=$pitch top=$top picture=$picture", top < picture)
                        projections++
                    }
                    val gap = Math.toDegrees(atan(screen.minOf { it.ndc(eye, 0.0) }) - atan(corners.maxOf { it.ndc(eye, 0.0) }))
                    minGap = minOf(minGap, gap)
                    val clearance = if (settingsExpanded) 0.2 else 1.5
                    assertTrue("$name gap=$gap", gap >= clearance)
                }
                // Never a chin-on-chest gaze, not even with the largest screen and a guessed eye height.
                val gaze = -Math.toDegrees(atan(corners.minOf { it.ndc(0f, 0.0) }))
                val limit = (if (drop == CINEMA_TRACKED_EYE_DROP_M) 31.0 else 36.0) + if (degrees == 0) 0.0 else 6.0
                assertTrue("scale=$scale aspect=$aspect yaw=$degrees drop=$drop gaze=$gaze", gaze <= limit)
            }
        }
        println("settingsExpanded=$settingsExpanded projections=$projections minimumGapDegrees=$minGap")
    }

    @Test fun closingSettingsRestoresB3110GiantScreenPlacement() {
        assertEquals(1.5625f, cinemaPanelUnitScale(1280f, 1.024f), 1e-6f)
        val pose = computeCinemaControlsPose(1.2f, DEFAULT_ASPECT)
        assertEquals(-1.2756351f, pose.positionY, 1e-5f)
        val expanded = computeCinemaControlsPose(1.2f, DEFAULT_ASPECT, settingsExpanded = true)
        assertEquals(pose.positionY - CINEMA_SETTINGS_DROP_M, expanded.positionY, 1e-6f)
        assertEquals(pose.pitchHalfRad, expanded.pitchHalfRad, 0f)
        assertEquals(pose, computeCinemaControlsPose(1.2f, DEFAULT_ASPECT, settingsExpanded = false))
    }

    /** 1.5.0 on B3110: panel at 0.00068 m/dp and the eye 0.8 m under the guessed anchor. */
    @Test fun panelUnitsMatchTheDeviceMeasurement() {
        val unit = cinemaPanelUnitScale(1280f, 1280f * 0.00068f)
        assertEquals(1.838f, unit, 0.001f)
        assertEquals(1f, cinemaPanelUnitScale(1280f, 1.6f), 1e-6f)
        for (bad in listOf(0f, Float.NaN, -1f)) assertEquals(1f, cinemaPanelUnitScale(1280f, bad), 0f)
        val picture = screens(1f, DEFAULT_ASPECT).getValue("curved").minOf { it.ndc(-0.8f, 0.0) }
        val pose = computeCinemaControlsPose(1f, DEFAULT_ASPECT)
        assertTrue(bar(pose, pose.positionZ, 0f, 0.00068f / CINEMA_PANEL_METERS_PER_DP * unit).maxOf { it.ndc(-0.8f, 0.0) } < picture)
        // A pose that only trusts the anchor reproduces the reported overlap, so the eye range matters.
        val naive = computeCinemaControlsPose(1f, DEFAULT_ASPECT, eyeDropM = 0f)
        assertTrue(bar(naive, naive.positionZ, 0f).maxOf { it.ndc(-0.8f, 0.0) } > picture)
        assertTrue(abs(pose.positionZ - CINEMA_CONTROLS_Z) < 1e-6f)
    }
}
