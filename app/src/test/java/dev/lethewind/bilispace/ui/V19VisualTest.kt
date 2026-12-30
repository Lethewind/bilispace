package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V19VisualTest : VisualWindowTest() {
    @Test fun undoRestoresInReverseDeletionOrderAndReturnsToFirstCard() {
        val original = data.cards.mapIndexed { i, card ->
            LocalHistoryEntry(card.bvid, "记录 $i", "", card.authorName, 120, 0, 100_000L - i)
        }
        data.browse = data.browse.copy(localHistory = original)
        val restored = mutableListOf<LocalHistoryEntry>()
        val actions = object : BiliSpaceActions by data {
            override fun deleteLocalHistory(bvid: String) {
                data.browse = data.browse.copy(localHistory = data.browse.localHistory.filterNot { it.bvid == bvid })
            }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                LocalHistorySection(data.browse, actions, onRestoreEntry = { restored += it })
            }
        }) {
            fun grid() = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            fun publishRestore() {
                // Publish on a later frame, as the host can deliver history after the click.
                val updated = (data.browse.localHistory + restored.last()).sortedByDescending { it.watchedAtMs }
                data.browse = data.browse.copy(localHistory = updated)
                settle()
            }
            val firstTop = text("记录 0").boundsInRoot.top
            repeat(2) { tap(icon("删除本机记录").boundsInRoot.center) }
            assertEquals(original.drop(2), data.browse.localHistory)
            text("已删除《记录 1》")
            text("撤回 (2)")
            assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!(4))
            settle()
            assertTrue(grid().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)

            tap("撤回 (2)")
            assertEquals(listOf(original[1]), restored)
            publishRestore()
            assertEquals(original.drop(1), data.browse.localHistory)
            assertEquals(firstTop, text("记录 1").boundsInRoot.top, 1f)
            text("已删除《记录 0》")
            tap("撤回")
            assertEquals(listOf(original[1], original[0]), restored)
            publishRestore()
            assertEquals(original, data.browse.localHistory)
            assertEquals(0f, grid().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0f)
            assertEquals(firstTop, text("记录 0").boundsInRoot.top, 1f)
            assertTrue(text("记录 1").boundsInRoot.top > firstTop)
            assertTrue(texts("撤回").isEmpty())

            // Popping one item starts a fresh 4.5s window for the remaining item.
            repeat(2) { tap(icon("删除本机记录").boundsInRoot.center) }
            advanceUptime(2_000)
            tap("撤回 (2)")
            publishRestore()
            advanceUptime(2_000)
            text("撤回")
            advanceUptime(2_600)
            assertTrue(texts("撤回").isEmpty())
            assertTrue(texts("已删除《记录 0》").isEmpty())
        }
    }

    private val embedded = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, subtitleEnabled = false)

    @Test fun defaultRetryStillWorksAfterDismissingQualityPanel() {
        var retries = 0
        val actions = object : BiliSpaceActions by data {
            override fun retryPlayback() { retries++ }
            override fun closePlayer() = fail("Back should only dismiss the quality panel")
        }
        data.player = data.player.copy(isPlaying = false, error = "加载失败", danmakuList = emptyList())
        window({ PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = embedded) }) {
            tap("重试")
            assertEquals(1, retries)
            val dispatcher = (view.context as ComponentActivity).onBackPressedDispatcher
            repeat(2) { index ->
                tap("切换清晰度")
                text("清晰度")
                assertTrue(texts("播放出错了").isEmpty())
                assertTrue(texts("重试").isEmpty())
                assertTrue(dispatcher.hasEnabledCallbacks())
                dispatcher.onBackPressed()
                settle()
                assertTrue(texts("清晰度").isEmpty())
                text("播放出错了")
                text("加载失败")
                tap("重试")
                assertEquals(index + 2, retries)
            }
        }
    }

    @Test fun narrowSplit() = checkSplit()

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-mdpi")
    fun shortSplit() = checkSplit(compact = false)

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
    fun regularSplit() = checkSplit(compact = false)

    private fun checkSplit(compact: Boolean = true) {
        data.player = data.player.copy(
            companionOpen = true, isPlaying = false, chapters = chapters, danmakuList = emptyList(),
            selectedQn = 116, detail = data.player.detail!!.copy(
                likeCount = 526000, coinCount = 438000, favoriteCount = 954000,
            ),
        )
        val clock = MutableStateFlow(data.player.positionMs)
        var compositions = 0
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                PlayerCinemaWindow(data.player, data, videoSurface = { SideEffect { compositions++ } }, v2 = embedded)
            }
        }) {
            useCompanion()
            val actions = listOf(
                "三连" to "一键三连", "52.6万" to "点赞", "43.8万" to "投币",
                "95.4万" to "收藏", "稍后" to "加入稍后再看", "收藏夹" to "选收藏夹",
            )
            actions.forEach { (caption, label) ->
                val layout = singleLine(caption)
                val box = text(caption).boundsInRoot
                val left = layout.getLineLeft(0)
                val right = layout.getLineRight(0)
                assertTrue("$caption touches edge: $left..$right / ${box.width}", left >= 1f && box.width - right >= 1f)
                // Wide transport bars also have a like button, below the captions.
                val detailIcon = nodes.single {
                    it.describes(label) && !it.boundsInRoot.isEmpty && it.boundsInRoot.bottom <= box.top
                }
                assertEquals(caption, detailIcon.boundsInRoot.center.x, box.left + (left + right) / 2, 1f)
            }
            capture("v19_details_${view.width}x${view.height}", view.height, view.width)
            usePlayer()
            tap(icon("更多功能").boundsInRoot.center)
            capture("v19_split_${view.width}x${view.height}", view.height, view.width)
            listOf("弹幕与互动", "发弹幕", "弹幕设置", "字幕", "点赞", "投币", "收藏", "稍后再看",
                "快捷操作", "上一章", "下一章").forEach { singleLine(it) }
            if (compact) listOf("后退 10 秒", "前进 10 秒").forEach { singleLine(it) }
            tap("画面与工具")
            capture("v19_split_tools_${view.width}x${view.height}", view.height, view.width)
            val expectedTools = listOf("播放与画面", "连播", "适应", "A-B", "镜像") +
                (if (BuildConfig.FLAVOR == "compat3d") emptyList() else listOf("3D · 2D")) +
                listOf(if (BuildConfig.FLAVOR == "compat3d") "环境调暗" else "影院调暗", "跳过片头", "跳过片尾", "跳过恰饭", "工具与帮助", "定时", "统计", "扫码接力", "手势指南")
            expectedTools.forEach { singleLine(it) }
            if (compact && BuildConfig.FLAVOR != "compat3d") singleLine("全屏影院")
            assertTrue(text("工具与帮助").boundsInRoot.top > text("跳过恰饭").boundsInRoot.bottom)
            val baseline = compositions
            repeat(4) {
                clock.value += 60L
                settle(64)
            }
            assertEquals(baseline, compositions)
        }
    }

    private fun singleLine(label: String): TextLayoutResult {
        val node = text(label)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        assertEquals(label, 1, layout.lineCount)
        assertFalse(label, layout.isLineEllipsized(0))
        assertEquals(label, label.length, layout.getLineEnd(0))
        assertTrue(label, node.boundsInRoot.height >= layout.size.height - 1)
        assertTrue(label, node.boundsInRoot.width >= layout.size.width - 1)
        return layout
    }
}
