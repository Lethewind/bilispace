package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.MutableStateFlow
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
class V13VisualTest : VisualWindowTest() {
    private fun snapshot(name: String) = capture("v13_$name", height = 800, width = 1280)

    private fun assertTapTarget(label: String) {
        val center = text(label).boundsInRoot.center
        assertTrue("Small hit area for $label", nodes.any {
            val rect = it.boundsInRoot
            it.config.contains(SemanticsActions.OnClick) && rect.contains(center) &&
                rect.height >= 48f && rect.width >= 48f
        })
    }

    @Test fun introRestartIsExclusiveAndExpiresAfterSixSeconds() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val message = "已跳过片头 01:30"
        var restarts = 0
        val actions = object : BiliSpaceActions by data {
            override fun restartFromBeginning() { restarts++ }
        }
        data.player = data.player.copy(skippedIntroSec = 90, positionMs = 90_000L, resumedFromMs = 73_000L)
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            text("已从 01:13 继续播放")
            assertTrue(texts(message).isEmpty())
            data.player = data.player.copy(resumedFromMs = null)
            settle()
            assertTrue(texts("重头看").isEmpty())
            text(message)
            assertTapTarget("从头看")
            snapshot("intro_skip_pill")
            tap("从头看")
            assertEquals(1, restarts)
            assertTrue(texts(message).isEmpty())

            data.player = data.player.copy(currentPartIndex = 1)
            settle(5_500)
            text(message)
            settle(650)
            assertTrue(texts(message).isEmpty())
        }
    }

    @Test fun quickJumpKeepsClockLocalAndDispatchesExactTargets() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val clock = MutableStateFlow(252_000L)
        val relative = mutableListOf<Long>()
        val absolute = mutableListOf<Long>()
        val actions = object : BiliSpaceActions by data {
            override fun seekRelative(deltaMs: Long) { relative += deltaMs }
            override fun seekTo(positionMs: Long) { absolute += positionMs }
        }
        data.player = data.player.copy(chapters = chapters, positionMs = clock.value, danmakuList = emptyList())
        var outer = 0
        var surface = 0
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                SideEffect { outer++ }
                PlayerCinemaWindow(data.player, actions, v2 = data.cinema, videoSurface = {
                    SideEffect { surface++ }
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                })
            }
        }) {
            val subscriptions = clock.subscriptionCount.value
            assertTrue(subscriptions > 0)
            assertTapTarget("04:12")
            tap("04:12")
            listOf("精准空降", "总长 10:00", "快捷步进", "比例直达", "章节速跳").forEach { text(it) }
            val steps = listOf("-60s", "-15s", "+15s", "+60s")
            val targets = listOf("0% · 00:00", "25% · 02:30", "50% · 05:00", "75% · 07:30", "90% · 09:00")
            val chapter = "04:00 · 第一缕阳光"
            (steps + targets + chapter + "×").forEach(::assertTapTarget)
            assertTapTarget("08:12 · 拍摄手记")
            assertTrue(text(chapter).boundsInRoot.bottom < icon("播放进度条").boundsInRoot.top)
            snapshot("quick_jump_panel")

            val before = outer to surface
            assertEquals(subscriptions, clock.subscriptionCount.value)
            repeat(20) {
                clock.value += 60L
                settle(64)
                assertEquals(before, outer to surface)
                assertEquals(subscriptions, clock.subscriptionCount.value)
            }
            text("04:13")
            println("20 × 60 ms: outer/surface $before -> ${outer to surface}, subscriptions $subscriptions -> ${clock.subscriptionCount.value}")
            for (step in steps) {
                tap(step)
                text("精准空降")
            }
            assertEquals(listOf(-60_000L, -15_000L, 15_000L, 60_000L), relative)
            for (label in targets + chapter) {
                tap(label)
                assertTrue(texts("精准空降").isEmpty())
                tap("04:13")
            }
            assertEquals(listOf(0L, 150_000L, 300_000L, 450_000L, 540_000L, 240_000L), absolute)
            tap("×")
            assertTrue(texts("精准空降").isEmpty())
        }
    }

    @Test fun quickJumpRendersUnsortedChaptersInTimeOrder() {
        data.player = data.player.copy(chapters = listOf(chapters[2], chapters[0], chapters[1]))
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = data.cinema) }) {
            tap("03:00")
            val labels = listOf("00:00 · 夜色中的山谷", "02:05 · 日出前的蓝调时刻", "04:00 · 第一缕阳光")
            val bounds = labels.map { text(it).boundsInRoot }
            assertTrue(bounds.zipWithNext().all { (left, right) -> left.right < right.left })
            tap(labels[1])
            assertEquals(125_000L, data.player.positionMs)
        }
    }

    @Test fun quickJumpClosesOnResumeButCanBeOpenedAndUsedDuringPlayback() {
        data.player = data.player.copy(isPlaying = false)
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = data.cinema) }) {
            tap("03:00")
            text("精准空降")
            data.togglePlayPause()
            settle()
            assertTrue(texts("精准空降").isEmpty())

            tap("03:00")
            text("精准空降")
            tap("25% · 02:30")
            assertEquals(150_000L, data.player.positionMs)
            assertTrue(texts("精准空降").isEmpty())
        }
    }

    @Test fun quickJumpClosesWhenCountdownStartsOrSeekingBecomesUnavailable() {
        val paused = data.player.copy(isPlaying = false)
        data.player = paused
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = data.cinema) }) {
            for (unavailable in listOf(
                paused.copy(upNextVideo = data.cards[2], upNextCountdownSec = 5),
                paused.copy(canSeek = false),
                paused.copy(durationMs = 0L),
            )) {
                tap("03:00")
                text("精准空降")
                data.player = unavailable
                settle()
                assertTrue(texts("精准空降").isEmpty())
                data.player = paused
                settle()
                assertTrue(texts("精准空降").isEmpty())
            }
        }
    }

    @Test fun quickJumpRequiresSeekableDurationAndSharesThePanelSlot() {
        data.player = data.player.copy(canSeek = false)
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = data.cinema) }) {
            tap("03:00")
            assertTrue(texts("精准空降").isEmpty())
            data.player = data.player.copy(canSeek = true, durationMs = 0L)
            settle()
            tap("03:00")
            assertTrue(texts("精准空降").isEmpty())
            data.player = data.player.copy(durationMs = 600_000L)
            settle()
            tap("03:00")
            text("精准空降")
            assertTrue(texts("章节速跳").isEmpty())
            tap(icon("更多功能").boundsInRoot.center)
            text("更多功能")
            assertTrue(texts("精准空降").isEmpty())
            tap("画面与工具")
            tap("定时")
            text("睡前定时关闭")
            assertTrue(texts("更多功能").isEmpty())
            tap("03:00")
            text("精准空降")
            tap("03:00")
            assertTrue(texts("精准空降").isEmpty())
        }
    }

    @Test fun moreMenuFoldsSecondaryControlsAndKeepsBarMinimal() {
        data.player = data.player.copy(chapters = chapters)
        window({ PlayerCinemaWindow(data.player, data, videoSurface = {}, v2 = data.cinema) }) {
            // Secondary controls stay tucked inside the More menu by default.
            for (hidden in listOf("连播", "适应", "统计", "定时", "镜像", "A-B", "发弹幕", "扫码接力", "手势指南")) {
                assertTrue("Expected $hidden to be folded", texts(hidden).isEmpty())
            }
            // Primary controls remain directly reachable on the bar.
            listOf("播放进度条", "暂停", "静音", "点赞", if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "compat3d") "调暗播放环境" else "全屏影院环境", "更多功能").forEach { icon(it) }
            tap(icon("更多功能").boundsInRoot.center)
            listOf("更多功能", "弹幕与互动", "发弹幕", "弹幕设置", "上一章").forEach { text(it) }
            tap("画面与工具")
            listOf("更多功能", "播放与画面", "工具与帮助", "连播", "适应", "A-B", "镜像", if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "compat3d") "环境调暗" else "影院调暗", "定时", "统计", "扫码接力", "手势指南").forEach {
                text(it)
            }
            tap(icon("关闭更多功能").boundsInRoot.center)
            assertTrue(texts("更多功能").isEmpty())
        }
    }

    @Test fun skipSettingsUpdateIndependentlyAndResetTogether() {
        data.browse = data.browse.copy(settingsOpen = true)
        val actions = object : BiliSpaceActions by browseActions {
            override fun resetSettingsToDefault() {
                data.browse = data.browse.copy(settings = AppSettings())
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            fun scrollTo(index: Int) {
                val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
                assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(index))
                settle()
            }
            fun showSkipOptions() {
                scrollTo(1)
                val list = nodes.single { it.config.contains(SemanticsActions.ScrollBy) }
                val delta = if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "compat3d") 380f else 460f
                assertTrue(list.config[SemanticsActions.ScrollBy].action!!(0f, delta))
                // ScrollBy animates. Wait for the list to stop consuming pointer input.
                settle(1_200)
            }
            fun option(row: String, label: String) = texts(label).single {
                text(row).boundsInRoot.center.y in it.boundsInRoot.top..it.boundsInRoot.bottom
            }.boundsInRoot.center
            fun assertSelected(row: String, label: String) {
                val center = option(row, label)
                assertTrue("Expected $row $label selected at $center", nodes.any {
                    it.config.getOrNull(SemanticsProperties.Selected) == true && it.boundsInRoot.contains(center)
                })
            }
            fun choose(row: String, sec: Int) {
                val label = if (sec == 0) "关" else "${sec}秒"
                tap(option(row, label))
                assertSelected(row, label)
            }
            showSkipOptions()
            val initial = data.browse.settings
            for (sec in listOf(30, 60, 120, 0, 90)) {
                choose("自动跳过片头", sec)
                assertEquals(initial.copy(skipIntroSec = sec), data.browse.settings)
            }
            for (sec in listOf(15, 60, 90, 0, 30)) {
                choose("提前跳过片尾", sec)
                assertEquals(initial.copy(skipIntroSec = 90, skipOutroSec = sec), data.browse.settings)
            }
            text("正文不足 30 秒或已有续播断点时不触发；手动拖进片尾后本集自动暂停跳过")
            snapshot("settings_skip_intro_outro")
            scrollTo(3)
            tap("恢复默认")
            assertEquals(90, data.browse.settings.skipIntroSec)
            assertEquals(30, data.browse.settings.skipOutroSec)
            tap("确认恢复")
            assertEquals(0, data.browse.settings.skipIntroSec)
            assertEquals(0, data.browse.settings.skipOutroSec)
            showSkipOptions()
            assertSelected("自动跳过片头", "关")
            assertSelected("提前跳过片尾", "关")
        }
    }
}
