package dev.lethewind.bilispace.ui

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalWindowInfo
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.PlayerUiState

// =====================================================================================
//  Playback keys, shared by every window that can show the player.
//
//  The standalone cinema window runs in PICO's SpatialStubActivity, so keys must be handled
//  inside Compose. The Activities only pick up what no composition consumed.
// =====================================================================================

internal enum class PlayerShortcut {
    TogglePlay, Play, Pause, Rewind, Forward, Back, ToggleMute, ToggleDanmaku, SlowDown, SpeedUp, ToggleDetails, Storyboard, ToggleAudioOnly,
}

private const val SeekStepMs = 10_000L

/**
 * [navigationReserved]: a text field, menu, dialog or side panel needs Space, arrows, Enter, A,
 * letters and symbols for itself.
 * [nothingSelected]: no control holds the focus, so Enter has nothing else to activate.
 */
internal fun playerShortcut(keyCode: Int, navigationReserved: Boolean, nothingSelected: Boolean = false): PlayerShortcut? =
    when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> PlayerShortcut.TogglePlay
        KeyEvent.KEYCODE_MEDIA_PLAY -> PlayerShortcut.Play
        KeyEvent.KEYCODE_MEDIA_PAUSE -> PlayerShortcut.Pause
        KeyEvent.KEYCODE_MEDIA_REWIND -> PlayerShortcut.Rewind
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> PlayerShortcut.Forward
        KeyEvent.KEYCODE_BUTTON_B -> PlayerShortcut.Back
        else -> if (navigationReserved) null else when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_BUTTON_A -> PlayerShortcut.TogglePlay
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_J -> PlayerShortcut.Rewind
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_L -> PlayerShortcut.Forward
            KeyEvent.KEYCODE_M -> PlayerShortcut.ToggleMute
            KeyEvent.KEYCODE_D -> PlayerShortcut.ToggleDanmaku
            KeyEvent.KEYCODE_LEFT_BRACKET -> PlayerShortcut.SlowDown
            KeyEvent.KEYCODE_RIGHT_BRACKET -> PlayerShortcut.SpeedUp
            KeyEvent.KEYCODE_C -> PlayerShortcut.ToggleDetails
            KeyEvent.KEYCODE_G -> PlayerShortcut.Storyboard
            KeyEvent.KEYCODE_A -> PlayerShortcut.ToggleAudioOnly
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER ->
                PlayerShortcut.TogglePlay.takeIf { nothingSelected }
            else -> null
        }
    }

/** One card of the guide. [bindings] ties its wording to [playerShortcut]: a test compares both for every key code. */
internal class PlayerShortcutHint(val keys: List<String>, val effect: String, val bindings: Map<Int, PlayerShortcut>)

internal val playerShortcutHints: List<PlayerShortcutHint> = listOf(
    PlayerShortcutHint(listOf("空格", "K", "手柄 A"), "播放或暂停", mapOf(
        KeyEvent.KEYCODE_SPACE to PlayerShortcut.TogglePlay,
        KeyEvent.KEYCODE_K to PlayerShortcut.TogglePlay,
        KeyEvent.KEYCODE_BUTTON_A to PlayerShortcut.TogglePlay,
    )),
    PlayerShortcutHint(listOf("←", "→", "J", "L"), "← 和 J 后退、→ 和 L 快进 ${SeekStepMs / 1000} 秒", mapOf(
        KeyEvent.KEYCODE_DPAD_LEFT to PlayerShortcut.Rewind,
        KeyEvent.KEYCODE_DPAD_RIGHT to PlayerShortcut.Forward,
        KeyEvent.KEYCODE_J to PlayerShortcut.Rewind,
        KeyEvent.KEYCODE_L to PlayerShortcut.Forward,
    )),
    PlayerShortcutHint(listOf("Enter", "方向键中键"), "没有选中按钮时，播放或暂停", mapOf(
        KeyEvent.KEYCODE_ENTER to PlayerShortcut.TogglePlay,
        KeyEvent.KEYCODE_NUMPAD_ENTER to PlayerShortcut.TogglePlay,
        KeyEvent.KEYCODE_DPAD_CENTER to PlayerShortcut.TogglePlay,
    )),
    PlayerShortcutHint(listOf("[", "]"), "降低、提高一档播放倍速", mapOf(
        KeyEvent.KEYCODE_LEFT_BRACKET to PlayerShortcut.SlowDown,
        KeyEvent.KEYCODE_RIGHT_BRACKET to PlayerShortcut.SpeedUp,
    )),
    PlayerShortcutHint(listOf("M"), "静音或取消静音", mapOf(KeyEvent.KEYCODE_M to PlayerShortcut.ToggleMute)),
    PlayerShortcutHint(listOf("D"), "开启或关闭弹幕", mapOf(KeyEvent.KEYCODE_D to PlayerShortcut.ToggleDanmaku)),
    PlayerShortcutHint(listOf("C"), "展开或收起详情栏", mapOf(KeyEvent.KEYCODE_C to PlayerShortcut.ToggleDetails)),
    PlayerShortcutHint(listOf("G"), "摊开看画面墙，再按收起", mapOf(KeyEvent.KEYCODE_G to PlayerShortcut.Storyboard)),
    PlayerShortcutHint(listOf("A"), "开启或退出躺平听播", mapOf(KeyEvent.KEYCODE_A to PlayerShortcut.ToggleAudioOnly)),
    PlayerShortcutHint(listOf("手柄 B"), "返回上一层", mapOf(KeyEvent.KEYCODE_BUTTON_B to PlayerShortcut.Back)),
    PlayerShortcutHint(listOf("播放/暂停", "播放", "暂停"), "媒体键，控制播放与暂停", mapOf(
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to PlayerShortcut.TogglePlay,
        KeyEvent.KEYCODE_MEDIA_PLAY to PlayerShortcut.Play,
        KeyEvent.KEYCODE_MEDIA_PAUSE to PlayerShortcut.Pause,
    )),
    PlayerShortcutHint(listOf("快退", "快进"), "媒体键，后退、快进 ${SeekStepMs / 1000} 秒", mapOf(
        KeyEvent.KEYCODE_MEDIA_REWIND to PlayerShortcut.Rewind,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to PlayerShortcut.Forward,
    )),
)

internal const val PlayerShortcutNote =
    "输入文字、打开菜单或使用详情栏时，空格、方向键、Enter、字母键、符号键和手柄 A 留给当前控件，媒体键和手柄 B 仍可用。" +
        "按住 Ctrl、Alt 或 Meta 时也是如此。"

/** Keys left over in an Activity. Navigation keys stay with the focus system. */
internal fun hostShortcut(keyCode: Int, state: MainBrowseUiState): PlayerShortcut? = when {
    keyCode == KeyEvent.KEYCODE_BUTTON_B -> PlayerShortcut.Back
    !state.player.isOpen || state.qrLogin.visible -> null
    // The browse window can still drive a player that lives in its own window.
    keyCode == KeyEvent.KEYCODE_BUTTON_A && !state.player.inMainWindow -> PlayerShortcut.TogglePlay
    else -> playerShortcut(keyCode, navigationReserved = true)
}

private fun BiliSpaceActions.perform(
    shortcut: PlayerShortcut,
    player: PlayerUiState,
    back: () -> Unit,
    storyboard: () -> Unit = {},
) {
    when (shortcut) {
        PlayerShortcut.TogglePlay -> togglePlayPause()
        PlayerShortcut.Play -> if (!player.playbackActive) togglePlayPause()
        PlayerShortcut.Pause -> if (player.playbackActive) togglePlayPause()
        PlayerShortcut.Rewind -> seekRelative(-SeekStepMs)
        PlayerShortcut.Forward -> seekRelative(SeekStepMs)
        PlayerShortcut.Back -> back()
        // Mute shows its own message. The control bar, woken by every key, shows the danmaku switch and the speed.
        PlayerShortcut.ToggleMute -> toggleMute()
        PlayerShortcut.ToggleDanmaku -> updateDanmakuSettings { it.copy(enabled = !it.enabled) }
        PlayerShortcut.SlowDown -> adjacentSpeed(player.playbackSpeed, faster = false)?.let(::setPlaybackSpeed)
        PlayerShortcut.SpeedUp -> adjacentSpeed(player.playbackSpeed, faster = true)?.let(::setPlaybackSpeed)
        PlayerShortcut.ToggleDetails -> if (player.companionOpen) closeCompanion() else toggleCompanion(null)
        // The wall belongs to the player window that has the focus.
        PlayerShortcut.Storyboard -> storyboard()
        PlayerShortcut.ToggleAudioOnly -> toggleAudioOnlyMode()
    }
}

/**
 * Consumes a whole press and acts once, on release. A release whose press went elsewhere is left alone,
 * so a press that crosses from one handler to another never fires twice.
 */
internal class PlayerKeyLatch {
    private val pressed = mutableSetOf<Int>()

    fun clear() = pressed.clear()

    fun handle(event: KeyEvent, shortcut: PlayerShortcut?, perform: (PlayerShortcut) -> Unit): Boolean = when (event.action) {
        KeyEvent.ACTION_DOWN -> {
            if (shortcut == null) pressed.remove(event.keyCode)
            else if (event.repeatCount == 0) pressed.add(event.keyCode)
            shortcut != null
        }
        KeyEvent.ACTION_UP -> pressed.remove(event.keyCode).also { owned ->
            if (owned && shortcut != null && !event.isCanceled) perform(shortcut)
        }
        else -> false
    }
}

/** Fallback for an Activity's onKeyDown / onKeyUp, which only see events Compose did not consume. */
internal class PlayerHostKeys(
    private val state: () -> MainBrowseUiState,
    private val actions: BiliSpaceActions,
    private val back: () -> Unit,
) {
    private val latch = PlayerKeyLatch()

    fun clear() = latch.clear()

    fun handle(event: KeyEvent): Boolean {
        val current = state()
        return latch.handle(event, hostShortcut(event.keyCode, current)) {
            actions.perform(it, current.player, back)
        }
    }
}

/** True while the host draws a dialog above the embedded player. The player then leaves every key alone. */
internal val LocalPlayerCovered = compositionLocalOf { false }

@Stable
internal class PlayerKeyFocus {
    val requester = FocusRequester()
    val latch = PlayerKeyLatch()
    var hasFocus by mutableStateOf(false)
    /** The window itself is focused, not one of its controls. */
    var nothingSelected = false
}

/**
 * Compose only delivers keys along the focus path. The window therefore keeps the focus itself whenever
 * none of its controls does: on open, and after a focused control or panel disappears.
 */
@Composable
internal fun Modifier.playerKeyShortcuts(
    focus: PlayerKeyFocus,
    player: PlayerUiState,
    actions: BiliSpaceActions,
    navigationReserved: () -> Boolean,
    onBack: () -> Unit,
    onHandled: () -> Unit,
    onStoryboard: () -> Unit = {},
): Modifier {
    val enabled = !LocalPlayerCovered.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focus, enabled, windowFocused) {
        if (!windowFocused) focus.latch.clear()
        if (enabled && windowFocused) snapshotFlow { focus.hasFocus }.collect { held ->
            if (!held) focus.requester.requestFocus()
        }
    }
    val perform by rememberUpdatedState<(PlayerShortcut) -> Unit> { shortcut ->
        onHandled()
        actions.perform(shortcut, player, onBack, onStoryboard)
    }
    return onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        val shiftBlocked = native.isShiftPressed &&
            (native.keyCode == KeyEvent.KEYCODE_LEFT_BRACKET || native.keyCode == KeyEvent.KEYCODE_RIGHT_BRACKET)
        val shortcut = if (!enabled) null else playerShortcut(
            native.keyCode,
            // Ctrl / Alt / Meta combinations (and Shift+bracket symbols) are never playback keys.
            navigationReserved = native.isCtrlPressed || native.isAltPressed || native.isMetaPressed ||
                shiftBlocked || navigationReserved(),
            nothingSelected = focus.nothingSelected,
        )
        focus.latch.handle(native, shortcut) { perform(it) }
    }.focusRequester(focus.requester).onFocusChanged {
        focus.hasFocus = it.hasFocus
        focus.nothingSelected = it.isFocused
    }.focusTarget()
}
