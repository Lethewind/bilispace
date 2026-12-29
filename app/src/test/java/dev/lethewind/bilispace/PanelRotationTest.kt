package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.CinemaScaleGesture
import dev.lethewind.bilispace.cinema.PanelHandle
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelRotationTest {
    private fun rotatingPanel() = CinemaScaleGesture { 0L }.apply {
        setAdjustmentMode(true)
        beginPanel(PanelHandle.ROTATE)
    }

    @Test fun equalAnglesAroundOppositeYAxesCommitOppositeYaw() {
        for (axisY in listOf(1f, -1f)) {
            val gesture = rotatingPanel()
            gesture.rotatePanel(10f, axisY)
            gesture.finishPanel(commit = true)
            assertEquals(10f * axisY, gesture.panel.yaw, 0f)
        }
    }

    @Test fun partialProjectionsAccumulateAndReverseWithinOneGesture() {
        val gesture = rotatingPanel()
        gesture.rotatePanel(12f, axisY = .5f)
        gesture.rotatePanel(4f, axisY = 1f)
        assertEquals(10f, gesture.panel.yaw, 0f)
        gesture.rotatePanel(20f, axisY = -.5f)
        assertEquals(0f, gesture.panel.yaw, 0f)
    }

    @Test fun zeroProjectionAndNonFiniteInputsLeaveYawIntact() {
        val gesture = rotatingPanel()
        gesture.rotatePanel(8f, axisY = -1f)
        gesture.rotatePanel(20f, axisY = 0f)
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            gesture.rotatePanel(invalid, axisY = 1f)
            gesture.rotatePanel(10f, axisY = invalid)
        }
        gesture.rotatePanel(Float.MAX_VALUE, axisY = 2f)
        assertEquals(-8f, gesture.panel.yaw, 0f)
    }

    @Test fun bothLimitsAllowImmediateReversalAndOnlyCommitSnapsToZero() {
        for (axisY in listOf(1f, -1f)) {
            val gesture = rotatingPanel()
            gesture.rotatePanel(40f, axisY)
            assertEquals(25f * axisY, gesture.panel.yaw, 0f)
            gesture.rotatePanel(22f, -axisY)
            assertEquals(3f * axisY, gesture.panel.yaw, 0f)
            gesture.finishPanel(commit = true)
            assertEquals(0f, gesture.panel.yaw, 0f)
        }
    }

    @Test fun cancelRestoresPreviousCommitAndLeavingAdjustmentRejectsLateDeltas() {
        val gesture = rotatingPanel()
        gesture.rotatePanel(9f, axisY = -1f)
        gesture.finishPanel(commit = true)
        gesture.beginPanel(PanelHandle.ROTATE)
        gesture.rotatePanel(15f, axisY = 1f)
        assertEquals(6f, gesture.panel.yaw, 0f)
        gesture.finishPanel(commit = false)
        assertEquals(-9f, gesture.panel.yaw, 0f)

        gesture.beginPanel(PanelHandle.ROTATE)
        gesture.rotatePanel(5f, axisY = -1f)
        gesture.setAdjustmentMode(false)
        gesture.beginPanel(PanelHandle.ROTATE)
        gesture.rotatePanel(12f, axisY = 1f)
        assertEquals(-9f, gesture.panel.yaw, 0f)
    }
}
