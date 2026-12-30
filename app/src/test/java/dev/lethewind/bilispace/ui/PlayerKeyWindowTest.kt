package dev.lethewind.bilispace.ui

import android.app.Application
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real key events through the window. The Activity fallback runs only for events Compose left over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerKeyWindowTest : VisualWindowTest() {
    private val log = mutableListOf<String>()
    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun togglePlayPause() { log += "toggle"; data.togglePlayPause() }
        override fun seekRelative(deltaMs: Long) { log += "seek $deltaMs" }
        override fun closeCompanion() = toggleCompanion(null)
        override fun closePlayer() { log += "close" }
        override fun toggleCompanion(tab: CompanionTab?) {
            log += "companion"
            data.player = data.player.copy(companionOpen = tab != null)
        }
    }
    private val fallback = PlayerHostKeys({ data.browse.copy(player = data.player) }, actions) { log += "host back" }

    private fun send(action: Int, code: Int, meta: Int = 0) {
        val event = KeyEvent(0, 0, action, code, 0, meta)
        val activity = view.context as ComponentActivity
        if (targetView !== view) targetView.rootView.dispatchKeyEvent(event)
        else if (!activity.dispatchKeyEvent(event)) fallback.handle(event)
        settle(64)
    }

    private fun press(code: Int, meta: Int = 0): List<String> {
        log.clear()
        send(ACTION_DOWN, code, meta)
        assertEquals("Acts on release only", emptyList<String>(), log)
        send(ACTION_UP, code, meta)
        return log.toList()
    }

    private fun focused() = nodes.filter { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun focus(node: SemanticsNode) {
        val target = generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.RequestFocus) }
        view.requestFocusFromTouch()
        assertTrue(target.config[SemanticsActions.RequestFocus].action!!())
        settle(64)
        assertTrue(focused().any { it.id == target.id })
    }

    private fun assertPlaybackKeys() {
        assertEquals(listOf("seek 10000"), press(KEYCODE_DPAD_RIGHT))
        assertEquals(listOf("seek -10000"), press(KEYCODE_DPAD_LEFT))
        assertEquals(listOf("toggle"), press(KEYCODE_SPACE))
        assertEquals(listOf("toggle"), press(KEYCODE_BUTTON_A))
        assertMediaKeys()
    }

    private fun assertMediaKeys() {
        assertEquals(listOf("seek 10000"), press(KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(listOf("seek -10000"), press(KEYCODE_MEDIA_REWIND))
        assertEquals(listOf("toggle"), press(KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(listOf("toggle"), press(KEYCODE_MEDIA_PLAY_PAUSE))
    }

    private fun assertNavigationIsFree() {
        for (code in listOf(KEYCODE_SPACE, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_ENTER, KEYCODE_DPAD_CENTER)) {
            assertEquals(keyCodeToString(code), emptyList<String>(), press(code))
        }
    }

    private fun player(mode: UiPlayerHostMode, verify: () -> Unit) {
        data.player = data.player.copy(isOpen = true, isPlaying = false, error = null, companionOpen = false,
            inMainWindow = mode == UiPlayerHostMode.EMBEDDED)
        val content: @Composable () -> Unit = {
            PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = data.cinema.copy(hostMode = mode))
        }
        window(content, verify)
    }

    private fun everyKeyActsOnce(mode: UiPlayerHostMode) = player(mode) {
        assertPlaybackKeys()
        assertEquals(listOf("toggle"), press(KEYCODE_ENTER))
        assertEquals(emptyList<String>(), press(KEYCODE_DPAD_RIGHT, META_CTRL_ON or META_CTRL_LEFT_ON))
        // Even with the close button selected, arrows and Space belong to playback.
        focus(icon(if (mode == UiPlayerHostMode.EMBEDDED) "返回列表" else "关闭"))
        assertPlaybackKeys()
        assertEquals("Enter still activates the selected control", listOf("close"), press(KEYCODE_ENTER))
        assertEquals(listOf("close"), press(KEYCODE_BUTTON_B))
    }

    @Test fun standaloneWindowHandlesEveryKeyOnce() = everyKeyActsOnce(UiPlayerHostMode.STANDALONE)
    @Test fun embeddedPlayerHandlesEveryKeyOnce() = everyKeyActsOnce(UiPlayerHostMode.EMBEDDED)

    private fun openMenu() = tap(icon("更多功能").boundsInRoot.center)

    private fun menusKeepTheirKeys(mode: UiPlayerHostMode) = player(mode) {
        openMenu()
        assertNavigationIsFree()
        assertMediaKeys()
        // Enter may have picked a tile. B always closes the layer, never the player.
        assertEquals(emptyList<String>(), press(KEYCODE_BUTTON_B))
        assertTrue(texts("画面与工具").isEmpty())
        assertPlaybackKeys()
    }

    @Test fun standaloneMenuKeepsItsKeys() = menusKeepTheirKeys(UiPlayerHostMode.STANDALONE)
    @Test fun embeddedMenuKeepsItsKeys() = menusKeepTheirKeys(UiPlayerHostMode.EMBEDDED)

    private fun composerKeepsTyping(mode: UiPlayerHostMode) = player(mode) {
        openMenu()
        tap("发弹幕")
        tap(field().boundsInRoot.center)
        assertTrue(field().config[SemanticsProperties.Focused])
        assertNavigationIsFree()
        assertMediaKeys()
        assertTrue("Playback keys must not take the caret", field().config[SemanticsProperties.Focused])
        assertEquals(emptyList<String>(), press(KEYCODE_BUTTON_B))
        assertTrue(nodes.none { it.config.contains(SemanticsActions.SetText) })
        // The focused field is gone. The window has to take the keys back by itself.
        assertPlaybackKeys()
    }

    @Test fun standaloneComposerKeepsTyping() = composerKeepsTyping(UiPlayerHostMode.STANDALONE)
    @Test fun embeddedComposerKeepsTyping() = composerKeepsTyping(UiPlayerHostMode.EMBEDDED)

    @Test fun embeddedDetailsKeepSearchKeysUntilThePictureIsTapped() = player(UiPlayerHostMode.EMBEDDED) {
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.DANMAKU)
        settle()
        assertPlaybackKeys()
        useCompanion()
        tap(field().boundsInRoot.center)
        assertTrue(field().config[SemanticsProperties.Focused])
        assertNavigationIsFree()
        assertMediaKeys()
        val searchWindow = targetView
        usePlayer()
        tap(Offset(view.width * .2f, view.height * .4f))
        assertFalse(searchWindow.hasWindowFocus())
        assertPlaybackKeys()
        useCompanion()
        tap(field().boundsInRoot.center)
        assertEquals(listOf("companion"), press(KEYCODE_BUTTON_B))
        usePlayer()
        assertPlaybackKeys()
        assertEquals(listOf("close"), press(KEYCODE_BUTTON_B))
    }

    @Test fun standaloneCompanionWindowOnlyTakesMediaKeysAndBack() = player(UiPlayerHostMode.STANDALONE) {
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.DANMAKU)
        settle()
        val companion = WindowInspector.getGlobalWindowViews().single { it.rootView !== view.rootView && it.walkViews().any { v -> v is RootForTest } }
        companion.dispatchWindowFocusChanged(true)
        val content = companion.walkViews().first { it is RootForTest }
        (content as RootForTest).measureAndLayoutForTest()
        content.requestFocusFromTouch()
        settle()
        fun pressThere(code: Int): List<String> {
            log.clear()
            for (action in listOf(ACTION_DOWN, ACTION_UP)) companion.dispatchKeyEvent(KeyEvent(action, code))
            settle(64)
            return log.toList()
        }
        assertEquals(listOf("seek 10000"), pressThere(KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(listOf("toggle"), pressThere(KEYCODE_MEDIA_PLAY_PAUSE))
        for (code in listOf(KEYCODE_SPACE, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT)) {
            assertEquals(keyCodeToString(code), emptyList<String>(), pressThere(code))
        }
        assertEquals(listOf("companion"), pressThere(KEYCODE_BUTTON_B))
    }

    private fun View.walkViews(): Sequence<View> = sequence {
        yield(this@walkViews)
        if (this@walkViews is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walkViews())
    }

    @Test fun errorCardButtonsStayNavigable() = player(UiPlayerHostMode.STANDALONE) {
        data.player = data.player.copy(error = "网络异常")
        settle()
        assertNavigationIsFree()
    }

    @Test fun loginDialogAboveThePlayerSilencesPlaybackKeys() {
        data.player = data.player.copy(isOpen = true, isPlaying = false, inMainWindow = true)
        data.browse = data.browse.copy(player = data.player)
        window({
            MainBrowseWindow(data.browse.copy(player = data.player), actions, v2 = data.extra, v2Callbacks = data.callbacks,
                embeddedVideoSurface = {})
        }) {
            assertPlaybackKeys()
            data.openQrLogin()
            settle()
            assertTrue(data.browse.qrLogin.visible)
            assertNavigationIsFree()
            assertEquals(emptyList<String>(), press(KEYCODE_MEDIA_PLAY_PAUSE))
            assertEquals(listOf("host back"), press(KEYCODE_BUTTON_B))
            data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(visible = false))
            settle()
            assertPlaybackKeys()
        }
    }
}
