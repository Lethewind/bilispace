package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// 960×540 pixels at 220 dpi, the default landscape window of the flat build.
private const val SHORT = "zh-rCN-w698dp-h393dp-land-220dpi"
private const val NARROW = "zh-rCN-w600dp-h500dp-land-hdpi"
private const val SPLIT = "zh-rCN-w720dp-h580dp-land-xhdpi"
private const val LANDSCAPE = "zh-rCN-w960dp-h540dp-land-xhdpi"
private const val WIDE = "zh-rCN-w1280dp-h800dp-land-mdpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = WIDE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V21CinemaMenuTest : VisualWindowTest() {
    private val density get() = view.resources.displayMetrics.density
    private val spatial = BuildConfig.FLAVOR != "compat3d"

    private fun clickable(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun assertTarget(node: SemanticsNode, what: String, dp: Float): Rect {
        val bounds = node.boundsInRoot
        // boundsInRoot is clipped by every parent. A target counts only when all of it can be hit.
        assertEquals("$what is cut off horizontally", node.size.width.toFloat(), bounds.width, 1f)
        assertEquals("$what is cut off vertically", node.size.height.toFloat(), bounds.height, 1f)
        assertTrue("$what is only ${bounds.width / density} × ${bounds.height / density} dp",
            minOf(bounds.width, bounds.height) >= dp * density - .5f)
        return bounds
    }

    private fun assertOneLine(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(text(label).config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        assertEquals(label, 1, layouts.single().lineCount)
        assertFalse("$label is truncated", layouts.single().isLineEllipsized(0))
    }

    private fun scroller(node: SemanticsNode) = generateSequence(node) { it.parent }
        .first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }

    private fun SemanticsNode.reveal(label: String) {
        val viewport = boundsInRoot
        val target = clickable(texts(label).first())
        val top = target.positionInRoot.y
        val dy = when {
            top < viewport.top -> top - viewport.top
            top + target.size.height > viewport.bottom -> top + target.size.height - viewport.bottom
            else -> return
        }
        assertTrue(config[SemanticsActions.ScrollBy].action!!(0f, dy))
        settle(900)
        capture("v21_scroll", view.height, view.width) // Placement-only relayouts need a draw.
    }

    private fun common(controls: String) = listOf("发弹幕", "弹幕 · 开", "弹幕设置", "字幕 · 开", "记一句", "点赞", "三连", "投币",
        "收藏", "稍后再看", "摊开看", "上一章", "下一章") +
        (if (controls == "wide") emptyList() else listOf("后退 10 秒", "前进 10 秒")) +
        (if (controls == "narrow") listOf("静音") else emptyList())

    private fun tools(controls: String) = listOf("连播", "适应", "A-B", "镜像") +
        (if (spatial) listOf("3D · 2D") else emptyList()) +
        listOf(if (spatial) "影院调暗" else "环境调暗", "躺平听播", "跳过片头", "跳过片尾", "跳过恰饭", "定时", "统计", "扫码接力", "手势指南") +
        (if (spatial && controls != "wide") listOf("全屏影院") else emptyList()) + (if (spatial) listOf("独立窗口") else emptyList())

    private fun menuTargets(controls: String, split: Boolean = false, scrolls: Boolean = false) {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        data.player = data.player.copy(isPlaying = false, companionOpen = split, chapters = chapters)
        val composed = mutableSetOf<String>()
        val observer: (String) -> Unit = { composed += it }
        window({
            CompositionLocalProvider(LocalMoreMenuTileObserver provides observer) {
                PlayerCinemaWindow(data.player, data, videoSurface = {
                    Image(frame, "video", it, contentScale = ContentScale.Crop)
                }, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
            }
        }) {
            val name = "${view.width}x${view.height}${if (split) "_split" else ""}"
            val entry = assertTarget(clickable(icon("更多功能")), "menu button", 48f)
            tap(entry.center)
            var header = emptyList<Rect>()
            for ((page, labels) in listOf("画面与工具" to tools(controls), "常用" to common(controls))) {
                composed.clear()
                tap(page)
                assertEquals("$name $page", labels.toSet(), composed)
                val fixed = listOf(
                    assertTarget(clickable(text("常用")), "常用", 48f),
                    assertTarget(clickable(text("画面与工具")), "画面与工具", 48f),
                    assertTarget(clickable(icon("关闭更多功能")), "close", 48f),
                )
                if (header.isEmpty()) header = fixed else assertEquals("Header moved", header, fixed)
                assertTrue(fixed.zipWithNext().all { (a, b) -> a.right <= b.left })
                assertTrue(clickable(text(page)).config[SemanticsProperties.Selected])
                val body = scroller(texts(labels.first()).first())
                val overflow = body.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
                assertEquals("$name $page overflow=$overflow", scrolls, overflow > 0f)
                capture("v21_menu_${name}_${if (page == "常用") "common" else "tools"}", view.height, view.width)
                val tiles = labels.map { label ->
                    body.reveal(label)
                    assertOneLine(label)
                    assertTarget(clickable(text(label)), label, 48f)
                }
                if (!scrolls) for ((i, a) in tiles.withIndex()) {
                    assertTrue(tiles.drop(i + 1).none { it.overlaps(a) })
                    assertTrue(a.top >= header.first().bottom)
                }
                println("$name $page tiles=${tiles.size} min=${tiles.minOf { minOf(it.width, it.height) } / density}dp overflow=$overflow")
            }
            // The outer edge of the close button is live, not just its glyph.
            tap(Offset(header.last().left + 2f, header.last().center.y))
            assertTrue(texts("画面与工具").isEmpty())
            tap(entry.center)
            assertTrue("Every opening starts on the common page", clickable(text("常用")).config[SemanticsProperties.Selected])
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w420dp-h393dp-land-220dpi")
    fun menuInTightWindow() = menuTargets("narrow", split = true, scrolls = true)
    @Test @Config(qualifiers = SHORT) fun menuInShortWindow() = menuTargets("medium")
    @Test @Config(qualifiers = SHORT) fun menuInShortSplit() = menuTargets("medium", split = true)
    @Test @Config(qualifiers = NARROW) fun menuInNarrowWindow() = menuTargets("medium")
    @Test @Config(qualifiers = NARROW) fun menuInNarrowSplit() = menuTargets("medium", split = true)
    @Test @Config(qualifiers = SPLIT) fun menuInMediumSplit() = menuTargets("medium", split = true)
    @Test @Config(qualifiers = LANDSCAPE) fun menuInLandscape() = menuTargets("wide")
    @Test @Config(qualifiers = LANDSCAPE) fun menuInLandscapeSplit() = menuTargets("wide", split = true)
    @Test fun menuInWideWindow() = menuTargets("wide")
    @Test fun menuInWideSplit() = menuTargets("wide", split = true)

    private fun danmakuTargets(split: Boolean = false) {
        data.player = data.player.copy(isPlaying = false, companionOpen = split)
        window({
            PlayerCinemaWindow(data.player, data, videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("弹幕设置")
            val body = scroller(text("弹幕设置"))
            capture("v21_danmaku_${view.width}x${view.height}_$split", view.height, view.width)
            for (label in listOf("30%", "55%", "85%", "100%", "小", "大", "特大", "1/4", "半屏", "3/4", "满屏", "慢", "快",
                "极快", "24", "48", "96", "200", "顶部", "底部", "彩色", "管理屏蔽词（0）")) {
                body.reveal(label)
                assertOneLine(label)
                assertTarget(clickable(text(label)), label, 48f)
            }
            assertEquals(2, texts("标准").size)
            tap("管理屏蔽词（0）")
            assertTarget(clickable(text("返回弹幕设置")), "返回弹幕设置", 48f)
        }
    }

    @Test @Config(qualifiers = SHORT) fun danmakuOptionsInShortWindow() = danmakuTargets()
    @Test @Config(qualifiers = SHORT) fun danmakuOptionsInShortSplit() = danmakuTargets(split = true)
    @Test @Config(qualifiers = SPLIT) fun danmakuOptionsInMediumSplit() = danmakuTargets(split = true)
    @Test @Config(qualifiers = LANDSCAPE) fun danmakuOptionsInLandscapeSplit() = danmakuTargets(split = true)
    @Test fun danmakuOptionsInWideWindow() = danmakuTargets()

    @Test fun everyTileDispatchesItsOwnAction() {
        val events = mutableListOf<String>()
        var settings = AppSettings()
        val actions = object : BiliSpaceActions by data {
            override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) {
                events += "danmaku ${transform(DanmakuSettings()).enabled}"
            }
            override fun toggleLike() { events += "like" }
            override fun tripleAction() { events += "triple" }
            override fun toggleSponsorBlock() { events += "sponsor" }
            override fun giveCoin() { events += "coin" }
            override fun toggleWatchLater() { events += "later" }
            override fun jumpChapter(delta: Int) { events += "chapter $delta" }
            override fun seekRelative(deltaMs: Long) { events += "seek $deltaMs" }
            override fun toggleMute() { events += "mute" }
            override fun cyclePlaybackLoopMode() { events += "loop" }
            override fun cycleVideoAspectMode() { events += "aspect" }
            override fun setAbLoopPoint() { events += "ab" }
            override fun toggleMirror() { events += "mirror" }
            override fun toggleTheaterDimming() { events += "dim" }
            override fun toggleAudioOnlyMode() { events += "audio" }
            override fun captureSubtitleNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?) {
                events += "note"
            }
            override fun toggleStatsOverlay() { events += "stats" }
            override fun updateSettings(transform: (AppSettings) -> AppSettings) {
                settings = transform(settings)
                events += "settings"
            }
        }
        val callbacks = UiV2Callbacks(
            onToggleSubtitle = { events += "subtitle" }, onToggleFavorite = { events += "favorite" },
            onSkipSponsorSegment = { events += "skip" }, onEnterCinemaStage = { events += "stage" },
        )
        data.player = data.player.copy(isPlaying = false, chapters = chapters)
        window({
            // 440dp leaves a narrow control bar, where the menu carries every shortcut.
            Box(Modifier.wrapContentSize(Alignment.TopStart).size(440.dp, 700.dp)) {
                PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2Callbacks = callbacks,
                    v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
            }
        }) {
            fun open(page: String) {
                if (texts("常用").isEmpty()) tap(icon("更多功能").boundsInRoot.center)
                tap(page)
            }
            for ((label, event) in listOf("弹幕 · 开" to "danmaku false", "字幕 · 开" to "subtitle", "记一句" to "note", "点赞" to "like",
                "三连" to "triple", "投币" to "coin", "收藏" to "favorite", "稍后再看" to "later", "上一章" to "chapter -1",
                "下一章" to "chapter 1", "后退 10 秒" to "seek -10000", "前进 10 秒" to "seek 10000", "静音" to "mute")) {
                open("常用")
                tap(label)
                if (event == "triple") tap("确认三连")
                assertEquals(label, listOf(event), events)
                events.clear()
            }
            for ((label, event) in listOf("连播" to "loop", "适应" to "aspect", "A-B" to "ab", "镜像" to "mirror",
                (if (spatial) "影院调暗" else "环境调暗") to "dim", "躺平听播" to "audio", "跳过片头" to "settings", "跳过片尾" to "settings", "跳过恰饭" to "sponsor",
                "统计" to "stats") + (if (spatial) listOf("全屏影院" to "stage", "独立窗口" to "settings") else emptyList())) {
                open("画面与工具")
                tap(label)
                if (event == "triple") tap("确认三连")
                assertEquals(label, listOf(event), events)
                events.clear()
            }
            assertEquals(30 to 15, settings.skipIntroSec to settings.skipOutroSec)
            assertEquals(spatial, settings.detachedPlayerWindow)
            for ((page, label, title) in listOf(
                Triple("常用", "发弹幕", "发送"), Triple("常用", "弹幕设置", "不透明度"),
            ) + (if (spatial) listOf(Triple("画面与工具", "3D · 2D", "3D 模式")) else emptyList()) + listOf(
                Triple("画面与工具", "定时", "睡前定时关闭"),
                Triple("画面与工具", "扫码接力", "手机接力 / 扫码分享"),
            )) {
                if (texts("常用").isEmpty()) tap(icon("更多功能").boundsInRoot.center)
                tap(page)
                tap(label)
                text(title)
                assertTrue(texts("常用").isEmpty())
            }
        }
    }

    @Test fun skipTilesShowTheSavedLengthAndWrapToOff() {
        val settings = mutableStateOf(AppSettings(skipIntroSec = 45, skipOutroSec = 90))
        val actions = object : BiliSpaceActions by data {
            override fun updateSettings(transform: (AppSettings) -> AppSettings) { settings.value = transform(settings.value) }
        }
        data.player = data.player.copy(isPlaying = false)
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = data.cinema, appSettings = settings.value)
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            // A length that is not one of the presets moves on to the next preset.
            for (label in listOf("片头 45秒", "片头 60秒", "片头 90秒", "片头 120秒", "跳过片头")) tap(label)
            text("片头 30秒")
            tap("片尾 90秒")
            text("跳过片尾")
            assertEquals(30 to 0, settings.value.skipIntroSec to settings.value.skipOutroSec)
        }
    }

    private val composerTargets = listOf("滚动", "顶部", "底部").map { it to 48f } +
        listOf("白", "粉", "金", "青", "绿", "紫").map { "${it}色弹幕" to 48f }

    private fun composerNode(label: String) = clickable(texts(label).firstOrNull() ?: nodes.first { it.describes(label) })

    @Test fun composerWrapsAtEveryWidth() {
        val size = mutableStateOf(DpSize(1000.dp, 400.dp))
        val frame = landscape(0, 1280, 800).asImageBitmap()
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Image(frame, "video", contentScale = ContentScale.Crop)
                Box(Modifier.wrapContentSize(Alignment.TopStart).size(size.value)) { DanmakuComposer(false) { _, _, _ -> } }
            }
        }) {
            for (width in listOf(320, 360, 418, 440, 480, 520, 599, 640, 700, 1000)) {
                size.value = DpSize(width.dp, 400.dp)
                settle()
                val bounds = composerTargets.map { (label, dp) -> assertTarget(composerNode(label), "$label at $width", dp) }
                for ((i, a) in bounds.withIndex()) assertTrue("Overlap at $width", bounds.drop(i + 1).none { it.overlaps(a) })
                val send = assertTarget(clickable(text("发送")), "发送 at $width", 48f)
                val field = nodes.single { it.config.contains(SemanticsActions.SetText) }.boundsInRoot
                assertTrue("Input is only ${field.width} at $width", field.width >= 160f && field.right <= send.left)
                assertTrue(bounds.all { it.bottom <= field.top })
                assertEquals("Rows at $width", if (width >= 640) 1 else if (width >= 418) 2 else 3,
                    bounds.map { it.top }.distinct().size)
                capture("v21_composer_$width", view.height, view.width)
            }
        }
    }

    private fun composerInPlayer() {
        val sent = mutableListOf<Triple<String, DanmakuMode, Int>>()
        val actions = object : BiliSpaceActions by data {
            override fun sendDanmaku(message: String, mode: DanmakuMode, colorRgb: Int) { sent += Triple(message, mode, colorRgb) }
        }
        data.player = data.player.copy(isPlaying = false, companionOpen = true)
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("发弹幕")
            capture("v21_composer_player_${view.width}x${view.height}", view.height, view.width)
            val body = scroller(texts("滚动").first())
            assertEquals("Every option is on screen", 0f, body.config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), 0f)
            composerTargets.forEach { (label, dp) -> assertTarget(composerNode(label), label, dp) }
            val send = assertTarget(clickable(text("发送")), "发送", 48f)
            assertTrue(send.bottom <= icon("播放进度条").boundsInRoot.top)
            tap("顶部")
            tap(composerNode("粉色弹幕").boundsInRoot.center)
            assertTrue(nodes.single { it.config.contains(SemanticsActions.SetText) }
                .config[SemanticsActions.SetText].action!!(AnnotatedString("好看")))
            settle()
            tap("发送")
            assertEquals(listOf(Triple("好看", DanmakuMode.TOP, 0xFB7299)), sent)
        }
    }

    @Test @Config(qualifiers = SHORT) fun composerInShortSplit() = composerInPlayer()
    @Test @Config(qualifiers = SPLIT) fun composerInMediumSplit() = composerInPlayer()
    @Test @Config(qualifiers = NARROW) fun composerInNarrowSplit() = composerInPlayer()

    private fun companion(tab: CompanionTab, open: String?, verify: (events: MutableList<String>) -> Unit) {
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun toggleCompanion(tab: CompanionTab?) { data.player = data.player.copy(companionTab = tab!!) }
            override fun retryComments() { events += "comments" }
            override fun loadMoreComments() { events += "more comments" }
            override fun retryRelated() { events += "related" }
            override fun openCommentThread(comment: CommentItem) { events += "thread ${comment.rpid}" }
            override fun loadMoreCommentReplies() { events += "more replies" }
            override fun openVideo(card: VideoCard) { events += "video ${card.bvid}" }
        }
        val callbacks = UiV2Callbacks(onOpenUploaderSpace = { mid, _ -> events += "uploader $mid" })
        data.player = data.player.copy(isPlaying = false, companionOpen = open != null, companionTab = tab)
        window({
            if (open != null) PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2Callbacks = callbacks,
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
            else BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                Box { CompanionPanel(data.player, actions, callbacks) }
            }
        }) {
            if (open != null) {
                useCompanion()
                tap(open)
            }
            verify(events)
        }
    }

    private fun retry(events: MutableList<String>, message: String, event: String) {
        settle()
        text(message)
        tap(assertTarget(clickable(text("重试")), "重试", 44f).center)
        assertEquals(message, listOf(event), events)
        events.clear()
    }

    private fun checkRelatedRetry(open: String?) {
        data.player = data.player.copy(relatedVideos = emptyList())
        companion(CompanionTab.RELATED, open) { retry(it, "暂无相关推荐", "related") }
    }

    @Test fun relatedRetryInCompanionWindow() = checkRelatedRetry(null)
    @Test @Config(qualifiers = SHORT) fun relatedRetryInShortSplit() = checkRelatedRetry("相关推荐")
    @Test fun relatedRetryInWideSplit() = checkRelatedRetry("相关推荐")

    private fun checkCommentsRetry(open: String?) {
        val root = data.player.comments.single()
        data.player = data.player.copy(comments = emptyList())
        companion(CompanionTab.COMMENTS, open) { events ->
            retry(events, "还没有评论，快来抢沙发", "comments")
            data.player = data.player.copy(commentsHasMore = true)
            retry(events, "暂时没有加载到评论", "more comments")
            data.player = data.player.copy(commentsLoadingMore = true)
            settle()
            assertTrue("No retry while loading", texts("重试").isEmpty())
            data.player = data.player.copy(activeCommentThread = CommentThreadState(root, hasMore = false))
            retry(events, "暂无回复", "thread ${root.rpid}")
            data.player = data.player.copy(activeCommentThread = CommentThreadState(root, hasMore = true))
            retry(events, "暂时没有加载到回复", "more replies")
        }
    }

    @Test fun commentsRetryInCompanionWindow() = checkCommentsRetry(null)
    @Test fun commentsRetryInWideSplit() = checkCommentsRetry("热评")

    private fun checkUploaderTarget(open: String?) {
        val card = data.cards[1].copy(authorMid = 7)
        data.player = data.player.copy(relatedVideos = listOf(card))
        companion(CompanionTab.RELATED, open) { events ->
            capture("v21_related_${view.width}_${open != null}", view.height, view.width)
            val name = text(card.authorName).boundsInRoot
            val target = assertTarget(clickable(text(card.authorName)), "uploader", 44f)
            // Aim beyond the glyphs in every direction. All of these used to open the video.
            for (point in listOf(name.center, Offset(name.center.x, target.top + 2), Offset(name.center.x, target.bottom - 2),
                Offset(target.right - 2, name.center.y))) tap(point)
            assertEquals(List(4) { "uploader 7" }, events)
            events.clear()
            tap(card.title)
            assertEquals(listOf("video ${card.bvid}"), events)
            // The merged node a headset announces names the action; the bare uploader name alone would not.
            val merged = (targetView as? RootForTest ?: view.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode.walk()
            val announced = merged.single { it.boundsInRoot == target }
            assertEquals(listOf("进入 UP 主 ${card.authorName} 的投稿空间"),
                announced.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    @Test fun uploaderTargetInCompanionWindow() = checkUploaderTarget(null)
    @Test fun uploaderTargetInWideSplit() = checkUploaderTarget("相关推荐")
    @Test @Config(qualifiers = SPLIT) fun uploaderTargetInMediumSplit() = checkUploaderTarget("相关推荐")
}
