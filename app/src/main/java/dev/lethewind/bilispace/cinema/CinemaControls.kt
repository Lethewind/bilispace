package dev.lethewind.bilispace.cinema

import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import dev.lethewind.bilispace.R
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import dev.lethewind.bilispace.state.diagnostic
import dev.lethewind.bilispace.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// The panel floats 2.8 m away instead of 1.75 m. The larger steps of the shared type ladder
// (title 22 sp, hero 30 sp) keep the same visual angle as body text in the windows.
private val KeyHeight = BiliTokens.HitMin
private val LocalKeyPadding = staticCompositionLocalOf { 16.dp }
private val ProgressHeight = 52.dp
private val TrackInset = 12.dp
private val PanelWidth = CINEMA_CONTROLS_PANEL_WIDTH_DP.dp
private val PanelHeight = CINEMA_CONTROLS_PANEL_HEIGHT_DP.dp
private val BarHeight = CINEMA_CONTROLS_BAR_HEIGHT_DP.dp
private val BarWidth = 1216.dp

/** A resting ray keeps the bar up this long. Only deliberate movement restarts the wait. */
private const val HOVER_IDLE_MS = 8_000L
private const val IDLE_MS = 4_000L
private const val FADE_MS = 180
/** Gap between subtitle and bar. It clears the scrub bubble. */
private val CueGap = 16.dp
/** With the bar folded away, the subtitle starts this far above the bar slot, right under the picture. */
private val FoldedCueTop = 68.dp

private val sizes = listOf("小幕" to .8f, "标准" to 1f, "巨幕" to 1.2f, "IMAX" to 1.4f)

private enum class KeyStyle { Plain, Option, Primary, Exit }

private enum class CinemaPopover { Quality, Settings }

/** Until a ray target exists there is no way to bring the bar back from the scene, so it stays up. */
internal fun cinemaControlsPinned(alwaysShow: Boolean, stageActive: Boolean, canWake: Boolean): Boolean =
    alwaysShow || !stageActive || !canWake

@Composable
private fun Key(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    style: KeyStyle = KeyStyle.Plain,
    cue: BiliCue = BiliCue.Click,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    action: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val fill = when {
        style == KeyStyle.Primary -> palette.pink
        selected -> palette.selectFill
        style == KeyStyle.Exit -> Color.Transparent
        else -> palette.controlFill
    }
    val ink = when {
        !enabled -> palette.tertiaryInk
        // Dark ink keeps 7:1 on the pink key in both themes.
        style == KeyStyle.Primary -> Color(0xFF12141A)
        selected || style != KeyStyle.Option -> palette.primaryInk
        else -> palette.secondaryInk
    }
    // Large accessibility text takes the room of the decorative glyphs. The labels carry the meaning.
    val showIcon = icon != null && LocalDensity.current.fontScale <= 1.3f
    Row(
        modifier.height(KeyHeight).widthIn(min = KeyHeight)
            .then(if (style == KeyStyle.Exit) Modifier.widthIn(min = 148.dp).onSizeChanged {
                diagnostic("cinema exit bounds width=${it.width} height=${it.height}")
            } else Modifier)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(fill)
            .then(if (style == KeyStyle.Exit) {
                Modifier.border(1.dp, palette.hairline, RoundedCornerShape(BiliTokens.PillRadius))
            } else Modifier)
            .then(if (style == KeyStyle.Option) Modifier.semantics { this.selected = selected } else Modifier)
            .biliClickable(radius = BiliTokens.PillRadius, cue = cue, enabled = enabled, onClick = action)
            .padding(horizontal = LocalKeyPadding.current),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showIcon) BiliIcon(checkNotNull(icon), Modifier.padding(end = 6.dp), tint = ink, size = 22.dp)
        Text(label, style = BiliType.title(), color = ink, maxLines = 1)
    }
}

@Composable
private fun OptionKey(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    action: () -> Unit,
) = Key(label, modifier, selected, KeyStyle.Option, BiliCue.Select, enabled, icon, action)

/** Glass tray above the bar. It fades and rises in, and swallows taps so they do not count as outside. */
@Composable
private fun Tray(compact: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalBiliPalette.current
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(FADE_MS)) }
    Column(
        Modifier
            .then(if (compact) Modifier.width(BarWidth).height(CINEMA_SETTINGS_HEIGHT_DP.dp) else Modifier)
            .graphicsLayer {
                alpha = appear.value
                translationY = (1f - appear.value) * 12.dp.toPx()
            }
            .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, clipContent = false)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(
                horizontal = if (compact) 12.dp else BiliTokens.GapRelaxed,
                vertical = if (compact) 6.dp else BiliTokens.CardInset,
            ),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        content = content,
    )
}

@Composable
private fun RowScope.SettingsGroup(@DrawableRes icon: Int, title: String, content: @Composable RowScope.() -> Unit) {
    val palette = LocalBiliPalette.current
    // Keep full-height ray targets. Larger accessibility fonts can scroll within each group.
    Row(
        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BiliIcon(icon, tint = palette.tertiaryInk, size = 20.dp)
        Text(title, style = BiliType.subtitle(), color = palette.tertiaryInk, maxLines = 1)
        CompositionLocalProvider(LocalKeyPadding provides 8.dp) { content() }
    }
}

@Composable
private fun Divider() =
    Box(Modifier.width(1.dp).height(32.dp).background(LocalBiliPalette.current.hairline))

/** The curve must be on screen, and the viewer may still prefer the flat panel over it. */
internal fun curvedDanmakuWanted(curveEligible: Boolean, settings: DanmakuSettings) = curveEligible && settings.curved

private val danmakuSizes = listOf("小字" to 0.8f, "中字" to 1f, "大字" to 1.25f)
private val danmakuOpacities = listOf("55%" to 0.55f, "85%" to 0.85f, "100%" to 1f)

internal fun PlayerUiState.cinemaDanmaku(): DanmakuSettings =
    if (subtitlesEnabled && (subtitleAvailable || subtitleText.isNotBlank())) danmakuSettings.copy(
        displayAreaFraction = danmakuSettings.displayAreaFraction.coerceAtMost(0.75f),
        showBottom = false,
    ) else danmakuSettings

/** Hands out the State itself. Reading it inside a composable body would recompose that body every tick. */
@Composable
internal fun PlayerUiState.cinemaPosition(): State<Long> =
    LocalPlaybackPositionMs.current?.collectAsState() ?: rememberUpdatedState(positionMs)

internal val CinemaDanmakuDefaultWidth = 1280.dp
internal val CinemaDanmakuDefaultHeight = 540.dp

/** Keep the frame-driven overlay separate from transport visibility and the subtitle baseline. */
@Composable
internal fun CinemaDanmaku(
    p: PlayerUiState,
    modifier: Modifier = Modifier,
    width: Dp = CinemaDanmakuDefaultWidth,
    height: Dp = CinemaDanmakuDefaultHeight,
    active: Boolean = true,
    wakeWhenHidden: (() -> Unit)? = null,
    /** False while the curved layer renders the text; the panel keeps handling wake input. */
    draw: Boolean = true,
) {
    // The attachment can receive Android input even with its spatial collider removed.
    // Keep the key handler mounted through the key-up that follows a successful wake.
    val wake by rememberUpdatedState(if (active) wakeWhenHidden else null)
    val enabled = wake != null
    val keys = remember { CinemaWakeKeys() }
    val focus = remember { FocusRequester() }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, enabled) {
        if (focused && enabled) focus.requestFocus()
    }
    val tap = if (enabled) Modifier.pointerInput(Unit) {
        detectTapGestures { wake?.invoke() }
    } else Modifier
    Box(modifier.width(width).height(height)
        .onPreviewKeyEvent { event ->
            keys.handle(event.nativeKeyEvent, enabled) { wake?.invoke() }
        }
        .focusRequester(focus)
        .focusTarget()
        .then(tap)) {
        if (active && draw && p.danmakuSettings.enabled && p.danmakuList.isNotEmpty()) {
            // The overlay follows the live clock by itself. The snapshot only serves hosts without one.
            DanmakuOverlay(p.danmakuList, p.positionMs, p.isPlaying && !p.isBuffering,
                p.playbackSpeed, p.cinemaDanmaku(), Modifier.fillMaxSize())
        }
    }
}

@Stable
private class CinemaBackFocusState {
    val requester = FocusRequester()
    var hasFocus by mutableStateOf(false)
    var pressedKeyCode: Int? = null
}

@Composable
internal fun CinemaControls(
    p: PlayerUiState,
    pinned: Boolean,
    controller: BiliSpaceActions,
    wake: MutableIntState,
    scaleGesture: CinemaScaleGesture = remember { CinemaScaleGesture() },
    canAdjust: Boolean = true,
    onRecenter: (suspend () -> Boolean)? = null,
    curved: Boolean = false,
    onCurveChange: ((Boolean) -> Unit)? = null,
    onVisibility: (Boolean) -> Unit = {},
    /** The stored "常驻播控" preference. */
    alwaysShow: Boolean = pinned,
    /** Counts taps on the film or the room. They close an open tray. */
    outsideTaps: IntState? = null,
    onSettingsExpanded: (Boolean) -> Unit = {},
) {
    val palette = LocalBiliPalette.current
    var autoHidden by remember { mutableStateOf(false) }
    // "收起" holds until the next wake, whatever pins the bar or restarts the idle timer.
    var foldedAtWake by remember { mutableStateOf<Int?>(null) }
    val visible = foldedAtWake != wake.intValue && (pinned || !autoHidden)
    val wakeKeys = remember { CinemaWakeKeys() }
    var popover by remember(p.detail?.bvid, p.currentPartIndex) { mutableStateOf<CinemaPopover?>(null) }
    var activity by remember { mutableIntStateOf(0) }
    var feedback by remember(p.gestureSession) { mutableStateOf<String?>(null) }
    LaunchedEffect(p.toastSequence) {
        if (p.toastMessage != null) feedback = p.toastMessage
    }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(3_000)
            feedback = null
        }
    }
    var pressing by remember { mutableStateOf(false) }
    val barSource = remember { MutableInteractionSource() }
    val barHovered by barSource.collectIsHoveredAsState()
    val scrub = rememberScrub(p)
    val scrubbing by remember(scrub) { derivedStateOf { scrub.value != null } }
    val adjusting = scaleGesture.adjusting
    val saved = scaleGesture.savedPercent
    val backFocus = remember { CinemaBackFocusState() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val backOwner = LocalOnBackPressedDispatcherOwner.current
    fun interact(action: () -> Unit) {
        if (!scaleGesture.canTap()) {
            diagnostic("cinema interact ignored")
            return
        }
        wake.intValue++
        action()
    }
    // Entering a tray ends a resize, so both never claim the space above the bar.
    fun toggle(target: CinemaPopover) {
        scaleGesture.setAdjustmentMode(false)
        popover = if (popover == target) null else target
    }
    val dispatchBack by rememberUpdatedState {
        diagnostic("cinema back dispatched popover=$popover adjusting=$adjusting")
        val dispatcher = backOwner?.onBackPressedDispatcher
        if (dispatcher != null && dispatcher.hasEnabledCallbacks()) {
            dispatcher.onBackPressed()
        } else {
            when {
                popover != null -> {
                    popover = null
                    wake.intValue++
                }
                adjusting -> {
                    scaleGesture.setAdjustmentMode(false)
                    wake.intValue++
                }
                else -> controller.exitCinemaStage()
            }
        }
    }

    BackHandler(enabled = popover != null || adjusting) {
        when {
            popover != null -> popover = null
            adjusting -> scaleGesture.setAdjustmentMode(false)
        }
        wake.intValue++
    }

    // Keep focus on the root key listener even after transport buttons auto-hide or while pinned.
    LaunchedEffect(backFocus, windowFocused, visible) {
        if (!windowFocused) {
            backFocus.pressedKeyCode = null
            return@LaunchedEffect
        }
        snapshotFlow { backFocus.hasFocus }.collect { held ->
            if (!held) runCatching { backFocus.requester.requestFocus() }
        }
    }

    LaunchedEffect(p.seekable, p.durationMs) {
        if (!p.seekable || p.durationMs <= 0L) scrub.value = null
    }
    LaunchedEffect(saved) {
        if (saved != null) {
            delay(1_200)
            scaleGesture.clearHint()
        }
    }
    LaunchedEffect(visible, pinned, windowFocused) {
        diagnostic("cinema controls visible=$visible pinned=$pinned focused=$windowFocused")
        onVisibility(visible)
    }
    LaunchedEffect(wake.intValue, activity, pinned, p.playbackActive, adjusting, scrubbing, popover, pressing) {
        autoHidden = false
        if (!pinned && p.playbackActive && !adjusting && !scrubbing && popover == null && !pressing) {
            delay(IDLE_MS)
            // Hover is read here and never restarts the wait: a ray flickering over an edge would hold the bar.
            if (barHovered) delay(HOVER_IDLE_MS - IDLE_MS)
            autoHidden = true
        }
    }
    LaunchedEffect(visible) { if (!visible) popover = null }
    val seenOutside = remember { intArrayOf(outsideTaps?.intValue ?: 0) }
    LaunchedEffect(outsideTaps?.intValue) {
        val count = outsideTaps?.intValue ?: 0
        if (count != seenOutside[0]) popover = null
        seenOutside[0] = count
    }
    val fade = animateFloatAsState(if (visible) 1f else 0f, tween(FADE_MS), label = "cinema-controls")
    val barShown by remember { derivedStateOf { fade.value > 0.01f } }
    val scope = rememberCoroutineScope()
    fun recenter() {
        val action = onRecenter ?: return
        scope.launch {
            val centered = try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!centered) feedback = "暂时无法回中，请确认头显定位后重试"
        }
    }

    // The attachment keeps one size, so the bar stays where the scene placed it below the picture.
    // It is transparent apart from the glass pieces, and hosts the back and wake keys while folded.
    Box(
        Modifier
            .width(PanelWidth)
            .height(PanelHeight)
            .onSizeChanged { diagnostic("cinema controls measured width=${it.width} height=${it.height}") }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (wakeKeys.handle(native, !visible) { wake.intValue++ }) return@onPreviewKeyEvent true
                if (native.action == KeyEvent.ACTION_DOWN) activity++
                val code = native.keyCode
                if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_BUTTON_B) return@onPreviewKeyEvent false
                when (native.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (native.repeatCount == 0) backFocus.pressedKeyCode = code
                        true
                    }
                    KeyEvent.ACTION_UP -> {
                        val owned = backFocus.pressedKeyCode == code
                        backFocus.pressedKeyCode = null
                        diagnostic("cinema back key code=$code owned=$owned cancelled=${native.isCanceled}")
                        if (owned && !native.isCanceled) dispatchBack()
                        true
                    }
                    else -> true
                }
            }
            .focusRequester(backFocus.requester)
            .onFocusChanged { backFocus.hasFocus = it.hasFocus }
            .focusTarget(),
    ) {
        // Behind everything: taps on empty space close a tray, or wake the folded bar.
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures {
                if (popover != null) popover = null
                wake.intValue++
            }
        })
        val upNext = p.upNextVideo
        val countdown = p.upNextCountdownSec
        val showNext = upNext != null && countdown != null
        Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            var cueHeight by remember { mutableIntStateOf(0) }
            val folded = animateFloatAsState(
                if (visible || showNext) 0f else 1f, tween(FADE_MS), label = "cinema-cue")
            val cue = p.error ?: p.subtitleText.takeIf { p.subtitlesEnabled }.orEmpty()
            Box(
                Modifier
                    .offset { IntOffset(0, (folded.value * (cueHeight + (CueGap - FoldedCueTop).toPx())).roundToInt()) }
                    .onSizeChanged { cueHeight = it.height },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    feedback != null -> Text(feedback.orEmpty(), style = BiliType.title(), color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.background(palette.theaterBackdrop, RoundedCornerShape(BiliTokens.ControlRadius))
                            .padding(16.dp, 6.dp))
                    saved != null || adjusting -> {
                        val percent = ((scaleGesture.preview ?: p.cinemaScreenScale) * 100).roundToInt()
                        Text(
                            if (saved != null) "已保存 · $saved%" else "双手捏合幕布 · $percent%",
                            style = BiliType.title(),
                            color = palette.blueInk,
                            maxLines = 1,
                            modifier = Modifier
                                .background(palette.floatingGlass, RoundedCornerShape(BiliTokens.PillRadius))
                                .padding(18.dp, 8.dp),
                        )
                    }
                    cue.isNotBlank() -> Text(
                        cue,
                        color = Color.White,
                        style = BiliType.hero(),
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        // Subtitles sit on the film, so they stay white on black in both themes.
                        modifier = Modifier.widthIn(max = 1120.dp)
                            .background(palette.theaterBackdrop.copy(alpha = 0.7f), RoundedCornerShape(BiliTokens.ControlRadius))
                            .padding(16.dp, 6.dp),
                    )
                }
            }
            if (upNext != null && countdown != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.widthIn(max = 1120.dp).height(62.dp)
                        .background(palette.theaterBackdrop.copy(alpha = 0.82f), RoundedCornerShape(BiliTokens.PillRadius))
                        .padding(start = 20.dp, end = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "$countdown 秒后即将播放：${upNext.title}",
                        color = Color.White, style = BiliType.title(), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    Key("立即播放", style = KeyStyle.Primary) { interact(controller::playUpNextNow) }
                    // The countdown plate is dark in both themes.
                    Box(Modifier.background(palette.floatingGlass, RoundedCornerShape(BiliTokens.PillRadius))) {
                        Key("取消") { interact(controller::cancelUpNext) }
                    }
                }
            }
            val activeScale = scaleGesture.preview ?: p.cinemaScreenScale
            if (visible && adjusting) {
                Spacer(Modifier.height(8.dp))
                Tray {
                    Row(horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
                        verticalAlignment = Alignment.CenterVertically) {
                        PanelHandles(scaleGesture, p.gestureSession)
                        if (onRecenter != null) {
                            Key("回中") { interact { recenter() } }
                            Key("舒适视角") {
                                interact {
                                    scaleGesture.resetToComfort(p.cinemaScreenScale, controller::setCinemaScreenScale)
                                    recenter()
                                }
                            }
                        }
                        Key("完成调整", selected = true) { interact { scaleGesture.setAdjustmentMode(false) } }
                    }
                }
            } else if (visible && popover == CinemaPopover.Quality) {
                Spacer(Modifier.height(8.dp))
                Tray {
                    Row(Modifier.widthIn(max = 1152.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy)) {
                        p.qualityOptions().forEach { option ->
                            val chipLabel = formatControlBarQualityLabel(option.label, option.qn, compact = true)
                            OptionKey(chipLabel, option.qn == p.selectedQn) {
                                interact {
                                    popover = null
                                    controller.selectQuality(option.qn)
                                }
                            }
                        }
                    }
                }
            } else if (visible && popover == CinemaPopover.Settings) {
                Spacer(Modifier.height(8.dp))
                DisposableEffect(onSettingsExpanded) {
                    onSettingsExpanded(true)
                    onDispose { onSettingsExpanded(false) }
                }
                Tray(compact = true) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SettingsGroup(R.drawable.ic_bili_3d, "画面立体") {
                            Video3dMode.entries.forEach { mode ->
                                OptionKey(mode.label, mode == p.video3dMode) {
                                    interact {
                                        onCurveChange?.invoke(false)
                                        controller.setVideo3dMode(mode)
                                    }
                                }
                            }
                            Divider()
                            if (onCurveChange != null && p.video3dMode == Video3dMode.MONO) {
                                Key(if (curved) "切回平面" else "切换曲面") { interact { onCurveChange(!curved) } }
                            }
                            OptionKey("防遮挡", p.danmakuSettings.protectPicture) {
                                interact { controller.updateDanmakuSettings { it.copy(protectPicture = !it.protectPicture) } }
                            }
                        }
                        SettingsGroup(R.drawable.ic_bili_cinema, "幕布视野") {
                            sizes.forEach { (label, scale) ->
                                OptionKey(label, abs(scale - activeScale) < 0.01f) {
                                    interact {
                                        scaleGesture.clearHint()
                                        controller.setCinemaScreenScale(scale)
                                    }
                                }
                            }
                            Divider()
                            if (canAdjust) {
                                Key("调整幕布") {
                                    interact {
                                        popover = null
                                        scaleGesture.setAdjustmentMode(true)
                                    }
                                }
                            } else {
                                Key("仅预设") { interact { feedback = "幕布交互暂不可用，请使用预设尺寸" } }
                            }
                            if (onRecenter != null) Key("回中") { interact { recenter() } }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SettingsGroup(R.drawable.ic_bili_theater, "观影环境") {
                            CinemaEnvironment.entries.forEach { env ->
                                OptionKey(env.label, env == p.cinemaEnvironment) { interact { controller.setCinemaEnvironment(env) } }
                            }
                            Divider()
                            // The stored preference, not [pinned]: the host also pins while nothing can wake.
                            OptionKey("常驻播控", alwaysShow, icon = R.drawable.ic_bili_pin) {
                                interact { controller.updateSettings { it.copy(alwaysShowPlayerControls = !it.alwaysShowPlayerControls) } }
                            }
                        }
                        SettingsGroup(R.drawable.ic_bili_danmaku, "弹幕") {
                            val style = p.danmakuSettings
                            // Only a curved or stereo screen has a curve to follow.
                            if (onCurveChange != null && (curved || p.video3dMode != Video3dMode.MONO)) {
                                OptionKey("曲面弹幕", style.curved) {
                                    interact { controller.updateDanmakuSettings { it.copy(curved = !it.curved) } }
                                }
                                Divider()
                            }
                            danmakuSizes.forEach { (label, size) ->
                                OptionKey(label, abs(size - style.fontScale) < 0.01f,
                                    Modifier.semantics { contentDescription = "弹幕字号 $label" }) {
                                    interact { controller.updateDanmakuSettings { it.copy(fontScale = size) } }
                                }
                            }
                            Divider()
                            danmakuOpacities.forEach { (label, opacity) ->
                                OptionKey(label, abs(opacity - style.opacity) < 0.01f,
                                    Modifier.semantics { contentDescription = "弹幕不透明度 $label" }) {
                                    interact { controller.updateDanmakuSettings { it.copy(opacity = opacity) } }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(if (visible && (adjusting || popover != null) || showNext) CINEMA_TRAY_GAP_DP.dp else CueGap))
            Box(Modifier.width(BarWidth).height(BarHeight)) {
                if (barShown) Column(
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = fade.value }
                        .hoverable(barSource)
                        .pointerInput(Unit) {
                            try {
                                awaitPointerEventScope {
                                    var anchor: Offset? = null
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val down = event.changes.any { it.pressed }
                                        if (down != pressing) diagnostic("cinema pointer target=Controls down=$down")
                                        pressing = down
                                        // A hand ray jitters while resting. Only a real move restarts the wait.
                                        val at = event.changes.firstOrNull()?.position ?: continue
                                        val from = anchor
                                        if (from == null || (at - from).getDistance() > 24.dp.toPx()) {
                                            anchor = at
                                            if (from != null) activity++
                                        }
                                    }
                                }
                            } finally {
                                pressing = false
                            }
                        }
                        .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, clipContent = false)
                        .padding(BiliTokens.GapRelaxed, 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CinemaProgress(p, scrub) { target -> interact { controller.seekTo(target) } }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Key("10秒", Modifier.semantics { contentDescription = "后退 10 秒" },
                            enabled = p.seekable, icon = R.drawable.ic_bili_rewind) {
                            interact { controller.seekRelative(-10_000) }
                        }
                        Key(
                            label = when {
                                p.error != null -> "重试"
                                p.playbackActive -> "暂停"
                                else -> "播放"
                            },
                            modifier = Modifier.widthIn(min = 132.dp),
                            style = KeyStyle.Primary,
                            icon = when {
                                p.error != null -> R.drawable.ic_bili_refresh
                                p.playbackActive -> R.drawable.ic_bili_pause
                                else -> R.drawable.ic_bili_play
                            },
                        ) {
                            interact {
                                if (p.error != null) controller.retryPlayback() else controller.togglePlayPause()
                            }
                        }
                        Key("10秒", Modifier.semantics { contentDescription = "前进 10 秒" },
                            enabled = p.seekable, icon = R.drawable.ic_bili_forward) {
                            interact { controller.seekRelative(10_000) }
                        }
                        Spacer(Modifier.weight(1f))
                        val danmakuOn = p.danmakuSettings.enabled
                        OptionKey(if (danmakuOn) "弹幕开" else "弹幕关", danmakuOn,
                            icon = if (danmakuOn) R.drawable.ic_bili_danmaku else R.drawable.ic_bili_danmaku_off) {
                            interact { controller.updateDanmakuSettings { it.copy(enabled = !it.enabled) } }
                        }
                        Key(formatControlBarQualityLabel(p.qualityLabel(), p.selectedQn, compact = true),
                            selected = popover == CinemaPopover.Quality, enabled = p.hasPart) {
                            interact { toggle(CinemaPopover.Quality) }
                        }
                        Key("影院设置", selected = popover == CinemaPopover.Settings, icon = R.drawable.ic_bili_tune) {
                            interact { toggle(CinemaPopover.Settings) }
                        }
                        Spacer(Modifier.weight(1f))
                        Key("收起", icon = R.drawable.ic_bili_collapse) {
                            if (scaleGesture.canTap()) {
                                popover = null
                                scaleGesture.setAdjustmentMode(false)
                                foldedAtWake = wake.intValue
                            }
                        }
                        Key("退出影院", style = KeyStyle.Exit, cue = BiliCue.Close, icon = R.drawable.ic_bili_close) {
                            diagnostic("cinema exit clicked")
                            popover = null
                            scaleGesture.setAdjustmentMode(false)
                            controller.exitCinemaStage()
                        }
                    }
                }
            }
        }
    }
}

// The dragged fraction belongs to one video. Replacing it also cancels the pointer handlers.
@Composable
private fun rememberScrub(p: PlayerUiState) =
    remember(p.gestureSession, p.detail?.bvid, p.currentPartIndex, p.seekable) { mutableStateOf<Float?>(null) }

/**
 * Tap to jump, drag to scrub. While dragging, the elapsed label and the bubble above the thumb show the target.
 * The seek is sent once, on release. The live clock is read while drawing, and by one label once per second.
 */
@Composable
internal fun CinemaProgress(
    p: PlayerUiState,
    scrub: MutableState<Float?> = rememberScrub(p),
    onSeek: (Long) -> Unit,
) {
    val palette = LocalBiliPalette.current
    val live = p.cinemaPosition()
    val feedback = rememberBiliFeedback()
    val duration by rememberUpdatedState(p.durationMs)
    val seekableDuration by rememberUpdatedState(if (p.seekable) p.durationMs else 0L)
    val buffered by rememberUpdatedState(p.bufferedMs)
    val seek by rememberUpdatedState(onSeek)
    val source = remember { MutableInteractionSource() }
    val lift = rememberHoverLift(source)
    fun played() = scrub.value ?: if (duration > 0) (live.value.toFloat() / duration).coerceIn(0f, 1f) else 0f
    fun seekToFraction(fraction: Float) {
        val targetDuration = seekableDuration
        if (targetDuration <= 0) return
        feedback(BiliCue.Click)
        seek((fraction.toDouble() * targetDuration).toLong())
    }
    val seconds = remember(live, scrub) {
        derivedStateOf { (scrub.value?.let { (it.toDouble() * duration).toLong() } ?: live.value) / 1000L }
    }
    // Fixed label widths: a changing digit must not move the track under a dragging finger.
    val label = Modifier.widthIn(min = if (p.durationMs >= 3_600_000L) 104.dp else 72.dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ElapsedLabel(seconds, label)
        Box(Modifier.weight(1f).height(ProgressHeight)) {
            Canvas(Modifier.fillMaxSize()
                .semantics {
                    contentDescription = "播放进度条"
                    progressBarRangeInfo = ProgressBarRangeInfo(played(), 0f..1f)
                    if (p.seekable && p.durationMs > 0) setProgress { fraction ->
                        if (!fraction.isFinite() || seekableDuration <= 0) return@setProgress false
                        seekToFraction(fraction.coerceIn(0f, 1f))
                        true
                    }
                }
                .hoverable(source)
                .pointerInput(scrub) {
                    detectTapGestures { seekToFraction(trackFraction(it.x, size.width, TrackInset.toPx())) }
                }
                .pointerInput(scrub) {
                    fun move(x: Float) {
                        if (seekableDuration > 0) scrub.value = trackFraction(x, size.width, TrackInset.toPx())
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { move(it.x) },
                        onDragEnd = {
                            val target = scrub.value
                            scrub.value = null
                            if (target != null) seekToFraction(target)
                        },
                        onDragCancel = { scrub.value = null },
                    ) { change, _ -> move(change.position.x) }
                },
            ) {
                val emphasis = if (scrub.value != null) 1f else lift.value
                val left = TrackInset.toPx()
                val width = (size.width - 2 * left).coerceAtLeast(1f)
                val height = (6 + 4 * emphasis).dp.toPx()
                val top = center.y - height / 2
                fun bar(color: Color, fraction: Float) = drawRoundRect(
                    color, Offset(left, top), Size(width * fraction, height), CornerRadius(height / 2))
                bar(palette.trackBase, 1f)
                if (duration > 0) bar(palette.trackBuffered, (buffered.toFloat() / duration).coerceIn(0f, 1f))
                bar(palette.pink, played())
                val thumb = Offset(left + width * played(), center.y)
                drawCircle(palette.pink.copy(alpha = 0.35f), (9 + 3 * emphasis).dp.toPx(), thumb)
                drawCircle(Color.White, (6 + 3 * emphasis).dp.toPx(), thumb)
            }
            ScrubBubble(scrub, seconds)
        }
        Text(formatPlaybackTime(p.durationMs), label, style = BiliType.title(), color = palette.secondaryInk,
            textAlign = TextAlign.End, maxLines = 1)
    }
}

/** The thumb never leaves the track, so touches map to the inset width. */
internal fun trackFraction(x: Float, width: Int, inset: Float): Float =
    ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)

@Composable
private fun ElapsedLabel(seconds: State<Long>, modifier: Modifier) =
    Text(formatPlaybackTime(seconds.value * 1000), modifier, style = BiliType.title(),
        color = LocalBiliPalette.current.primaryInk, maxLines = 1)

/** Follows the thumb in the layout phase and ends 6 dp above it, clear of the subtitle over the panel. */
@Composable
private fun ScrubBubble(scrub: State<Float?>, seconds: State<Long>) {
    val shown by remember(scrub) { derivedStateOf { scrub.value != null } }
    if (!shown) return
    val palette = LocalBiliPalette.current
    Text(
        formatPlaybackTime(seconds.value * 1000), style = BiliType.title(), color = palette.tooltipInk, maxLines = 1,
        modifier = Modifier
            .layout { measurable, constraints ->
                val bubble = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val inset = TrackInset.toPx()
                val thumb = inset + (constraints.maxWidth - 2 * inset) * (scrub.value ?: 0f)
                val bottom = constraints.maxHeight / 2f - 14.dp.toPx()
                val clampedX = (thumb - bubble.width / 2f).roundToInt()
                    .coerceIn(0, (constraints.maxWidth - bubble.width).coerceAtLeast(0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    bubble.place(clampedX, (bottom - bubble.height).roundToInt())
                }
            }
            .background(palette.tooltipFill, RoundedCornerShape(BiliTokens.PillRadius))
            .padding(horizontal = 14.dp),
    )
}

@Composable
private fun PanelHandles(gesture: CinemaScaleGesture, session: Long) {
    val palette = LocalBiliPalette.current
    val handle = Modifier.height(KeyHeight).background(palette.controlFill, CircleShape)
        .padding(horizontal = 16.dp)
    Box(handle.pointerInput(gesture, session) {
        try {
            detectDragGestures(
                onDragStart = { gesture.beginPanel(PanelHandle.MOVE) },
                onDragEnd = { gesture.finishPanel(commit = true, target = PanelHandle.MOVE) },
                onDragCancel = { gesture.finishPanel(commit = false, target = PanelHandle.MOVE) },
            ) { change, delta ->
                change.consume()
                gesture.movePanel(delta.x / density, delta.y / density)
            }
        } finally {
            gesture.finishPanel(commit = false, target = PanelHandle.MOVE)
        }
    }, contentAlignment = Alignment.Center) {
        Text("拖动播控", style = BiliType.subtitle(), color = palette.primaryInk)
    }
    Box(handle.panelRotation(gesture, session), contentAlignment = Alignment.Center) {
        Text("双手转向 ${gesture.panel.yaw.roundToInt()}°", style = BiliType.subtitle(), color = palette.primaryInk)
    }
    Key("左转") { gesture.nudge(-5f) }
    Key("右转") { gesture.nudge(5f) }
}
