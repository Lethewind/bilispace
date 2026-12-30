@file:OptIn(InternalComposeTracingApi::class)

package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentItem
import dev.lethewind.bilispace.model.CommentThreadState
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val ROOMY = "zh-rCN-w1600dp-h1000dp-land-mdpi"
private const val SPLIT = "zh-rCN-w960dp-h540dp-land-mdpi"
private const val NARROW = "zh-rCN-w600dp-h500dp-land-mdpi"
private const val PORTRAIT = "zh-rCN-w600dp-h800dp-port-mdpi"
private const val SHORT = "zh-rCN-w698dp-h393dp-land-mdpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = SPLIT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V27FrontendPolishTest : VisualWindowTest() {
    private val modes = listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)
    private val events = mutableListOf<String>()

    private fun shot(name: String, mode: UiAppearanceMode) =
        capture("v27_${name}_${mode.name.lowercase()}", view.height, view.width)

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun SemanticsNode.lines(): TextLayoutResult = mutableListOf<TextLayoutResult>().also {
        assertTrue(config[SemanticsActions.GetTextLayoutResult].action!!(it))
    }.single()

    /** boundsInRoot is clipped by parents, so a cut node is smaller than its own size. */
    private fun assertWhole(node: SemanticsNode, what: String) {
        assertEquals("$what is cut sideways", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        assertEquals("$what is cut vertically", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    /** A plain scroll only moves its content while drawing, as on a device. */
    private fun playFrames(count: Int = 60) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        repeat(count) {
            settle(16)
            view.draw(canvas)
        }
        bitmap.recycle()
    }

    // ---- Window steps and the browse tree

    /** Counts the bodies that really run. A skipped composable reports nothing. */
    private class CompositionCounter : CompositionTracer {
        private val runs = mutableMapOf<String, Int>()
        override fun isTraceInProgress() = true
        override fun traceEventEnd() = Unit
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            runs.merge(info.substringBefore(" (").substringAfterLast('.'), 1, Int::plus)
        }
        operator fun get(name: String) = runs[name] ?: 0
        fun clear() = runs.clear()
    }

    @Test @Config(qualifiers = ROOMY) fun unrelatedWindowStepsLeaveTheBrowseTreeAlone() {
        val page = listOf("BrowseTree", "BrowseTopBar", "NavRail", "BrowseContent", "VideoGrid")
        val counter = CompositionCounter()
        var size by mutableStateOf(DpSize(960.dp, 600.dp))
        data.browse = data.browse.copy(user = UserProfile(42, "云海观测员", "", level = 6))
        Composer.setTracer(counter)
        try {
            for (tab in listOf(MainNavTab.RECOMMEND, MainNavTab.POPULAR)) {
                size = DpSize(960.dp, 600.dp)
                counter.clear()
                data.browse = data.browse.copy(activeTab = tab)
                window({
                    Box(Modifier.requiredSize(size), Alignment.TopStart) {
                        MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = data.callbacks)
                    }
                }) {
                    for (name in page) assertTrue("$name is not being counted", counter[name] > 0)
                    // 1360, 760 and 900 dp wide, then 540 dp high, each crossed both ways.
                    for ((width, height) in listOf(1400 to 600, 960 to 600, 740 to 600, 960 to 600, 880 to 600,
                        960 to 600, 960 to 500, 960 to 600)) {
                        val before = BiliWindowClass.of(size.width, size.height)
                        counter.clear()
                        size = DpSize(width.dp, height.dp)
                        assertTrue("$width x $height crosses no step", before != BiliWindowClass.of(size.width, size.height))
                        settle()
                        val rail = nodes.first { it.describes("哔哩空间") }.boundsInRoot
                        assertFalse("The page was not laid out again", rail.isEmpty)
                        assertEquals("$tab at $width x $height", page.associateWith { 0 }, page.associateWith { counter[it] })
                    }
                    // The one step the tree does use still gets through.
                    counter.clear()
                    size = DpSize(960.dp, 430.dp)
                    settle()
                    assertEquals(1, counter["BrowseTree"])
                    assertEquals("The list keeps its cards", 0, counter["VideoGrid"])
                }
            }
        } finally {
            Composer.setTracer(null)
        }
    }

    @Test @Config(qualifiers = ROOMY) fun openAccountCapsuleStillFoldsInANarrowWindow() {
        var size by mutableStateOf(DpSize(960.dp, 600.dp))
        data.browse = data.browse.copy(user = UserProfile(42, "云海观测员", "", level = 6))
        window({
            Box(Modifier.requiredSize(size)) {
                MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = data.callbacks)
            }
        }) {
            tap(texts("云海观测员").minBy { it.boundsInRoot.top }.boundsInRoot.center)
            text("退出登录")
            val names = texts("云海观测员").size
            size = DpSize(880.dp, 600.dp)
            settle()
            text("退出登录")
            assertEquals("Only the avatar is left of the capsule", names - 1, texts("云海观测员").size)

            // Collapsing in a narrow window waits for the logout exit transition and restores the full capsule cleanly.
            val foldedAvatar = nodes.first { it.describes("云海观测员") && !it.boundsInRoot.isEmpty }
            assertEquals("账号操作已展开", foldedAvatar.config.getOrNull(SemanticsProperties.StateDescription))
            tap(foldedAvatar.boundsInRoot.center)
            settle(600)
            assertTrue("Logout button should be gone after collapse", texts("退出登录").isEmpty())
            assertEquals("Full capsule name returns after collapse", names, texts("云海观测员").size)
        }
    }

    // ---- Comments and companion lists

    private val replies = listOf(
        "山野相册" to "02:15 那一段的云瀑太震撼了，专门倒回去看了三遍，求分享机位和当天的天气情况！",
        "慢车旅行社" to "同问机位",
        "像素研究所" to "第三条只在宽敞的窗口里显示",
    ).mapIndexed { i, (name, message) -> CommentItem(20L + i, name, "", 5, message, 12, 0, isUpLiked = i == 0) }

    private val comments = listOf(
        CommentItem(1, "旅人", "", 5, "日出那一刻真的起鸡皮疙瘩。", 1280, 0, subReplyCount = 36, topReplies = replies, isPinned = true),
        CommentItem(2, "云端行者", "", 6, "期待下一期！", 128, 0, subReplyCount = 4),
        CommentItem(3, "星野频道", "", 4, "配乐是什么？", 56, 0),
    )

    private val playerActions = object : BiliSpaceActions by data {
        override fun toggleCompanion(tab: CompanionTab?) {
            data.player = data.player.copy(companionOpen = tab != null, companionTab = tab ?: data.player.companionTab)
        }
        override fun openCommentThread(comment: CommentItem) {
            events += "thread ${comment.rpid}"
            data.player = data.player.copy(activeCommentThread = CommentThreadState(comment, comment.topReplies))
        }
        override fun closeCommentThread() { data.player = data.player.copy(activeCommentThread = null) }
        override fun retryDanmaku() { events += "danmaku" }
        override fun retryRelated() { events += "related" }
        override fun retryComments() { events += "comments" }
        override fun loadMoreComments() { events += "more comments" }
        override fun retryPlayback() { events += "video" }
        override fun jumpToTimestamp(positionMs: Long) { events += "jump $positionMs" }
    }

    private fun details(mode: UiAppearanceMode, tab: CompanionTab, verify: () -> Unit) {
        data.player = data.player.copy(isPlaying = false, companionOpen = true, companionTab = tab, activeCommentThread = null)
        window({
            BiliSpatialTheme(mode) {
                PlayerCinemaWindow(data.player, playerActions, videoSurface = {},
                    v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, appearanceMode = mode))
            }
        }) {
            useCompanion()
            verify()
        }
    }

    private fun repliesPreview() {
        data.player = data.player.copy(comments = comments)
        for (mode in modes) details(mode, CompanionTab.COMMENTS) {
            tap("热评")
            shot("compact_comments_${view.width}x${view.height}", mode)
            val total = text("共 36 条回复")
            val entry = button(total)
            assertWhole(entry, "Reply preview")
            assertTrue("Reply entry is only ${entry.size.height} high", entry.size.height >= 44)
            for ((i, name) in listOf("山野相册 · UP赞：", "慢车旅行社：").withIndex()) {
                val line = nodes.single { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == name + replies[i].message } == true
                }
                assertWhole(line, name)
                assertTrue(line.lines().layoutInput.style.fontSize.value >= 14f)
                assertTrue(entry.boundsInRoot.run { line.boundsInRoot.left >= left && line.boundsInRoot.right <= right })
                assertTrue(line.boundsInRoot.bottom <= total.boundsInRoot.top)
            }
            val tall = targetView.height >= 680
            assertEquals("A tall companion shows the third reply", tall, nodes.any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { replies[2].message in it.text } == true
            })

            events.clear()
            val previewLine = nodes.single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "山野相册 · UP赞：" + replies[0].message } == true
            }
            tap(if (tall) total.boundsInRoot.center else previewLine.boundsInRoot.center)
            assertEquals("Tapping compact reply text opens the thread without misfiring timestamps", listOf("thread 1"), events)
            text("返回热评 · 36 条回复")
            shot("compact_thread_${view.width}x${view.height}", mode)
            tap("返回热评 · 36 条回复")
            text("共 36 条回复")
        }
    }

    @Test fun compactCommentsPreviewRepliesInASplitWindow() = repliesPreview()
    @Test @Config(qualifiers = PORTRAIT) fun portraitCommentsPreviewRepliesOutsideTheVideo() = repliesPreview()

    @Test fun repliesWithoutAPreviewKeepAFullSizeEntry() {
        data.player = data.player.copy(comments = comments.drop(1))
        details(UiAppearanceMode.LIGHT, CompanionTab.COMMENTS) {
            tap("热评")
            val entry = button(text("共 4 条回复"))
            assertWhole(entry, "Reply entry")
            assertTrue(entry.size.height >= 44)
            tap(entry.boundsInRoot.center)
            assertEquals(listOf("thread 2"), events)
        }
    }

    private fun type(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    private fun typed() = field().config[SemanticsProperties.EditableText].text

    @Test fun danmakuSearchWithoutMatchesClearsInOneTap() {
        for (mode in modes) details(mode, CompanionTab.DANMAKU) {
            text("共 3 条")
            type("不存在的词")
            text("没有匹配的弹幕")
            text("共 0 条")
            val clear = button(text("清空筛选"))
            assertWhole(clear, "Clear button")
            assertTrue(clear.size.height >= 44)
            shot("danmaku_no_match", mode)
            tap(clear.boundsInRoot.center)
            assertEquals("", typed())
            text("共 3 条")
            text("想去这里看日出！")
            assertTrue(texts("清空筛选").isEmpty())
        }
    }

    @Test fun partSearchWithoutMatchesClearsInOneTap() {
        val detail = data.player.detail!!
        data.player = data.player.copy(detail = detail.copy(parts = (1..6).map { VideoPart(it.toLong(), it, "第 $it 段", 60) }))
        details(UiAppearanceMode.LIGHT, CompanionTab.PARTS) {
            tap("选集")
            type("不存在")
            text("没有匹配的选集")
            tap("清空筛选")
            assertEquals("", typed())
            text("第 1 段")
        }
    }

    /** With no danmaku at all, a keyword is not to blame and clearing it would not help. */
    @Test fun missingDanmakuOffersAnotherRequestEvenWithAKeyword() {
        data.player = data.player.copy(danmakuList = emptyList(), danmakuLoadFailed = true)
        details(UiAppearanceMode.LIGHT, CompanionTab.DANMAKU) {
            type("日出")
            text("弹幕加载失败")
            assertTrue(texts("清空筛选").isEmpty())
            tap("重试")
            assertEquals(listOf("danmaku"), events)
            data.player = data.player.copy(danmakuLoading = true)
            settle()
            text("正在加载弹幕…")
            assertTrue(texts("重试").isEmpty())
        }
    }

    /** The standalone companion, where the error card of the player does not take the keys or the room. */
    @Test @Config(qualifiers = ROOMY) fun everyTabWaitsForTheVideoAndRetriesItAfterAFailure() {
        val loading = mapOf(CompanionTab.PARTS to "视频信息加载中…", CompanionTab.DANMAKU to "正在加载弹幕…",
            CompanionTab.RELATED to "正在加载相关推荐…")
        data.player = data.player.copy(detail = null, danmakuList = emptyList(), relatedVideos = emptyList(), comments = emptyList())
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                Box(Modifier.size(460.dp, 760.dp)) { CompanionPanel(data.player, playerActions, data.callbacks) }
            }
        }) {
            for (tab in CompanionTab.entries) {
                data.player = data.player.copy(companionTab = tab, error = null)
                settle()
                loading[tab]?.let { text(it) }
                assertTrue("$tab offers a retry while loading", texts("重试").isEmpty())
                data.player = data.player.copy(error = "网络不可用")
                settle()
                text("视频信息加载失败")
                for (misleading in listOf("暂无弹幕", "还没有评论，快来抢沙发", "暂无相关推荐")) {
                    assertTrue("$tab must not show misleading '$misleading' on video failure", texts(misleading).isEmpty())
                }
                events.clear()
                tap("重试")
                assertEquals("$tab", listOf("video"), events)
            }
        }
    }

    // ---- Shortcut guide

    @Test fun guideListsExactlyTheKeysThePlayerHandles() {
        val listed = mutableMapOf<Int, PlayerShortcut>()
        for (hint in playerShortcutHints) for ((code, shortcut) in hint.bindings) {
            assertNull("$code is listed twice", listed.put(code, shortcut))
        }
        val handled = (0..KeyEvent.getMaxKeyCode()).mapNotNull { code ->
            playerShortcut(code, navigationReserved = false, nothingSelected = true)?.let { code to it }
        }.toMap()
        assertEquals(handled, listed)

        // The wording of the exceptions follows the same function.
        fun codes(match: (Int) -> Boolean) = handled.keys.filter(match).toSet()
        fun bound(vararg first: String) = playerShortcutHints.filter { it.keys.first() in first }.flatMap { it.bindings.keys }.toSet()
        assertEquals("Only these need nothing selected", bound("Enter"), codes { playerShortcut(it, false) == null })
        assertEquals("These give way to controls", bound("空格", "←", "Enter", "[", "M", "D", "C", "G", "A"), codes { playerShortcut(it, true) == null })
    }

    private fun guide() {
        val labels = listOf("键盘与手柄快捷键", "在视频播放窗中使用", PlayerShortcutNote) +
            playerShortcutHints.flatMap { it.keys + it.effect }
        for (mode in modes) {
            var closed = 0
            val video = landscape(0, 1280, 800).asImageBitmap()
            window({
                BiliSpatialTheme(mode) {
                    Image(video, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    GestureGuideModal { closed++ }
                }
            }) {
                val name = "guide_${view.width}x${view.height}"
                shot("${name}_top", mode)
                fun body() = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                assertTrue(
                    "Shortcut section heading should carry Heading semantics",
                    texts("键盘与手柄快捷键").any { it.config.contains(SemanticsProperties.Heading) },
                )
                val seen = mutableSetOf<String>()
                while (true) {
                    val frame: Rect = body().boundsInRoot
                    for (label in labels) for (node in texts(label)) {
                        if (node.boundsInRoot.isEmpty || node.boundsInRoot.height < node.size.height - 1) continue
                        assertWhole(node, label)
                        assertTrue("$label leaves the guide", node.boundsInRoot.left >= frame.left && node.boundsInRoot.right <= frame.right)
                        val lines = node.lines()
                        assertFalse("$label is shortened", lines.isLineEllipsized(lines.lineCount - 1))
                        assertTrue("$label overflows", lines.size.height <= node.size.height + 1 &&
                            (0 until lines.lineCount).all { lines.getLineRight(it) <= node.size.width + 1 })
                        seen += label
                    }
                    val range = body().config[SemanticsProperties.VerticalScrollAxisRange]
                    val before = range.value()
                    if (before >= range.maxValue()) break
                    assertTrue(body().config[SemanticsActions.ScrollBy].action!!(0f, frame.height * .4f))
                    playFrames()
                    assertTrue("The guide stopped scrolling", body().config[SemanticsProperties.VerticalScrollAxisRange].value() > before)
                }
                assertEquals("Every line can be read in full", labels.toSet(), seen)
                assertWhole(button(icon("关闭指南")), "Close button")
                shot("${name}_keys", mode)
                tap(icon("关闭指南").boundsInRoot.center)
                assertEquals(1, closed)
            }
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w1360dp-h765dp-land-mdpi") fun guideInTheDefaultWindow() = guide()
    @Test @Config(qualifiers = NARROW) fun guideInANarrowWindow() = guide()
    @Test @Config(qualifiers = SHORT) fun guideInAShortWindow() = guide()

    @Test @Config(qualifiers = SHORT) fun guideScrollsWithDpadKeys() {
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                GestureGuideModal {}
            }
        }) {
            fun body() = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            // Focus the close button (the default focusable control in the modal) and scroll via D-pad.
            val closeBtn = generateSequence(icon("关闭指南")) { it.parent }
                .first { it.config.contains(SemanticsActions.RequestFocus) }
            view.requestFocusFromTouch()
            assertTrue(closeBtn.config[SemanticsActions.RequestFocus].action!!())
            playFrames(10)
            val start = body().config[SemanticsProperties.VerticalScrollAxisRange].value()
            var moved = start
            repeat(12) {
                if (moved >= body().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()) return@repeat
                assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
                playFrames(25)
                moved = body().config[SemanticsProperties.VerticalScrollAxisRange].value()
            }
            assertTrue("D-pad down should scroll guide to shortcuts ($start -> $moved)", moved > start)
            assertEquals(
                "D-pad down should reach the bottom of the guide",
                body().config[SemanticsProperties.VerticalScrollAxisRange].maxValue(),
                moved,
                2f,
            )
            assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP))
            playFrames(25)
            assertTrue(
                "D-pad up should scroll back up",
                body().config[SemanticsProperties.VerticalScrollAxisRange].value() < moved,
            )
        }
    }

    // ---- Hot search

    @Test fun hotSearchRanksStayReadable() {
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH)
        for (mode in modes) {
            data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
            browse {
                // The medals are gone. Every numeral is read straight off its row, over any room behind the glass.
                val palette = if (mode == UiAppearanceMode.LIGHT) BiliSpatialPalettes.CloudLight else BiliSpatialPalettes.ObsidianDark
                val inks = (1..6).map { text("$it").lines().layoutInput.style.color }
                for (room in listOf(ComposeColor.Black, ComposeColor.White)) {
                    val row = palette.tileSurface.compositeOver(palette.windowTint.compositeOver(room)).luminance()
                    inks.forEachIndexed { i, ink ->
                        val ratio = (maxOf(ink.luminance(), row) + .05f) / (minOf(ink.luminance(), row) + .05f)
                        assertTrue("Rank ${i + 1} in $mode is $ratio:1", ratio >= 4.5f)
                    }
                }
                assertTrue("The leader stands out", inks[0] !in inks.drop(1))
                shot("hot_search", mode)
            }
        }
    }
}
