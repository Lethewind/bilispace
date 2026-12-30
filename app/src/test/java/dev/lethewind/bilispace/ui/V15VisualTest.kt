package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentItem
import dev.lethewind.bilispace.model.CommentThreadState
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.SearchDuration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V15VisualTest : VisualWindowTest() {
    private val actions = object : BiliSpaceActions by data {
        override fun toggleCompanion(tab: CompanionTab?) {
            data.player = data.player.copy(companionOpen = !data.player.companionOpen)
        }

        override fun closeCompanion() = toggleCompanion(null)
        override fun openCommentThread(comment: CommentItem) {
            data.player = data.player.copy(activeCommentThread = CommentThreadState(comment, comment.topReplies))
        }

        override fun closeCommentThread() {
            data.player = data.player.copy(activeCommentThread = null)
        }

        override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) {
            data.player = data.player.copy(danmakuSettings = transform(data.player.danmakuSettings))
        }
    }

    private fun player(verify: () -> Unit) {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val extra = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        data.player = data.player.copy(isPlaying = false, danmakuList = emptyList())
        window({
            PlayerCinemaWindow(data.player, actions, v2 = extra, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }, verify)
    }

    private fun fullyVisible(label: String) {
        val node = text(label)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        val bounds = node.boundsInRoot
        assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1))
        repeat(layout.lineCount) { line ->
            assertFalse(layout.isLineEllipsized(line))
            assertTrue("Truncated $label", layout.getLineRight(line) <= bounds.width + 1)
        }
        assertTrue("Clipped $label at $bounds, expected ${layout.size}",
            bounds.width >= layout.size.width - 1 && bounds.height >= layout.size.height - 1)
    }

    @Test fun compactSplit() = verifySplit(720, 580)

    @Test @Config(qualifiers = "zh-rCN-w720dp-h580dp-land-hdpi")
    fun denseCompactSplit() = verifySplit(1080, 870)

    private fun verifySplit(width: Int, height: Int) {
        val sample = data.player.comments.single()
        val replies = (1..12).map { sample.copy(rpid = 10L + it, message = "第 ${it} 条子回复") }
        val root = sample.copy(message = "云海翻过山脊的镜头很美。", topReplies = replies, subReplyCount = replies.size)
        val second = sample.copy(rpid = 2, message = "这段延时拍了多久？")
        data.player = data.player.copy(companionOpen = true, comments = listOf(root, second))
        player {
            fullyVisible("收起详情")
            useCompanion()
            assertEquals(1, texts(data.player.detail!!.authorName).size)
            tap("热评")
            fullyVisible(root.message)
            fullyVisible(second.message)
            icon("选收藏夹")
            val hot = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }.boundsInRoot
            assertTrue(hot.height > height * .50f)
            capture("v15_hot_$width", height, width)
            tap("共 12 条回复")
            val back = "返回热评 · 12 条回复"
            fullyVisible(back)
            icon("关闭详情")
            listOf("三连", "热评", "收藏夹", "关注", "热门").forEach { assertTrue(texts(it).isEmpty()) }
            fullyVisible(root.message)
            fullyVisible(replies.first().message)
            val input = field().boundsInRoot
            val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            val viewport = list.boundsInRoot
            println("split ${width}x$height hot=$hot thread=$viewport input=$input details=${targetView.width}x${targetView.height}")
            assertTrue(viewport.height > height * .75f)
            assertTrue(viewport.top > text(back).boundsInRoot.bottom && viewport.bottom < input.top)
            capture("v15_thread_$width", height, width)
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(replies.size))
            settle()
            fullyVisible(replies.last().message)
            assertTrue(texts(root.message).none { !it.boundsInRoot.isEmpty })
            assertEquals(input, field().boundsInRoot)
            tap(back)
            fullyVisible(second.message)
            usePlayer()
            tap("收起详情")
            assertFalse(data.player.companionOpen)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w600dp-h500dp-land-mdpi")
    fun narrowSplitUsesIconsAndScrollsLongParent() {
        val root = data.player.comments.single().copy(message = "这是很长的主楼正文。".repeat(40))
        val reply = root.copy(rpid = 2, message = "主楼之后的回复")
        data.player = data.player.copy(companionOpen = true,
            activeCommentThread = CommentThreadState(root, listOf(reply)))
        player {
            fullyVisible("收起详情")
            useCompanion()
            val close = icon("关闭详情").boundsInRoot
            assertTrue(close.width >= 20f)
            val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(text(root.message).boundsInRoot.height > list.boundsInRoot.height * .65f)
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(1))
            settle()
            fullyVisible(reply.message)
            tap(close.center)
            assertFalse(data.player.companionOpen)
        }
    }

    @Test fun selectedDurationAndUploaderError() {
        data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = UiAppearanceMode.DARK))
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "music",
            searchResults = data.cards, searchDuration = SearchDuration.OVER_60)
        browse {
            settle(600)
            assertTrue(texts("「music」相关视频").isEmpty())
            capture("v15_filters", 580, 720)
            fullyVisible("60分以上")
            val filters = nodes.single { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
            assertTrue(filters.boundsInRoot.width > 480f)
            println("filters=${filters.boundsInRoot} duration=${text("60分以上").boundsInRoot}")
            assertTrue(filters.config[SemanticsActions.ScrollBy].action!!(-1000f, 0f))
            settle(1000)
            capture("v15_sort", 580, 720)
            fullyVisible("综合排序")

            val space = UiUploaderSpace(1, "旅人")
            val error = "加载投稿失败，请稍后重试"
            data.extra = data.extra.copy(uploaderSpace = space)
            data.browse = data.browse.copy(errorBanner = error)
            settle()
            text("暂时无法加载投稿列表")
            assertEquals(1, texts(error).size)
            capture("v15_space_error", 580, 720)
            data.extra = data.extra.copy(uploaderSpace = space.copy(videos = data.cards))
            settle()
            assertTrue(texts("暂时无法加载投稿列表").isEmpty())
            fullyVisible(error)
        }
    }

    @Test fun compactMoreMenu() = player {
        tap(icon("更多功能").boundsInRoot.center)
        listOf("弹幕与互动", "快捷操作", "前进 10 秒").forEach(::fullyVisible)
        tap("画面与工具")
        listOf("播放与画面", "工具与帮助", "手势指南").forEach(::fullyVisible)
        capture("v15_more", 580, 720)
        tap(icon("关闭更多功能").boundsInRoot.center)
        assertTrue(texts("更多功能").isEmpty())
    }

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
    fun danmakuFitsAndEditsFilters() = player {
        tap(icon("更多功能").boundsInRoot.center)
        tap("弹幕设置")
        listOf("不透明度", "100%", "字号", "显示区域", "速度", "极快", "同屏上限", "200",
            "弹幕类型", "顶部", "底部", "彩色", "管理屏蔽词（0）").forEach(::fullyVisible)
        assertTrue(text("同屏上限").boundsInRoot.left > text("100%").boundsInRoot.right)
        val scroll = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }.single()
        assertEquals(0f, scroll.maxValue(), 0f)
        capture("v15_danmaku", 800, 1280)
        tap("顶部")
        tap("彩色")
        assertFalse(data.player.danmakuSettings.showTop)
        assertFalse(data.player.danmakuSettings.showColor)
        tap("管理屏蔽词（0）")
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("剧透")))
        settle()
        tap("添加")
        assertEquals(listOf("剧透"), data.player.danmakuSettings.blockKeywords)
        tap(icon("移除屏蔽词 剧透").boundsInRoot.center)
        assertTrue(data.player.danmakuSettings.blockKeywords.isEmpty())
        tap("返回弹幕设置")
        fullyVisible("管理屏蔽词（0）")
    }
}
