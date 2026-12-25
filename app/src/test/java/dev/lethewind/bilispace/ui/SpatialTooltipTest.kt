package dev.lethewind.bilispace.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.lethewind.bilispace.ui.SpatialTooltipPlacement.Above
import dev.lethewind.bilispace.ui.SpatialTooltipPlacement.Below
import org.junit.Assert.assertEquals
import org.junit.Test

class SpatialTooltipTest {
    private fun position(
        placement: SpatialTooltipPlacement,
        anchor: IntRect,
        popup: IntSize = IntSize(80, 20),
    ) = TooltipPosition(placement, gap = 10).calculatePosition(
        anchorBounds = anchor,
        windowSize = IntSize(200, 120),
        layoutDirection = LayoutDirection.Ltr,
        popupContentSize = popup,
    )

    @Test fun topCornersFlipBelowAndClampHorizontally() {
        assertEquals(IntOffset(0, 30), position(Above, IntRect(0, 0, 20, 20)))
        assertEquals(IntOffset(120, 30), position(Above, IntRect(180, 0, 200, 20)))
    }

    @Test fun bottomCornersFlipAboveAndClampHorizontally() {
        assertEquals(IntOffset(0, 70), position(Below, IntRect(0, 100, 20, 120)))
        assertEquals(IntOffset(120, 70), position(Below, IntRect(180, 100, 200, 120)))
    }

    @Test fun prefersRequestedSideWhenBothFit() {
        val anchor = IntRect(90, 50, 110, 70)
        assertEquals(IntOffset(60, 20), position(Above, anchor))
        assertEquals(IntOffset(60, 80), position(Below, anchor))
    }

    @Test fun keepsRequestedSideWhenPopupFitsExactly() {
        assertEquals(IntOffset(60, 0), position(Above, IntRect(90, 30, 110, 50)))
        assertEquals(IntOffset(60, 100), position(Below, IntRect(90, 70, 110, 90)))
    }

    @Test fun clampsFallbackSideWhenNeitherSideFits() {
        val anchor = IntRect(90, 50, 110, 70)
        val popup = IntSize(80, 60)
        assertEquals(IntOffset(60, 60), position(Above, anchor, popup))
        assertEquals(IntOffset(60, 0), position(Below, anchor, popup))
    }

    @Test fun widerThanWindowPinsPopupToLeftEdge() {
        val anchor = IntRect(180, 50, 200, 70)
        assertEquals(IntOffset(0, 80), position(Below, anchor, IntSize(240, 20)))
    }
}
