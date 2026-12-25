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
        assertEquals(Color.White, dark.onAccent)
        assertTextContrast(dark.onAccent, fill)
    }

    @Test fun darkAccentsStayReadableOnCinemaCards() {
        val backdrop = dark.theaterBackdrop.compositeOver(Color.White)
        val card = dark.cardSurface.compositeOver(backdrop)
        assertTextContrast(dark.pink, card)
        assertTextContrast(dark.pinkInk, dark.pinkSoft.compositeOver(card))
    }

    @Test fun otherFillsKeepTheirOriginalColors() {
        val light = BiliSpatialPalettes.CloudLight
        assertEquals(light.pink, light.buttonFill(light.pink))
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

    @Test fun lightPrimaryButtonKeepsTheBrandPink() {
        val light = BiliSpatialPalettes.CloudLight
        assertEquals(Color(0xFFFB7299), light.pink)
        assertEquals(Color(0xFFFB7299), light.picoColorScheme.fillPrimary)
    }

    private fun assertTextContrast(ink: Color, fill: Color) {
        assertEquals(1f, ink.alpha, 0f)
        assertEquals(1f, fill.alpha, 0f)
        val a = ink.luminance()
        val b = fill.luminance()
        val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
        assertTrue("Expected at least 4.5:1 for $ink on $fill, got $ratio:1", ratio >= 4.5)
    }
}
