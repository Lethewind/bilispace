package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.model.QualityOption
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V20CinemaVisualTest : VisualWindowTest() {
    @Test @Config(qualifiers = "zh-rCN-w720dp-h580dp-land-xhdpi")
    fun narrowSplit() = checkMenu(720, 580, split = true, shortcuts = true, dark = true)

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    fun shortLightSplit() = checkMenu(960, 540, split = true, dense = true)

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-xhdpi")
    fun wideSplit() = checkMenu(1280, 800, split = true, dense = true, dark = true)

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    fun shortFullWidth() = checkMenu(960, 540, split = false, dense = true)

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-xhdpi")
    fun wideFullWidth() = checkMenu(1280, 800, split = false, dense = true, dark = true)

    @Test @Config(qualifiers = "zh-rCN-w960dp-h640dp-land-xhdpi")
    fun wideMenuFitsAtEveryHeight() = checkWideMenuHeights()

    @Test @Config(qualifiers = "zh-rCN-w960dp-h640dp-land-mdpi")
    fun wideMenuFitsAtEveryHeightMdpi() = checkWideMenuHeights()

    @Test @Config(qualifiers = "zh-rCN-w960dp-h640dp-land-220dpi")
    fun wideMenuFitsAtEveryHeightFractionalDensity() = checkWideMenuHeights()

    private fun checkWideMenuHeights() {
        val contentHeight = mutableIntStateOf(394)
        val extra = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        data.player = data.player.copy(isPlaying = false, chapters = chapters)
        window({
            // Top inset 80, controls 128 + 14, bottom gap 8, menu padding 2 × 8.
            Box {
                PlayerCinemaWindow(data.player, data, videoSurface = {},
                    modifier = Modifier.height((contentHeight.intValue + 246).dp), v2 = extra)
            }
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            val density = view.resources.displayMetrics.density
            for (busy in listOf(false, true)) {
                if (busy) data.player = data.player.copy(
                    streamInfo = PlayStreamInfo("BV1", 1L, 80,
                        listOf(QualityOption(80, "1080P 高码率 高帧率")), emptyList(), emptyList()),
                    isMuted = true, isMirrored = true, abLoopStartMs = 0, abLoopEndMs = 2000,
                    sleepTimerOption = SleepTimerOption.END_OF_VIDEO,
                )
                // 151 is what a 393dp window leaves. Below that two 48dp rows and the tabs cannot fit.
                for (height in (151..394 step 9)) {
                    contentHeight.intValue = height
                    settle(96)
                    for ((page, label) in listOf("画面与工具" to "统计", "常用" to "发弹幕")) {
                        tap(page)
                        val menu = ancestor(label) { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                        val max = menu.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
                        val button = tile(label).height / density
                        val layout = "wide density=$density busy=$busy height=$height page=$page tile=$button max=$max"
                        println(layout)
                        assertEquals(layout, 0f, max, 0f)
                        assertTrue(layout, button >= 48f)
                        if (busy) {
                            assertTrue(text("已静音").boundsInRoot.top > text("倍速 1.0x").boundsInRoot.top)
                            assertTrue(text("已静音").boundsInRoot.bottom <= menu.boundsInRoot.top)
                        }
                    }
                }
            }
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w420dp-h393dp-land-220dpi")
    fun repeatedToastRestartsTimeoutAndHeaderStaysWhileTilesScroll() {
        val message = "已是最后一章"
        var dismissedAt = 0L
        val dismissed = mutableListOf<Long?>()
        val extra = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        data.player = data.player.copy(isPlaying = false, companionOpen = true, chapters = chapters)
        val actions = object : BiliSpaceActions by data {
            override fun jumpChapter(delta: Int) { data.player = data.player.withToast(message) }
            override fun dismissToast(sequence: Long?) {
                dismissedAt = SystemClock.uptimeMillis()
                dismissed += sequence
                data.player = data.player.copy(toastMessage = null)
            }
        }
        var compositions = 0
        val observer: (String) -> Unit = { compositions++ }
        window({
            CompositionLocalProvider(LocalMoreMenuTileObserver provides observer) {
                PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = extra)
            }
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            val menu = ancestor("发弹幕") { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            val range = menu.config[SemanticsProperties.VerticalScrollAxisRange]
            val scroll = menu.config[SemanticsActions.ScrollBy].action!!
            assertTrue(range.maxValue() > 0)
            fun header() = listOf(text("常用"), text("画面与工具"), icon("关闭更多功能")).map { it.boundsInRoot }
            val header = header()
            actions.jumpChapter(1)
            settle()
            assertTrue(pillBounds(message).bottom <= menu.boundsInRoot.top)
            assertEquals(header, header())
            val pill = pillBounds(message)
            val baseline = compositions
            assertTrue(baseline > 0)
            assertTrue(scroll(0f, 40f))
            settle()
            assertTrue(range.value() > 0f)
            assertEquals(baseline, compositions)
            assertEquals(pill, pillBounds(message))
            assertEquals(header, header())

            val renewed = SystemClock.uptimeMillis()
            actions.jumpChapter(1)
            assertEquals(2L, data.player.toastSequence)
            advanceUptime(2_550)
            text(message)
            advanceUptime(150)
            assertNull(data.player.toastMessage)
            assertEquals("The timer must name the message it was started for", listOf<Long?>(2L), dismissed)
            val duration = dismissedAt - renewed
            println("Repeated toast dismissed after ${duration}ms, additional tile compositions within scroll = 0")
            assertTrue("Unexpected toast duration: $duration", duration in 2_600L..2_700L)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    fun compactToastLimitsBleedInMenuAndTitleStrip() {
        val message = "已设置 A 点"
        val backdrop = mutableStateOf(Color.Black)
        val mode = mutableStateOf(UiAppearanceMode.LIGHT)
        data.player = data.player.copy(isPlaying = false, danmakuList = emptyList())
        window({
            PlayerCinemaWindow(data.player, data, videoSurface = { Box(it.background(backdrop.value)) },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, appearanceMode = mode.value))
        }) {
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            tap(icon("更多功能").boundsInRoot.center)
            for (slot in listOf("menu", "strip")) {
                if (slot == "strip") tap("弹幕设置")
                for (appearance in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
                    mode.value = appearance
                    data.player = data.player.withToast(message)
                    val (black, white) = listOf(Color.Black, Color.White).map {
                        backdrop.value = it
                        settle(160)
                        view.draw(Canvas(frame))
                        frame.interior(pillBounds(message))
                    }
                    // The strip's own scrim halves the backdrop, so a light pill may not change at all.
                    assertBleed("compact toast $slot", appearance == UiAppearanceMode.DARK, black, white, least = 0)
                }
            }
            frame.recycle()
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w720dp-h460dp-land-xhdpi")
    fun composerAndTimerLimitBleedOverBlackAndWhite() {
        val mode = mutableStateOf(UiAppearanceMode.LIGHT)
        var composer = Rect.Zero
        var timer = Rect.Zero
        window({
            BiliSpatialTheme(mode.value) {
                Column {
                    Box(Modifier.onGloballyPositioned { composer = it.boundsInRoot() }) {
                        DanmakuComposer(false) { _, _, _ -> }
                    }
                    Box(Modifier.onGloballyPositioned { timer = it.boundsInRoot() }) {
                        SleepTimerPanel(SleepTimerOption.OFF) {}
                    }
                }
            }
        }) {
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            for (appearance in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
                mode.value = appearance
                settle()
                frame.eraseColor(android.graphics.Color.BLACK)
                view.draw(Canvas(frame))
                val composerBlack = frame.interior(composer)
                val timerBlack = frame.interior(timer)
                frame.eraseColor(android.graphics.Color.WHITE)
                view.draw(Canvas(frame))
                val dark = appearance == UiAppearanceMode.DARK
                assertBleed("composer", dark, composerBlack, frame.interior(composer))
                assertBleed("timer", dark, timerBlack, frame.interior(timer))
            }
            frame.recycle()
        }
    }

    private fun assertBleed(slot: String, dark: Boolean, before: IntArray, after: IntArray, least: Int = 1) {
        val delta = before.indices.maxOf { i ->
            maxOf(
                abs((before[i] and 255) - (after[i] and 255)),
                abs((before[i] shr 8 and 255) - (after[i] shr 8 and 255)),
                abs((before[i] shr 16 and 255) - (after[i] shr 16 and 255)),
            )
        }
        val result = "$slot dark=$dark max RGB channel change = $delta"
        println(result)
        // Round 1% or 5% of 255 to the nearest channel step. Zero means the test saw no backdrop change.
        assertTrue("Missing backdrop or excessive bleed: $result", delta in least..(if (dark) 13 else 3))
    }

    private fun checkMenu(
        width: Int, height: Int, split: Boolean, shortcuts: Boolean = false,
        dense: Boolean = false, dark: Boolean = false,
    ) {
        val name = "v20_${if (split) "split" else "full"}_${width}x${height}"
        val frame = landscape(0, width * 2, height * 2).asImageBitmap()
        val extra = data.cinema.copy(
            hostMode = UiPlayerHostMode.EMBEDDED, subtitleEnabled = dense,
            appearanceMode = if (dark) UiAppearanceMode.DARK else UiAppearanceMode.LIGHT,
        )
        val comments = List(12) { index ->
            data.player.danmakuList.first().copy(
                id = index.toLong(), mode = DanmakuMode.TOP,
                text = "第${index + 1}排  太阳升起来了！山谷里的云海太美了  每一帧都是壁纸",
            )
        }
        data.player = data.player.copy(
            companionOpen = split, isPlaying = false, chapters = chapters,
            danmakuList = if (dense) comments else emptyList(),
            danmakuSettings = data.player.danmakuSettings.copy(opacity = 1f, displayAreaFraction = 1f),
        )
        val chapter = "下一章：${chapters[2].title}"
        val actions = object : BiliSpaceActions by data {
            override fun jumpChapter(delta: Int) {
                assertEquals(1, delta)
                data.player = data.player.withToast(chapter)
            }
            override fun setAbLoopPoint() {
                data.player = data.player.copy(abLoopStartMs = data.player.positionMs).withToast("已设置 A 点")
            }
            override fun toggleMirror() {
                data.player = data.player.copy(isMirrored = true).withToast("已开启水平镜像")
            }
            override fun dismissToast(sequence: Long?) { data.player = data.player.copy(toastMessage = null) }
        }
        val clock = MutableStateFlow(data.player.positionMs)
        val counts = mutableMapOf<String, Int>()
        val observer: (String) -> Unit = { counts[it] = counts.getOrDefault(it, 0) + 1 }
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides clock, LocalMoreMenuTileObserver provides observer) {
                PlayerCinemaWindow(data.player, actions, videoSurface = {
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                }, v2 = extra)
            }
        }) {
            fun snapshot(suffix: String, check: (Bitmap) -> Unit = {}) =
                capture("${name}_$suffix", height * 2, width * 2, check)
            assertEquals(view.width.toFloat(), icon("video").boundsInRoot.width, 0f)
            assertEquals(view.height.toFloat(), icon("video").boundsInRoot.height, 0f)
            fun checkBleed(slot: String, area: Rect) {
                var before = IntArray(0)
                snapshot("${slot}_dense") { before = it.interior(area) }
                data.player = data.player.copy(danmakuList = emptyList())
                settle()
                snapshot("${slot}_clear") { bitmap ->
                    val after = bitmap.interior(area)
                    assertBleed("$name $slot", dark, before, after)
                }
            }
            if (dense) {
                snapshot("danmaku")
                data.player = data.player.withToast(chapter)
                settle()
                checkBleed("toast", pillBounds(chapter))
                actions.dismissToast()
                data.player = data.player.copy(danmakuList = comments)
                settle()
            }
            tap(icon("更多功能").boundsInRoot.center)
            val density = view.resources.displayMetrics.density
            val common = listOf("发弹幕", "弹幕 · 开", "弹幕设置", if (dense) "字幕 · 开" else "字幕",
                "记一句", "点赞", "三连", "投币", "收藏", "稍后再看", "摊开看", "上一章", "下一章") +
                (if (shortcuts) listOf("后退 10 秒", "前进 10 秒") else emptyList())
            val tools = listOf("连播", "适应", "A-B", "镜像") +
                (if (BuildConfig.FLAVOR == "compat3d") emptyList() else listOf("3D · 2D")) +
                listOf(if (BuildConfig.FLAVOR == "compat3d") "环境调暗" else "影院调暗", "躺平听播", "跳过片头", "跳过片尾", "跳过恰饭",
                "定时", "统计", "扫码接力", "手势指南") + (if (shortcuts && BuildConfig.FLAVOR != "compat3d") listOf("全屏影院") else emptyList()) +
                (if (BuildConfig.FLAVOR == "compat3d") emptyList() else listOf("独立窗口"))
            fun header() = listOf(text("常用"), text("画面与工具"), icon("关闭更多功能")).map { it.boundsInRoot }
            fun menu(label: String) = ancestor(label) { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            val header = header()
            // Tools first, so the rest of the test continues on the page the menu opens with.
            for ((page, labels, headings) in listOf(
                Triple("画面与工具", tools, listOf("播放与画面", "工具与帮助")),
                Triple("常用", common, listOf("弹幕与互动", "快捷操作")),
            )) {
                counts.clear()
                tap(page)
                assertEquals(page, labels.toSet(), counts.keys)
                assertEquals("$page moved the header", header, header())
                assertEquals("$page requires scrolling", 0f,
                    menu(labels.first()).config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), 0f)
                headings.forEach { singleLine(it) }
                labels.forEach {
                    singleLine(it)
                    assertTrue("$it ${tile(it)}", tile(it).height >= 48 * density && tile(it).width >= 48 * density)
                }
                text("03:0${clock.value / 1000 % 60}")
                val baseline = counts.toMap()
                repeat(20) {
                    clock.value += 60L
                    settle(64)
                    assertEquals("$page clock tick ${it + 1}", baseline, counts)
                }
                println("$name $page tiles=${counts.size} height=${tile(labels.first()).height}px ticks=20 recompositions=0")
                snapshot(if (page == "常用") "common" else "tools")
            }
            tap("下一章")
            checkFeedback(chapter)
            snapshot("next")
            if (dense) {
                actions.dismissToast()
                settle()
                val body = menu("发弹幕").boundsInRoot
                checkBleed("menu", body.copy(top = icon("关闭更多功能").boundsInRoot.top))
            }
            tap("画面与工具")
            tap("A-B")
            checkFeedback("已设置 A 点")
            assertTrue("Tile observer missed state change", "设 B" in counts)
            tap("镜像")
            checkFeedback("已开启水平镜像")
            val long = "下一章：" + "云海漫过山脊".repeat(10)
            data.player = data.player.withToast(long)
            settle()
            checkFeedback(long, ellipsis = true)
            advanceUptime(2_700)
            assertTrue(texts(long).isEmpty())
            if (width != 720) singleLine("倍速 1.0x")
            if (dense) {
                tap("常用")
                tap("下一章")
                tap("弹幕设置")
                val toast = pillBounds(chapter)
                val settings = ancestor("弹幕设置") { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                assertTrue(toast.bottom <= settings.boundsInRoot.top)
                snapshot("settings")
            }
        }
    }

    private fun checkFeedback(message: String, ellipsis: Boolean = false) {
        singleLine(message, ellipsis)
        val pill = pillBounds(message)
        val first = listOf("发弹幕", "弹幕设置", "连播", "适应").filter { texts(it).isNotEmpty() }.map { tile(it) }
        println("feedback=$pill first=$first")
        assertFalse(pill.isEmpty)
        assertTrue(first.all { pill.bottom <= it.top })
        assertTrue(pill.right <= tile("常用").left)
    }

    private fun pillBounds(message: String): Rect {
        val label = text(message)
        assertEquals(LiveRegionMode.Polite, label.config[SemanticsProperties.LiveRegion])
        // The parent includes the dot and padding, which are outside the text bounds.
        return requireNotNull(label.parent).boundsInRoot
    }

    private fun ancestor(label: String, match: (SemanticsNode) -> Boolean) =
        generateSequence(text(label)) { it.parent }.first(match)

    private fun tile(label: String) = ancestor(label) { it.config.contains(SemanticsActions.OnClick) }.boundsInRoot

    private fun singleLine(label: String, ellipsis: Boolean = false) {
        val node = text(label)
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(results))
        val layout = results.single()
        assertEquals(label, 1, layout.lineCount)
        assertEquals(label, ellipsis, layout.isLineEllipsized(0))
        assertTrue(label, node.boundsInRoot.height >= layout.size.height - 1)
    }

    // Exclude rounded corners, where the video should remain visible.
    private fun Bitmap.interior(area: Rect): IntArray {
        val w = area.width.toInt() - 128
        val h = area.height.toInt() - 32
        return IntArray(w * h).also { getPixels(it, 0, w, area.left.toInt() + 64, area.top.toInt() + 16, w, h) }
    }
}
