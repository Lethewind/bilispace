package dev.lethewind.bilispace.cinema

import android.os.SystemClock
import android.view.Surface
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.player.HeadPoseSink
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.ui.DanmakuEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*

private val Entity.pose get() = checkNotNull(components[TransformComponent::class.java])

// Camera and auditorium are siblings. Undo the auditorium's translation and rotation
// so the renderer receives a right-handed head-to-auditorium pose after each recenter.
internal fun HeadPoseSink.pushCameraPose(
    position: Vector3,
    rotation: Quat,
    origin: Vector3 = Vector3.ZERO,
    orientation: Quat = Quat(),
) {
    val inverse = orientation.conjugate()
    val relative = inverse.rotateVector(position - origin)
    val facing = inverse * rotation
    push(relative.x, relative.y, relative.z, facing.x, facing.y, facing.z, facing.w)
}

internal fun CinemaPose.orientation() =
    Quat(0f, sin(halfYaw), 0f, cos(halfYaw)) * Quat(sin(halfPitch), 0f, 0f, cos(halfPitch))

internal data class ScreenOptions(
    val mode: Video3dMode,
    val environment: CinemaEnvironment,
    val scale: Float,
    val aspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val panel: PanelPose = PanelPose(),
)

private fun release(block: () -> Unit) {
    runCatching(block).onFailure { diagnostic("cinema release", it) }
}

/** Track an entity before addChild so a rejected or partially built layer can unwind independently. */
internal class CinemaLayer : AutoCloseable {
    private val entities = mutableListOf<Entity>()
    private val resources = mutableListOf<Resource>()

    fun own(resource: Resource) {
        resources.add(resource)
    }

    fun child(parent: Entity, entity: Entity): Entity {
        entities.add(entity)
        check(parent.addChild(entity))
        return entity
    }

    override fun close() {
        entities.asReversed().forEach { release { if (it.valid) it.destroy() } }
        entities.clear()
        resources.asReversed().forEach { release { it.close() } }
        resources.clear()
    }
}

internal class CinemaScene(private val stage: StageSession) {
    private var engine: BiliMediaPlayerController? = null
    val panelSurface = MutableStateFlow<Surface?>(null)
    private lateinit var picture: Entity
    private var panelScale = 1f
    private var unitScale = 1f
    private var eyeDrop = CINEMA_FALLBACK_EYE_DROP_M
    private var curve: CinemaCurve? = null
    val root = Entity()
    private val required = CinemaLayer()
    private val backdropLayer = CinemaLayer()
    private val tapLayer = CinemaLayer()
    private val colliderLayer = CinemaLayer()
    private val blankTargets = mutableListOf<Entity>()
    private lateinit var head: Entity
    private lateinit var auditorium: Entity
    private lateinit var screen: Entity
    private lateinit var panel: Entity
    private var danmakuPanel: Entity? = null
    private var arc: ArcDanmakuStage? = null
    private var arcScreen: ArcScreen? = null
    private var arcAllowed = false
    private var backdrop: CinemaBackdrop? = null
    private val mesh by lazy {
        CurvedScreenMesh(DEFAULT_ASPECT, 1f).resource().retainForCinema().also {
            required.own(it)
            stage.log("curve mesh created valid=${it.valid}")
        }
    }
    private var appliedOptions: ScreenOptions? = null
    private var appliedAspect = DEFAULT_ASPECT
    private var settingsExpanded = false
    private var surface: Surface? = null
    private var closed = false
    var screenTarget: TargetEntity? = null
        private set
    private val wakeSources = CinemaWakeSources()
    val canWake get() = wakeSources.canWake
    private var lastHit: CinemaHit? = null
    private var lastHitMs = 0L
    private var lastPoseLogMs = -500L
    private var trackingRequested = false
    val tapTarget = TargetEntity.any { entity ->
        val target = hit(entity)
        val now = SystemClock.elapsedRealtime()
        if (lastHit != target || now - lastHitMs >= 500L) {
            stage.log("ray hit target=$target wake=${target.canWake}")
            lastHit = target
            lastHitMs = now
        }
        target.canWake
    }

    fun hit(entity: Entity?): CinemaHit = when {
        entity == null || closed -> CinemaHit.Unknown
        entity === panel -> CinemaHit.Controls
        entity === danmakuPanel -> CinemaHit.Danmaku
        entity === screen || entity === picture -> CinemaHit.Screen
        blankTargets.any { it === entity } -> CinemaHit.Background
        else -> CinemaHit.Unknown
    }

    fun build(controls: Entity, picturePanel: Entity, widthMeters: Float, danmaku: () -> Entity?) {
        check(!closed && !::screen.isInitialized)
        val start = SystemClock.elapsedRealtime()
        stage.log("root created valid=${root.valid}")
        head = required.child(root, Entity())
        auditorium = required.child(root, Entity())
        auditorium.pose.position = Vector3(0f, CinemaPose().eyeY, 0f)
        panel = controls
        check(auditorium.addChild(panel))
        stage.log("controls entity ready attachmentComponent=${panel.components[AttachmentPanelComponent::class.java] != null}")
        picture = picturePanel
        // Older SDK delegates expose a plain Entity. The panel Surface and frame are checked separately.
        val hasComponent = picture.components[AttachmentPanelComponent::class.java] != null
        check(auditorium.addChild(picture))
        picture.pose.position = Vector3(0f, 0f, CINEMA_SCREEN_Z)
        check(widthMeters.isFinite() && widthMeters > 0f)
        panelScale = CINEMA_SCREEN_BASE_WIDTH_M / widthMeters
        unitScale = cinemaPanelUnitScale(CINEMA_CONTROLS_PANEL_WIDTH_DP.toFloat(), widthMeters)
        panel.pose.scaleVector = Vector3(unitScale, unitScale, unitScale)
        screen = required.child(auditorium, Entity())
        screen.pose.position = Vector3(0f, 0f, CINEMA_SCREEN_Z)
        stage.log("video panel mounted attachmentComponent=$hasComponent widthM=$widthMeters " +
            "elapsedMs=${SystemClock.elapsedRealtime() - start}")

        cinemaOptional("danmaku entity", ::disableDanmaku) {
            val overlay = checkNotNull(danmaku())
            danmakuPanel = overlay
            overlay.enabled = false
            overlay.components.remove(CollisionComponent::class.java)
            overlay.components.remove(InteractableComponent::class.java)
            check(auditorium.addChild(overlay))
        }
        arc = ArcDanmakuStage(auditorium, ::mounted)
        if (!stage.mixed) {
            backdrop = cinemaOptional("backdrop", backdropLayer::close) { CinemaBackdrop(auditorium, backdropLayer) }
        }
        val physics = cinemaOptional("physics") { PhysicsMaterialResource().also(required::own) } ?: return
        cinemaOptional("screen collider", {
            release { screen.components.remove(InteractableComponent::class.java) }
            release { screen.components.remove(CollisionComponent::class.java) }
            colliderLayer.close()
        }) {
            // Both renderers share this hit plane. Flat playback never needs a RawMesh or a VideoMaterial.
            val size = Vector3(CINEMA_SCREEN_BASE_WIDTH_M, CINEMA_SCREEN_BASE_WIDTH_M / DEFAULT_ASPECT, 0.02f)
            val shape = ShapeResource.createBox(size).also(colliderLayer::own)
            screen.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = physics))
            screen.components.set(InteractableComponent())
            screenTarget = TargetEntity.hit(screen)
            wakeSources.screen = true
        }
        cinemaOptional("tap targets", ::removeTapTargets) { addTapTargets(physics) }
    }

    private fun disableDanmaku() {
        val overlay = danmakuPanel ?: return
        danmakuPanel = null
        release { if (overlay.valid) overlay.enabled = false }
        release { if (overlay.valid) overlay.removeFromParent() }
    }

    fun available(target: Surface) {
        if (closed || stage.exitRequested) return
        stage.log("panel surface available valid=${target.isValid}")
        panelSurface.value = target
    }

    fun updated(target: Surface) {
        if (target === surface && target === panelSurface.value) engine?.cinemaPanelUpdated(target)
    }

    fun detached(target: Surface) {
        if (target === panelSurface.value) panelSurface.value = null
        if (target !== surface) return
        stage.log("panel surface detached")
        release { engine?.detachSurface(target) }
        surface = null
    }

    fun bind(
        current: BiliMediaPlayerController,
        mode: Video3dMode,
        curved: Boolean,
        width: Int,
        height: Int,
    ): Boolean {
        check(!closed)
        if (mode == Video3dMode.MONO && !curved) {
            picture.enabled = true
            val target = panelSurface.value ?: return false
            check(target.isValid)
            closeCurve()
            attachChecked(current, target)
        } else {
            curve?.let { previous ->
                cinemaOptional("curve layout $mode", ::closeCurve) { previous.setLayout(mode) }
            }
            val output = curve ?: CinemaCurve(screen, mesh, mode, ::mounted, ::detachTexture).also { curve = it }
            output.resize(width, height) { attachChecked(current, it) }
            // A new decoder may reuse the current texture without a resize.
            attachChecked(current, checkNotNull(surface))
            check(output.ready)
            picture.enabled = false
        }
        return true
    }

    private fun detachTexture(target: Surface) {
        if (surface !== target) return
        val player = checkNotNull(engine)
        player.detachSurface(target)
        check(!player.ownsSurface(target))
        surface = null
    }

    private fun closeCurve() {
        val output = curve ?: return
        output.close()
        curve = null
    }

    private fun attachChecked(current: BiliMediaPlayerController, target: Surface) {
        if (engine === current && surface === target && current.ownsSurface(target)) return
        check(target.isValid)
        if (engine !== current) {
            resetHeadPose()
            surface?.let { engine?.detachSurface(it) }
        }
        try {
            current.attachSurface(target)
            check(current.ownsSurface(target))
        } catch (e: Exception) {
            runCatching { current.detachSurface(target) }.onFailure(e::addSuppressed)
            stage.log("engine bind failed surfaceValid=${target.isValid}", e)
            throw e
        }
        engine = current
        surface = target
        val route = if (target === panelSurface.value) "TextureView" else "VideoComponent"
        stage.log("engine bound route=$route outputGeneration=${current.cinemaVideo(target).generation}")
    }

    private fun mounted(): Boolean {
        if (closed || !root.valid || !root.enabledInHierarchy) return false
        // SpatialView wraps our root in its own entity. Only a Scene's top-level entity carries scene.
        var parent = root
        while (parent.scene == null) {
            parent = parent.getParent() ?: return false
            if (!parent.valid || !parent.enabledInHierarchy) return false
        }
        return parent.valid && head.valid && head.getParent() === root &&
            auditorium.valid && auditorium.getParent() === root && auditorium.enabledInHierarchy &&
            screen.valid && screen.getParent() === auditorium && screen.enabledInHierarchy &&
            picture.valid && picture.getParent() === auditorium &&
            panel.valid && panel.getParent() === auditorium && panel.enabledInHierarchy
    }

    fun sample(current: BiliMediaPlayerController?): CinemaVideoSample {
        val target = surface
        val detached = CinemaVideoSample(CinemaVideoStatus.Detached)
        if (current == null || engine !== current || target == null ||
            !current.ownsSurface(target) || !mounted()
        ) return detached
        val flat = curve == null
        if (flat) {
            if (!picture.enabledInHierarchy || target !== panelSurface.value) return detached
        } else if (picture.selfEnabled || curve?.ready != true) return detached
        return current.cinemaVideo(target, requirePanelFrame = flat)
    }

    private var screenScale = 1f

    fun publishHeadPose() {
        // The engine can be bound after the first layout; the router drops repeats.
        engine?.headPoseSink?.screen(0f, 0f, CINEMA_SCREEN_Z, screenScale)
        if (closed || !head.valid || !head.enabledInHierarchy || !auditorium.valid) return
        val camera = head.pose
        val eye = camera.position
        val rotation = camera.quaternion
        if (eye == Vector3.ZERO && rotation.x == 0f && rotation.y == 0f && rotation.z == 0f) return
        val room = auditorium.pose
        engine?.headPoseSink?.pushCameraPose(eye, rotation, room.position, room.quaternion)
    }

    fun resetHeadPose() {
        engine?.headPoseSink?.push(0f, 0f, 0f, 0f, 0f, 0f, 1f)
    }

    fun center(elapsedNanos: Long): Boolean {
        if (!mounted()) return waitingForPose("hierarchy", elapsedNanos)
        // Only request tracking after the Stage opens and the anchor has a live scene.
        if (!trackingRequested) {
            trackingRequested = true
            cinemaOptional("camera tracking") {
                val target = AnchorTarget.createCameraTarget()
                head.components.set(AnchorComponent(target, AnchorComponent.TrackingMode.CONTINUOUS))
            }
            return waitingForPose("anchor", elapsedNanos)
        }
        val camera = if (!head.enabledInHierarchy) null else try {
            val transform = head.pose
            val eye = transform.position
            val q = transform.quaternion
            cinemaAnchorPose(eye.x, eye.y, eye.z, q.x, q.y, q.z, q.w)
        } catch (_: IllegalStateException) {
            null
        }
        val pose = resolveCinemaPose(camera, elapsedNanos)
            ?: return waitingForPose("anchor", elapsedNanos)
        // Only the sampling entity tracks the camera. A late native anchor update must
        // never override the committed eye height or move the screen with the head.
        if (camera == null) trackingRequested = false
        auditorium.pose.position = Vector3(pose.eyeX, pose.eyeY, pose.eyeZ)
        auditorium.pose.quaternion = pose.orientation()
        val source = if (camera == null) "fallback" else "camera"
        eyeDrop = if (camera == null) CINEMA_FALLBACK_EYE_DROP_M else CINEMA_TRACKED_EYE_DROP_M
        reapplyControls()
        stage.log("controls placed y=${panel.pose.position.y} unitScale=$unitScale eyeDropM=$eyeDrop")
        stage.log("pose committed source=$source elapsedMs=${elapsedNanos / 1_000_000}")
        return true
    }

    private fun waitingForPose(reason: String, elapsedNanos: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPoseLogMs >= 500L) {
            lastPoseLogMs = now
            stage.log("pose waiting reason=$reason elapsedMs=${elapsedNanos / 1_000_000} " +
                "rootValid=${root.valid} headValid=${head.valid} headEnabled=${head.valid && head.enabledInHierarchy}")
        }
        return false
    }

    fun update(
        settings: ScreenOptions,
        aspect: Float,
        danmakuVisible: Boolean,
        adjusting: Boolean,
    ): CinemaDanmakuLayout? {
        if (closed || settings.environment.mixed != stage.mixed) return null
        if (appliedOptions?.environment != settings.environment) backdrop?.let { layer ->
            cinemaOptional("backdrop update", {
                backdrop = null
                backdropLayer.close()
            }) { layer.show(settings.environment) }
        }
        appliedOptions = settings
        val safeScale = safeCinemaScale(settings.scale)
        val safeAspect = safeCinemaAspect(aspect)
        val scale = safeScale * min(1f, safeAspect / DEFAULT_ASPECT)
        screen.pose.scaleVector = Vector3(scale, scale * DEFAULT_ASPECT / safeAspect, scale)
        val flatScale = panelScale * scale
        picture.pose.scaleVector = Vector3(flatScale, flatScale * DEFAULT_ASPECT / safeAspect, flatScale)
        val layout = computeCinemaDanmakuLayout(safeScale, safeAspect)
        appliedAspect = safeAspect
        placeControls(settings, safeScale, safeAspect, layout)
        screenScale = scale
        engine?.headPoseSink?.screen(0f, 0f, CINEMA_SCREEN_Z, scale)
        arcAllowed = danmakuVisible && !adjusting
        if (!arcAllowed) arc?.hide()
        danmakuPanel?.let { overlay ->
            try {
                overlay.pose.position = Vector3(layout.positionX, layout.positionY, layout.positionZ)
                overlay.pose.quaternion = Quat()
                overlay.pose.scaleVector = Vector3(
                    layout.scaleX * unitScale, layout.scaleY * unitScale, layout.scaleZ * unitScale)
                overlay.enabled = danmakuVisible && !adjusting
            } catch (e: Exception) {
                stage.log("danmaku update unavailable", e)
                disableDanmaku()
            }
        }
        return layout
    }

    fun setSettingsExpanded(expanded: Boolean) {
        if (closed || settingsExpanded == expanded) return
        settingsExpanded = expanded
        reapplyControls()
    }

    /** Recenter and tray changes both start from the stored pose, never the previous offset. */
    private fun reapplyControls() {
        val options = appliedOptions ?: return
        val scale = safeCinemaScale(options.scale)
        placeControls(options, scale, appliedAspect, computeCinemaDanmakuLayout(scale, appliedAspect))
    }

    private fun placeControls(
        settings: ScreenOptions, safeScale: Float, safeAspect: Float, layout: CinemaDanmakuLayout,
    ) {
        val offset = settings.panel
        val controlsPose = computeCinemaControlsPose(
            safeScale, safeAspect, Math.toRadians(offset.yaw.toDouble()).toFloat(), eyeDrop, settingsExpanded)
        val yaw = Math.toRadians(offset.yaw.toDouble()).toFloat() / 2f
        val pitch = controlsPose.pitchHalfRad
        arcScreen = ArcScreen(
            safeAspect, safeScale,
            arcDanmakuMinDistance(controlsPose, safeScale, safeAspect, yaw),
            settings.mode,
        )
        val depth = controlsDepth(controlsPose, layout, yaw)
        panel.pose.position = Vector3(offset.x, controlsPose.positionY + offset.y, depth)
        panel.pose.quaternion = Quat(cos(yaw) * sin(pitch), sin(yaw) * cos(pitch),
            -sin(yaw) * sin(pitch), cos(yaw) * cos(pitch))
    }

    fun hideArcDanmaku() {
        arc?.hide()
    }

    val arcEligible get() = !closed && arc != null && arcAllowed && arcScreen != null &&
        curve?.ready == true && mounted()

    private val readback = ArcReadbackGuard()

    fun renderArcDanmaku(
        engine: DanmakuEngine, settings: DanmakuSettings, nowNanos: Long, periodNanos: Long,
        windowFlags: Int?,
    ): Boolean {
        val output = arc ?: return false
        val screen = arcScreen
        if (!arcEligible || screen == null) {
            output.hide()
            return false
        }
        val video = surface
        val sourceId = if (screen.mode == Video3dMode.MONO) -1L
            else readback.source(windowFlags, this.engine, video)
        val blocked = sourceId < 0L
        val guarded = if (screen.protectedContent == blocked) screen
            else screen.copy(protectedContent = blocked).also { arcScreen = it }
        return output.render(engine, settings, guarded, video, sourceId, nowNanos, periodNanos)
    }

    private fun addTapTargets(physics: PhysicsMaterialResource) {
        for (axis in 0..2) {
            fun vector(a: Float, b: Float) = Vector3(if (axis == 0) a else b,
                if (axis == 1) a else b, if (axis == 2) a else b)
            val shape = ShapeResource.createBox(vector(0.03f, 10.06f)).also(tapLayer::own)
            for (sign in listOf(-1f, 1f)) {
                val target = tapLayer.child(auditorium, Entity())
                target.enabled = false
                target.pose.position = vector(sign * 5f, 0f)
                target.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = physics))
                target.components.set(InteractableComponent())
                blankTargets.add(target)
                wakeSources.background = true
            }
        }
    }

    fun controlsVisible(visible: Boolean) {
        if (closed || blankTargets.isEmpty()) return
        cinemaOptional("blank targets visible=${!visible}", ::removeTapTargets) {
            blankTargets.forEach { it.enabled = !visible }
        }
    }

    private fun removeTapTargets() {
        blankTargets.clear()
        wakeSources.background = false
        tapLayer.close()
    }

    fun dispose() {
        if (closed) return
        closed = true
        resetHeadPose()
        disableDanmaku()
        release { arc?.close() }
        arc = null
        if (::panel.isInitialized) release { if (panel.valid) panel.enabled = false }
        release { closeCurve() }
        surface?.let { target -> release { detachTexture(target) } }
        panelSurface.value = null
        removeTapTargets()
        backdropLayer.close()
        required.close()
        colliderLayer.close()
        release { if (root.valid) root.destroy() }
        // Entity destruction also drops any component whose explicit removal failed.
        if (curve != null) release { closeCurve() }
        engine = null
        surface = null
    }
}
