package dev.lethewind.bilispace.ui

import android.app.Application
import android.view.KeyEvent
import android.view.KeyEvent.*
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.QrLoginState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayerKeyShortcutsTest {
    private val media = mapOf(
        KEYCODE_MEDIA_PLAY_PAUSE to PlayerShortcut.TogglePlay,
        KEYCODE_MEDIA_PLAY to PlayerShortcut.Play,
        KEYCODE_MEDIA_PAUSE to PlayerShortcut.Pause,
        KEYCODE_MEDIA_REWIND to PlayerShortcut.Rewind,
        KEYCODE_MEDIA_FAST_FORWARD to PlayerShortcut.Forward,
        KEYCODE_BUTTON_B to PlayerShortcut.Back,
    )
    private val navigation = mapOf(
        KEYCODE_SPACE to PlayerShortcut.TogglePlay,
        KEYCODE_BUTTON_A to PlayerShortcut.TogglePlay,
        KEYCODE_DPAD_LEFT to PlayerShortcut.Rewind,
        KEYCODE_DPAD_RIGHT to PlayerShortcut.Forward,
        KEYCODE_K to PlayerShortcut.TogglePlay,
        KEYCODE_J to PlayerShortcut.Rewind,
        KEYCODE_L to PlayerShortcut.Forward,
        KEYCODE_M to PlayerShortcut.ToggleMute,
        KEYCODE_D to PlayerShortcut.ToggleDanmaku,
        KEYCODE_LEFT_BRACKET to PlayerShortcut.SlowDown,
        KEYCODE_RIGHT_BRACKET to PlayerShortcut.SpeedUp,
        KEYCODE_C to PlayerShortcut.ToggleDetails,
        KEYCODE_G to PlayerShortcut.Storyboard,
        KEYCODE_A to PlayerShortcut.ToggleAudioOnly,
    )
    private val confirm = listOf(KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER, KEYCODE_DPAD_CENTER)

    @Test fun mediaKeysAlwaysActAndNavigationKeysYield() {
        for ((code, shortcut) in media) for (reserved in listOf(false, true)) {
            assertEquals(keyCodeToString(code), shortcut, playerShortcut(code, reserved))
        }
        for ((code, shortcut) in navigation) {
            assertEquals(keyCodeToString(code), shortcut, playerShortcut(code, navigationReserved = false))
            assertNull(keyCodeToString(code), playerShortcut(code, navigationReserved = true, nothingSelected = true))
        }
        for (code in confirm) {
            assertEquals(PlayerShortcut.TogglePlay, playerShortcut(code, navigationReserved = false, nothingSelected = true))
            assertNull("A selected control owns Enter", playerShortcut(code, navigationReserved = false))
            assertNull(playerShortcut(code, navigationReserved = true, nothingSelected = true))
        }
        for (code in listOf(KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_TAB, KEYCODE_BACK, KEYCODE_F, KEYCODE_VOLUME_UP)) {
            assertNull(playerShortcut(code, navigationReserved = false, nothingSelected = true))
        }
    }

    @Test fun activitiesOnlyPickUpKeysThatNeverNavigate() {
        fun state(open: Boolean = true, main: Boolean = true, login: Boolean = false) = MainBrowseUiState(
            player = PlayerUiState(isOpen = open, inMainWindow = main), qrLogin = QrLoginState(visible = login),
        )
        for ((code, shortcut) in media) {
            assertEquals(shortcut, hostShortcut(code, state()))
            val always = shortcut.takeIf { it == PlayerShortcut.Back }
            assertEquals(always, hostShortcut(code, state(open = false)))
            assertEquals(always, hostShortcut(code, state(login = true)))
        }
        for (code in navigation.keys + confirm) assertNull(keyCodeToString(code), hostShortcut(code, state()))
        // The browse window still drives a detached player with A, but arrows and Space browse.
        assertEquals(PlayerShortcut.TogglePlay, hostShortcut(KEYCODE_BUTTON_A, state(main = false)))
        assertNull(hostShortcut(KEYCODE_BUTTON_A, state(main = false, login = true)))
        for (code in navigation.keys - KEYCODE_BUTTON_A + confirm) assertNull(hostShortcut(code, state(main = false)))
    }

    @Test fun latchActsOncePerOwnedPress() {
        val latch = PlayerKeyLatch()
        var fired = 0
        fun send(action: Int, shortcut: PlayerShortcut? = PlayerShortcut.Forward, repeat: Int = 0, flags: Int = 0) =
            latch.handle(KeyEvent(0, 0, action, KEYCODE_DPAD_RIGHT, repeat, 0, 0, 0, flags), shortcut) { fired++ }

        assertFalse("Release without a press", send(ACTION_UP))
        assertTrue(send(ACTION_DOWN))
        assertTrue(send(ACTION_DOWN, repeat = 1))
        assertEquals(0, fired)
        assertTrue(send(ACTION_UP))
        assertFalse(send(ACTION_UP))
        assertEquals(1, fired)

        send(ACTION_DOWN)
        assertTrue(send(ACTION_UP, flags = FLAG_CANCELED))
        send(ACTION_DOWN)
        assertTrue("An owned press stays consumed after a menu opens", send(ACTION_UP, shortcut = null))
        send(ACTION_DOWN)
        assertFalse(send(ACTION_DOWN, shortcut = null))
        assertFalse("The menu owns the newer press", send(ACTION_UP))
        send(ACTION_DOWN)
        latch.clear()
        assertFalse(send(ACTION_UP))
        assertEquals(1, fired)
    }
}
