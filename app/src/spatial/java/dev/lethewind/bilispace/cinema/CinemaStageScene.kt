package dev.lethewind.bilispace.cinema

import android.opengl.EGL14
import android.app.Activity
import android.content.Intent
import android.os.Looper
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.VideoSize
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.ui.foundation.annotation.ExperimentalSpatialUIApi
import com.pico.spatial.ui.foundation.content.AttachmentPanelStyle
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.detectSpatialScaleGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.foundation.spatialhittest.enableSpatialHittestProvider
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.LaunchActivity
import dev.lethewind.bilispace.player.DanmakuRenderMode
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.BindWindowBackDispatcher
import dev.lethewind.bilispace.state.WindowLocals
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.state.findActivity
import dev.lethewind.bilispace.ui.DanmakuEngine
import dev.lethewind.bilispace.ui.DanmakuVSyncClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

private const val CONTROLS = "cinema-controls"
private const val DANMAKU = "cinema-danmaku"
private const val VIDEO = "cinema-video"
private val videoWidth = 1280.dp

@Composable
internal fun CinemaStageScene(controller: BiliSpaceController, mixed: Boolean, requestId: String?) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalActivity.current ?: lifecycleOwner as? Activity ?: context.findActivity()
    val lifecycle = lifecycleOwner.lifecycle
    val owner = remember(controller, requestId, mixed, lifecycle) { Any() }
    var session by remember(owner) { mutableStateOf<StageSession?>(null) }
    var attempted by remember(owner) { mutableStateOf(false) }

    // Claim only after Compose commits. An abandoned composition must not reserve the session.
    DisposableEffect(owner) {
        diagnostic("cinema onStageCreated mixed=$mixed hasRequest=${requestId != null} activity=${activity != null}")
        val claimed = controller.claimCinemaSession(requestId, mixed, owner)
        session = claimed
        attempted = true
        val observer = LifecycleEventObserver { _, event ->
            claimed?.log("host lifecycle event=$event")
            when (event) {
                Lifecycle.Event.ON_START -> controller.onForegroundTokenStarted(owner)
                Lifecycle.Event.ON_STOP -> controller.onForegroundTokenStopped(owner)
                else -> Unit
            }
        }
        if (claimed != null) lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.onForegroundTokenStopped(owner)
            claimed?.releaseOwner(owner, activity?.isChangingConfigurations == true)
        }
    }

    // Never call the SDK's global closeStage from a stale Activity. It might find a newer Stage.
    val finishHost: () -> Unit = {
        diagnostic("cinema safe return local=${activity != null}")
        runCatching {
            if (activity != null && activity !is LaunchActivity) {
                activity.finish()
            } else {
                context.startActivity(Intent(context, LaunchActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }.onFailure { diagnostic("cinema safe return failed", it) }
    }
    val stage = session
    if (stage == null) {
        if (attempted) CinemaStageReturn(null, finishHost, finishHost)
        return
    }
    BindWindowBackDispatcher(controller.backLayers)
    val phase by stage.phase.collectAsState()
    var retired by remember(stage) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        if (!retired && !stage.exitRequested) {
            CinemaSpatialContent(controller, stage, owner, activity, onRetire = { retired = true })
        }
        if (retired || phase != CinemaStageHost.State.Presenting) {
            CinemaStageReturn(phase, controller::exitCinemaStage, finishHost) {
                val dispatcher = controller.backLayers.dispatcher
                if (phase == CinemaStageHost.State.SceneReady && dispatcher.hasEnabledCallbacks()) {
                    dispatcher.onBackPressed()
                } else {
                    controller.exitCinemaStage()
                }
            }
        }
    }
}

@OptIn(ExperimentalSpatialUIApi::class)
@Composable
private fun CinemaSpatialContent(
    controller: BiliSpaceController,
    stage: StageSession,
    owner: Any,
    activity: Activity?,
    onRetire: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scene = remember(stage) {
        runCatching { CinemaScene(stage) }.onFailure { stage.log("init", it) }.getOrNull()
    }
    if (scene == null) {
        LaunchedEffect(stage) { if (stage.owns(owner)) stage.onFailed() }
        return
    }
    val converter = LocalPhysicalLengthConverter.current
    val view = LocalView.current
    LaunchedEffect(converter) {
        cinemaOptional("controls metrics") {
            val width = converter.dpToLength(CINEMA_CONTROLS_PANEL_WIDTH_DP.dp, LengthUnit.Meters)
            val height = converter.dpToLength(CINEMA_CONTROLS_PANEL_HEIGHT_DP.dp, LengthUnit.Meters)
            stage.log("controls density=${converter.density} fontScale=${converter.fontScale} " +
                "widthM=$width heightM=$height")
        }
    }
    val wake = remember { mutableIntStateOf(0) }
    val outsideTaps = remember { mutableIntStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var built by remember(stage) { mutableStateOf(false) }
    var aligned by remember(stage) { mutableStateOf(false) }
    var ready by remember(stage) { mutableStateOf(false) }
    var curved by remember(stage) { mutableStateOf(false) }
    var danmakuLayout by remember(stage) {
        mutableStateOf(computeCinemaDanmakuLayout(1f, DEFAULT_ASPECT))
    }
    // True while the curved layer draws the lines; the panel then only handles wake input.
    var arcDrawing by remember(stage) { mutableStateOf(false) }
    val arcEngine = remember(stage) { DanmakuEngine() }
    LaunchedEffect(arcEngine, controller) {
        controller.state.map { it.player.danmakuList }.distinctUntilChanged()
            .collect { list -> arcEngine.setSource(list.sortedBy { it.timeMs }) }
    }
    LaunchedEffect(arcEngine, controller) {
        controller.playbackPositionMs.collect { arcEngine.onPositionReported(it, System.nanoTime()) }
    }
    LaunchedEffect(arcEngine, controller) {
        controller.state.map { (it.player.isPlaying && !it.player.isBuffering) to it.player.playbackSpeed }
            .distinctUntilChanged()
            .collect { (playing, speed) -> arcEngine.clock.setPlayback(playing, speed, System.nanoTime()) }
    }
    DisposableEffect(stage, scene) {
        stage.releaseScene = scene::dispose
        stage.retirePanels = onRetire
        onDispose {
            stage.retirePanels = null
            if (stage.exitRequested || stage.phase.value == CinemaStageHost.State.Closing) stage.onPanelsDetached()
        }
    }

    fun fail(e: Exception) {
        if (e is CancellationException) throw e
        if (stage.owns(owner)) {
            stage.log("scene failed", e)
            stage.onFailed()
        }
    }

    // The controller publishes a player state after replacing media. Keep the same
    // attachment across replacements, resizing only when the new video warrants it.
    val engine by remember(controller) {
        controller.state.map { controller.media }.distinctUntilChanged()
    }.collectAsState(initial = controller.media)
    DisposableEffect(engine, arcDrawing) {
        val current = engine
        current?.danmakuMode = if (arcDrawing) DanmakuRenderMode.CINEMA_ARC else DanmakuRenderMode.CINEMA_PANEL
        onDispose { current?.danmakuMode = DanmakuRenderMode.WINDOW }
    }
    val gesture = remember(scene) { CinemaScaleGesture() }
    val window = LocalWindowInfo.current
    DisposableEffect(lifecycle, gesture) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) gesture.setAdjustmentMode(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            gesture.setAdjustmentMode(false)
        }
    }
    val session = remember(controller) {
        controller.state.map { it.player.scaleSession() }.distinctUntilChanged()
    }.collectAsState(initial = null).value
    LaunchedEffect(session, window.isWindowFocused) {
        if (session == null || !window.isWindowFocused) gesture.setAdjustmentMode(false)
        gesture.cancel()
        gesture.finishPanel(commit = false)
    }
    val target = if (ready) scene.screenTarget else null
    fun wakeFromPanel() {
        if (!controlsVisible && !gesture.adjusting && stage.owns(owner) && gesture.canTap()) wake.intValue++
    }
    val modifier = Modifier.fillMaxSize()
    val input = when {
        !ready -> modifier
        !gesture.adjusting -> modifier.pointerInput(scene) {
            detectSpatialTapGesture(context, scene.tapTarget) { value ->
                val hit = scene.hit(value.targetEntity)
                val accepted = hit.canWake && gesture.canTap() && stage.owns(owner) &&
                    (hit != CinemaHit.Danmaku || !controlsVisible)
                stage.log("tap target=$hit accepted=$accepted")
                if (accepted) {
                    outsideTaps.intValue++
                    wake.intValue++
                }
            }
        }
        target == null || session == null || !window.isWindowFocused -> modifier
        else -> modifier.pointerInput(context, target, session, engine) {
            fun valid() = gesture.adjusting && window.isWindowFocused &&
                controller.media === engine && controller.state.value.player.scaleSession() == session
            try {
                detectSpatialScaleGesture(context, target,
                    onScaleStart = {
                        stage.log("scale start accepted=${valid()}")
                        if (valid()) gesture.begin(controller.state.value.player.cinemaScreenScale)
                    },
                    onScaleEnd = {
                        stage.log("scale end accepted=${valid()}")
                        if (valid()) gesture.finish(controller::setCinemaScreenScale) else gesture.cancel()
                    },
                    onScaleCancel = { stage.log("scale cancel"); gesture.cancel() },
                ) { value ->
                    if (valid()) gesture.adjust(value.scaleValue) else gesture.cancel()
                }
            } finally {
                gesture.cancel()
            }
        }
    }
    SpatialView(
        modifier = input,
        attachments = {
            AttachmentPanel(
                VIDEO,
                style = AttachmentPanelStyle(
                    backgroundMaterial = Material.None,
                    highlight = MaterialHighlight.Hidden,
                ),
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ) {
                val wakeEnabled = !controlsVisible && !gesture.adjusting
                AndroidView(
                    modifier = Modifier.size(videoWidth, videoWidth / DEFAULT_ASPECT)
                        .enableSpatialHittestProvider(wakeEnabled),
                    factory = {
                        CinemaPanelView(it, scene::available, scene::updated, scene::detached, ::fail)
                    },
                    onRelease = CinemaPanelView::release,
                    update = { view ->
                        view.wakeWhenHidden = if (wakeEnabled) ::wakeFromPanel else null
                    },
                )
            }
            try {
                AttachmentPanel(
                    DANMAKU,
                    style = AttachmentPanelStyle(
                        backgroundMaterial = Material.None,
                        highlight = MaterialHighlight.Hidden,
                    ),
                    alignment = AttachmentPanelComponent.Alignment.CENTER,
                ) {
                    controller.WindowLocals {
                        val state = controller.state.collectAsState()
                        val player by remember(state) { derivedStateOf { state.value.player } }
                        val wakeEnabled = !controlsVisible && !gesture.adjusting
                        CinemaDanmaku(
                            p = player,
                            modifier = Modifier.enableSpatialHittestProvider(wakeEnabled),
                            width = danmakuLayout.panelWidthDp.dp,
                            height = danmakuLayout.panelHeightDp.dp,
                            active = !gesture.adjusting,
                            wakeWhenHidden = if (wakeEnabled) ::wakeFromPanel else null,
                            draw = !arcDrawing,
                        )
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                stage.log("danmaku attachment unavailable", e)
            }
            AttachmentPanel(
                CONTROLS,
                // The system plate would cover the picture even while the controls are folded.
                style = AttachmentPanelStyle(
                    backgroundMaterial = Material.None,
                    highlight = MaterialHighlight.Hidden,
                ),
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ) {
                CinemaStagePanel(controller) {
                    val state by controller.state.collectAsState()
                    CinemaControls(
                        state.player,
                        cinemaControlsPinned(
                            state.settings.alwaysShowPlayerControls,
                            state.player.theaterStageActive,
                            scene.canWake,
                        ),
                        controller,
                        wake,
                        gesture,
                        canAdjust = ready && scene.screenTarget != null,
                        alwaysShow = state.settings.alwaysShowPlayerControls,
                        outsideTaps = outsideTaps,
                        curved = curved,
                        onCurveChange = { curved = it },
                        onSettingsExpanded = scene::setSettingsExpanded,
                        onVisibility = {
                            controlsVisible = it
                            scene.controlsVisible(it)
                        },
                        onRecenter = {
                            gesture.centerPanel()
                            try {
                                val centered = awaitCinemaPose(center = scene::center)
                                if (!centered && stage.owns(owner)) {
                                    stage.log("recenter timeout")
                                    stage.onFailed()
                                }
                                centered
                            } catch (e: Exception) {
                                fail(e)
                                false
                            }
                        },
                    )
                }
            }
        },
        initial = { content, panels ->
            try {
                if (!stage.owns(owner)) return@SpatialView
                stage.log("initial begin mainThread=${Looper.myLooper() == Looper.getMainLooper()} " +
                    "hasEglContext=${EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT}")
                val current = checkNotNull(controller.media)
                val controls = checkNotNull(panels.entity(CONTROLS))
                val picture = checkNotNull(panels.entity(VIDEO))
                scene.build(controls, picture, converter.dpToLength(videoWidth, LengthUnit.Meters)) {
                    panels.entity(DANMAKU)
                }
                val player = controller.state.value.player
                val size = current.videoSize.value
                val aspect = screenAspect(
                    size.width, size.height, size.pixelWidthHeightRatio,
                    player.video3dMode, player.videoAspectMode,
                )
                val danmakuActive = player.danmakuSettings.enabled && player.danmakuList.isNotEmpty()
                scene.update(player.screenOptions(), aspect, danmakuActive, gesture.adjusting)?.let {
                    danmakuLayout = it
                }
                content.addEntity(scene.root)
                stage.log("root added parent=${scene.root.getParent() != null}")
                built = true
            } catch (e: Exception) {
                fail(e)
            }
        },
    )
    LaunchedEffect(built) {
        if (!built) return@LaunchedEffect
        try {
            // Keep the window output until the SDK allows entry and the whole hierarchy is in view.
            stage.opened.await()
            val centered = awaitCinemaPose(center = scene::center)
            if (!stage.owns(owner)) return@LaunchedEffect
            if (!centered) {
                stage.log("pose timeout rootValid=${scene.root.valid}")
                stage.onFailed()
                return@LaunchedEffect
            }
            stage.log("root attached")
            aligned = true
        } catch (e: Exception) {
            fail(e)
        }
    }
    LaunchedEffect(aligned, ready) {
        if (aligned && !ready) {
            delay(3_000)
            if (!ready && stage.owns(owner)) {
                stage.log("video surface timeout")
                stage.onFailed()
            }
        }
    }
    LaunchedEffect(aligned, engine) {
        if (!aligned || engine == null) return@LaunchedEffect
        val current = checkNotNull(engine)
        try {
            val modes = controller.state.map { it.player.video3dMode }.distinctUntilChanged()
            combine(modes, current.videoSize, snapshotFlow { curved }, scene.panelSurface) { mode, size, curve, _ ->
                Triple(mode, size, curve)
            }.collect { (mode, size, curve) ->
                if (!stage.owns(owner) || current !== controller.media) return@collect
                val bound = try {
                    scene.bind(current, mode, curve, size.width, size.height)
                } catch (e: Exception) {
                    if (e is CancellationException || mode == Video3dMode.MONO && !curve) throw e
                    stage.log("curve unavailable switching to panel", e)
                    curved = false
                    controller.setVideo3dMode(Video3dMode.MONO)
                    scene.bind(current, Video3dMode.MONO, false, size.width, size.height)
                }
                if (bound && !ready) {
                    controller.prepareCinemaWindows(stage, owner, context::setCinemaWindowVisible)
                    ready = true
                    stage.onSceneReady {
                        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            CinemaVideoSample(CinemaVideoStatus.Background)
                        } else {
                            scene.sample(controller.media)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            fail(e)
        }
    }
    // Surface binding collects a long-lived flow. Tracking must run alongside that collector.
    LaunchedEffect(ready, scene, activity) {
        if (!ready) return@LaunchedEffect
        try {
            val vsync = DanmakuVSyncClock()
            val fontScale = converter.fontScale
            var lastDanmakuSize = Float.NaN
            while (stage.owns(owner)) {
                withFrameNanos { now ->
                    if (!stage.owns(owner)) return@withFrameNanos
                    scene.publishHeadPose()
                    val player = controller.state.value.player
                    // Submit a size change on the very next frame, even with the playback clock stopped.
                    if (!vsync.shouldRender(now, view.display) && lastDanmakuSize == player.danmakuSettings.fontScale) return@withFrameNanos
                    lastDanmakuSize = player.danmakuSettings.fontScale
                    val settings = player.cinemaDanmaku()
                    if (!curvedDanmakuWanted(scene.arcEligible, settings)) {
                        scene.hideArcDanmaku()
                        arcDrawing = false
                        return@withFrameNanos
                    }
                    // The same virtual canvas as the panel, at two pixels per dp.
                    arcEngine.viewport = IntSize(danmakuLayout.panelWidthDp * 2, danmakuLayout.panelHeightDp * 2)
                    if (settings.enabled && player.danmakuList.isNotEmpty()) {
                        arcEngine.step(now, settings, 2f, fontScale)
                    } else {
                        arcEngine.clearActive()
                    }
                    arcDrawing = scene.renderArcDanmaku(
                        arcEngine, settings, now, vsync.periodNanos, activity?.window?.attributes?.flags,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostic("acoustics event=tracking active=false", e)
        } finally {
            scene.resetHeadPose()
        }
    }
    LaunchedEffect(ready, engine) {
        if (!ready || !stage.owns(owner) || engine !== controller.media) return@LaunchedEffect
        try {
            val current = checkNotNull(engine)
            val options = controller.state.map {
                it.player.screenOptions() to (it.player.danmakuSettings.enabled && it.player.danmakuList.isNotEmpty())
            }.distinctUntilChanged()
            // A quality switch can change both dimensions without changing the aspect ratio.
            // Ignore transient VideoSize.UNKNOWN (0x0) updates once a valid size is known for this video/part.
            var lastValidSize: VideoSize? = current.videoSize.value.takeIf { it.width > 0 && it.height > 0 }
            var lastVideoKey: Pair<String?, Int> =
                controller.state.value.player.detail?.bvid to controller.state.value.player.currentPartIndex
            combine(options, current.videoSize, snapshotFlow {
                Triple(gesture.preview, gesture.adjusting, gesture.panel)
            }) { (_, danmakuActive), size, (preview, adjusting, panel) ->
                // Read the committed size directly so releasing a preview cannot replay an old flow value.
                val playerState = controller.state.value.player
                val videoKey = playerState.detail?.bvid to playerState.currentPartIndex
                if (videoKey != lastVideoKey) {
                    lastVideoKey = videoKey
                    lastValidSize = null
                }
                val effectiveSize = if (size.width > 0 && size.height > 0) {
                    lastValidSize = size
                    size
                } else {
                    lastValidSize ?: size
                }
                val settings = playerState.screenOptions()
                val aspect = screenAspect(
                    effectiveSize.width,
                    effectiveSize.height,
                    effectiveSize.pixelWidthHeightRatio,
                    settings.mode,
                    settings.aspectMode,
                )
                SceneFrame(settings.copy(scale = preview ?: settings.scale, panel = panel), aspect, danmakuActive, adjusting)
            }.distinctUntilChanged().collect { frame ->
                if (current !== controller.media || !stage.owns(owner)) return@collect
                scene.update(frame.options, frame.aspect, frame.danmakuActive, frame.adjusting)?.let {
                    danmakuLayout = it
                }
            }
        } catch (e: Exception) {
            fail(e)
        }
    }
}

private data class SceneFrame(
    val options: ScreenOptions,
    val aspect: Float,
    val danmakuActive: Boolean,
    val adjusting: Boolean,
)

private fun PlayerUiState.scaleSession() =
    if (isOpen && cinemaSessionActive) gestureSession to cinemaEnvironment else null

private fun PlayerUiState.screenOptions() =
    ScreenOptions(video3dMode, cinemaEnvironment, cinemaScreenScale, videoAspectMode)
