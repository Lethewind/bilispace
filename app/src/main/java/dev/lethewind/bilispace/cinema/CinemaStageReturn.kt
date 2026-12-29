package dev.lethewind.bilispace.cinema

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lethewind.bilispace.state.diagnostic

/** Draw directly in the Stage Activity, even when SpatialView or its attachments could not be built. */
@Composable
internal fun CinemaStageReturn(
    phase: CinemaStageHost.State?,
    onReturn: () -> Unit,
    finishHost: () -> Unit,
    onBack: () -> Unit = onReturn,
) {
    val recovery = phase == CinemaStageHost.State.Recovery
    val closing = phase == CinemaStageHost.State.Closing
    val message = when (phase) {
        null -> "影院会话已失效"
        CinemaStageHost.State.Recovery -> "影院未能关闭，请重试或安全返回窗口"
        CinemaStageHost.State.Closing -> "正在返回播放窗口"
        CinemaStageHost.State.SceneReady -> "正在等待视频画面，可使用下方播控"
        else -> "正在打开影院"
    }
    val local = closing || phase == null
    val action = if (local) finishHost else onReturn
    val back = if (local) finishHost else onBack
    val focus = remember { FocusRequester() }
    var held by remember { mutableStateOf<Int?>(null) }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler(onBack = back)
    LaunchedEffect(phase) {
        diagnostic("cinema host controls phase=$phase")
        runCatching { focus.requestFocus() }.onFailure { diagnostic("cinema host focus", it) }
    }
    Box(Modifier.fillMaxSize()
        .onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (key.keyCode != KeyEvent.KEYCODE_BACK && key.keyCode != KeyEvent.KEYCODE_BUTTON_B) {
                return@onPreviewKeyEvent false
            }
            if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) held = key.keyCode
            if (key.action == KeyEvent.ACTION_UP) {
                val accepted = !key.isCanceled && held == key.keyCode
                held = null
                if (accepted) back()
            }
            true
        }.focusRequester(focus).focusTarget(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.background(Color(0xF51B1E29), RoundedCornerShape(24.dp)).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            BasicText(message, style = TextStyle(color = Color.White, fontSize = 24.sp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ReturnButton(if (recovery) "重试关闭" else "返回窗口", action)
                if (recovery) ReturnButton("安全返回窗口", finishHost)
            }
        }
    }
}

@Composable
private fun ReturnButton(label: String, action: () -> Unit) {
    BasicText(
        label,
        modifier = Modifier.background(Color(0xFFFAFAFF), RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = action).padding(28.dp, 18.dp),
        style = TextStyle(color = Color(0xFF161922), fontSize = 24.sp),
    )
}
