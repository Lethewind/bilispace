package dev.lethewind.bilispace.ui

import android.app.Application
import android.view.KeyEvent
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentThreadState
import dev.lethewind.bilispace.model.CompanionTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The details window must close from every tab, by its button, by Back and from the player, and hand the focus back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompanionCloseTest : VisualWindowTest() {
    private val labels = listOf("简介", "选集", "弹幕", "热评", "相关推荐", "笔记")
    private var toggles = 0
    private var plays = 0
    private var closedPlayer = 0

    // Same transitions as BiliSpaceController, including the flip on toggleCompanion(null).
    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun toggleCompanion(tab: CompanionTab?) {
            toggles++
            val now = data.player
            data.player = now.copy(
                companionOpen = !now.companionOpen || tab != null && tab != now.companionTab,
                companionTab = tab ?: now.companionTab,
            )
        }
        override fun closeCompanion() { data.player = data.player.copy(companionOpen = false, activeCommentThread = null) }
        override fun closeCommentThread() { data.player = data.player.copy(activeCommentThread = null) }
        override fun togglePlayPause() { plays++ }
        override fun closePlayer() { closedPlayer++ }
    }

    private fun embedded(verify: () -> Unit) {
        data.player = data.player.copy(isOpen = true, isPlaying = false, inMainWindow = true, companionOpen = true,
            companionTab = CompanionTab.RELATED)
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
        }, verify)
    }

    private fun open(label: String) {
        usePlayer()
        if (!data.player.companionOpen) data.player = data.player.copy(companionOpen = true)
        settle()
        useCompanion()
        tap(label)
        assertTrue(label, data.player.companionOpen)
    }

    private fun assertPlayerHasFocus(label: String) {
        assertFalse("$label should be closed", data.player.companionOpen)
        usePlayer()
        assertTrue("$label: player lost the focus", view.hasFocus())
        plays = 0
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            view.rootView.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        }
        settle(64)
        assertEquals("$label: keys must reach the player", 1, plays)
        assertEquals(0, closedPlayer)
    }

    private fun closeByButton() = embedded {
        for (label in labels) {
            open(label)
            val close = icon("关闭详情").boundsInRoot
            val density = view.resources.displayMetrics.density
            assertTrue("$label: $close", close.left >= 0f && close.top >= 0f &&
                close.right <= targetView.width && close.bottom <= targetView.height)
            // The icon sits in the middle of its target, clear of the tab row below.
            assertTrue("$label: close covers the tabs", close.bottom <= text("简介").boundsInRoot.top)
            assertTrue(targetView.width / density >= 300f)
            for (action in listOf("点赞", "选收藏夹")) {
                val box = icon(action).boundsInRoot
                assertTrue("$label: $action at $box is pushed out", box.left >= 0f && box.right <= targetView.width)
                assertFalse("$label: $action under close", box.overlaps(close))
            }
            tap(close.center)
            assertPlayerHasFocus(label)
        }
    }

    @Test fun everyTabClosesByButton() = closeByButton()

    @Test @Config(qualifiers = "zh-rCN-w900dp-h500dp-land-mdpi")
    fun everyTabClosesByButtonInAShortWindow() = closeByButton()

    @Test fun everyTabClosesByBackAndGamepadB() = embedded {
        for (code in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B)) for (label in labels) {
            open(label)
            pressInDetails(code)
            assertPlayerHasFocus("$label ${KeyEvent.keyCodeToString(code)}")
        }
    }

    @Test fun backLeavesTheThreadBeforeTheWindow() = embedded {
        open("热评")
        val root = data.player.comments.first()
        data.player = data.player.copy(activeCommentThread = CommentThreadState(root, emptyList()))
        settle()
        pressInDetails(KeyEvent.KEYCODE_BACK)
        assertEquals(null, data.player.activeCommentThread)
        assertTrue(data.player.companionOpen)
        pressInDetails(KeyEvent.KEYCODE_BACK)
        assertPlayerHasFocus("thread")
    }

    @Test fun playerEntryClosesAnOpenWindowFromEveryTab() = embedded {
        for (label in labels) {
            open(label)
            usePlayer()
            toggles = 0
            tap("收起详情")
            assertEquals("Closing must not flip", 0, toggles)
            assertPlayerHasFocus(label)
            text("详情 / 评论")
        }
    }

    private fun pressInDetails(code: Int) {
        val window = targetView.rootView
        val now = android.os.SystemClock.uptimeMillis()
        window.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        if (window.isAttachedToWindow) window.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        settle()
    }
}
