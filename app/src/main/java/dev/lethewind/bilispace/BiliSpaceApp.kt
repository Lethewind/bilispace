package dev.lethewind.bilispace

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.foundation.dsl.*
import com.pico.spatial.ui.platform.LocalStageImmersionManager
import com.pico.spatial.ui.platform.StageImmersionManager
import com.pico.spatial.ui.platform.resize.ContainerResizeType
import dev.lethewind.bilispace.cinema.CINEMA_STAGE_ID
import dev.lethewind.bilispace.cinema.CinemaStageScene
import dev.lethewind.bilispace.cinema.PASSTHROUGH_STAGE_ID
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.BiliVideoSurface
import dev.lethewind.bilispace.player.observePlaybackPress
import dev.lethewind.bilispace.player.StageDimming
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.WindowLocals
import dev.lethewind.bilispace.state.PLAYER_WINDOW_ID
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.state.trimImageCache
import dev.lethewind.bilispace.ui.*
import kotlinx.coroutines.delay

typealias VideoSurface = @Composable (Modifier) -> Unit

object BiliUiSlots {
    val mainWindowContent: @Composable (MainBrowseUiState, BiliSpaceActions, Modifier) -> Unit =
        { state, actions, modifier ->
            MainBrowseWindow(state = state, actions = actions, modifier = modifier)
        }
    val playerWindowContent: @Composable (PlayerUiState, BiliSpaceActions, VideoSurface, Modifier) -> Unit =
        { state, actions, surface, modifier ->
            PlayerCinemaWindow(
                state = state,
                actions = actions,
                videoSurface = surface,
                modifier = modifier,
            )
        }
}

class BiliSpaceApp : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimImageCache(level)
    }

    internal val controller by lazy { BiliSpaceController(this) }

    override fun onCreate() {
        super.onCreate()
        diagnostic("application start")
        launch {
            Stage(
                id = CINEMA_STAGE_ID,
                immersion = Immersion(default = 100, min = 0, max = 100),
            ) { CinemaStageScene(controller, mixed = false) }
            Stage(
                id = PASSTHROUGH_STAGE_ID,
                immersion = Immersion(default = 0, min = 0, max = 100),
                brightness = Brightness.Dim,
            ) { CinemaStageScene(controller, mixed = true) }
            DefaultWindowContainer {
                controller.WindowLocals {
                    val state by controller.state.collectAsState()
                    val callbacks = remember(controller) { controller.toUiV2Callbacks() }
                    DisposableEffect(controller) {
                        onDispose {
                            controller.dismissQrLogin()
                            val player = controller.state.value.player
                            if (player.inMainWindow && !player.theaterStageActive) controller.closePlayer()
                        }
                    }
                    val login = state.qrLogin
                    if (login.visible && login.method == LoginMethod.WEB_LOGIN && login.status == QrLoginStatus.ERROR) {
                        LaunchedEffect(login) {
                            Toast.makeText(this@BiliSpaceApp, login.message + "，请关闭登录窗口后重试", Toast.LENGTH_LONG).show()
                        }
                    }
                    val embedded = state.player.isOpen && state.player.inMainWindow
                    val engine = controller.media
                    val displayState = remember(state) {
                        val player = state.player.withSubtitleSafeDanmaku()
                        if (player === state.player) state else state.copy(player = player)
                    }
                    val extra = remember(state) { state.toUiV2Extra() }
                    Box(Modifier.windowConstraints(minWidth = 720.dp, minHeight = 480.dp).fillMaxSize()) {
                        if (embedded) {
                            CinemaDimming(state.player.theaterDimming && !state.player.theaterStageActive)
                        }
                        MainBrowseWindow(
                            state = displayState,
                            actions = controller.windowActions,
                            modifier = Modifier.fillMaxSize().observePlaybackPress(engine.takeIf { embedded }),
                            v2 = extra,
                            v2Callbacks = callbacks,
                            embeddedVideoSurface = if (embedded && engine != null && !state.player.theaterStageActive) {
                                { surfaceModifier -> BiliVideoSurface(engine, surfaceModifier) }
                            } else if (embedded) {
                                { surfaceModifier -> Box(surfaceModifier.background(Color.Black)) }
                            } else {
                                null
                            },
                        )
                        if (!embedded && state.player.isOpen && state.player.theaterDimming && !state.player.theaterStageActive) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)))
                        }
                    }
                }
            }
            WindowContainer(
                id = PLAYER_WINDOW_ID,
                resizeType = ContainerResizeType.ContentSize,
                defaultSize = WindowContainerSize(width = 1360.dp, height = 910.dp),
                form = Form.Planar,
                worldScale = WorldScale.Dynamic,
                enableMaterialBackground = false,
            ) {
                controller.WindowLocals {
                    val state by controller.state.collectAsState()
                    val callbacks = remember(controller) { controller.toUiV2Callbacks() }
                    DisposableEffect(controller) {
                        onDispose { controller.windowDisposed() }
                    }
                    val engine = controller.media
                    if (state.player.isOpen && !state.player.inMainWindow && engine != null) {
                        CinemaDimming(state.player.theaterDimming && !state.player.theaterStageActive)
                        val displayState = remember(state.player) { state.player.withSubtitleSafeDanmaku() }
                        val extra = remember(state.player, state.settings, state.watchLaterCount, state.user) {
                            state.player.toUiV2Extra(
                                settings = state.settings,
                                hostMode = UiPlayerHostMode.STANDALONE,
                                watchLaterCount = state.watchLaterCount,
                                user = state.user,
                            )
                        }
                        PlayerCinemaWindow(
                            state = displayState,
                            actions = controller.windowActions,
                            videoSurface = if (!state.player.theaterStageActive) {
                                { surfaceModifier -> BiliVideoSurface(engine, surfaceModifier) }
                            } else {
                                { surfaceModifier -> Box(surfaceModifier.background(Color.Black)) }
                            },
                            modifier = Modifier.fillMaxSize().observePlaybackPress(engine),
                            v2 = extra,
                            v2Callbacks = callbacks,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaDimming(enabled: Boolean) {
    if (!enabled) return
    val context = LocalContext.current
    val manager: StageImmersionManager? = LocalStageImmersionManager.current
    val stage = remember(manager) {
        runCatching {
            manager?.let { StageDimming.connect(it, it.currentImmersionLevel.intValue, it.immersionMaxLevel) }
        }.getOrNull()
    }
    var fallback by remember(stage) { mutableStateOf(stage == null) }
    if (stage != null && !fallback) {
        DisposableEffect(stage) { onDispose { stage.restore() } }
        LaunchedEffect(stage) {
            diagnostic("dimming stage")
            val steps = (stage.maximum - stage.original).coerceAtMost(12)
            for (step in 1..steps) {
                val level = stage.original + (stage.maximum - stage.original).toLong() * step / steps
                if (!stage.apply(level.toInt())) {
                    fallback = true
                    break
                }
                delay(24)
            }
        }
    } else DisposableEffect(context) {
        diagnostic("dimming window")
        val host = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
        val flag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
        val previous = host?.attributes?.dimAmount
        val hadFlag = host != null && host.attributes.flags and flag != 0
        if (host != null) runCatching {
            host.setDimAmount(0.65f)
            host.addFlags(flag)
        }
        onDispose {
            if (host != null) runCatching {
                previous?.let(host::setDimAmount)
                if (!hadFlag) host.clearFlags(flag)
            }
        }
    }
}
