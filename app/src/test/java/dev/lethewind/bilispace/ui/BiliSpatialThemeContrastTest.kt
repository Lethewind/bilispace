package dev.lethewind.bilispace.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliSpatialThemeContrastTest {
    private val dark = BiliSpatialPalettes.ObsidianDark

    @Test fun darkPrimaryButtonMeetsNormalTextContrast() {
        // Search and follow use the default pink, login passes the same accent explicitly.
        val fill = dark.buttonFill(dark.pink)
        assertEquals(dark.picoColorScheme.fillPrimary, fill)
        // Smoked glass primary buttons are white with ink content. Brand pink never fills a button here.
        assertTrue(dark.onAccent.luminance() < 0.02f && fill.luminance() > 0.8f)
        assertTextContrast(dark.onKey, dark.keyFill)
        assertTextContrast(dark.onAccent, fill)
    }

    @Test fun darkAccentsStayReadableOnCinemaCards() {
        val backdrop = dark.theaterBackdrop.compositeOver(Color.White)
        val card = dark.cardSurface.compositeOver(backdrop)
        assertTextContrast(dark.pink, card)
        assertTextContrast(dark.pinkInk, dark.pinkSoft.compositeOver(card))
    }

    /** The companion panel is a window of its own: nothing but the room is behind it. */
    @Test fun standalonePanelsStayReadableOverAnyRoom() {
        for (palette in listOf(BiliSpatialPalettes.CloudLight, dark)) for (room in listOf(Color.Black, Color.White)) {
            val panel = palette.floatingGlass.compositeOver(room)
            for (plate in listOf(palette.controlFill, palette.selectFill)) {
                assertTextContrast(palette.primaryInk, plate.compositeOver(panel))
            }
            assertTextContrast(palette.secondaryInk, palette.controlFill.compositeOver(panel))
        }
    }

    @Test fun otherFillsKeepTheirOriginalColors() {
        val light = BiliSpatialPalettes.CloudLight
        assertEquals(light.blue, light.buttonFill(light.blue))
        assertEquals(dark.blue, dark.buttonFill(dark.blue))
        assertEquals(dark.controlFill, dark.buttonFill(dark.controlFill))
    }

    @Test fun levelBadgesStayReadableInBothThemes() {
        for (palette in listOf(BiliSpatialPalettes.CloudLight, dark)) {
            for (level in 0..7) {
                val (container, ink) = palette.levelBadge(level)
                // An opaque container keeps the ratio independent of the glass and the room behind it.
                assertTextContrast(ink, container)
                // The ink must also hold up against the card itself, not only against its own pill.
                assertTextContrast(ink, palette.cardSurface.copy(alpha = 1f))
            }
            val looks = (1..6).map { palette.levelBadge(it) }
            assertEquals("Levels must stay distinguishable", looks.size, looks.toSet().size)
        }
    }

    @Test fun lightKeepsTheBrandPinkAsAPointAccentOnly() {
        val light = BiliSpatialPalettes.CloudLight
        assertEquals(Color(0xFFFB7299), light.pink)
        // White on #FB7299 was only 2.7:1. Primary buttons are ink now, like the white ones on smoked glass.
        assertEquals(light.picoColorScheme.fillPrimary, light.buttonFill(light.pink))
        assertTextContrast(light.onAccent, light.buttonFill(light.pink))
    }

    @Test fun lightUncheckedSwitchTrackAndBorderHaveClearContrastWhileDarkStaysUnchanged() {
        val light = BiliSpatialPalettes.CloudLight
        val card = light.cardSurface.copy(alpha = 1f)
        // WCAG 2.1 SC 1.4.11 non-text UI component contrast >= 3.0:1 against both card and white thumb.
        assertUiContrast(light.switchUncheckedTrack, card)
        assertUiContrast(light.switchUncheckedTrack, Color.White)
        assertUiContrast(light.switchUncheckedBorder, card)

        // Dark mode keeps exact original PICO track fill and no extra border.
        assertEquals(dark.picoColorScheme.fillTertiary, dark.switchUncheckedTrack)
        assertEquals(Color.Transparent, dark.switchUncheckedBorder)
        assertEquals(Color(0xFFFB7299), dark.pink)
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        assertEquals(1f, a.alpha, 0f)
        assertEquals(1f, b.alpha, 0f)
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun assertTextContrast(ink: Color, fill: Color) {
        val ratio = contrastRatio(ink, fill)
        assertTrue("Expected at least 4.5:1 for $ink on $fill, got $ratio:1", ratio >= 4.5)
    }

    private fun assertUiContrast(fg: Color, bg: Color) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("Expected at least 3.0:1 for $fg on $bg, got $ratio:1", ratio >= 3.0)
    }
}
