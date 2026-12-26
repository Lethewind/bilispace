package dev.lethewind.bilispace.cinema

import android.opengl.EGL14
import android.opengl.GLES20
import android.view.Surface
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.VideoSize
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.annotation.ExperimentalSpatialUIApi
import com.pico.spatial.ui.foundation.content.AttachmentPanelStyle
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialScaleGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.foundation.spatialhittest.enableSpatialHittestProvider
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.BindWindowBackDispatcher
import dev.lethewind.bilispace.state.WindowLocals
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.ui.BiliSpatialTheme
import dev.lethewind.bilispace.ui.SpatialUiSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlin.math.*

private const val CONTROLS = "cinema-controls"
private const val DANMAKU = "cinema-danmaku"
private val Entity.pose get() = checkNotNull(components[TransformComponent::class.java])

internal const val CINEMA_SCREEN_Z = -3.6f
internal const val CINEMA_CONTROLS_Z = -2.8f
internal const val CINEMA_SCREEN_BASE_WIDTH_M = 4.6f
private const val CINEMA_CURVE_HALF_ANGLE_RAD = 14.0 * PI / 180.0
// CurvedScreenMesh edges curve forward (+Z) by radius * (1 - cos(halfAngle)) = (width / 2) * tan(halfAngle / 2).
internal val CINEMA_SCREEN_BASE_SAGITTA_M =
    (CINEMA_SCREEN_BASE_WIDTH_M / 2.0 * tan(CINEMA_CURVE_HALF_ANGLE_RAD / 2.0)).toFloat()
internal const val CINEMA_DANMAKU_Z_CLEARANCE_M = 0.08f
private const val CINEMA_DANMAKU_WIDTH_COVERAGE = 0.94f
private const val CINEMA_DANMAKU_HEIGHT_COVERAGE = 0.76f
private const val CINEMA_DANMAKU_TOP_MARGIN = 0.03f
private const val CINEMA_PANEL_METERS_PER_DP = 0.00125f
private const val CINEMA_DANMAKU_MAX_WIDTH_DP = 1280
private const val CINEMA_DANMAKU_MAX_HEIGHT_DP = 960
private const val CINEMA_DANMAKU_MIN_SIDE_DP = 320

internal const val CINEMA_FLOOR_Y = -2.1f
private const val CINEMA_CONTROLS_MIN_DROP_M = 0.85f
private const val CINEMA_CONTROLS_MAX_DROP_M = 1.55f
private const val CINEMA_CONTROLS_CLEARANCE_M = 0.30f
internal const val CINEMA_CONTROLS_HALF_HEIGHT_M = 348f * CINEMA_PANEL_METERS_PER_DP / 2f

internal data class CinemaControlsPose(
    val positionY: Float,
    val positionZ: Float,
    val pitchHalfRad: Float,
)

/**
 * Pure placement math for the floating controls panel below the curved cinema screen.
 * Keeps the controls comfortably below the screen bottom while guaranteeing the panel never
 * sinks into or below the theater floor ([CINEMA_FLOOR_Y]) at 巨幕/IMAX scales.
 */
internal fun computeCinemaControlsPose(
    screenScale: Float,
    aspect: Float,
): CinemaControlsPose {
    val safeScale = if (screenScale.isFinite() && screenScale > 0f) screenScale.coerceIn(0.75f, 1.45f) else 1f
    val safeAspect = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.4f, 4.0f) else DEFAULT_ASPECT
    val effectiveScale = safeScale * min(1f, safeAspect / DEFAULT_ASPECT)
    val screenHalfHeightM = (CINEMA_SCREEN_BASE_WIDTH_M * effectiveScale / safeAspect) / 2f
    val projectedBottomDrop = screenHalfHeightM * (abs(CINEMA_CONTROLS_Z) / abs(CINEMA_SCREEN_Z))
    val drop = (projectedBottomDrop + CINEMA_CONTROLS_CLEARANCE_M)
        .coerceIn(CINEMA_CONTROLS_MIN_DROP_M, CINEMA_CONTROLS_MAX_DROP_M)
    val pitchHalfRad = -atan2(drop, abs(CINEMA_CONTROLS_Z)) / 2f
    return CinemaControlsPose(
        positionY = -drop,
        positionZ = CINEMA_CONTROLS_Z,
        pitchHalfRad = pitchHalfRad,
    )
}

internal data class CinemaDanmakuLayout(
    val positionX: Float,
    val positionY: Float,
    val positionZ: Float,
    val scaleX: Float,
    val scaleY: Float,
    val scaleZ: Float,
    val panelWidthDp: Int,
    val panelHeightDp: Int,
    val screenFrontZ: Float,
)

/**
 * Pure placement math for the floating danmaku panel in front of the curved cinema screen.
 * Keeps the panel strictly closer to the viewer than the screen's curved vertical edges (preventing
 * depth clipping), centered over the upper/main viewing area, and uniformly scaled so glyphs never stretch.
 */
internal fun computeCinemaDanmakuLayout(
    screenScale: Float,
    aspect: Float,
): CinemaDanmakuLayout {
    val safeScale = if (screenScale.isFinite() && screenScale > 0f) screenScale.coerceIn(0.75f, 1.45f) else 1f
    val safeAspect = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.4f, 4.0f) else DEFAULT_ASPECT
    val effectiveScale = safeScale * min(1f, safeAspect / DEFAULT_ASPECT)
    val screenWidthM = CINEMA_SCREEN_BASE_WIDTH_M * effectiveScale
    val screenHeightM = screenWidthM / safeAspect
    val screenFrontZ = CINEMA_SCREEN_Z + CINEMA_SCREEN_BASE_SAGITTA_M * effectiveScale
    val positionZ = (screenFrontZ + CINEMA_DANMAKU_Z_CLEARANCE_M).coerceAtMost(CINEMA_CONTROLS_Z - 0.15f)
    val widthDepthRatio = abs(positionZ) / abs(screenFrontZ)
    val heightDepthRatio = abs(positionZ) / abs(CINEMA_SCREEN_Z)
    val targetWidthM = screenWidthM * widthDepthRatio * CINEMA_DANMAKU_WIDTH_COVERAGE
    val projectedScreenHeightM = screenHeightM * heightDepthRatio
    val targetHeightM = projectedScreenHeightM * CINEMA_DANMAKU_HEIGHT_COVERAGE
    val positionY = projectedScreenHeightM * (0.5f - CINEMA_DANMAKU_TOP_MARGIN - CINEMA_DANMAKU_HEIGHT_COVERAGE / 2f)
    val panelAspect = (targetWidthM / targetHeightM).coerceIn(0.35f, 4.0f)
    val panelWidthDp: Int
    val panelHeightDp: Int
    if (panelAspect >= 1f) {
        panelWidthDp = CINEMA_DANMAKU_MAX_WIDTH_DP
        panelHeightDp = (panelWidthDp / panelAspect).roundToInt()
            .coerceIn(CINEMA_DANMAKU_MIN_SIDE_DP, CINEMA_DANMAKU_MAX_HEIGHT_DP)
    } else {
        panelHeightDp = CINEMA_DANMAKU_MAX_HEIGHT_DP
        panelWidthDp = (panelHeightDp * panelAspect).roundToInt()
            .coerceIn(CINEMA_DANMAKU_MIN_SIDE_DP, CINEMA_DANMAKU_MAX_WIDTH_DP)
    }
    val uniformScale = min(
        targetWidthM / (panelWidthDp * CINEMA_PANEL_METERS_PER_DP),
        targetHeightM / (panelHeightDp * CINEMA_PANEL_METERS_PER_DP),
    )
    return CinemaDanmakuLayout(
        positionX = 0f,
        positionY = positionY,
        positionZ = positionZ,
        scaleX = uniformScale,
        scaleY = uniformScale,
        scaleZ = uniformScale,
        panelWidthDp = panelWidthDp,
        panelHeightDp = panelHeightDp,
        screenFrontZ = screenFrontZ,
    )
}

@Composable
internal fun CinemaStagePanel(controller: BiliSpaceController, content: @Composable () -> Unit) {
    controller.WindowLocals {
        BindWindowBackDispatcher(controller.backLayers)
        // Same appearance rule as the player window: dimming the room never overrides the user's choice.
        BiliSpatialTheme(SpatialUiSession.appearanceMode) {
            Column { content() }
        }
    }
}

@OptIn(ExperimentalSpatialUIApi::class)
@Composable
internal fun CinemaStageScene(controller: BiliSpaceController, mixed: Boolean) {
    val context = LocalContext.current
    val stage = remember(controller, mixed) { CinemaStageHost.sceneSession(mixed) } ?: return
    BindWindowBackDispatcher(controller.backLayers)
    var retired by remember(stage) { mutableStateOf(stage.exitRequested) }
    val scene = remember(stage) {
        runCatching { CinemaScene(mixed) }.onFailure { diagnostic("cinema init", it) }.getOrNull()
    }
    val wake = remember { mutableIntStateOf(0) }
    var ready by remember(stage) { mutableStateOf(false) }
    var danmakuLayout by remember(stage) {
        mutableStateOf(computeCinemaDanmakuLayout(1f, DEFAULT_ASPECT))
    }
    // Keep stage disposal observer outside `if (retired)` so retiring AttachmentPanels before
    // destroying scene.root and calling closeStage() never prematurely signals Activity disposal.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(stage, lifecycle) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            controller.onForegroundTokenStarted(stage)
        }
        val foregroundObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> controller.onForegroundTokenStarted(stage)
                Lifecycle.Event.ON_STOP -> controller.onForegroundTokenStopped(stage)
                else -> Unit
            }
        }
        lifecycle.addObserver(foregroundObserver)
        stage.releaseScene = { scene?.dispose() }
        stage.retirePanels = {
            if (retired || scene == null) {
                retired = true
                stage.onPanelsDetached()
            } else {
                retired = true
            }
        }
        onDispose {
            lifecycle.removeObserver(foregroundObserver)
            controller.onForegroundTokenStopped(stage)
            scene?.dispose()
            stage.onDisposed()
        }
    }
    if (retired) return
    if (scene == null) {
        LaunchedEffect(stage) {
            stage.onPanelsDetached()
            stage.onFailed()
        }
        return
    }
    DisposableEffect(stage, scene) {
        onDispose {
            stage.onPanelsDetached()
        }
    }

    fun fail(e: Exception) {
        if (e is CancellationException) throw e
        diagnostic("cinema scene", e)
        stage.onFailed()
    }

    // The controller publishes a player state after replacing media. Keep the same
    // attachment across replacements, resizing only when the new video warrants it.
    val engine by remember(controller) {
        controller.state.map { controller.media }.distinctUntilChanged()
    }.collectAsState(initial = controller.media)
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
    val target = if (ready) scene.screenTarget else null
    val modifier = Modifier.fillMaxSize()
    val input = when {
        !gesture.adjusting -> modifier.pointerInput(scene) {
            detectSpatialTapGesture(context, null) { if (gesture.canTap()) wake.intValue++ }
        }
        target == null || session == null || !window.isWindowFocused -> modifier
        else -> modifier.pointerInput(context, target, session, engine) {
            fun valid() = gesture.adjusting && window.isWindowFocused &&
                controller.media === engine && controller.state.value.player.scaleSession() == session
            try {
                detectSpatialScaleGesture(context, target,
                    onScaleStart = {
                        if (valid()) gesture.begin(controller.state.value.player.cinemaScreenScale)
                    },
                    onScaleEnd = {
                        if (valid()) gesture.finish(controller::setCinemaScreenScale) else gesture.cancel()
                    },
                    onScaleCancel = { gesture.cancel() },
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
                    CinemaDanmaku(
                        p = player,
                        modifier = Modifier.enableSpatialHittestProvider(false),
                        width = danmakuLayout.panelWidthDp.dp,
                        height = danmakuLayout.panelHeightDp.dp,
                        active = !gesture.adjusting,
                    )
                }
            }
            AttachmentPanel(CONTROLS, alignment = AttachmentPanelComponent.Alignment.CENTER) {
                CinemaStagePanel(controller) {
                    val state by controller.state.collectAsState()
                    CinemaControls(
                        state.player,
                        state.settings.alwaysShowPlayerControls,
                        controller,
                        wake,
                        gesture,
                        canAdjust = ready && scene.screenTarget != null,
                        onRecenter = { scene.center() },
                    )
                }
            }
        },
        initial = { content, panels ->
            try {
                if (retired || stage.exitRequested || stage.change.isCompleted || stage.disposed.isCompleted) {
                    return@SpatialView
                }
                val current = controller.media
                if (current == null) {
                    diagnostic("cinema scene missing media")
                    stage.onFailed()
                    return@SpatialView
                }
                scene.build(
                    controlsAttachment = checkNotNull(panels.entity(CONTROLS)),
                    danmakuAttachment = checkNotNull(panels.entity(DANMAKU)),
                    current = current,
                )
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
                ready = true
                stage.onReady {
                    controller.state.value.player.theaterStageActive && scene.isLive(controller.media)
                }
            } catch (e: Exception) {
                fail(e)
            }
        },
    )
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        try {
            // Sample the opening pose once the head anchor is ready. Subsequent head movement must not move the film.
            repeat(3) { withFrameNanos { } }
            for (attempt in 0 until 12) {
                if (scene.center()) break
                withFrameNanos { }
            }
        } catch (e: Exception) {
            fail(e)
        }
    }
    LaunchedEffect(ready, engine) {
        if (!ready || retired || stage.exitRequested || stage.change.isCompleted) return@LaunchedEffect
        try {
            val current = controller.media
            if (current == null) {
                if (!retired && !stage.exitRequested && !stage.change.isCompleted && !stage.disposed.isCompleted) {
                    diagnostic("cinema scene lost media")
                    stage.onFailed()
                }
                return@LaunchedEffect
            }
            scene.bind(current)
            val options = controller.state.map {
                it.player.screenOptions() to (it.player.danmakuSettings.enabled && it.player.danmakuList.isNotEmpty())
            }.distinctUntilChanged()
            // A quality switch can change both dimensions without changing the aspect ratio.
            // Ignore transient VideoSize.UNKNOWN (0x0) updates once a valid size is known for this video/part.
            var lastValidSize: VideoSize? = current.videoSize.value.takeIf { it.width > 0 && it.height > 0 }
            var lastVideoKey: Pair<String?, Int> =
                controller.state.value.player.detail?.bvid to controller.state.value.player.currentPartIndex
            val sizes = current.videoSize.onEach { scene.resize(it.width, it.height) }
            combine(options, sizes, snapshotFlow { gesture.preview to gesture.adjusting }) { (_, danmakuActive), size, (preview, adjusting) ->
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
                SceneFrame(settings.copy(scale = preview ?: settings.scale), aspect, danmakuActive, adjusting)
            }.distinctUntilChanged().collect { frame ->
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
    if (isOpen && theaterStageActive) Triple(detail?.bvid, currentPartIndex, cinemaEnvironment) else null

private data class ScreenOptions(
    val mode: Video3dMode,
    val environment: CinemaEnvironment,
    val scale: Float,
    val aspectMode: VideoAspectMode = VideoAspectMode.FIT,
)

private fun PlayerUiState.screenOptions() =
    ScreenOptions(video3dMode, cinemaEnvironment, cinemaScreenScale, videoAspectMode)

private fun textureLimit(): Int {
    // Spatial callbacks may run without a current GL context.
    if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) return 4096
    val limit = IntArray(1)
    GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0)
    return limit[0]
}

private class CinemaScene(private val mixed: Boolean) {
    private var engine: BiliMediaPlayerController? = null
    private var textures: CinemaTextureSlot<SurfaceRenderTexture>? = null
    val root = Entity()
    private val head = Entity()
    private val auditorium = Entity()
    private val resources = mutableListOf<Resource>()
    private val backdrop = if (mixed) null else CinemaBackdrop { resources.add(it) }
    private lateinit var screen: Entity
    var screenTarget: TargetEntity? = null
        private set
    private lateinit var panel: Entity
    private lateinit var danmakuPanel: Entity
    private var video: VideoMaterial? = null
    private var appliedOptions: ScreenOptions? = null
    private var surface: Surface? = null
    private var closed = false

    fun build(controlsAttachment: Entity, danmakuAttachment: Entity, current: BiliMediaPlayerController) {
        check(!closed)
        root.addChild(head)
        head.components.set(AnchorComponent(AnchorTarget.createCameraTarget()))
        root.addChild(auditorium)
        auditorium.pose.position = Vector3(0f, 1.5f, 0f)
        panel = controlsAttachment
        auditorium.addChild(panel)
        danmakuPanel = danmakuAttachment
        // Ensure the floating danmaku panel never intercepts raycasts intended for the curved screen.
        danmakuPanel.components.remove(CollisionComponent::class.java)
        danmakuPanel.components.remove(InteractableComponent::class.java)
        danmakuPanel.enabled = false
        auditorium.addChild(danmakuPanel)
        val physics = PhysicsMaterialResource().also { resources.add(it) }
        addTapTargets(physics)
        backdrop?.build(auditorium)
        val size = current.videoSize.value
        val material = VideoMaterial(BlendingMode.OPAQUE, Video3dMode.MONO.dimension(), MaterialCullingMode.NONE)
        resources.add(material)
        video = material
        textures = CinemaTextureSlot(textureLimit(), { SurfaceRenderTexture(it.width, it.height) },
            material::bindSurfaceRenderTexture, material::unbindSurfaceRenderTexture)
        engine = current
        resize(size.width, size.height)
        val mesh = CurvedScreenMesh(DEFAULT_ASPECT, 1f).resource()
        resources.add(mesh)
        screen = ModelEntity(mesh, material)
        auditorium.addChild(screen)
        screen.pose.position = Vector3(0f, 0f, CINEMA_SCREEN_Z)
        try {
            val shape = ShapeResource.createStaticMesh(mesh).also { resources.add(it) }
            screen.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = physics))
            screen.components.set(InteractableComponent())
            screenTarget = TargetEntity.hit(screen)
        } catch (e: ResourceLoadingException) {
            // Keep playback and the preset buttons usable without a screen collider.
            diagnostic("cinema screen collider", e)
        }
    }

    fun resize(width: Int, height: Int) {
        if (closed) return
        checkNotNull(textures).update(width, height) { texture ->
            val target = checkNotNull(texture.acquireSurface())
            check(target.isValid)
            // attachSurface replaces the player output directly, without rebinding the window.
            checkNotNull(engine).attachSurface(target)
            surface = target
        }
    }

    fun isLive(current: BiliMediaPlayerController?) =
        !closed && root.valid && surface?.isValid == true && current != null

    fun bind(current: BiliMediaPlayerController) {
        if (closed || engine === current) return
        val target = checkNotNull(surface)
        check(target.isValid)
        engine?.detachSurface(target)
        engine = current
        current.attachSurface(target)
    }

    fun center(): Boolean {
        if (closed || !head.enabledInHierarchy) return false
        val p = root.convertPositionFrom(Vector3.ZERO, head)
        if (p.x.isFinite() && p.y.isFinite() && p.z.isFinite()) auditorium.pose.position = p
        val forward = head.convertRotationTo(Quat(), root).rotateVector(Vector3(0f, 0f, -1f))
        if (forward.x.isFinite() && forward.z.isFinite() && hypot(forward.x, forward.z) > 1e-4f) {
            val yaw = atan2(-forward.x, -forward.z) / 2
            if (yaw.isFinite()) auditorium.pose.quaternion = Quat(0f, sin(yaw), 0f, cos(yaw))
        }
        return true
    }

    fun update(
        settings: ScreenOptions,
        aspect: Float,
        danmakuVisible: Boolean,
        adjusting: Boolean,
    ): CinemaDanmakuLayout? {
        if (closed || settings.environment.mixed != mixed) return null
        if (appliedOptions?.environment != settings.environment) backdrop?.show(settings.environment)
        if (appliedOptions?.mode != settings.mode) video?.setDimensionMode(settings.mode.dimension())
        appliedOptions = settings
        val safeScale = if (settings.scale.isFinite() && settings.scale > 0f) settings.scale.coerceIn(0.75f, 1.45f) else 1f
        val safeAspect = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.4f, 4.0f) else DEFAULT_ASPECT
        // Cap portrait height, maintaining aspect and keeping the panel within reach.
        val scale = safeScale * min(1f, safeAspect / DEFAULT_ASPECT)
        screen.pose.scaleVector = Vector3(scale, scale * DEFAULT_ASPECT / safeAspect, scale)
        val controlsPose = computeCinemaControlsPose(safeScale, safeAspect)
        panel.pose.position = Vector3(0f, controlsPose.positionY, controlsPose.positionZ)
        panel.pose.quaternion = Quat(sin(controlsPose.pitchHalfRad), 0f, 0f, cos(controlsPose.pitchHalfRad))
        val layout = computeCinemaDanmakuLayout(safeScale, safeAspect)
        danmakuPanel.enabled = danmakuVisible && !adjusting
        danmakuPanel.pose.position = Vector3(layout.positionX, layout.positionY, layout.positionZ)
        danmakuPanel.pose.quaternion = Quat()
        danmakuPanel.pose.scaleVector = Vector3(layout.scaleX, layout.scaleY, layout.scaleZ)
        return layout
    }

    // Invisible colliders outside the panel receive taps even in empty passthrough space.
    private fun addTapTargets(physics: PhysicsMaterialResource) {
        for (axis in 0..2) {
            fun vector(a: Float, b: Float) = Vector3(if (axis == 0) a else b,
                if (axis == 1) a else b, if (axis == 2) a else b)
            val shape = ShapeResource.createBox(vector(0.03f, 10.06f)).also { resources.add(it) }
            for (sign in listOf(-1f, 1f)) {
                val target = Entity()
                auditorium.addChild(target)
                target.pose.position = vector(sign * 5f, 0f)
                target.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = physics))
                target.components.set(InteractableComponent())
            }
        }
    }

    fun dispose() {
        if (closed) return
        closed = true
        fun release(block: () -> Unit) {
            runCatching(block).onFailure { diagnostic("cinema release", it) }
        }
        if (::danmakuPanel.isInitialized && danmakuPanel.valid) release { danmakuPanel.enabled = false }
        if (::panel.isInitialized && panel.valid) release { panel.enabled = false }
        surface?.let { target -> release { engine?.detachSurface(target) } }
        engine = null
        surface = null
        release { textures?.close() }
        textures = null
        video = null
        release { if (root.valid) root.destroy() }
        resources.asReversed().forEach { release { it.close() } }
        resources.clear()
    }
}
