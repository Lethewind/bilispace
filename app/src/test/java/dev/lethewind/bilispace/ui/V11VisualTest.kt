package dev.lethewind.bilispace.ui

import android.app.Application
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.VideoChapter
import dev.lethewind.bilispace.model.VideoPart
import dev.lethewind.bilispace.model.VideoSeason
import dev.lethewind.bilispace.model.VideoSeasonEpisode
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import java.time.Duration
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
class V11VisualTest : VisualWindowTest() {
    private fun snapshot(name: String, check: (Bitmap) -> Unit = {}) =
        capture("v11_$name", height = 800, width = 1280, check = check)

    private fun filter(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    private fun checkHover(point: Offset) {
        assertEquals(180L, SpatialTooltipDefaults.DelayMillis)
        hover(MotionEvent.ACTION_HOVER_ENTER, point)
        assertEquals(1, tooltipWindows().size)
        hover(MotionEvent.ACTION_HOVER_EXIT, point)
    }

    // Encoding runs off the virtual frame clock. Only decoding needs the bitmap to be ready.
    private fun awaitShareQr() {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (nodes.none { it.describes("分享二维码") && !it.boundsInRoot.isEmpty } && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        icon("分享二维码")
    }

    private fun decodeQr(bitmap: Bitmap): String {
        val bounds = icon("分享二维码").boundsInRoot.inflate(12f)
        val w = bounds.width.toInt()
        val h = bounds.height.toInt()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, bounds.left.toInt(), bounds.top.toInt(), w, h)
        val source = RGBLuminanceSource(w, h, pixels)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    @Test fun shareSnapshotsOnceAndDoesNotCollectOrRecomposeOnClockTicks() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val clock = MutableStateFlow(192_980L)
        val base = "https://www.bilibili.com/video/BV1xx411c7mD?p=2"
        data.player = data.player.copy(detail = data.player.detail!!.copy(bvid = "BV1xx411c7mD"), currentPartIndex = 1)
        var outer = 0
        var surface = 0
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
                SideEffect { outer++ }
                PlayerCinemaWindow(data.player, data, v2 = data.cinema, videoSurface = {
                    SideEffect { surface++ }
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                })
            }
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            val share = icon("手机扫码接力 / 分享").boundsInRoot.center
            checkHover(share)
            val subscriptions = clock.subscriptionCount.value
            assertTrue(subscriptions > 0)
            tap(share)
            val before = outer to surface
            repeat(20) {
                clock.value += 60L
                settle(64)
            }
            assertEquals(before, outer to surface)
            assertEquals(subscriptions, clock.subscriptionCount.value)
            text("携带当前进度 03:12")
            text("$base&t=192")
            awaitShareQr()
            snapshot("player_share_qr_modal") { assertEquals("$base&t=192", decodeQr(it)) }
            tap("复制链接")
            text("已复制 ✓")
            val clipboard = view.context.getSystemService(ClipboardManager::class.java)!!
            assertEquals("$base&t=192", clipboard.primaryClip!!.getItemAt(0).text.toString())
            tap("携带当前进度 03:12")
            text(base)
            text("复制链接")
            awaitShareQr()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            assertEquals(base, decodeQr(bitmap))
            bitmap.recycle()
            tap(icon("关闭分享").boundsInRoot.center)
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap(icon("手机扫码接力 / 分享").boundsInRoot.center)
            text("$base&t=194")
        }
    }

    @Test fun lightThemeSharesFallbackPositionWithoutClock() {
        val extra = data.cinema.copy(appearanceMode = UiAppearanceMode.LIGHT, alwaysShowControls = true)
        data.player = data.player.copy(positionMs = 999L, detail = data.player.detail!!.copy(bvid = "BV1xx411c7mD"))
        window({ PlayerCinemaWindow(data.player, data, v2 = extra, videoSurface = {}) }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap(icon("手机扫码接力 / 分享").boundsInRoot.center)
            text("携带当前进度 00:00")
            val base = "https://www.bilibili.com/video/BV1xx411c7mD"
            text(base)
            awaitShareQr()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            assertEquals(base, decodeQr(bitmap))
            bitmap.recycle()
            tap(icon("关闭分享").boundsInRoot.center)
            data.player = data.player.copy(positionMs = 61_500L)
            settle()
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap(icon("手机扫码接力 / 分享").boundsInRoot.center)
            text("携带当前进度 01:01")
            text("$base?t=61")
        }
    }

    @Test fun abLoopAndMuteToggle() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        data.player = data.player.copy(chapters = listOf(VideoChapter("山谷", 120), VideoChapter("云海", 340)))
        val actions = object : BiliSpaceActions by data {
            override fun toggleMute() { data.player = data.player.copy(isMuted = !data.player.isMuted) }
            override fun setAbLoopPoint() {
                val state = data.player
                data.player = when {
                    state.abLoopStartMs == null -> state.copy(abLoopStartMs = 90_000L)
                    state.abLoopEndMs == null -> state.copy(abLoopEndMs = 405_000L)
                    else -> state.copy(abLoopStartMs = null, abLoopEndMs = null)
                }
            }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(alwaysShowControls = true), videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            val mute = icon("静音").boundsInRoot.center
            checkHover(mute)
            tap(mute)
            icon("取消静音")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            checkHover(text("A-B").boundsInRoot.center)
            tap("A-B")
            tap("设 B")
            text("A-B ✓")
            val rail = icon("播放进度条").boundsInRoot
            snapshot("player_ab_loop_muted") { bitmap ->
                val y = rail.center.y.toInt()
                val band = bitmap.getPixel(rail.center.x.toInt(), y)
                assertTrue("Blue loop band", Color.blue(band) > Color.red(band) + 100)
                val whites = (rail.left.toInt() until rail.right.toInt()).count {
                    bitmap.getPixel(it, y) == Color.WHITE
                }
                assertTrue("White thumb still visible", whites >= 12)
            }
            tap("A-B ✓")
            text("A-B")
            tap(mute)
            icon("静音")
        }
    }

    @Test fun partsAndSeasonClickOriginalTargets() {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val titles = listOf("云海 · 日出", "海岸线", "云海 · 群山", "星夜", "云海 · 暮色", "尾声")
        val parts = titles.mapIndexed { i, title -> VideoPart(i + 1L, i + 1, title, 600 + 15 * i) }
        val detail = data.player.detail!!.copy(parts = parts)
        data.player = data.player.copy(detail = detail, currentPartIndex = 2, companionOpen = true,
            companionTab = CompanionTab.PARTS, danmakuList = emptyList())
        var selected = -1
        var opened = ""
        val actions = object : BiliSpaceActions by data {
            override fun selectPart(index: Int) { selected = index }
            override fun openVideo(card: VideoCard) { opened = card.bvid }
        }
        val extra = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        window({
            PlayerCinemaWindow(data.player, actions, v2 = extra, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }) {
            useCompanion()
            tap("选集")
            filter("云海")
            tap("正序")
            text("倒序")
            assertTrue(text("P5").boundsInRoot.top < text("P3").boundsInRoot.top)
            assertTrue(texts("P4").isEmpty())
            snapshot("companion_parts_filter")
            tap(titles[4])
            assertEquals(4, selected)
            val episodes = titles.mapIndexed { i, title -> VideoSeasonEpisode("BV$i", title = title) }
            data.player = data.player.copy(currentPartIndex = 0, detail = detail.copy(
                bvid = "BV0", parts = parts.take(1), season = VideoSeason(1, "山海", episodes)))
            settle()
            tap("选集")
            text("筛选选集标题…")
            filter("云海")
            tap("正序")
            tap(titles[4])
            assertEquals("BV4", opened)
            filter("2")
            tap(titles[1])
            assertEquals("BV1", opened)
        }
    }

    @Test fun libraryFilterClearAndResetAcrossTabs() {
        val history = data.cards.mapIndexed { i, card -> card.copy(progressSec = 80 + i * 42) }
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, user = UserProfile(42, "云海观测员", ""),
            librarySubTab = LibrarySubTab.HISTORY, historyItems = history, watchLaterItems = history, favItems = history)
        val actions = object : BiliSpaceActions by data {
            override fun selectLibrarySubTab(tab: LibrarySubTab) {
                data.browse = data.browse.copy(librarySubTab = tab)
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }) {
            filter("山海")
            text(history[0].title)
            assertTrue(texts(history[8].title).isEmpty())
            snapshot("library_local_filter")
            filter("无匹配")
            text("没有匹配的视频")
            tap("清空筛选")
            text("筛选标题或 UP 主…")
            filter("光影手记")
            text(history.first().title)
            assertTrue(texts(history[1].title).isEmpty())
            for (tab in listOf(LibrarySubTab.WATCH_LATER, LibrarySubTab.FAVORITES)) {
                tap(tab.label)
                text("筛选标题或 UP 主…")
                filter("星野频道")
                text(history[10].title)
            }
            tap("×")
            text("筛选标题或 UP 主…")
        }
    }

    @Test fun hiResSettingUpdatesHost() {
        data.browse = data.browse.copy(settingsOpen = true)
        browse {
            val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(1))
            settle()
            tap("优先无损 Hi-Res 音轨")
            assertTrue(data.extra.settings.preferHiResAudio)
            tap("优先无损 Hi-Res 音轨")
            assertFalse(data.extra.settings.preferHiResAudio)
        }
    }
}
