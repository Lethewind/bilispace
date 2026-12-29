package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.SleepTimerOption
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V17VisualTest : VisualWindowTest() {
    @Test fun narrow() = verifyWindows(2, 1)

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-mdpi")
    fun shortWide() = verifyWindows(3, 1)

    @Test @Config(qualifiers = "zh-rCN-w1080dp-h820dp-land-mdpi")
    fun medium() = verifyWindows(3, 2)

    @Test @Config(qualifiers = "zh-rCN-w1360dp-h910dp-land-mdpi")
    fun large() = verifyWindows(4, 2)

    @Test @Config(qualifiers = "zh-rCN-w1600dp-h900dp-land-mdpi")
    fun wide() = verifyWindows(4, 3)

    private val activity get() = view.context as ComponentActivity
    private val dispatcher get() = activity.onBackPressedDispatcher

    private fun verifyWindows(columns: Int, historyColumns: Int) {
        val history = data.cards.mapIndexed { index, card ->
            LocalHistoryEntry(card.bvid, card.title, card.coverUrl, card.authorName, card.durationSec,
                (index + 2) * 90000L, System.currentTimeMillis() - index * 3600000L)
        }
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val actions = object : BiliSpaceActions by data {
            override fun closePlayer() = fail("Back reached the player")
            override fun clearLocalHistory() = fail("Back confirmed deletion")
        }
        data.player = data.player.copy(
            isPlaying = false, danmakuList = emptyList(), selectedQn = 116, playbackSpeed = 1.5f,
            isMirrored = true, isMuted = true, abLoopStartMs = 150000, abLoopEndMs = 200000,
            sleepTimerOption = SleepTimerOption.MIN_15, sleepTimerRemainingSec = 745,
        )
        var playing by mutableStateOf(false)
        window({
            if (playing) {
                PlayerCinemaWindow(data.player, actions, videoSurface = {
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                }, v2 = data.cinema.copy(appearanceMode = data.extra.settings.appearanceMode,
                    hostMode = UiPlayerHostMode.EMBEDDED, subtitleEnabled = false))
            } else {
                MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks)
            }
        }) {
            for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
                fun shot(scene: String, subtitle: String? = null) {
                    val name = "v17_${view.width}x${view.height}_${mode.name.lowercase()}_$scene"
                    capture(name, view.height, view.width) {
                        if (subtitle != null) checkSubtitle(it, subtitle, mode == UiAppearanceMode.LIGHT)
                    }
                }
                playing = false
                data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
                data.browse = data.browse.copy(activeTab = MainNavTab.RECOMMEND, localHistory = history)
                settle()
                checkGrid(columns)
                shot("home")
                data.selectMainTab(MainNavTab.POPULAR)
                settle()
                checkGrid(columns)
                // The categories replaced the subtitle. An unselected one is the faintest text on the bar.
                shot("popular", "知识")
                data.selectMainTab(MainNavTab.SEARCH)
                data.submitSearch("山海")
                settle()
                checkGrid(columns)
                data.selectMainTab(MainNavTab.LIBRARY)
                settle()
                val delete = nodes.filter { it.describes("删除本机记录") }.map { it.boundsInRoot }.filterNot { it.isEmpty }
                assertEquals(historyColumns, delete.count { it.top == delete.first().top })
                shot("history", "本机观看历史 · 登录后解锁云端同步")
                repeat(2) {
                    tap(field().boundsInRoot.center)
                    assertTrue(field().config.getOrNull(SemanticsProperties.Focused) == true)
                    tap("清空本机历史")
                    text("清空本机历史？")
                    assertFalse(field().config.getOrNull(SemanticsProperties.Focused) == true)
                    backOnce()
                    assertTrue(texts("清空本机历史？").isEmpty())
                    assertEquals(history, data.browse.localHistory)
                }
                playing = true
                settle()
                assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.StateDescription) == "有已启用的功能" })
                shot("controls")
                checkPlayerBack { shot("more") }
            }
        }
    }

    private fun checkPlayerBack(snapshotMenu: () -> Unit) {
        // Exercise the click-to-recomposition interval, with no frame or delay in between.
        clickNow(icon("更多功能"))
        assertTrue(dispatcher.hasEnabledCallbacks())
        dispatcher.onBackPressed()
        settle(32)
        assertTrue(texts("更多功能").isEmpty())
        assertFalse(dispatcher.hasEnabledCallbacks())
        repeat(2) { round ->
            for ((button, title) in listOf(
                null to "更多功能", "扫码接力" to "手机接力 / 扫码分享",
                "手势指南" to "MR 手势与操作指南", "弹幕设置" to "弹幕设置",
            )) {
                clickNow(icon("更多功能"))
                settle(48)
                if (button != null) {
                    if (texts(button).isEmpty()) {
                        clickNow(text("画面与工具"))
                        settle(48)
                    }
                    clickNow(text(button))
                    settle(48)
                } else if (round == 0) {
                    listOf("画质 1080P60", "倍速 1.5x", "定时 15 分钟", "A-B 复读中", "水平镜像", "已静音")
                        .forEach { text(it) }
                    snapshotMenu()
                }
                text(title)
                backOnce()
                assertTrue("Still showing $title", texts(title).isEmpty())
                assertTrue(texts("更多功能").isEmpty())
                assertTrue(data.player.isOpen)
                assertEquals(180000L, data.player.positionMs)
            }
        }
    }

    @Test fun activeIndicatorTracksMuteAndSpeedIndependently() {
        val extra = data.cinema.copy(subtitleEnabled = false)
        data.player = data.player.copy(isPlaying = false, danmakuList = emptyList())
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = extra) }) {
            for ((muted, speed) in listOf(false to 1f, true to 1f, false to 1.25f, false to 1f)) {
                data.player = data.player.copy(isMuted = muted, playbackSpeed = speed)
                settle(48)
                val indicated = nodes.any {
                    it.config.getOrNull(SemanticsProperties.StateDescription) == "有已启用的功能"
                }
                assertEquals(muted || speed != 1f, indicated)
            }
        }
    }

    private fun clickNow(node: SemanticsNode) {
        val clickable = generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }
        assertTrue(clickable.config[SemanticsActions.OnClick].action!!())
    }

    private fun backOnce() {
        assertTrue(dispatcher.hasEnabledCallbacks())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            activity.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        }
        settle(32)
        assertFalse(activity.isFinishing)
        assertFalse(dispatcher.hasEnabledCallbacks())
    }

    private fun checkGrid(columns: Int) {
        val covers = nodes.filter { node -> data.cards.any { node.describes(it.title) } }
            .map { it.boundsInRoot }.filterNot { it.isEmpty }
        val first = covers.filter { it.top == covers.minOf { rect -> rect.top } }.sortedBy { it.left }
        assertEquals(columns, first.size)
        assertTrue(first.all { it.width >= 248 })
        assertTrue(first.zipWithNext().all { (left, right) -> right.left - left.right >= 16 })
    }

    private fun checkSubtitle(bitmap: Bitmap, label: String, light: Boolean) {
        val bounds = text(label).boundsInRoot
        val paper = Color(bitmap.getPixel(bounds.left.toInt() - 2, bounds.center.y.toInt())).luminance()
        // Use the solid interiors of strokes, excluding anti-aliased edge pixels.
        val samples = mutableListOf<Float>()
        for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
            for (x in bounds.left.toInt() until bounds.right.toInt()) {
                val ink = Color(bitmap.getPixel(x, y)).luminance()
                samples += if (light) (paper + .05f) / (ink + .05f) else (ink + .05f) / (paper + .05f)
            }
        }
        val ratio = samples.sortedDescending()[19]
        println("${view.width} $label light=$light contrast=$ratio")
        assertTrue("$label contrast $ratio", ratio >= 4.5f)
    }
}
