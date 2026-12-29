package dev.lethewind.bilispace.cinema

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.BindWindowBackDispatcher
import dev.lethewind.bilispace.state.WindowLocals
import dev.lethewind.bilispace.ui.BiliSpatialTheme
import dev.lethewind.bilispace.ui.SpatialUiSession
import kotlin.math.*

internal const val CINEMA_SCREEN_Z = -4.8f
internal const val CINEMA_CONTROLS_Z = -2.8f
internal const val CINEMA_SCREEN_BASE_WIDTH_M = 4.6f
internal const val CINEMA_CURVE_HALF_ANGLE_RAD = 14.0 * PI / 180.0
// CurvedScreenMesh edges curve forward (+Z) by radius * (1 - cos(halfAngle)) = (width / 2) * tan(halfAngle / 2).
internal val CINEMA_SCREEN_BASE_SAGITTA_M =
    (CINEMA_SCREEN_BASE_WIDTH_M / 2.0 * tan(CINEMA_CURVE_HALF_ANGLE_RAD / 2.0)).toFloat()
internal const val CINEMA_DANMAKU_Z_CLEARANCE_M = 0.08f
private const val CINEMA_DANMAKU_WIDTH_COVERAGE = 0.94f
private const val CINEMA_DANMAKU_HEIGHT_COVERAGE = 0.76f
private const val CINEMA_DANMAKU_TOP_MARGIN = 0.03f
private const val CINEMA_DANMAKU_MAX_WIDTH_DP = 1280
private const val CINEMA_DANMAKU_MAX_HEIGHT_DP = 960
private const val CINEMA_DANMAKU_MIN_SIDE_DP = 320

internal const val CINEMA_FLOOR_Y = -2.1f
// The controls attachment has one fixed size. Only the bar at its bottom is solid while idle;
// the space above it is transparent and hosts subtitles and the on-demand trays.
internal const val CINEMA_CONTROLS_PANEL_WIDTH_DP = 1280
internal const val CINEMA_CONTROLS_PANEL_HEIGHT_DP = 540
internal const val CINEMA_CONTROLS_BAR_HEIGHT_DP = 136
internal const val CINEMA_SETTINGS_HEIGHT_DP = 136
internal const val CINEMA_TRAY_GAP_DP = 8
// Two 60 dp rows need a little more than the closed bar's 100 dp of clearance.
internal const val CINEMA_SETTINGS_DROP_M = 0.08f
internal const val CINEMA_CONTROLS_HALF_HEIGHT_M = CINEMA_CONTROLS_PANEL_HEIGHT_DP * CINEMA_PANEL_METERS_PER_DP / 2f
internal const val CINEMA_CONTROLS_BAR_HEIGHT_M = CINEMA_CONTROLS_BAR_HEIGHT_DP * CINEMA_PANEL_METERS_PER_DP
/** Visible gap between the bottom of the picture and the top of the bar, about two degrees of view. */
internal const val CINEMA_CONTROLS_CLEARANCE_M = 0.125f
private const val CINEMA_CONTROLS_MIN_DROP_M = 0.6f

/** How far the eye may sink below a tracked anchor while the viewer settles into the seat. */
internal const val CINEMA_TRACKED_EYE_DROP_M = 0.15f
/** Without tracking the anchor is a guessed 1.5 m; a seated eye was measured about 0.8 m below it. */
internal const val CINEMA_FALLBACK_EYE_DROP_M = 0.9f

/**
 * The runtime decides how many metres a dp spans (about 0.00068 on B3110), while all placement here
 * assumes [CINEMA_PANEL_METERS_PER_DP]. Scaling the panel entity by this makes the assumption true.
 */
internal fun cinemaPanelUnitScale(widthDp: Float, widthMeters: Float): Float {
    val scale = widthDp * CINEMA_PANEL_METERS_PER_DP / widthMeters
    return if (scale.isFinite() && scale > 0f) scale else 1f
}

internal data class CinemaControlsPose(
    val positionY: Float,
    val positionZ: Float,
    val pitchHalfRad: Float,
)

/**
 * Pure placement math for the controls panel. The top edge of the bar stays [CINEMA_CONTROLS_CLEARANCE_M]
 * under the lowest sightline to the picture for every eye between the anchor and [eyeDropM] below it.
 * The bar is nearer than the screen, so a lower eye sees it move up into the picture.
 * A yawed bar has one end farther away, so it drops far enough for that end too.
 */
internal fun computeCinemaControlsPose(
    screenScale: Float,
    aspect: Float,
    yawRad: Float = 0f,
    eyeDropM: Float = CINEMA_FALLBACK_EYE_DROP_M,
    settingsExpanded: Boolean = false,
): CinemaControlsPose {
    val safeScale = if (screenScale.isFinite() && screenScale > 0f) screenScale.coerceIn(0.75f, 1.45f) else 1f
    val safeAspect = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.4f, 4.0f) else DEFAULT_ASPECT
    val yaw = if (yawRad.isFinite()) yawRad else 0f
    val eyeDrop = if (eyeDropM.isFinite()) eyeDropM.coerceIn(0f, 1.5f) else CINEMA_FALLBACK_EYE_DROP_M
    val effectiveScale = safeScale * min(1f, safeAspect / DEFAULT_ASPECT)
    val screenHalfHeightM = (CINEMA_SCREEN_BASE_WIDTH_M * effectiveScale / safeAspect) / 2f
    val screenBack = abs(CINEMA_SCREEN_Z)
    val screenFront = screenBack - CINEMA_SCREEN_BASE_SAGITTA_M * effectiveScale
    // Needed drop is convex in the eye height, so the two extreme eyes cover all those between. Curved
    // corners are lowest from above the bottom edge, the flat screen or curve centre from below it.
    fun dropAt(distance: Float) = max(CINEMA_CONTROLS_MIN_DROP_M, CINEMA_CONTROLS_CLEARANCE_M +
        listOf(0f, eyeDrop).maxOf { eye ->
            eye + max((screenHalfHeightM - eye) / screenFront, (screenHalfHeightM - eye) / screenBack) * distance
        })
    val distance = abs(CINEMA_CONTROLS_Z)
    // Tilt the face of the bar, not the empty centre of the panel, towards the eye.
    val tilt = -atan2(dropAt(distance) + CINEMA_CONTROLS_BAR_HEIGHT_M / 2f, distance)
    // Height of the bar's top edge above the panel centre, along the panel.
    val barTop = CINEMA_CONTROLS_BAR_HEIGHT_M - CINEMA_CONTROLS_HALF_HEIGHT_M
    val centre = distance - barTop * sin(tilt) * cos(yaw)
    val side = CINEMA_CONTROLS_PANEL_WIDTH_DP * CINEMA_PANEL_METERS_PER_DP / 2f * abs(sin(yaw))
    val topDrop = max(dropAt(centre - side), dropAt(centre + side))
    val settingsDrop = if (settingsExpanded) CINEMA_SETTINGS_DROP_M else 0f
    return CinemaControlsPose(
        positionY = -topDrop - barTop * cos(tilt) - settingsDrop,
        positionZ = CINEMA_CONTROLS_Z,
        pitchHalfRad = tilt / 2f,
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

/** How far behind its centre the far edge of a yawed, pitched control panel reaches. */
private fun controlsDepthExtent(controls: CinemaControlsPose, halfYaw: Float): Float {
    val yaw = halfYaw * 2f
    val halfWidth = CINEMA_CONTROLS_PANEL_WIDTH_DP * CINEMA_PANEL_METERS_PER_DP / 2f
    return halfWidth * abs(sin(yaw)) +
        CINEMA_CONTROLS_HALF_HEIGHT_M * abs(sin(controls.pitchHalfRad * 2f) * cos(yaw))
}

/**
 * Nearest distance curved danmaku may be pushed to by foreground avoidance. Their arc edges
 * (the part closest to the viewer) must stay behind every point of the controls and its trays.
 */
internal fun arcDanmakuMinDistance(
    controls: CinemaControlsPose,
    screenScale: Float,
    aspect: Float,
    halfYaw: Float,
): Float {
    val scale = (screenScale.coerceIn(0.75f, 1.45f) * min(1f, aspect / DEFAULT_ASPECT))
    val sagitta = CINEMA_SCREEN_BASE_SAGITTA_M * scale
    val nearestAllowedZ = controls.positionZ - controlsDepthExtent(controls, halfYaw) - 0.1f
    val push = (nearestAllowedZ - CINEMA_SCREEN_Z - sagitta) / cos(CINEMA_CURVE_HALF_ANGLE_RAD).toFloat()
    return (abs(CINEMA_SCREEN_Z) - push).coerceIn(
        0.85f, abs(CINEMA_SCREEN_Z) - CINEMA_DANMAKU_Z_CLEARANCE_M)
}

/** Keep even the far edge of a yawed, pitched control panel in front of the danmaku plane. */
internal fun controlsDepth(controls: CinemaControlsPose, danmaku: CinemaDanmakuLayout, halfYaw: Float): Float {
    return max(controls.positionZ, danmaku.positionZ + 0.05f + controlsDepthExtent(controls, halfYaw))
}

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
