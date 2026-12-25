package dev.lethewind.bilispace.ui

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionTrackerTest {
    private val tracker = InteractionTracker()
    private val hover = HoverInteraction.Enter()
    private val press = PressInteraction.Press(Offset.Zero)
    private val focus = FocusInteraction.Focus()

    @Test fun rayClickNeverLeavesAFocusRingBehind() {
        tracker.accept(hover)
        tracker.accept(focus)
        tracker.accept(press)
        assertTrue(tracker.pressed)
        assertFalse(tracker.focusRing)
        tracker.accept(PressInteraction.Release(press))
        tracker.accept(HoverInteraction.Exit(hover))
        assertFalse(tracker.hovered)
        assertFalse(tracker.pressed)
        assertFalse(tracker.focusRing)
    }

    @Test fun keyboardFocusKeepsItsRingWhilePressingEnter() {
        tracker.accept(focus)
        assertTrue(tracker.focusRing)
        tracker.accept(press)
        assertTrue(tracker.focusRing)
        tracker.accept(PressInteraction.Cancel(press))
        assertTrue(tracker.focusRing)
    }

    @Test fun ringReturnsWhenFocusComesBackWithoutThePointer() {
        tracker.accept(hover)
        tracker.accept(focus)
        tracker.accept(press)
        tracker.accept(PressInteraction.Release(press))
        tracker.accept(HoverInteraction.Exit(hover))
        tracker.accept(FocusInteraction.Unfocus(focus))
        tracker.accept(FocusInteraction.Focus())
        assertTrue(tracker.focusRing)
    }

    @Test fun rayClickWithoutFocusClearsPointerFocusOnReleaseAndCancel() {
        tracker.accept(hover)
        tracker.accept(press)
        assertTrue(tracker.pressed)
        assertFalse(tracker.focusRing)
        tracker.accept(PressInteraction.Release(press))
        tracker.accept(HoverInteraction.Exit(hover))
        // No focus arrived during the ray click; a subsequent D-pad focus must show the ring.
        tracker.accept(focus)
        assertTrue(tracker.focusRing)

        tracker.accept(FocusInteraction.Unfocus(focus))
        val secondHover = HoverInteraction.Enter()
        val secondPress = PressInteraction.Press(Offset.Zero)
        tracker.accept(secondHover)
        tracker.accept(secondPress)
        tracker.accept(PressInteraction.Cancel(secondPress))
        tracker.accept(HoverInteraction.Exit(secondHover))
        tracker.accept(FocusInteraction.Focus())
        assertTrue(tracker.focusRing)
    }

    @Test fun rayClickThatGainsFocusMidPressStillSuppressesRing() {
        tracker.accept(hover)
        tracker.accept(press)
        tracker.accept(focus)
        assertFalse(tracker.focusRing)
        tracker.accept(PressInteraction.Release(press))
        tracker.accept(HoverInteraction.Exit(hover))
        assertFalse(tracker.focusRing)
        tracker.accept(FocusInteraction.Unfocus(focus))
        tracker.accept(FocusInteraction.Focus())
        assertTrue(tracker.focusRing)
    }

    @Test fun overlappingRayPressesWithoutFocusClearOnlyAfterLastEnds() {
        val secondPress = PressInteraction.Press(Offset.Zero)
        tracker.accept(hover)
        tracker.accept(press)
        tracker.accept(secondPress)
        tracker.accept(PressInteraction.Release(press))
        assertTrue(tracker.pressed)
        tracker.accept(PressInteraction.Release(secondPress))
        assertFalse(tracker.pressed)
        tracker.accept(HoverInteraction.Exit(hover))
        tracker.accept(FocusInteraction.Focus())
        assertTrue(tracker.focusRing)
    }

    @Test fun twoControllersCanShareOneTarget() {
        val second = HoverInteraction.Enter()
        tracker.accept(hover)
        tracker.accept(second)
        tracker.accept(HoverInteraction.Exit(hover))
        assertTrue(tracker.hovered)
        // A duplicate exit must not poison the next hover.
        repeat(3) { tracker.accept(HoverInteraction.Exit(second)) }
        assertFalse(tracker.hovered)
        tracker.accept(HoverInteraction.Enter())
        assertTrue(tracker.hovered)
    }

    @Test fun systemGlowSuppressesOnlyTheCustomHover() {
        for (palette in listOf(BiliSpatialPalettes.CloudLight, BiliSpatialPalettes.ObsidianDark)) {
            val flat = biliIndication(palette, BiliTokens.CardRadius, systemHover = false)
            val spatial = biliIndication(palette, BiliTokens.CardRadius, systemHover = true)
            assertTrue(flat.drawHover)
            assertEquals(flat.copy(drawHover = false), spatial)
            assertEquals(1f, flat.focus.alpha, 0f)
        }
    }
}
