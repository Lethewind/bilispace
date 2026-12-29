package dev.lethewind.bilispace.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.PlayerHost
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

internal enum class CinemaPanel { Quality, Speed, Danmaku, BlockKeywords, Composer, Stereo, SleepTimer, QuickJump, More, Storyboard }

internal fun quickJumpPercentTargetMs(durationMs: Long, percent: Int): Long {
    if (durationMs <= 0L) return 0L
    val clamped = percent.coerceIn(0, 100)
    return (durationMs.toDouble() * clamped / 100.0).toLong().coerceIn(0L, durationMs)
}

/** Cinema layout tokens shared by floating and pinned controls. */
internal object CinemaTokens {
    /** Breathing gap between the 16:9 canvas bottom edge and the transport bar. */
    val CanvasToBarGap = 12.dp
    /** Canvas corner: tiny, NO stroke, NO padding, NO frame. */
    val CanvasRadius = 12.dp
    val InfoInset = 80.dp
    val BarHeight = 128.dp
    val OverlayInset = 14.dp
    const val MotionMs = 220
    val BottomInset = 8.dp
    val PreviewWidth = 240.dp
    val PreviewHeight = 135.dp
}

internal fun hostPlaybackClock(actions: BiliSpaceActions, application: Context): StateFlow<Long>? =
    hostController(actions, application)?.playbackPositionMs

private fun hostController(actions: BiliSpaceActions, application: Context): BiliSpaceController? {
    if (actions is BiliSpaceController) return actions
    return (application as? PlayerHost)?.controller?.takeIf {
        actions === it.windowActions || BuildConfig.FLAVOR == "compat3d"
    }
}

/** Both hosting modes share one video surface. Only pinned controls reserve layout space. */
@Composable
fun PlayerCinemaWindow(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    videoSurface: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    v2: UiV2PlayerExtra = UiV2PlayerExtra(),
    v2Callbacks: UiV2Callbacks = UiV2Callbacks(),
    appSettings: AppSettings? = null,
    onRetry: (() -> Unit)? = null,
) {
    // Hosts may already supply a clock. Only pass its stable reference through the window.
    val application = LocalContext.current.applicationContext
    val controller = remember(actions, application) { hostController(actions, application) }
    val clock = LocalPlaybackPositionMs.current ?: controller?.playbackPositionMs
    // Both hosts keep persisted settings on the browse state, outside PlayerUiState.
    val settings = appSettings ?: if (controller != null) {
        val browse = controller.state.collectAsState()
        remember(browse) { derivedStateOf { browse.value.settings } }.value
    } else remember { AppSettings() }
    // The player state may carry subtitle-safe danmaku overrides. Settings controls edit what is saved.
    val savedDanmaku = settings.danmakuSettings.takeIf { appSettings != null || controller != null }
    CompositionLocalProvider(LocalPlaybackPositionMs provides clock) {
        CinemaContent(
            state, actions, videoSurface, modifier, v2, v2Callbacks, settings, savedDanmaku,
            onRetry = onRetry ?: actions::retryPlayback,
        )
    }
}

@Composable
private fun CinemaContent(
    state: PlayerUiState,
    playerActions: BiliSpaceActions,
    videoSurface: @Composable (Modifier) -> Unit,
    modifier: Modifier,
    v2: UiV2PlayerExtra,
    v2Callbacks: UiV2Callbacks,
    appSettings: AppSettings,
    savedDanmaku: DanmakuSettings?,
    onRetry: () -> Unit,
) {
    BiliSpatialTheme(appearanceMode = v2.appearanceMode ?: SpatialUiSession.appearanceMode) {
        val palette = LocalBiliPalette.current
        val pinned = v2.alwaysShowControls ||
            (v2.hostMode == UiPlayerHostMode.STANDALONE && SpatialUiSession.alwaysShowPlayerControls)
        var idle by remember { mutableStateOf(false) }
        var interactionStamp by remember { mutableIntStateOf(0) }
        var panel by remember(state.accountMid, state.detail?.bvid, state.currentPartIndex) { mutableStateOf<CinemaPanel?>(null) }
        LaunchedEffect(state.cinemaSessionActive) {
            if (state.cinemaSessionActive) panel = null
        }
        if (panel == CinemaPanel.QuickJump) {
            // Resuming closes the panel. A step that makes the decoder rebuffer must not.
            var wasPlaying by remember { mutableStateOf(state.playbackActive) }
            LaunchedEffect(state.seekable, state.upNextVideo, state.playbackActive) {
                if (!state.seekable || state.upNextVideo != null ||
                    (!wasPlaying && state.playbackActive)) {
                    panel = null
                }
                wasPlaying = state.playbackActive
            }
        }
        val playbackClock = LocalPlaybackPositionMs.current
        val storyboard = remember(state.accountMid, state.detail?.bvid, state.currentPartIndex) { StoryboardSession() }
        var sharePosition by remember(state.accountMid, state.detail?.bvid, state.currentPartIndex) { mutableStateOf<Long?>(null) }
        var showGuide by remember(state.detail?.bvid) { mutableStateOf(false) }
        var previewVisible by remember { mutableStateOf(false) }
        var pressing by remember { mutableStateOf(false) }
        var bottomHovered by remember { mutableStateOf(false) }
        val infoSource = remember { MutableInteractionSource() }
        val infoHovered by infoSource.collectIsHoveredAsState()
        val barSource = remember { MutableInteractionSource() }
        val barHovered by barSource.collectIsHoveredAsState()
        // The restart, skip and up-next buttons slide down with the controls. Hold still while one is aimed at.
        val transientSource = remember { MutableInteractionSource() }
        val transientHovered = transientSource.collectIsHoveredAsState()
        // Right and bottom edges of the picture in pixels. The details panel beside or below it has no transport bar.
        val pictureBounds = remember { floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE) }
        val bump: () -> Unit = {
            idle = false
            interactionStamp++
        }
        val keyFocus = remember { PlayerKeyFocus() }
        // Match paint order. Never unregister between the menu and its replacement modal.
        val inThread = state.companionOpen && state.activeCommentThread != null
        val covered = LocalPlayerCovered.current
        var confirmTriple by remember(state.gestureSession, state.detail?.bvid, state.currentPartIndex,
            state.theaterStageActive, state.audioOnlyMode, covered, v2.hostMode) { mutableStateOf(false) }
        val actions = remember(playerActions, state.gestureSession, state.detail?.bvid, state.currentPartIndex,
            state.theaterStageActive, state.audioOnlyMode, covered, v2.hostMode) {
            object : BiliSpaceActions by playerActions {
                override fun tripleAction() { confirmTriple = true }
            }
        }
        val modalOpen = { confirmTriple || showGuide || sharePosition != null || state.favoritePickerVisible || panel != null }
        val overlayOpen = { !covered && (modalOpen() || state.statsOverlayVisible || inThread) }
        val dismissOverlay = {
            when {
                confirmTriple -> confirmTriple = false
                showGuide -> showGuide = false
                sharePosition != null -> sharePosition = null
                state.favoritePickerVisible -> actions.dismissFavoritePicker()
                panel == CinemaPanel.BlockKeywords -> panel = CinemaPanel.Danmaku
                panel != null -> {
                    val wasStoryboard = panel == CinemaPanel.Storyboard
                    panel = null
                    if (wasStoryboard) keyFocus.requester.requestFocus()
                }
                state.statsOverlayVisible -> actions.toggleStatsOverlay()
                inThread -> actions.closeCommentThread()
            }
            bump()
        }
        val prepareOverlay = rememberOverlayBackHandler(overlayOpen, dismissOverlay)
        val embedded = v2.hostMode == UiPlayerHostMode.EMBEDDED
        var detailsFocused by remember { mutableStateOf(false) }
        LaunchedEffect(state.companionOpen) {
            if (!state.companionOpen && detailsFocused) {
                detailsFocused = false
                keyFocus.requester.requestFocus()
            }
        }
        LaunchedEffect(state.audioOnlyMode) {
            if (state.audioOnlyMode) {
                panel = null
                showGuide = false
                sharePosition = null
                keyFocus.requester.requestFocus()
            }
        }
        val keyBack = {
            when {
                overlayOpen() -> dismissOverlay()
                state.cinemaSessionActive -> actions.exitCinemaStage()
                state.companionOpen -> actions.toggleCompanion(null)
                state.audioOnlyMode -> actions.setAudioOnlyMode(false)
                else -> actions.closePlayer()
            }
        }
        val canHide = !pinned && !confirmTriple && !showGuide && sharePosition == null && !state.favoritePickerVisible &&
            state.playbackActive && state.error == null && panel == null && (!pressing || idle) &&
            (!bottomHovered || transientHovered.value) && !barHovered && !infoHovered
        val chromeVisible = !canHide || !idle
        LaunchedEffect(canHide, interactionStamp, state.detail?.bvid, state.currentPartIndex) {
            idle = false
            if (canHide) {
                delay(3_500L)
                snapshotFlow { transientHovered.value }.first { !it }
                idle = true
            }
        }

        // Theater dimming ONLY swaps the backdrop; the palette (light / dark) is untouched.
        val backdrop by animateColorAsState(
            targetValue = if (state.theaterDimming) palette.theaterBackdrop else Color.Transparent,
            animationSpec = tween(420),
            label = "theater-backdrop",
        )

        // Observe before children consume input. A held scrub stays active even outside the bar.
        BoxWithConstraints(modifier = modifier.fillMaxSize().playerKeyShortcuts(
            keyFocus, state, actions,
            // The error card is a row of buttons, and the embedded details hold tabs, lists and text fields.
            navigationReserved = {
                modalOpen() || state.error != null || (embedded && state.companionOpen && detailsFocused)
            },
            onBack = keyBack,
            onHandled = bump,
            onStoryboard = {
                if (canOpenStoryboard(state) && !modalOpen()) {
                    prepareOverlay()
                    panel = CinemaPanel.Storyboard
                }
            },
        ).clipToBounds().background(backdrop).observeChromePointers(
            pictureBounds, onPressing = { pressing = it }, onBottomHovered = { bottomHovered = it },
        )) {
            val stackedDetails = maxWidth < 680.dp && maxHeight > maxWidth
            val panelWidth = minOf(380.dp, (maxWidth - 800.dp).coerceAtLeast(280.dp))
            val stackedVideoHeight = minOf(
                maxHeight * 0.48f,
                maxOf(
                    340.dp,
                    maxWidth * (9f / 16f) + if (pinned) CinemaTokens.BarHeight + CinemaTokens.CanvasToBarGap + CinemaTokens.BottomInset else 0.dp,
                ),
            )
            val panelHeight = (maxHeight - stackedVideoHeight).coerceAtLeast(220.dp)
            val revealX by animateDpAsState(
                if (embedded && state.companionOpen && !stackedDetails) panelWidth else 0.dp, tween(280), label = "embedded-details-x",
            )
            val revealY by animateDpAsState(
                if (embedded && state.companionOpen && stackedDetails) panelHeight else 0.dp, tween(280), label = "embedded-details-y",
            )
            val videoWidth = maxWidth - revealX
            val videoHeight = maxHeight - revealY
            val rightEdge = with(LocalDensity.current) { videoWidth.toPx() }
            val bottomEdge = with(LocalDensity.current) { videoHeight.toPx() }
            SideEffect {
                pictureBounds[0] = rightEdge
                pictureBounds[1] = bottomEdge
            }
            Box(Modifier.width(videoWidth).height(videoHeight)) {
                val availableWidth = if (pinned) videoWidth else videoWidth - CinemaTokens.OverlayInset * 2
                val barHeight = CinemaTokens.BarHeight
                val budget = videoHeight - barHeight - CinemaTokens.CanvasToBarGap - CinemaTokens.BottomInset
                val canvasWidth = if (pinned && !state.audioOnlyMode) minOf(videoWidth, budget.coerceAtLeast(0.dp) * (16f / 9f)) else videoWidth
                val canvasHeight = if (pinned && !state.audioOnlyMode) canvasWidth * (9f / 16f) else videoHeight
                val barWidth = if (pinned) minOf(videoWidth, maxOf(canvasWidth, 1200.dp))
                    else minOf(availableWidth, 1240.dp)
                val controls = when {
                    barWidth >= 860.dp -> ControlLayout.Wide
                    barWidth >= 560.dp -> ControlLayout.Medium
                    else -> ControlLayout.Narrow
                }
                val overlayHeight = if (pinned || state.audioOnlyMode) 0.dp else barHeight + CinemaTokens.OverlayInset
                val controlsInset by animateDpAsState(
                    if (chromeVisible && !state.audioOnlyMode) overlayHeight else 0.dp, tween(CinemaTokens.MotionMs), label = "subtitle-clearance",
                )
                CinemaCanvas(
                    gesturesBlocked = covered || confirmTriple || showGuide || sharePosition != null ||
                        state.favoritePickerVisible,
                    detailsFocused = detailsFocused,
                    state = state,
                    actions = actions,
                    v2 = v2,
                    v2Callbacks = v2Callbacks,
                    videoSurface = videoSurface,
                    chromeVisible = chromeVisible,
                    controlsInset = controlsInset,
                    canvasSize = DpSize(canvasWidth, canvasHeight),
                    previewVisible = previewVisible,
                    darkPopovers = !pinned,
                    controls = controls,
                    appSettings = appSettings,
                    savedDanmaku = savedDanmaku,
                    infoSource = infoSource,
                    transientSource = transientSource,
                    panel = panel,
                    onRetry = onRetry,
                    onSelectPanel = { target ->
                        prepareOverlay()
                        panel = target
                        bump()
                    },
                    onShare = {
                        prepareOverlay()
                        // Snapshot only on click. The scrubber owns the clock subscription.
                        sharePosition = playbackClock?.value ?: state.positionMs
                        panel = null
                        bump()
                    },
                    onShowGuide = { prepareOverlay(); panel = null; showGuide = true; bump() },
                    onTapCanvas = {
                        // Leaving the details for the picture hands the arrows and Space back to playback.
                        if (detailsFocused) keyFocus.requester.requestFocus()
                        if (panel == null && canHide && !idle) idle = true
                        else { panel = null; bump() }
                    },
                    onDismissPanel = { panel = null },
                    onInteraction = bump,
                    modifier = Modifier.align(Alignment.TopCenter).size(canvasWidth, canvasHeight),
                )
                val placement = if (pinned) {
                    Modifier.align(Alignment.TopCenter).padding(top = canvasHeight + CinemaTokens.CanvasToBarGap)
                } else {
                    Modifier.align(Alignment.BottomCenter).padding(bottom = CinemaTokens.OverlayInset)
                }
                AnimatedVisibility(
                    // The wall and ambient audio stage cover the bar; hidden controls must not take focus behind them.
                    visible = chromeVisible && !state.audioOnlyMode && panel != CinemaPanel.Storyboard,
                    modifier = placement,
                    enter = fadeIn(tween(CinemaTokens.MotionMs)) + slideInVertically(tween(CinemaTokens.MotionMs)) { it },
                    exit = fadeOut(tween(CinemaTokens.MotionMs)) + slideOutVertically(tween(CinemaTokens.MotionMs)) { it },
                ) {
                    CompositionLocalProvider(LocalBiliPalette provides if (pinned) palette else BiliSpatialPalettes.ObsidianDark) {
                        CinemaControlBar(
                            state = state,
                            actions = actions,
                            v2 = v2,
                            v2Callbacks = v2Callbacks,
                            energy = state.highEnergyCurve.takeIf { appSettings.highEnergyBarEnabled && it.size >= 4 },
                            controls = controls,
                            barWidth = barWidth,
                            onPreview = { previewVisible = it },
                            activePanel = panel,
                            onTogglePanel = { target ->
                                if (panel != target) prepareOverlay()
                                panel = if (panel == target) null else target
                                bump()
                            },
                            onInteraction = bump,
                            modifier = Modifier.width(barWidth).hoverable(barSource),
                        )
                    }
                }
                StoryboardWallLayer(
                    visible = panel == CinemaPanel.Storyboard,
                    state = state,
                    actions = actions,
                    videoshot = v2.videoshot,
                    session = storyboard,
                    onClose = { panel = null; keyFocus.requester.requestFocus(); bump() },
                )
            }
            if (embedded && !stackedDetails && revealX > 0.dp) {
                EmbeddedDetails(
                    state, actions, v2, v2Callbacks, compact = maxHeight < 680.dp,
                    modifier = Modifier.align(Alignment.CenterEnd)
                        .offset { IntOffset((panelWidth - revealX).roundToPx(), 0) }
                        .width(panelWidth).fillMaxHeight().onFocusChanged { detailsFocused = it.hasFocus },
                )
            }
            if (embedded && stackedDetails && revealY > 0.dp) {
                EmbeddedDetails(
                    state, actions, v2, v2Callbacks, compact = panelHeight < 520.dp,
                    stacked = true,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .offset { IntOffset(0, (panelHeight - revealY).roundToPx()) }
                        .fillMaxWidth().height(panelHeight).onFocusChanged { detailsFocused = it.hasFocus },
                )
            }
            if (!embedded && state.companionOpen) {
                CompanionWindow {
                    // A separate platform window with its own focus. Only media keys and B act on playback here.
                    Box(Modifier.playerKeyShortcuts(
                        remember { PlayerKeyFocus() }, state, actions,
                        navigationReserved = { true }, onBack = keyBack, onHandled = bump,
                    )) {
                        CompanionPanel(state = state, actions = actions, v2Callbacks = v2Callbacks)
                    }
                }
            }
            if (state.favoritePickerVisible) FavoritePicker(state, actions)
            sharePosition?.let { snapshot ->
                val detail = state.detail ?: return@let
                ShareVideoModal(
                    detail.bvid, detail.title,
                    detail.parts.getOrNull(state.currentPartIndex)?.page ?: 1, detail.parts.size, snapshot,
                ) { sharePosition = null; bump() }
            }
            if (confirmTriple) ConfirmationDialog(
                title = "确认一键三连？",
                message = "将为《${state.detail?.title.orEmpty()}》点赞、投币并收藏。",
                confirmLabel = "确认三连",
                onDismiss = { confirmTriple = false },
                onConfirm = {
                    if (confirmTriple) {
                        confirmTriple = false
                        playerActions.tripleAction()
                    }
                },
            )
            if (showGuide) GestureGuideModal { showGuide = false; bump() }
        }
    }
}

private fun Modifier.observeChromePointers(
    pictureBounds: FloatArray,
    onPressing: (Boolean) -> Unit,
    onBottomHovered: (Boolean) -> Unit,
) = pointerInput(Unit) {
    awaitPointerEventScope {
        var multiple = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressing = event.changes.any { it.pressed }
            onPressing(pressing)
            // The second hand can hit a different sibling. Cancel both until all lift.
            if (event.changes.count { it.pressed } > 1) multiple = true
            if (multiple) event.changes.forEach { it.consume() }
            if (!pressing) multiple = false
            val bottomHovered = when (event.type) {
                PointerEventType.Enter, PointerEventType.Move -> !pressing &&
                    event.changes.any {
                        val bottom = minOf(size.height.toFloat(), pictureBounds[1])
                        it.position.x < pictureBounds[0] &&
                            it.position.y >= bottom - 64.dp.toPx() &&
                            it.position.y <= bottom
                    }
                else -> false
            }
            onBottomHovered(bottomHovered)
        }
    }
}
