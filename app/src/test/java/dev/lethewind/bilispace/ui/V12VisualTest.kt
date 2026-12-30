package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V12VisualTest : VisualWindowTest() {

    private fun snapshot(name: String, check: (Bitmap) -> Unit = {}) =
        capture("v12_$name", height = 800, width = 1280, check = check)

    private fun search(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    private fun timeline() {
        val lines = listOf("云海来了，快看左边！", "这片云海像瀑布", "云海上的第一缕光", "云海翻涌的瞬间", "好想去看云海", "云海太美了")
        val items = List(36) { i ->
            DanmakuItem(i.toLong(), 138_000L + i * 6_000L, DanmakuMode.SCROLL, 24, 0xffffff,
                lines.getOrNull(i) ?: if (i == 19) "云海漫过山脊了！" else "云海记录 · $i", isSelf = i == 2)
        }
        data.player = data.player.copy(
            companionOpen = true, chapters = chapters,
            danmakuSettings = data.player.danmakuSettings.copy(blockKeywords = listOf("剧透")),
            danmakuList = items.reversed() + items.first().copy(id = 40, text = "云海剧透") +
                items.first().copy(id = 41, text = "山巅"),
        )
    }

    private val actions = object : BiliSpaceActions by data {
        override fun toggleCompanion(tab: CompanionTab?) {
            data.player = data.player.copy(companionTab = requireNotNull(tab))
        }
    }

    @Test fun embeddedDanmakuWithoutSubscribingOrRecomposingOnTicks() {
        timeline()
        val clock = MutableStateFlow(251_000L)
        var outer = 0
        var surface = 0
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                SideEffect { outer++ }
                PlayerCinemaWindow(
                    data.player, actions,
                    v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, alwaysShowControls = true),
                    videoSurface = { SideEffect { surface++ } },
                )
            }
        }) {
            val subscriptions = clock.subscriptionCount.value
            assertTrue(subscriptions > 0)
            useCompanion()
            tap("弹幕")
            text("搜索弹幕找名场面…")
            assertEquals(subscriptions, clock.subscriptionCount.value)
            search("云海")
            text("共 36 条")
            val before = outer to surface
            repeat(20) {
                clock.value += 60L
                settle(64)
            }
            assertEquals(before, outer to surface)
            assertEquals(subscriptions, clock.subscriptionCount.value)
            usePlayer()
            text("04:12")
            println("20 × 60 ms: outer/surface $before -> ${outer to surface}, subscriptions $subscriptions -> ${clock.subscriptionCount.value}")
        }
    }

    @Test fun duplicateIdsAndTimesSurviveRenderingFilteringAndSeeking() {
        val first = DanmakuItem(0, 5_000L, DanmakuMode.SCROLL, 24, 0xffffff, "开场")
        val repeated = first.copy(id = 7, timeMs = 20_000L, text = "云海翻涌")
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.DANMAKU,
            danmakuList = listOf(repeated, first, first.copy(text = "云海初现"), repeated))
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                videoSurface = {})
        }) {
            useCompanion()
            text("共 4 条")
            assertEquals(2, texts("云海翻涌").size)
            search("云海")
            text("共 3 条")
            assertTrue(texts("开场").isEmpty())
            assertEquals(2, texts("云海翻涌").size)
            tap("云海翻涌")
            assertEquals(20_000L, data.player.positionMs)
            tap("×")
            text("共 4 条")
            tap("开场")
            assertEquals(5_000L, data.player.positionMs)
        }
    }

    @Test fun embeddedSearchLocatesAndSeeksThenResetsOnVideoChange() {
        timeline()
        val frame = landscape(0, 900, 800).asImageBitmap()
        data.player = data.player.copy(positionMs = 252_200L)
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                videoSurface = { Image(frame, "video", it, contentScale = ContentScale.Crop) })
        }) {
            useCompanion()
            tap("弹幕")
            text("共 37 条")
            text("搜索弹幕找名场面…")
            search("云海")
            text("共 36 条")
            text("我")
            assertTrue(text("02:18").boundsInRoot.top < text("云海上的第一缕光").boundsInRoot.top)
            assertTrue(texts("云海剧透").isEmpty() && texts("山巅").isEmpty())
            usePlayer()
            assertTrue(icon("播放进度条").boundsInRoot.width > 200f)
            useCompanion()
            snapshot("danmaku_list_search")
            tap("定位当前")
            settle(800)
            tap("云海漫过山脊了！")
            assertEquals(252_000L, data.player.positionMs)
            tap("×")
            text("共 37 条")
            tap("02:18")
            assertEquals(138_000L, data.player.positionMs)
            search("云海")
            data.player = data.player.copy(detail = data.player.detail!!.copy(bvid = "other"))
            settle()
            text("搜索弹幕找名场面…")
        }
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test fun standaloneDrawerReadsClockExactlyOnceOnLocateAndSupportsFallback() {
        timeline()
        val live = MutableStateFlow(252_000L)
        var reads = 0
        val clock = object : StateFlow<Long> by live {
            override val value: Long get() {
                reads++
                return live.value
            }
        }
        window({
            BiliSpatialTheme {
                CompositionLocalProvider(LocalPlaybackPositionMs provides clock.takeIf { data.player.currentPartIndex == 0 }) {
                    Box { CompanionPanel(data.player, actions, UiV2Callbacks()) }
                }
            }
        }) {
            tap("弹幕列表")
            search("云海")
            text("共 36 条")
            assertEquals(0, live.subscriptionCount.value)
            assertEquals(0, reads)
            tap("定位当前")
            live.value = 300_000L
            settle(800)
            assertEquals(1, reads)
            assertEquals(0, live.subscriptionCount.value)
            println("Drawer locate: $reads clock read, ${live.subscriptionCount.value} subscriptions")
            tap("云海漫过山脊了！")
            assertEquals(252_000L, data.player.positionMs)
            data.player = data.player.copy(currentPartIndex = 1, positionMs = 299_500L)
            settle()
            text("搜索弹幕找名场面…")
            tap("定位当前")
            settle(800)
            tap("云海记录 · 27")
            assertEquals(300_000L, data.player.positionMs)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h900dp-land-mdpi")
    fun wideChapterButtonsKeepSeekMidpointCentered() {
        data.player = data.player.copy(chapters = chapters)
        window({ PlayerCinemaWindow(data.player, data, v2 = data.cinema, videoSurface = {}) }) {
            val rail = icon("播放进度条").boundsInRoot
            assertTrue(texts("上一章").isEmpty() && texts("下一章").isEmpty())
            assertEquals(view.width / 2f, rail.center.x, 1f)
            tap(rail.center)
            assertEquals(data.player.durationMs / 2.0, data.player.positionMs.toDouble(), 500.0)
            tap(icon("更多功能").boundsInRoot.center)
            text("上一章")
            text("下一章")
        }
    }

    @Test fun mirrorFlipsOnlyVideoAndChapterButtonsDispatchBothDirections() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val jumps = mutableListOf<Int>()
        val controls = object : BiliSpaceActions by data {
            override fun toggleMirror() { data.player = data.player.copy(isMirrored = !data.player.isMirrored) }
            override fun jumpChapter(delta: Int) { jumps += delta }
        }
        window({
            PlayerCinemaWindow(data.player, controls, v2 = data.cinema, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            val rail = icon("播放进度条").boundsInRoot
            tap(icon("更多功能").boundsInRoot.center)
            assertTrue(texts("上一章").isEmpty() && texts("下一章").isEmpty())
            data.player = data.player.copy(chapters = chapters)
            settle()
            assertEquals(rail, icon("播放进度条").boundsInRoot)
            assertEquals(180L, SpatialTooltipDefaults.DelayMillis)
            for (label in listOf("上一章", "下一章", "镜像")) {
                if (label == "镜像") tap("画面与工具")
                val point = text(label).boundsInRoot.center
                hover(MotionEvent.ACTION_HOVER_ENTER, point)
                assertEquals(1, tooltipWindows().size)
                hover(MotionEvent.ACTION_HOVER_EXIT, point)
                tap(point)
            }
            assertEquals(listOf(-1, 1), jumps)
            val mirror = text("镜像").boundsInRoot.center
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true && it.boundsInRoot.contains(mirror) })
            tap(icon("关闭更多功能").boundsInRoot.center)
            text(data.cinema.subtitleText)
            snapshot("player_mirror_chapters") {
                // The sun in the source frame is on the left.
                assertEquals(0xfffff1c9.toInt(), it.getPixel(960, 312))
                assertTrue(it.getPixel(320, 312) != it.getPixel(960, 312))
            }
        }
    }

    @Test fun upNextBadgeOnlyForWatchLaterQueue() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        data.player = data.player.copy(upNextVideo = data.cards[1], upNextCountdownSec = 5,
            positionMs = 600_000L, bufferedMs = 600_000L, danmakuList = emptyList())
        window({
            PlayerCinemaWindow(data.player, data, v2 = data.cinema.copy(subtitleText = ""), videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            text("5 秒后即将播放")
            assertTrue(texts("稍后再看连播").isEmpty())
            data.player = data.player.copy(watchLaterQueueActive = true, upNextFromWatchLater = false)
            settle()
            text("5 秒后即将播放")
            assertTrue(texts("稍后再看连播").isEmpty())
            snapshot("upnext_nonqueue_candidate")
            data.player = data.player.copy(upNextFromWatchLater = true)
            settle()
            assertTrue(text("稍后再看连播").boundsInRoot.right < text("5 秒后即将播放").boundsInRoot.left)
            snapshot("upnext_watchlater_queue")
            data.player = data.player.copy(upNextVideo = null)
            settle()
            assertTrue(texts("稍后再看连播").isEmpty())
        }
    }
}
