package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.model.MainNavTab
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val DEFAULT_LANDSCAPE = "zh-rCN-w698dp-h393dp-land-220dpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V18VisualTest : VisualWindowTest() {
    private val themes = listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)
    private val history = data.cards.take(3).map { card ->
        LocalHistoryEntry(card.bvid, card.title, card.coverUrl, card.authorName, card.durationSec,
            120_000L, System.currentTimeMillis())
    }

    private val historyActions = object : BiliSpaceActions by data {
        override fun deleteLocalHistory(bvid: String) {
            data.browse = data.browse.copy(localHistory = data.browse.localHistory.filterNot { it.bvid == bvid })
        }
    }

    private fun shot(scene: String, mode: UiAppearanceMode, verify: (Bitmap) -> Unit = {}) {
        capture("v18_${view.width}x${view.height}_${mode.name.lowercase()}_$scene", view.height, view.width, verify)
    }

    private fun back() {
        val activity = view.context as ComponentActivity
        assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            activity.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        }
        settle(64)
        assertFalse(activity.isFinishing)
    }

    @Test fun backDismissesConfirmationBeforeClearingFilterAndFocus() {
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, localHistory = history)
        browse {
            val query = history[1].authorName
            tap(field().boundsInRoot.center)
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(query)))
            settle()
            assertTrue(texts(history.first().title).isEmpty())
            tap("清空本机历史")
            text("清空本机历史？")
            back()
            assertTrue(texts("清空本机历史？").isEmpty())
            assertEquals(query, field().config[SemanticsProperties.EditableText].text)
            assertEquals(history, data.browse.localHistory)
            tap(field().boundsInRoot.center)
            assertTrue(field().config[SemanticsProperties.Focused])
            back()
            assertEquals("", field().config[SemanticsProperties.EditableText].text)
            assertFalse(field().config[SemanticsProperties.Focused])
            text(history.first().title)
            assertEquals(MainNavTab.LIBRARY, data.browse.activeTab)
            assertFalse((view.context as ComponentActivity).onBackPressedDispatcher.hasEnabledCallbacks())
        }
    }

    @Test fun deletionWithoutRestoreHookOnlyShowsFeedback() {
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, localHistory = history)
        window({ BiliSpatialTheme(UiAppearanceMode.LIGHT) { LocalHistorySection(data.browse, historyActions) } }) {
            tap(icon("删除本机记录").boundsInRoot.center)
            val notice = "已删除《${history.first().title}》"
            text(notice)
            assertTrue(texts("撤回").isEmpty())
            tap("清空本机历史")
            assertTrue(texts(notice).isEmpty())
            back()
            assertTrue(texts(notice).isEmpty())
        }
    }

    @Test fun mainBrowseLibraryWiresRestoreLocalHistory() {
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, localHistory = history)
        val restored = mutableListOf<LocalHistoryEntry>()
        val actions = object : BiliSpaceActions by historyActions {
            override fun restoreLocalHistory(entry: LocalHistoryEntry) {
                restored += entry
                data.browse = data.browse.copy(localHistory = listOf(entry) + data.browse.localHistory)
            }
        }
        window({ MainBrowseWindow(data.browse, actions) }) {
            tap(icon("删除本机记录").boundsInRoot.center)
            val notice = "已删除《${history.first().title}》"
            text(notice)
            tap("撤回")
            assertEquals(listOf(history.first()), restored)
            assertTrue(texts(notice).isEmpty())
            assertEquals(history.size, data.browse.localHistory.size)
        }
    }

    @Test @Config(qualifiers = DEFAULT_LANDSCAPE)
    fun immediateDeleteUndoAndExpiry() {
        var mode by mutableStateOf(themes.first())
        val restored = mutableListOf<LocalHistoryEntry>()
        window({
            BiliSpatialTheme(mode) {
                LocalHistorySection(data.browse, historyActions, Modifier.background(LocalBiliPalette.current.windowTint)
                    .padding(12.dp), onRestoreEntry = {
                        restored += it
                        data.browse = data.browse.copy(localHistory = listOf(it) + data.browse.localHistory)
                    })
            }
        }) {
            fun delete() = tap(icon("删除本机记录").boundsInRoot.center)
            for (theme in themes) {
                mode = theme
                data.browse = data.browse.copy(localHistory = history.take(2))
                settle()
                delete()
                assertEquals(listOf(history[1]), data.browse.localHistory)
                text("已删除《${history.first().title}》")
                assertTrue(text("撤回").boundsInRoot.top > view.height * .75f)
                shot("undo", theme)
                tap("撤回")
                assertEquals(history.take(2), data.browse.localHistory)
                assertTrue(texts("撤回").isEmpty())
            }
            assertEquals(listOf(history.first(), history.first()), restored)
            data.browse = data.browse.copy(localHistory = history)
            settle()
            delete()
            advanceUptime(2_000)
            delete()
            advanceUptime(2_000)
            text("已删除《${history[1].title}》")
            advanceUptime(2_600)
            assertTrue(texts("撤回").isEmpty())
            delete()
            text("暂无本机历史")
            tap("撤回")
            assertEquals(history.takeLast(1), data.browse.localHistory)
            data.browse = data.browse.copy(localHistory = history)
            settle()
            delete()
            tap("清空本机历史")
            back()
            assertTrue(texts("撤回").isEmpty())
        }
    }

    private fun fullyVisible(label: String) {
        val node = text(label)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1))
        repeat(layout.lineCount) {
            assertFalse(label, layout.isLineEllipsized(it))
            assertTrue(label, layout.getLineRight(it) - layout.getLineLeft(it) <= node.boundsInRoot.width + 1)
        }
        assertTrue(label, node.boundsInRoot.height >= layout.size.height - 1)
        assertTrue(label, node.boundsInRoot.width >= layout.size.width - 1)
    }

    @Test @Config(qualifiers = DEFAULT_LANDSCAPE)
    fun defaultLandscape() {
        data.browse = data.browse.copy(localHistory = history)
        browse {
            assertEquals(220, view.resources.displayMetrics.densityDpi)
            for (mode in themes) {
                data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
                for (tab in listOf(MainNavTab.RECOMMEND, MainNavTab.POPULAR, MainNavTab.SEARCH, MainNavTab.LIBRARY)) {
                    data.selectMainTab(tab)
                    if (tab == MainNavTab.SEARCH) data.submitSearch("山海")
                    settle()
                    shot(tab.name.lowercase(), mode)
                    if (tab == MainNavTab.LIBRARY) {
                        fullyVisible(history.first().title)
                        icon("删除本机记录")
                    } else {
                        val covers = nodes.filter { node -> data.cards.any { node.describes(it.title) } }
                            .map { it.boundsInRoot }.filterNot { it.isEmpty }
                        assertEquals(2, covers.count { it.top == covers.first().top })
                        val cards = if (tab == MainNavTab.POPULAR) data.cards.reversed() else data.cards
                        for (card in cards.take(2)) {
                            fullyVisible(card.title)
                            fullyVisible(card.authorName)
                        }
                    }
                }
            }
        }
    }

    private fun checkContrast(bitmap: Bitmap, label: String) {
        val bounds = text(label).boundsInRoot
        // Sample solid strokes and the adjacent background inside the same surface.
        val paper = Color(bitmap.getPixel(bounds.left.toInt() - 2, bounds.center.y.toInt())).luminance()
        val ratios = mutableListOf<Float>()
        for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
            for (x in bounds.left.toInt() until bounds.right.toInt()) {
                val ink = Color(bitmap.getPixel(x, y)).luminance()
                ratios += (maxOf(ink, paper) + .05f) / (minOf(ink, paper) + .05f)
            }
        }
        val contrast = ratios.sortedDescending()[19]
        println("$label contrast=$contrast")
        assertTrue("$label contrast=$contrast", contrast >= 4.5f)
    }

    @Test fun narrowErrorCard() = errorCard()

    @Test @Config(qualifiers = DEFAULT_LANDSCAPE)
    fun shortErrorCard() = errorCard()

    private fun errorCard() {
        val message = "视频解码失败，请重试或切换到较低清晰度"
        data.player = data.player.copy(isPlaying = false, error = message, danmakuList = emptyList(), selectedQn = 116)
        var mode by mutableStateOf(themes.first())
        var retries = 0
        var defaultRetries = 0
        val qualities = mutableListOf<Int>()
        val actions = object : BiliSpaceActions by data {
            override fun retryPlayback() { defaultRetries++ }
            override fun selectQuality(qn: Int) { qualities += qn }
        }
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = {},
                v2 = data.cinema.copy(appearanceMode = mode, hostMode = UiPlayerHostMode.EMBEDDED, subtitleEnabled = false),
                onRetry = if (mode == UiAppearanceMode.LIGHT) ({ retries++ }) else null)
        }) {
            for (theme in themes) {
                mode = theme
                settle()
                shot("error", mode) { bitmap ->
                    for (label in listOf("播放出错了", message, "切换清晰度")) {
                        checkContrast(bitmap, label)
                    }
                }
                listOf("播放出错了", message, "重试", "切换清晰度").forEach(::fullyVisible)
                tap("重试")
                assertEquals(1, retries)
                assertEquals(if (mode == UiAppearanceMode.LIGHT) 0 else 1, defaultRetries)
                tap("切换清晰度")
                text("清晰度")
                text("大会员画质需登录")
                assertTrue(texts("重试").isEmpty())
                shot("quality", mode)
                if (mode == UiAppearanceMode.LIGHT) {
                    back()
                } else {
                    val panel = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                    assertTrue(panel.config[SemanticsActions.ScrollBy].action!!(0f, 1200f))
                    settle(900)
                    shot("quality_low", mode)
                    tap("720P")
                    assertEquals(listOf(64), qualities)
                }
                text("重试")
            }
        }
    }
}
