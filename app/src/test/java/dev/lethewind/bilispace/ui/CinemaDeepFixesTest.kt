package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.cinema.CinemaDanmaku
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.state.ForegroundTracker
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end regression tests for BiliSpace cinema deep fixes across 3D Stage & 2D Cinema paths:
 * - ForegroundTracker multi-window/stage reference counting (B1)
 * - Controller B in 2D window exits active 3D Stage instead of closing player (B2)
 * - Paused DanmakuOverlay renders after viewport initializes / resizes (B7)
 * - CinemaDanmaku(active = false) and 2D PictureLayer(theaterStageActive = true) stop duplicate rendering (B7)
 * - Compat3d cinema button reflects theaterDimming active state (B8)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaDeepFixesTest : VisualWindowTest() {

    private fun countNonBlackPixels(): Int {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLACK)
        view.draw(Canvas(bitmap))
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        bitmap.recycle()
        return pixels.count { (it and 0x00FFFFFF) != 0 }
    }

    @Test fun foregroundTrackerHandlesMultiActivityAndStageTokensIdempotently() {
        val tracker = ForegroundTracker()
        val launch = Any()
        val stage = Any()
        val standalone = Any()

        assertFalse(tracker.isForeground)
        assertTrue(tracker.start(launch))
        assertFalse("Duplicate start must be idempotent", tracker.start(launch))
        assertFalse(tracker.start(stage))
        assertTrue(tracker.isForeground)

        // LaunchActivity stopping while 3D Stage is started must NOT background the app.
        assertFalse(tracker.stop(launch))
        assertTrue(tracker.isForeground)

        // Stopping an untracked token must never underflow or background.
        assertFalse(tracker.stop(standalone))
        assertTrue(tracker.isForeground)

        // Stopping the final token backgrounds the app exactly once.
        assertTrue(tracker.stop(stage))
        assertFalse(tracker.isForeground)
        assertFalse(tracker.stop(stage))
    }

    @Test fun controllerButtonBExitsActiveCinemaStageBeforeClosingPlayer() {
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun exitCinemaStage() { events += "exitStage" }
            override fun closePlayer() { events += "closePlayer" }
            override fun toggleCompanion(tab: dev.lethewind.bilispace.model.CompanionTab?) { events += "companion" }
        }
        data.player = data.player.copy(
            isOpen = true,
            isPlaying = false,
            companionOpen = true,
            theaterStageActive = true,
        )
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = actions,
                videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.STANDALONE, theaterStageActive = true),
            )
        }) {
            val activity = view.context as ComponentActivity
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B))
            settle()
            assertEquals(listOf("exitStage"), events)
        }
    }

    @Test fun pausedDanmakuRendersOnceViewportIsMeasuredAndPausesWhenInactive() {
        val clock = MutableStateFlow(10_000L)
        val items = listOf(
            DanmakuItem(1L, 9_900L, DanmakuMode.TOP, 36, 0xFFFFFF, "高能预警测试弹幕"),
            DanmakuItem(2L, 9_950L, DanmakuMode.BOTTOM, 36, 0xFB7299, "前方核能测试弹幕"),
        )
        val active = mutableStateOf(true)
        val player = data.player.copy(
            isPlaying = false,
            isBuffering = false,
            positionMs = 10_000L,
            danmakuList = items,
            danmakuSettings = DanmakuSettings(enabled = true, opacity = 1f, fontScale = 1.5f),
        )
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                Box(Modifier.size(800.dp, 400.dp).background(Color.Black)) {
                    CinemaDanmaku(
                        p = player,
                        width = 800.dp,
                        height = 400.dp,
                        active = active.value,
                    )
                }
            }
        }) {
            val pausedPixels = countNonBlackPixels()
            assertTrue("Paused CinemaDanmaku must render glyphs once viewport is measured, got $pausedPixels px", pausedPixels > 50)

            // Disabling active (e.g. while adjusting curved screen scale) unmounts danmaku cleanly.
            active.value = false
            settle()
            assertEquals(0, countNonBlackPixels())
        }
    }

    @Test fun twoDCinemaSkipsBackgroundDanmakuWhileThreeDStageIsActive() {
        val clock = MutableStateFlow(10_000L)
        val items = listOf(
            DanmakuItem(1L, 9_900L, DanmakuMode.TOP, 36, 0xFF00FF, "双渲染排查弹幕"),
        )
        val stageActive = mutableStateOf(false)
        data.player = data.player.copy(
            isPlaying = false,
            isBuffering = false,
            positionMs = 10_000L,
            danmakuList = items,
            danmakuSettings = DanmakuSettings(enabled = true, opacity = 1f, fontScale = 1.5f),
        )
        fun countMagentaPixels(): Int {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLACK)
            view.draw(Canvas(bitmap))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
            return pixels.count {
                val r = (it shr 16) and 0xFF
                val g = (it shr 8) and 0xFF
                val b = it and 0xFF
                r > 200 && g < 40 && b > 200
            }
        }
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                Box(Modifier.size(800.dp, 400.dp).background(Color.Black)) {
                    PlayerCinemaWindow(
                        state = data.player.copy(theaterStageActive = stageActive.value),
                        actions = data,
                        videoSurface = { Box(it.background(Color.Black)) },
                        v2 = data.cinema.copy(
                            hostMode = UiPlayerHostMode.STANDALONE,
                            theaterStageActive = stageActive.value,
                            subtitleEnabled = false,
                        ),
                    )
                }
            }
        }) {
            val twoDPixels = countMagentaPixels()
            assertTrue("2D cinema should render danmaku when Stage is inactive, got $twoDPixels px", twoDPixels > 50)

            stageActive.value = true
            settle()
            assertEquals("2D cinema must stop rendering duplicate danmaku while 3D Stage is active", 0, countMagentaPixels())
        }
    }

    @Test fun cinemaButtonReflectsDimmingInCompat3dAndStageInSpatial() {
        val player = data.player.copy(
            isPlaying = false,
            theaterDimming = true,
            theaterStageActive = false,
        )
        val extra = data.cinema.copy(
            hostMode = UiPlayerHostMode.EMBEDDED,
            theaterStageActive = false,
        )
        val compat = BuildConfig.FLAVOR == "compat3d"
        val action = if (compat) MoreMenuAction.Theater else MoreMenuAction.Stage
        val items = toolsMenu(player, extra, dev.lethewind.bilispace.model.AppSettings(), ControlLayout.Medium)
            .flatMap { it.items }
        val button = items.single { it.action == action }
        assertEquals(compat, button.active)
        assertEquals(if (compat) "环境调暗" else "全屏影院", button.label)
        assertEquals(if (compat) "退出环境调暗" else "全屏影院环境", button.tooltip)
        if (compat) assertTrue(items.none { it.action == MoreMenuAction.Stage })

        val stageActiveItem = toolsMenu(
            player.copy(theaterDimming = false, theaterStageActive = true),
            extra.copy(theaterStageActive = true),
            dev.lethewind.bilispace.model.AppSettings(),
            ControlLayout.Medium,
        ).flatMap { it.items }.single { it.action == action }
        assertEquals(!compat, stageActiveItem.active)
        assertEquals(if (compat) "调暗播放环境" else "全屏影院环境", stageActiveItem.tooltip)
    }
}
