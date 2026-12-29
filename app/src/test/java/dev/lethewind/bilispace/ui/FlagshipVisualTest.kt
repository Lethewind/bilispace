package dev.lethewind.bilispace.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.SearchDuration
import dev.lethewind.bilispace.model.UpSpaceOrder
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlagshipVisualTest : VisualWindowTest() {
    private fun snapshot(name: String) = capture("v10_$name", height = 800, width = 1280)

    private fun verifyHover(point: Offset) {
        assertEquals(180L, SpatialTooltipDefaults.DelayMillis)
        hover(MotionEvent.ACTION_HOVER_ENTER, point)
        assertEquals(1, tooltipWindows().size)
        hover(MotionEvent.ACTION_HOVER_EXIT, point)
    }

    @Test fun uploaderFollowAndSort() {
        val profile = UiUploaderSpace(
            mid = 42, name = "光影手记", faceUrl = data.cards[3].coverUrl,
            sign = "记录山海之间的光影变化。每周六更新户外摄影、延时与旅行短片。",
            followerCount = 1286000L, videoCount = 186,
            videos = data.cards.map { it.copy(authorMid = 42, authorName = "光影手记") },
        )
        data.extra = data.extra.copy(uploaderSpace = profile)
        val actions = object : BiliSpaceActions by data {
            override fun toggleFollowUpSpace() {
                val space = data.extra.uploaderSpace!!
                data.extra = data.extra.copy(uploaderSpace = space.copy(isFollowing = !space.isFollowing))
            }
            override fun selectUpSpaceOrder(order: UpSpaceOrder) {
                data.browse = data.browse.copy(upSpaceOrder = order)
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }) {
            icon(profile.name)
            text(profile.sign)
            text("粉丝 ${formatBiliCount(profile.followerCount)}")
            text("投稿 186")
            text("搜索 TA 的投稿…")
            tap("+ 关注")
            text("已关注")
            UpSpaceOrder.entries.forEach { text(it.label) }
            tap("最多播放")
            assertEquals(UpSpaceOrder.CLICK, data.browse.upSpaceOrder)
            snapshot("up_space_flagship")
            tap("最多收藏")
            assertEquals(UpSpaceOrder.STOW, data.browse.upSpaceOrder)
            tap("已关注")
            assertFalse(data.extra.uploaderSpace!!.isFollowing)
        }
    }

    @Test fun durationAndWatchLaterButtonsDoNotOpenVideo() {
        var opens = 0
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, user = UserProfile(42, "云海观测员", ""), watchLaterSynced = true)
        data.submitSearch("山海")
        val actions = object : BiliSpaceActions by data {
            override fun selectSearchDuration(duration: SearchDuration) {
                data.browse = data.browse.copy(searchDuration = duration)
            }
            override fun toggleCardWatchLater(card: VideoCard) {
                val items = data.browse.watchLaterItems
                data.browse = data.browse.copy(watchLaterItems = if (card in items) items - card else items + card)
            }
            override fun openVideo(card: VideoCard) { opens++ }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }) {
            SearchDuration.entries.forEach { text(it.label) }
            tap("10-30分")
            assertEquals(SearchDuration.FROM_10_TO_30, data.browse.searchDuration)
            val add = icon("加入稍后再看").boundsInRoot.center
            verifyHover(add)
            tap(add)
            assertEquals(listOf(data.cards.first()), data.browse.watchLaterItems)
            val remove = icon("移出稍后再看").boundsInRoot.center
            assertEquals(add, remove)
            snapshot("search_duration_watchlater")
            verifyHover(remove)
            tap(remove)
            assertTrue(data.browse.watchLaterItems.isEmpty())
            assertEquals(0, opens)
            data.browse = data.browse.copy(
                activeTab = MainNavTab.LIBRARY, librarySubTab = LibrarySubTab.WATCH_LATER,
                watchLaterItems = data.cards.take(1),
            )
            settle()
            assertEquals(1, nodes.count { it.describes("移出稍后再看") })
            assertTrue(nodes.none { it.describes("加入稍后再看") })
        }
    }

    @Test fun cinemaHoldShowsBoostAndRestoresSpeedWithoutHidingControls() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val speeds = mutableListOf<Float?>()
        val actions = object : BiliSpaceActions by data {
            override fun setTemporarySpeed(speed: Float?) {
                speeds += speed
                data.player = data.player.copy(playbackSpeed = speed ?: 1.5f)
            }
        }
        data.player = data.player.copy(playbackSpeed = 1.5f)
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            val center = icon("video").boundsInRoot.center
            val start = SystemClock.uptimeMillis()
            touch(start, MotionEvent.ACTION_DOWN, center)
            settle()
            text("▶▶ 2.0x 倍速播放中")
            snapshot("player_hold_boost")
            touch(start, MotionEvent.ACTION_UP, center)
            settle()
            assertEquals(listOf(2f, null), speeds)
            assertEquals(1.5f, data.player.playbackSpeed)
            assertTrue(texts("▶▶ 2.0x 倍速播放中").isEmpty())
            icon("更多功能")
        }
    }

    @Test fun playerGuideKeepsClockLocal() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val position = MutableStateFlow(data.player.positionMs)
        var compositions = 0
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides position) {
                PlayerCinemaWindow(data.player, data, v2 = data.cinema, videoSurface = {
                    SideEffect { compositions++ }
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                })
            }
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            val button = icon("手势指南").boundsInRoot.center
            verifyHover(button)
            tap(button)
            text("MR 手势与操作指南")
            listOf("画布双击", "画布长按", "横向拖动", "纵向拖动", "长按点赞", "影院双手捏合", "双版本说明").forEach { text(it) }
            text("手机扫码接力")
            text("A-B 区间复读")
            val baseline = compositions
            repeat(5) {
                position.value += 60L
                settle(64)
            }
            assertEquals(baseline, compositions)
            snapshot("player_gesture_guide")
            tap(icon("关闭指南").boundsInRoot.center)
            assertTrue(texts("画布长按").isEmpty())
        }
    }

    @Test fun settingsGuideAndResetRequiresSecondTapWithinFiveSeconds() {
        data.browse = data.browse.copy(settingsOpen = true, user = UserProfile(42, "云海观测员", data.cards[0].coverUrl, level = 5))
        data.extra = data.extra.copy(settings = data.extra.settings.copy(alwaysShowPlayerControls = true))
        var resets = 0
        val actions = object : BiliSpaceActions by data {
            override fun resetSettingsToDefault() {
                resets++
                data.extra = data.extra.copy(settings = UiAppSettings())
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(3))
            settle()
            text("关于哔哩空间 v${data.extra.appVersionName}")
            text("旗舰版")
            tap("MR 手势与操作指南")
            text("双版本说明")
            tap(icon("关闭指南").boundsInRoot.center)
            tap("恢复默认")
            text("确认恢复")
            settle(5100)
            assertTrue(texts("确认恢复").isEmpty())
            tap("恢复默认")
            assertEquals(0, resets)
            assertTrue(SpatialUiSession.alwaysShowPlayerControls)
            snapshot("settings_v100_reset")
            tap("确认恢复")
            assertEquals(1, resets)
            assertEquals(UiAppSettings(), data.extra.settings)
            assertFalse(SpatialUiSession.alwaysShowPlayerControls)
            text("恢复默认")
        }
    }
}
