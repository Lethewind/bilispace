package dev.lethewind.bilispace.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.PlayerUiState
import kotlinx.coroutines.delay

@Composable
internal fun CinemaCanvas(
    gesturesBlocked: Boolean,
    state: PlayerUiState,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    v2Callbacks: UiV2Callbacks,
    videoSurface: @Composable (Modifier) -> Unit,
    chromeVisible: Boolean,
    controlsInset: Dp,
    canvasSize: DpSize,
    previewVisible: Boolean,
    darkPopovers: Boolean,
    controls: ControlLayout,
    appSettings: AppSettings,
    savedDanmaku: DanmakuSettings?,
    infoSource: MutableInteractionSource,
    transientSource: MutableInteractionSource,
    panel: CinemaPanel?,
    onRetry: () -> Unit,
    onSelectPanel: (CinemaPanel) -> Unit,
    onShare: () -> Unit,
    onShowGuide: () -> Unit,
    onTapCanvas: () -> Unit,
    onDismissPanel: () -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestTap by rememberUpdatedState(onTapCanvas)
    // Keep the timeout independent of the slot displaying the message, even if a panel changes.
    val message = state.toastMessage
    val latestActions by rememberUpdatedState(actions)
    val toastSequence = state.toastSequence
    LaunchedEffect(message, toastSequence) {
        if (message != null) {
            delay(2_600L)
            latestActions.dismissToast(toastSequence)
        }
    }
    val menuPadding = when {
        canvasSize.height < 420.dp -> 2.dp
        controls == ControlLayout.Wide -> 8.dp
        else -> 6.dp
    }
    val menuWidth = minOf(680.dp, canvasSize.width - PopoverInset * 2) - menuPadding * 2
    // The menu header never scrolls. Below this width it has no room for feedback beside the tabs.
    val feedbackInMenu = panel == CinemaPanel.More && menuWidth >= 340.dp
    var brightness by remember { mutableFloatStateOf(1f) }
    // Outlives the composer, which closes on send. A rejected message is still there when it reopens.
    val danmakuDraft = remember(state.accountMid, state.detail?.bvid, state.currentPartIndex) { DanmakuDraft() }
    DraftDelivery(danmakuDraft.message, state.danmakuSent, danmakuDraft::resetStyle)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(CinemaTokens.CanvasRadius))
            .background(Color.Black),
    ) {
        PictureLayer(state, v2, videoSurface, brightness, chromeVisible, controlsInset, canvasSize.width,
            composing = panel == CinemaPanel.Composer)

        if (state.audioOnlyMode) {
            AmbientAudioStage(
                state = state,
                actions = actions,
                embedded = v2.hostMode == UiPlayerHostMode.EMBEDDED,
                onOpenSpeed = { onSelectPanel(CinemaPanel.Speed) },
                onOpenStoryboard = if (canOpenStoryboard(state)) { { onSelectPanel(CinemaPanel.Storyboard) } } else null,
                onInteraction = onInteraction,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (panel != null) {
            Box(Modifier.fillMaxSize().pointerInput(panel) { detectTapGestures { latestTap() } })
        } else if (!gesturesBlocked && !state.audioOnlyMode && state.isOpen && !state.theaterStageActive && state.error == null &&
            !state.loading && LocalWindowInfo.current.isWindowFocused
        ) {
            key(state.gestureSession, state.detail?.bvid, state.currentPartIndex, v2.hostMode) {
                CanvasGestures(state, actions, v2.videoshot, brightness, { brightness = it }, onTapCanvas, onInteraction)
            }
        }

        // Buffering / loading stays BELOW interactive popovers (QuickJump, SleepTimer, Composer, Stats).
        if (state.error == null && (state.loading || state.isBuffering || (state.detail == null && state.isOpen))) {
            BusyCard(state.loading, Modifier.align(Alignment.Center))
        }

        // Independent top-start stats HUD so popovers never crush its height and dark glass blocks danmaku bleed.
        if (state.statsOverlayVisible) {
            CompositionLocalProvider(LocalBiliPalette provides BiliSpatialPalettes.ObsidianDark) {
                Box(Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 92.dp, bottom = controlsInset + 16.dp)) {
                    PlaybackStatsCard(state.playbackStats, state.videoAspectMode) {
                        actions.toggleStatsOverlay()
                        onInteraction()
                    }
                }
            }
        }

        if (!state.audioOnlyMode) {
            CaptionStack(
                state = state,
                actions = actions,
                v2 = v2,
                v2Callbacks = v2Callbacks,
                controlsInset = controlsInset,
                canvasHeight = canvasSize.height,
                previewVisible = previewVisible,
                darkPopovers = darkPopovers,
                panel = panel,
                transientSource = transientSource,
                danmakuDraft = danmakuDraft,
                onDismissPanel = onDismissPanel,
                onInteraction = onInteraction,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else if (panel == null && state.upNextVideo != null && state.upNextCountdownSec != null) {
            CompositionLocalProvider(LocalBiliPalette provides BiliSpatialPalettes.ObsidianDark) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(start = 16.dp, end = 20.dp, bottom = 148.dp)
                        .hoverable(transientSource),
                ) {
                    UpNextCard(
                        state.upNextVideo,
                        state.upNextCountdownSec,
                        state.upNextFromWatchLater,
                        actions,
                    )
                }
            }
        }

        val hasNext = state.upNextVideo != null && state.upNextCountdownSec != null
        // Paused glyph (only when everything else is quiet)
        if (!state.audioOnlyMode && panel == null && !hasNext && !state.isPlaying && !state.loading && !state.isBuffering && state.error == null && state.detail != null) {
            PausedGlyph(Modifier.align(Alignment.Center), actions::togglePlayPause)
        }

        // Minimal top info strip (tap / paused only).
        AnimatedVisibility(
            visible = chromeVisible && !state.audioOnlyMode,
            enter = fadeIn(tween(200)) + slideInVertically { -it / 3 },
            exit = fadeOut(tween(160)) + slideOutVertically { -it / 3 },
            modifier = Modifier.align(Alignment.TopCenter).hoverable(infoSource),
        ) {
            CanvasInfoStrip(
                width = canvasSize.width,
                state = state,
                v2 = v2,
                feedback = if (panel != null && !feedbackInMenu) message else null,
                onUploader = v2Callbacks.onOpenUploaderSpace,
                onDetails = {
                    if (state.companionOpen) actions.closeCompanion() else actions.toggleCompanion(null)
                    onInteraction()
                },
                onClose = actions::closePlayer,
            )
        }

        if (panel == null && state.error != null) {
            StageErrorCard(
                message = state.error,
                onRetry = onRetry,
                onChangeQuality = if (state.hasPart) ({ onSelectPanel(CinemaPanel.Quality) }) else null,
                onClose = actions::closePlayer,
                closeLabel = if (v2.hostMode == UiPlayerHostMode.EMBEDDED) "返回列表" else "关闭",
                modifier = Modifier.align(Alignment.Center)
                    .padding(start = 12.dp, end = 12.dp, top = 80.dp, bottom = controlsInset + 8.dp),
            )
        }

        // Popovers anchored to the canvas bottom-right, right above the transport bar (staying clear of top strip).
        // Remove the panel and its hit targets in the same frame as the scrim. The caption
        // stack owns the composer, timer and quick jump.
        if (panel != null && panel != CinemaPanel.Composer && panel != CinemaPanel.SleepTimer &&
            panel != CinemaPanel.QuickJump && panel != CinemaPanel.Storyboard
        ) {
            val more = panel == CinemaPanel.More
            val bottomInset = controlsInset + if (more) 8.dp else 12.dp
            SidePopover(
                panel = panel,
                bottomInset = bottomInset,
                menuWidth = menuWidth,
                menuPadding = menuPadding,
                darkPopovers = darkPopovers,
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                when (panel) {
                    CinemaPanel.Composer, CinemaPanel.SleepTimer, CinemaPanel.QuickJump, CinemaPanel.Storyboard -> Unit
                    CinemaPanel.Stereo -> StereoPanel(v2.video3dMode) { mode ->
                        v2Callbacks.onVideo3dModeChange(mode)
                        onDismissPanel()
                    }
                    CinemaPanel.Quality -> QualityPanel(
                        state = state,
                        onSelect = { qn ->
                            actions.selectQuality(qn)
                            onDismissPanel()
                        },
                        userLoggedIn = v2.userLoggedIn,
                        userIsVip = v2.userIsVip,
                    )
                    CinemaPanel.Speed -> SpeedPanel(current = state.playbackSpeed, onSelect = { speed ->
                        actions.setPlaybackSpeed(speed)
                        onDismissPanel()
                    })
                    CinemaPanel.Danmaku, CinemaPanel.BlockKeywords -> DanmakuSettingsPanel(
                        // Showing a forced-off value would make its toggle save the opposite choice.
                        settings = savedDanmaku ?: state.danmakuSettings,
                        editing = panel == CinemaPanel.BlockKeywords,
                        onSelectPanel = onSelectPanel,
                        onChange = { transform ->
                            actions.updateDanmakuSettings(transform)
                            onInteraction()
                        },
                    )
                    CinemaPanel.More -> MoreMenuPanel(
                        controls = controls,
                        contentSize = DpSize(
                            menuWidth,
                            canvasSize.height - CinemaTokens.InfoInset - bottomInset - menuPadding * 2,
                        ),
                        feedback = if (feedbackInMenu) message else null,
                        state = state,
                        settings = appSettings,
                        actions = actions,
                        v2 = v2,
                        v2Callbacks = v2Callbacks,
                        onOpenPanel = onSelectPanel,
                        onShare = onShare,
                        onShowGuide = onShowGuide,
                        onDismiss = onDismissPanel,
                        onInteraction = onInteraction,
                    )
                }
            }
        }
        if (panel == null) {
            ToastHost(message, Modifier.align(Alignment.TopCenter).padding(top = 96.dp))
        }
    }
}

/** Video, dimming and danmaku. */
@Composable
private fun PictureLayer(
    state: PlayerUiState,
    v2: UiV2PlayerExtra,
    videoSurface: @Composable (Modifier) -> Unit,
    brightness: Float,
    chromeVisible: Boolean,
    controlsInset: Dp,
    width: Dp,
    composing: Boolean,
) {
    Box(Modifier.fillMaxSize().graphicsLayer { scaleX = if (state.isMirrored) -1f else 1f }) {
        videoSurface(Modifier.fillMaxSize())
    }
    if (brightness < 1f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimAlpha(brightness))))

    if (state.danmakuSettings.enabled && !state.theaterStageActive && !state.audioOnlyMode) {
        val topInset by animateDpAsState(if (chromeVisible) 84.dp else 0.dp, tween(200), label = "danmaku-inset")
        DanmakuOverlay(
            danmakuList = state.danmakuList,
            positionMs = state.positionMs,
            isPlaying = state.isPlaying && !state.isBuffering,
            playbackSpeed = state.playbackSpeed,
            settings = state.danmakuSettings,
            modifier = Modifier.fillMaxSize().padding(
                top = topInset,
                bottom = controlsInset + (if (!composing) 0.dp else if (width < 640.dp) 238.dp else 178.dp) +
                    (if (v2.subtitleEnabled && v2.subtitleText.isNotBlank()) 100.dp else 0.dp),
            ),
        )
    }
}

@Composable
private fun BusyCard(loading: Boolean, modifier: Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(BiliTokens.CardRadius))
            .background(BiliMediaColors.Pill)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BiliSpinner(size = 48.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (loading) "正在加载视频…" else "缓冲中…",
            style = BiliType.meta(),
            color = Color.White,
        )
    }
}

/** Captions stay above transient actions, including when the controls slide away. */
@Composable
private fun CaptionStack(
    state: PlayerUiState,
    actions: BiliSpaceActions,
    v2: UiV2PlayerExtra,
    v2Callbacks: UiV2Callbacks,
    controlsInset: Dp,
    canvasHeight: Dp,
    previewVisible: Boolean,
    darkPopovers: Boolean,
    panel: CinemaPanel?,
    transientSource: MutableInteractionSource,
    danmakuDraft: DanmakuDraft,
    onDismissPanel: () -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier,
) {
    // A short canvas gives the composer and the timer every free dp, and the subtitle steps aside.
    val tightPopover = (panel == CinemaPanel.Composer || panel == CinemaPanel.SleepTimer) && canvasHeight < 540.dp
    val previewInset = if (!previewVisible) 0.dp else if (v2.videoshot != null) 202.dp else 54.dp
    Column(
        modifier.fillMaxWidth().padding(
            top = if (tightPopover) 76.dp else if (panel != null) CinemaTokens.InfoInset else 0.dp,
            bottom = controlsInset + (if (tightPopover) 8.dp else 20.dp) + previewInset,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!tightPopover && !state.favoritePickerVisible && v2.subtitleEnabled && v2.subtitleText.isNotBlank()) {
            Text(
                text = v2.subtitleText,
                style = BiliType.title().copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(BiliMediaColors.Subtitle)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }

        SponsorSkip(v2.sponsorSegmentActive, Modifier.align(Alignment.Start).padding(start = 20.dp).hoverable(transientSource)) {
            v2Callbacks.onSkipSponsorSegment()
            onInteraction()
        }
        TransientActions(state, actions, transientSource)
        val popoverPalette = if (darkPopovers) BiliSpatialPalettes.ObsidianDark else LocalBiliPalette.current
        CompositionLocalProvider(LocalBiliPalette provides popoverPalette) {
            CenterPopover(panel, state, actions, danmakuDraft, onDismissPanel, onInteraction)
        }
    }
}

/** SponsorBlock: one-pinch skip while inside a sponsor segment. */
@Composable
private fun SponsorSkip(visible: Boolean, modifier: Modifier, onSkip: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier,
    ) {
        SpatialTooltipBox("跳过恰饭片段") {
            Row(
                modifier = Modifier
                    .heightIn(min = BiliTokens.HitCompact)
                    .clip(RoundedCornerShape(BiliTokens.PillRadius))
                    .background(BiliMediaColors.SponsorPill)
                    .biliClickable(radius = BiliTokens.PillRadius, onClick = onSkip)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BiliIcon(R.drawable.ic_bili_skip, tint = BiliMediaColors.SponsorIcon, size = 20.dp)
                Spacer(Modifier.width(8.dp))
                Text(text = "跳过恰饭片段", style = BiliType.meta().copy(fontWeight = FontWeight.SemiBold), color = Color.White)
            }
        }
    }
}

/** Resume / intro notices on the left, the next video on the right. */
@Composable
private fun TransientActions(state: PlayerUiState, actions: BiliSpaceActions, hover: MutableInteractionSource) {
    val next = state.upNextVideo
    val countdown = state.upNextCountdownSec
    val intro = state.skippedIntroSec
    var introVisible by remember(state.detail?.bvid, state.currentPartIndex, intro) {
        mutableStateOf(intro != null)
    }
    LaunchedEffect(state.detail?.bvid, state.currentPartIndex, intro) {
        if (intro != null) {
            delay(6_000L)
            introVisible = false
        }
    }
    if (state.resumedFromMs != null || introVisible || (next != null && countdown != null)) {
        CompositionLocalProvider(LocalBiliPalette provides BiliSpatialPalettes.ObsidianDark) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box(Modifier.hoverable(hover)) {
                    if (state.resumedFromMs != null) {
                        ResumePill(state.resumedFromMs, actions::restartFromBeginning)
                    } else if (introVisible && intro != null) {
                        IntroSkipPill(intro) {
                            introVisible = false
                            actions.restartFromBeginning()
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (next != null && countdown != null) Box(Modifier.hoverable(hover)) {
                    UpNextCard(next, countdown, state.upNextFromWatchLater, actions)
                }
            }
        }
    }
}

/** Quick jump, sleep timer and danmaku composer sit in the caption stack. */
@Composable
private fun CenterPopover(
    panel: CinemaPanel?,
    state: PlayerUiState,
    actions: BiliSpaceActions,
    danmakuDraft: DanmakuDraft,
    onDismissPanel: () -> Unit,
    onInteraction: () -> Unit,
) {
    if (panel == CinemaPanel.QuickJump) {
        PopoverSurface(maxWidth = 960.dp) {
            QuickJumpPanel(state.durationMs, state.chapters, actions, onDismissPanel)
        }
    } else if (panel == CinemaPanel.SleepTimer) {
        SleepTimerPanel(state.sleepTimerOption) { option ->
            actions.setSleepTimer(option)
            onDismissPanel()
            onInteraction()
        }
    } else if (panel == CinemaPanel.Composer) {
        DanmakuComposer(state.danmakuSending || !state.hasPart, danmakuDraft, state.danmakuSent) { message, mode, color ->
            actions.sendDanmaku(message, mode, color)
            onDismissPanel()
            onInteraction()
        }
    }
}

@Composable
private fun PausedGlyph(modifier: Modifier, onPlay: () -> Unit) {
    SpatialTooltipBox("播放", modifier) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(BiliMediaColors.PausedGlyph)
                .biliClickable(radius = 48.dp, onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) {
            BiliIcon(R.drawable.ic_bili_play, tint = Color.White, size = 44.dp, contentDescription = "播放")
        }
    }
}

@Composable
private fun StereoPanel(current: UiVideo3dMode, onSelect: (UiVideo3dMode) -> Unit) {
    PanelTitle("3D 模式")
    Text("立体效果进入空间影院后生效", style = BiliType.meta(), color = LocalBiliPalette.current.secondaryInk)
    Row(horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy)) {
        UiVideo3dMode.entries.forEach { mode ->
            SpatialTooltipBox(mode.label) {
                BiliChoiceChip(
                    label = mode.label,
                    selected = mode == current,
                    minHeight = BiliTokens.HitMin,
                    onClick = { onSelect(mode) },
                )
            }
        }
    }
}

/** Anchored to the canvas bottom-right, above the transport bar and clear of the top strip. */
@Composable
private fun SidePopover(
    panel: CinemaPanel,
    bottomInset: Dp,
    menuWidth: Dp,
    menuPadding: Dp,
    darkPopovers: Boolean,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val more = panel == CinemaPanel.More
    Box(modifier.padding(
        top = CinemaTokens.InfoInset,
        start = PopoverInset,
        end = PopoverInset,
        bottom = bottomInset,
    )) {
        val sidePopoverPalette = if (darkPopovers && !more) BiliSpatialPalettes.ObsidianDark else LocalBiliPalette.current
        CompositionLocalProvider(LocalBiliPalette provides sidePopoverPalette) {
            PopoverSurface(
                maxWidth = when (panel) {
                    CinemaPanel.Danmaku, CinemaPanel.BlockKeywords -> 820.dp
                    CinemaPanel.More -> menuWidth + menuPadding * 2
                    else -> 520.dp
                },
                padding = when (panel) {
                    CinemaPanel.Danmaku, CinemaPanel.BlockKeywords -> 0.dp
                    CinemaPanel.More -> menuPadding
                    else -> 20.dp
                },
                scrollState = if (more) null else key(panel) { rememberScrollState() },
                content = content,
            )
        }
    }
}
