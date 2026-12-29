package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.cinema.CINEMA_CONTROLS_BAR_HEIGHT_DP
import dev.lethewind.bilispace.cinema.CINEMA_CONTROLS_CLEARANCE_M
import dev.lethewind.bilispace.cinema.CINEMA_CONTROLS_PANEL_HEIGHT_DP
import dev.lethewind.bilispace.cinema.CINEMA_CONTROLS_PANEL_WIDTH_DP
import dev.lethewind.bilispace.cinema.CINEMA_PANEL_METERS_PER_DP
import dev.lethewind.bilispace.cinema.CINEMA_SETTINGS_DROP_M
import dev.lethewind.bilispace.cinema.CinemaControls
import dev.lethewind.bilispace.cinema.CinemaWakeSources
import dev.lethewind.bilispace.cinema.cinemaControlsPinned
import dev.lethewind.bilispace.cinema.curvedDanmakuWanted
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The stage controls deck: folding, waking, trays, and review screenshots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaControlsDeckTest : VisualWindowTest() {
    private val wake = mutableIntStateOf(0)
    private val outside = mutableIntStateOf(0)
    private val sources = CinemaWakeSources()

    private fun deck(mode: UiAppearanceMode = UiAppearanceMode.DARK, verify: () -> Unit) = window({
        BiliSpatialTheme(mode) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CinemaControls(data.player, cinemaControlsPinned(false, true, sources.canWake),
                    data, wake, alwaysShow = false, outsideTaps = outside)
            }
        }
    }, verify)

    @Test fun danmakuGroupTogglesTheCurveAndStylesThroughStoredSettings() {
        sources.screen = true
        val curved = mutableStateOf(true)
        val actions = object : BiliSpaceActions by data {
            override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) {
                data.player = data.player.copy(danmakuSettings = transform(data.player.danmakuSettings))
            }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CinemaControls(data.player, cinemaControlsPinned(false, true, sources.canWake),
                        actions, wake, alwaysShow = false, curved = curved.value, onCurveChange = { curved.value = it })
                }
            }
        }) {
            assertTrue("Stays off the bar", texts("曲面弹幕").isEmpty())
            tap("影院设置")
            tap("曲面弹幕")
            assertTrue(!data.player.danmakuSettings.curved)
            assertTrue("Only the lines change", curved.value && data.player.danmakuSettings.enabled)
            assertTrue(!curvedDanmakuWanted(true, data.player.danmakuSettings))
            tap("曲面弹幕")
            assertTrue(curvedDanmakuWanted(true, data.player.danmakuSettings))
            assertTrue(!curvedDanmakuWanted(false, data.player.danmakuSettings))
            tap(icon("弹幕字号 大字").boundsInRoot.center)
            assertEquals(1.25f, data.player.danmakuSettings.fontScale, 0f)
            tap(icon("弹幕不透明度 55%").boundsInRoot.center)
            assertEquals(0.55f, data.player.danmakuSettings.opacity, 0f)
            // Nothing to follow on a flat screen.
            tap("切回平面")
            assertTrue(texts("曲面弹幕").isEmpty())
            icon("弹幕字号 小字")
        }
    }

    private val folded get() = texts("退出影院").isEmpty()

    @Test fun lateRayTargetsReleaseTheFirstFramePin() = deck {
        settle(6_000)
        assertTrue("Nothing could wake the bar yet", !folded)
        // The scene finishes building. No player state changes.
        sources.screen = true
        settle(3_500)
        assertTrue(!folded)
        settle(1_000)
        assertTrue("Folds four seconds after a target appears", folded)
    }

    @Test fun collapseFoldsAtOnceAndEmptySpaceWakes() {
        sources.background = true
        // Paused and pinned bars never fold by themselves, but the button still works.
        for (playing in listOf(true, false)) {
            data.player = data.player.copy(isPlaying = playing)
            deck {
                val empty = Offset(view.width / 2f, view.height / 2f - 100f)
                tap("收起")
                assertTrue(folded)
                settle(6_000)
                assertTrue("Stays folded", folded)
                tap(empty)
                assertTrue(!folded)
            }
        }
    }

    @Test fun trayHoldsTheDeckAndOutsideTapsCloseIt() {
        sources.screen = true
        deck {
            tap("影院设置")
            settle(10_000)
            text("常驻播控")
            // A tap on the glass of the tray is not an outside tap.
            tap("画面立体")
            text("常驻播控")
            tap(Offset(140f, view.height / 2f))
            assertTrue(texts("常驻播控").isEmpty())
            tap("影院设置")
            // A tap on the film or the room arrives from the scene.
            outside.intValue++
            settle()
            assertTrue(texts("常驻播控").isEmpty())
            assertTrue(!folded)
        }
    }

    @Test fun restingRayLetsTheBarFold() {
        sources.screen = true
        deck {
            val bar = icon("播放进度条").boundsInRoot.center
            hover(MotionEvent.ACTION_HOVER_ENTER, bar)
            var jitter = 1f
            repeat(20) {
                jitter = -jitter
                hover(MotionEvent.ACTION_HOVER_MOVE, bar + Offset(jitter, 0f))
                settle(500)
            }
            assertTrue("A trembling ray must not hold the bar forever", folded)
        }
    }

    @Test fun deckKeepsOneRowInsideTheBarAtTheFixedPanelSize() = deck {
        val density = view.resources.displayMetrics.density
        val keys = listOf("暂停", "弹幕开", "影院设置", "收起", "退出影院").map { text(it).boundsInRoot }
        val bar = icon("播放进度条").boundsInRoot
        keys.forEach { key ->
            assertEquals(keys.first().center.y, key.center.y, 2f)
            assertTrue(key.left >= 0f && key.right <= view.width)
            assertTrue(key.top >= bar.bottom)
        }
        assertTrue((keys.first().bottom - bar.top) / density <= CINEMA_CONTROLS_BAR_HEIGHT_DP)
    }

    /**
     * Review shots. The picture ends where the film's lower edge falls on the panel plane: the bar top
     * less the clearance. A burnt-in caption marks the film's last lines.
     */
    private fun shots(mode: UiAppearanceMode) {
        sources.screen = true
        val frame = landscape(0, 1280, 640).asImageBitmap()
        val gap = CINEMA_CONTROLS_CLEARANCE_M / CINEMA_PANEL_METERS_PER_DP
        val filmBottom = CINEMA_CONTROLS_PANEL_HEIGHT_DP - CINEMA_CONTROLS_BAR_HEIGHT_DP - gap
        val showCue = mutableStateOf(true)
        val expanded = mutableStateOf(false)
        val settingsDrop = (CINEMA_SETTINGS_DROP_M / CINEMA_PANEL_METERS_PER_DP).dp
        data.player = data.player.copy(subtitlesEnabled = true, subtitleText = "当第一缕阳光越过山脊，云海开始流动。")
        window({
            BiliSpatialTheme(mode) {
                val room = if (mode == UiAppearanceMode.DARK) Color(0xFF07080C) else Color(0xFFB9C0CC)
                Box(Modifier.fillMaxSize().background(room), contentAlignment = Alignment.Center) {
                    Box(Modifier.requiredSize(CINEMA_CONTROLS_PANEL_WIDTH_DP.dp, CINEMA_CONTROLS_PANEL_HEIGHT_DP.dp)) {
                        Box(Modifier.fillMaxWidth().height(filmBottom.dp)) {
                            Image(frame, "film", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Text("▲ 片内硬字幕位置（画面最底部）", Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
                                color = Color.White, style = BiliType.subtitle())
                        }
                        // Model the spatial panel translation against the fixed film in this front view.
                        Box(Modifier.offset { IntOffset(0, if (expanded.value) settingsDrop.roundToPx() else 0) }) {
                            CinemaControls(if (showCue.value) data.player else data.player.copy(subtitlesEnabled = false),
                                cinemaControlsPinned(false, true, sources.canWake), data, wake,
                                alwaysShow = false, curved = true, onCurveChange = {}, onRecenter = { true },
                                onSettingsExpanded = { expanded.value = it })
                        }
                    }
                }
            }
        }) {
            val name = "cinema_deck_${mode.name.lowercase()}"
            showCue.value = false
            settle()
            val film = icon("film").boundsInRoot
            fun subtitleBand(bitmap: Bitmap): IntArray {
                val width = film.width.toInt()
                val height = (40 * view.resources.displayMetrics.density).toInt()
                return IntArray(width * height).also {
                    bitmap.getPixels(it, 0, width, film.left.toInt(), film.bottom.toInt() - height, width, height)
                }
            }
            val bar = icon("播放进度条").boundsInRoot
            lateinit var baseline: IntArray
            capture("${name}_main") { baseline = subtitleBand(it) }
            tap("影院设置")
            assertTrue(expanded.value)
            capture("${name}_settings") { assertArrayEquals(baseline, subtitleBand(it)) }
            val scroll = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) }
            assertTrue("All settings must fit at normal font size: ${scroll.map { it.maxValue() }}",
                scroll.all { it.maxValue() == 0f })
            tap("影院设置")
            assertTrue(!expanded.value)
            assertEquals(bar, icon("播放进度条").boundsInRoot)
            tap("1080P")
            capture("${name}_quality")
            tap("1080P")
            showCue.value = true
            settle()
            capture("${name}_subtitle")
            tap("收起")
            capture("${name}_folded_subtitle")
        }
    }

    @Test fun darkShots() = shots(UiAppearanceMode.DARK)

    @Test fun lightShots() = shots(UiAppearanceMode.LIGHT)

    @Test fun adjustingShot() {
        sources.screen = true
        deck {
            tap("影院设置")
            tap("调整幕布")
            settle(6_000)
            text("完成调整")
            capture("cinema_deck_adjusting")
        }
    }
}
