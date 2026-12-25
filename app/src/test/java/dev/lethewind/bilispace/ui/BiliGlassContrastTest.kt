package dev.lethewind.bilispace.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliGlassContrastTest {
    @Test fun cloudLightOnGlass() = checkGlass(BiliSpatialPalettes.CloudLight)

    @Test fun obsidianDarkOnGlass() = checkGlass(BiliSpatialPalettes.ObsidianDark)

    @Test fun cloudLightOnMeasuredWindow() {
        // Sampled from the device screenshot, already composited.
        checkInks(BiliSpatialPalettes.CloudLight, "measured #BFC0C4", Color(0xFFBFC0C4))
    }

    private fun checkGlass(palette: BiliSpatialPalette) {
        assertEquals(palette.tertiaryInk, palette.inkMuted)
        assertEquals(palette.primaryInk, palette.picoColorScheme.labelPrimary)
        assertEquals(palette.secondaryInk, palette.picoColorScheme.labelSecondary)
        assertEquals(palette.tertiaryInk, palette.picoColorScheme.labelTertiary)

        // Black and white bound the luminance of the scene behind each translucent layer.
        for ((scene, backdrop) in listOf("black" to Color.Black, "white" to Color.White)) {
            val window = palette.windowTint.compositeOver(backdrop)
            checkInks(palette, "windowTint over $scene", window)
            checkSurfaces(palette, scene, backdrop)
            checkSurfaces(palette, "windowTint over $scene", window)
        }
    }

    private fun checkSurfaces(palette: BiliSpatialPalette, base: String, background: Color) {
        val wash = palette.rimLight.glassWash()
        fun checkSurface(name: String, fill: Color) {
            val surface = fill.compositeOver(background)
            checkInks(palette, "$name over $base", surface)
            checkInks(palette, "highlight on $name over $base", wash.compositeOver(surface))
        }
        checkSurface("cardSurface", palette.cardSurface)
        checkSurface("floatingGlass", palette.floatingGlass)
    }

    private fun checkInks(palette: BiliSpatialPalette, surface: String, background: Color) {
        val theme = if (palette.isLight) "CloudLight" else "ObsidianDark"
        val bg = background.luminance()
        fun checkInk(name: String, ink: Color, minimum: Double = 4.5) {
            val fg = ink.compositeOver(background).luminance()
            val ratio = (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
            assertTrue("$theme $name on $surface ($background) was $ratio:1, expected >= $minimum:1", ratio >= minimum)
        }
        checkInk("primaryInk", palette.primaryInk, 7.0)
        checkInk("secondaryInk", palette.secondaryInk)
        checkInk("tertiaryInk", palette.tertiaryInk)
        checkInk("pinkInk", palette.pinkInk)
        checkInk("blueInk", palette.blueInk)
    }
}
