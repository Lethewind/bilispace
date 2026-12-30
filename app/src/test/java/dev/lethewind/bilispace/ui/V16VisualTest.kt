package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentThreadState
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.MainNavTab
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V16VisualTest : VisualWindowTest() {
    private val actions = object : BiliSpaceActions by data {
        override fun closePlayer() = fail("Dismissed player instead of overlay")
        override fun closeCommentThread() {
            data.player = data.player.copy(activeCommentThread = null)
        }
        override fun toggleCompanion(tab: CompanionTab?) {
            data.player = data.player.copy(companionOpen = tab != null, companionTab = tab ?: data.player.companionTab)
        }
        override fun toggleLike() {
            data.player = data.player.copy(detail = data.player.detail!!.copy(isLiked = true))
        }
        override fun seekRelative(deltaMs: Long) = data.seekTo(data.player.positionMs + deltaMs)
        override fun setAbLoopPoint() {
            data.player = data.player.copy(abLoopStartMs = data.player.positionMs, toastMessage = "已设置 A 点")
        }
        override fun cycleVideoAspectMode() {
            data.player = data.player.copy(toastMessage = "画面比例 · 填充")
        }
    }

    private fun player(verify: () -> Unit) {
        val frame = landscape(0, 1280, 800).asImageBitmap()
        val extra = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        data.player = data.player.copy(isPlaying = false, danmakuList = emptyList(), selectedQn = 116, playbackSpeed = 1.25f)
        window({
            PlayerCinemaWindow(data.player, actions, v2 = extra, videoSurface = {
                Image(frame, "video", it, contentScale = ContentScale.Crop)
            })
        }, verify)
    }

    private fun snapshot(name: String) = capture("v16_${name}_${view.width}", view.height, view.width)

    private fun fullyVisible(label: String): SemanticsNode {
        val node = text(label)
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(results))
        val layout = results.single()
        val bounds = node.boundsInRoot
        assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1))
        repeat(layout.lineCount) { line ->
            assertFalse(label, layout.isLineEllipsized(line))
            assertTrue("$label clipped at $bounds", layout.getLineRight(line) <= bounds.width + 1)
        }
        assertTrue("$label clipped at $bounds", bounds.width >= layout.size.width - 1 && bounds.height >= layout.size.height - 1)
        return node
    }

    private val dispatcher get() = (view.context as ComponentActivity).onBackPressedDispatcher

    private fun back() {
        assertTrue("No handler above the host", dispatcher.hasEnabledCallbacks())
        dispatcher.onBackPressed()
        settle()
        assertEquals(180000L, data.player.positionMs)
        assertTrue(data.player.isOpen)
    }

    private fun SemanticsNode.scroll(dy: Float) {
        assertTrue(config[SemanticsActions.ScrollBy].action!!(0f, dy))
        settle(900)
        // Flush the graphics layer transforms before reading clipped semantics bounds.
        val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        frame.recycle()
    }

    private fun scrollBody() = nodes.single {
        it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && !it.config.contains(SemanticsActions.ScrollToIndex)
    }

    private fun more() = tap(icon("更多功能").boundsInRoot.center)

    private fun checkControls(count: Int) {
        val canvas = icon("video").boundsInRoot
        val y = icon("更多功能").boundsInRoot.center.y
        val buttons = nodes.filter {
            it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.let { b ->
                b.left < canvas.right && y in b.top..b.bottom
            }
        }.map { it.boundsInRoot }.sortedBy { it.left }
        println("canvas=$canvas buttons=$buttons")
        assertEquals(count, buttons.size)
        assertTrue(buttons.all { it.width >= 52 && it.left >= canvas.left && it.right <= canvas.right })
        assertTrue(buttons.zipWithNext().all { (a, b) -> a.right <= b.left })
        assertTrue(buttons.last().contains(icon("更多功能").boundsInRoot.center))
        assertTrue(nodes.none { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) })
        fullyVisible("1080P60")
        fullyVisible("1.25x")
        icon("关闭弹幕")
        if (count >= 6) { icon("静音"); icon("摊开看（G）") }
        if (count == 12) {
            val like = if (data.player.detail!!.isLiked) "取消点赞" else "点赞"
            listOf("后退 10 秒", "前进 10 秒", like, "躺平听播", if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "compat3d") "调暗播放环境" else "全屏影院环境").forEach { icon(it) }
        }
    }

    private fun split(count: Int) {
        data.player = data.player.copy(companionOpen = true)
        player {
            checkControls(count)
            snapshot("split")
            tap("1.25x")
            text("播放速度")
            back()
            tap("1080P60")
            text("清晰度")
            back()
            if (count < 12) {
                more()
                scrollBody().scroll(1200f)
                snapshot("folded")
                tap("后退 10 秒")
                assertEquals(170000L, data.player.positionMs)
                tap("前进 10 秒")
                tap("点赞")
                assertTrue(data.player.detail!!.isLiked)
                back()
                useCompanion()
                for (label in listOf("热评", "选集")) {
                    tap(label)
                    val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }.boundsInRoot
                    println("$label viewport=$list")
                    assertTrue(list.height > view.height * .60f)
                    snapshot(if (label == "热评") "comments" else "parts")
                }
            }
            usePlayer()
            tap("收起详情")
            checkControls(count)
            snapshot("full")
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w480dp-h580dp-port-mdpi") fun narrow() = split(5)
    @Test fun small() = split(7)
    @Test @Config(qualifiers = "zh-rCN-w960dp-h640dp-land-mdpi") fun medium() = split(12)
    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi") fun large() = split(12)
    @Test @Config(qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi") fun wide() = split(12)

    @Test fun fixedHeadersAndBack() = player {
        for ((label, close) in listOf("扫码接力" to "关闭分享", "手势指南" to "关闭指南")) {
            more()
            tap("画面与工具")
            tap(label)
            val header = icon(close).boundsInRoot
            val title = if (label == "扫码接力") "手机接力 / 扫码分享" else "MR 手势与操作指南"
            val titleBounds = fullyVisible(title).boundsInRoot
            val body = scrollBody()
            val scroll = body.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(scroll.maxValue() > 0)
            assertTrue(header.bottom <= body.boundsInRoot.top)
            body.scroll(2000f)
            assertEquals(scroll.maxValue(), scroll.value(), 1f)
            assertEquals(header, icon(close).boundsInRoot)
            assertEquals(titleBounds, fullyVisible(title).boundsInRoot)
            snapshot(if (label == "扫码接力") "share" else "guide")
            back()
            assertFalse(nodes.any { it.describes(close) })
            assertFalse(dispatcher.hasEnabledCallbacks())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
    fun overlaysBeforeThreadBeforeHost() {
        data.player = data.player.copy(companionOpen = true, activeCommentThread = CommentThreadState(data.player.comments.single()))
        player {
            more()
            tap("画面与工具")
            tap("扫码接力")
            icon("关闭分享")
            back()
            assertFalse(nodes.any { it.describes("关闭分享") })
            more()
            tap("弹幕设置")
            tap("管理屏蔽词（0）")
            text("返回弹幕设置")
            back()
            text("管理屏蔽词（0）")
            back()
            assertTrue(texts("弹幕设置").isEmpty())
            assertNotNull(data.player.activeCommentThread)
            back()
            assertNull(data.player.activeCommentThread)
            useCompanion()
            text("热评")
            text(data.player.comments.single().message)
            assertFalse(dispatcher.hasEnabledCallbacks())
        }
    }

    @Test fun feedbackPaintsOverMore() = player {
        more()
        tap("画面与工具")
        for ((button, message) in listOf("A-B" to "已设置 A 点", "适应" to "画面比例 · 填充")) {
            tap(button)
            val toast = fullyVisible(message).boundsInRoot
            // The menu header holds feedback, above every tile and clear of the tabs.
            assertTrue(toast.bottom <= scrollBody().boundsInRoot.top)
            assertTrue(toast.right <= text("常用").boundsInRoot.left)
            // The solid pink dot beside the text must survive compositing over the dark menu.
            capture("v16_feedback_$button", view.height, view.width) { bitmap ->
                val dot = bitmap.getPixel(toast.left.toInt() - 14, toast.center.y.toInt())
                assertTrue("Occluded toast: ${dot.toUInt().toString(16)}", android.graphics.Color.red(dot) > 230)
            }
        }
    }

    @Test fun settingsAndPopular() {
        data.browse = data.browse.copy(activeTab = MainNavTab.POPULAR)
        browse {
            snapshot("popular")
            fullyVisible("知识")
            browseActions.openSettings()
            settle()
            fun settingsList() = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(settingsList().config[SemanticsActions.ScrollToIndex].action!!(1))
            settle()
            for ((label, name) in listOf("记忆上次播放进度（断点续播）" to "resume", "自动跳过片头" to "skip")) {
                for (i in 0..12) {
                    val list = settingsList()
                    val bounds = texts(label).firstOrNull()?.boundsInRoot
                    if (bounds != null && !bounds.isEmpty && bounds.top < list.boundsInRoot.center.y) break
                    list.scroll(160f)
                }
                fullyVisible(label)
                snapshot(name)
            }
            fullyVisible("提前跳过片尾")
            tap("120秒")
            assertEquals(120, data.browse.settings.skipIntroSec)
            tap("15秒")
            assertEquals(15, data.browse.settings.skipOutroSec)
        }
    }
}
