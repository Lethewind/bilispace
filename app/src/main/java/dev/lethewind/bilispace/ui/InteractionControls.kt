package dev.lethewind.bilispace.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import kotlinx.coroutines.launch
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.PlaybackStats
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.VideoAspectMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SleepTimerPanel(current: SleepTimerOption, onSelect: (SleepTimerOption) -> Unit) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints {
        // Five chips need about 500dp inside the panel. Below that they take two rows instead of losing their unit.
        val wrap = maxWidth < 560.dp
        Column(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 620.dp).fillMaxWidth()
                .biliThemedGlass(palette.cinemaGlass, BiliTokens.WindowRadius)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(horizontal = 16.dp, vertical = if (wrap) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (wrap) 8.dp else 12.dp),
        ) {
            Text("睡前定时关闭", style = BiliType.subtitle(), color = palette.primaryInk,
                modifier = Modifier.padding(start = 6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = if (wrap) 3 else SleepTimerOption.entries.size,
            ) {
                SleepTimerOption.entries.forEach { option ->
                    BiliChoiceChip(
                        label = option.label,
                        selected = option == current,
                        onClick = { onSelect(option) },
                        minHeight = if (wrap) MenuHit else BiliTokens.HitMin,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Text waiting to be sent. It stays until the host confirms the send, so a failure never costs the typing. */
@Stable
internal class MessageDraft {
    var text by mutableStateOf("")
    private var submitted: String? = null
    private var sentBefore = 0

    fun submit(sentCount: Int): String? = text.trim().ifEmpty { null }?.also {
        submitted = it
        sentBefore = sentCount
    }

    /** Clears any pending delivery expectation without erasing the user's draft text. */
    fun cancelPending() {
        submitted = null
    }

    /** True once per accepted message. */
    fun onDelivered(sentCount: Int): Boolean {
        val message = submitted ?: return false
        if (sentCount <= sentBefore) return false
        submitted = null
        // Keep anything typed while the message was on its way.
        if (text.trim() == message) text = ""
        return true
    }
}

@Composable
internal fun DraftDelivery(draft: MessageDraft, sentCount: Int, onDelivered: () -> Unit = {}) {
    LaunchedEffect(draft, sentCount) { if (draft.onDelivered(sentCount)) onDelivered() }
}

@Stable
internal class DanmakuDraft {
    val message = MessageDraft()
    var mode by mutableStateOf(DanmakuMode.SCROLL)
    var color by mutableIntStateOf(0xFFFFFF)

    fun resetStyle() {
        mode = DanmakuMode.SCROLL
        color = 0xFFFFFF
    }
}

@Composable
internal fun MessageInput(
    placeholder: String,
    sending: Boolean,
    draft: MessageDraft,
    sentCount: Int,
    height: Dp = BiliTokens.HitCompact,
    onSend: (String) -> Unit,
) {
    val palette = LocalBiliPalette.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // The button may keep the first instance of this lambda, so it reads everything through state.
    val busy by rememberUpdatedState(sending)
    val sent by rememberUpdatedState(sentCount)
    val latestDraft by rememberUpdatedState(draft)
    val latestSend by rememberUpdatedState(onSend)
    val submit: () -> Unit = submit@{
        if (busy) return@submit
        val message = latestDraft.submit(sent) ?: return@submit
        // The system keyboard floats in front of the list the message is about to join.
        keyboard?.hide()
        focus.clearFocus()
        latestSend(message)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicTextField(
            value = draft.text,
            onValueChange = { draft.text = it },
            singleLine = true,
            textStyle = BiliType.body().copy(color = palette.primaryInk),
            cursorBrush = SolidColor(palette.pinkInk),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            modifier = Modifier.weight(1f).height(height)
                .background(palette.controlFill, CircleShape)
                .semantics { contentDescription = placeholder },
            decorationBox = { field ->
                Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    if (draft.text.isEmpty()) Text(placeholder, style = BiliType.meta(), color = palette.secondaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            },
        )
        val ready = draft.text.isNotBlank() && !sending
        Box(
            Modifier.size(76.dp, height)
                .background(if (ready) palette.keyFill else palette.controlFill, CircleShape)
                .biliClickable(BiliTokens.PillRadius, enabled = ready, onClick = submit),
            contentAlignment = Alignment.Center,
        ) {
            if (sending) BiliSpinner(size = 24.dp, modifier = Modifier.semantics { contentDescription = "发送中" })
            else Text("发送", style = BiliType.body(),
                color = if (!ready) palette.secondaryInk else palette.onKey)
        }
    }
}

private val danmakuModes = listOf("滚动" to DanmakuMode.SCROLL, "顶部" to DanmakuMode.TOP, "底部" to DanmakuMode.BOTTOM)
private val danmakuColors = listOf(
    "白" to 0xFFFFFF, "粉" to 0xFB7299, "金" to 0xFFD166,
    "青" to 0x38BDF8, "绿" to 0x4ADE80, "紫" to 0xC084FC,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DanmakuComposer(
    sending: Boolean,
    draft: DanmakuDraft = remember { DanmakuDraft() },
    sentCount: Int = 0,
    send: (String, DanmakuMode, Int) -> Unit,
) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints {
        // Both groups share a line from 640dp and wrap below it. When the usual rows do not fit the height,
        // 48dp ones do in every supported window. Below that the options scroll and the input stays whole.
        val tight = maxHeight < if (maxWidth < 640.dp) 206.dp else 146.dp
        val target = if (tight) 48.dp else BiliTokens.HitCompact
        val rowGap = if (tight) 3.dp else 4.dp
        Column(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 680.dp).fillMaxWidth()
                .biliThemedGlass(palette.cinemaGlass, BiliTokens.WindowRadius)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(horizontal = 16.dp, vertical = if (tight) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (tight) 3.dp else 10.dp),
        ) {
            FlowRow(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(rowGap),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(rowGap)) {
                    danmakuModes.forEach { (label, option) ->
                        BiliChoiceChip(label, draft.mode == option, { draft.mode = option }, minHeight = target)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(rowGap)) {
                    danmakuColors.forEach { (name, rgb) ->
                        val active = draft.color == rgb
                        Box(
                            Modifier.size(target)
                                .semantics {
                                    contentDescription = "${name}色弹幕"
                                    selected = active
                                }
                                .biliClickable(BiliTokens.PillRadius, role = Role.RadioButton) { draft.color = rgb },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (active) Box(Modifier.size(42.dp).border(2.dp, palette.primaryInk, CircleShape))
                            Box(Modifier.size(30.dp).background(Color(rgb or 0xFF000000.toInt()), CircleShape)
                                .border(1.dp, palette.hairline, CircleShape))
                        }
                    }
                }
            }
            MessageInput("发一条弹幕…", sending, draft.message, sentCount, target) { send(it, draft.mode, draft.color) }
        }
    }
}

@Composable
internal fun FavoritePicker(state: PlayerUiState, actions: BiliSpaceActions) {
    val palette = LocalBiliPalette.current
    val folders = state.favoritePickerFolders
    var selection by remember(state.accountMid, state.detail?.bvid, folders) {
        mutableStateOf(folders.filter { it.containsVideo }.map { it.id }.toSet())
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = .56f))
            .pointerInput(Unit) { detectTapGestures { actions.dismissFavoritePicker() } }.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 488.dp).fillMaxWidth()
                .modalFocusAndEscape(onDismiss = actions::dismissFavoritePicker)
                .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius)
                .pointerInput(Unit) { detectTapGestures {} }.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BiliIcon(R.drawable.ic_bili_star, tint = palette.gold, size = 26.dp)
                Spacer(Modifier.width(10.dp))
                Text(if (state.favoriteSaving) "收藏提交中，请稍候" else "选择收藏夹", style = BiliType.subtitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
                if (!state.favoritePickerLoading) {
                    Text("已选 ${selection.size}", style = BiliType.meta(), color = palette.secondaryInk)
                }
            }
            if (state.favoritePickerLoading || folders.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(104.dp), contentAlignment = Alignment.Center) {
                    if (state.favoritePickerLoading) BiliSpinner(
                        Modifier.semantics { contentDescription = "正在加载收藏夹" }, size = 32.dp,
                    )
                    else Text("暂无收藏夹", style = BiliType.body(), color = palette.secondaryInk)
                }
            } else {
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(folders, key = { it.id }) { folder ->
                        val checked = folder.id in selection
                        Row(
                            Modifier.fillMaxWidth().height(72.dp)
                                .background(if (checked) palette.selectFill else palette.controlFill, RoundedCornerShape(BiliTokens.ControlRadius))
                                .semantics { toggleableState = ToggleableState(checked) }
                                .biliClickable(role = Role.Checkbox) {
                                    selection = if (checked) selection - folder.id else selection + folder.id
                                }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(folder.title, style = BiliType.body(), color = palette.primaryInk,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("${folder.mediaCount} 个视频", style = BiliType.meta(), color = palette.secondaryInk)
                            val shape = RoundedCornerShape(7.dp)
                            Box(Modifier.size(26.dp).border(2.dp, if (checked) palette.pink else palette.tertiaryInk, shape)
                                .background(if (checked) palette.pink else Color.Transparent, shape),
                                contentAlignment = Alignment.Center) {
                                if (checked) BiliIcon(R.drawable.ic_bili_check, tint = Color.White, size = 20.dp)
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BiliTextButton("取消", actions::dismissFavoritePicker, Modifier.weight(1f), primary = false,
                    enabled = !state.favoriteSaving)
                BiliTextButton("保存收藏", { actions.saveFavoriteSelection(selection) }, Modifier.weight(1f),
                    enabled = !state.favoritePickerLoading && folders.isNotEmpty())
            }
        }
    }
}

@Composable
internal fun PlaybackStatsCard(stats: PlaybackStats, aspect: VideoAspectMode, onClose: () -> Unit) {
    val palette = LocalBiliPalette.current
    Column(
        Modifier.width(344.dp)
            .biliThemedGlass(palette.floatingGlass.copy(alpha = .94f), BiliTokens.CardRadius, elevation = 6.dp)
            .pointerInput(Unit) { detectTapGestures {} }
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 10.dp, top = 6.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(palette.blue, CircleShape))
            Spacer(Modifier.width(10.dp))
            Text("播放统计", style = BiliType.subtitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
            SpatialTooltipIconButton("关闭播放统计", R.drawable.ic_bili_close, onClose,
                container = Color.Transparent, cue = BiliCue.Close)
        }
        StatLine("画面", stats.resolution, stats.fps.withUnit("fps"))
        StatLine("视频", stats.videoCodec, stats.videoBitrateMbps.withUnit("Mbps"))
        StatLine("音频", stats.audioCodec)
        StatLine("流协议", stats.streamType)
        StatLine("画面比例", aspect.label)
        StatLine("缓冲余量", "${stats.bufferAheadSec.coerceAtLeast(0)}s")
    }
}

private fun String.withUnit(unit: String): String =
    if (isBlank() || endsWith(unit, ignoreCase = true)) this else "$this $unit"

@Composable
private fun StatLine(label: String, vararg values: String) {
    val palette = LocalBiliPalette.current
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = BiliType.meta(), color = palette.secondaryInk, modifier = Modifier.width(86.dp))
        Text(values.joinToString(" · ") { it.ifBlank { "—" } },
            style = BiliType.mono().copy(fontFamily = FontFamily.Monospace), color = palette.primaryInk)
    }
}

/**
 * One lifecycle-bound callback per host. Call the returned function before opening a layer:
 * a Back arriving between the click and the first composition must already belong to it.
 * Read local layer state at dispatch time, including when replacing a menu with a modal.
 */
@Composable
internal fun rememberOverlayBackHandler(enabled: () -> Boolean, onBack: () -> Unit): () -> Unit {
    val owner = LocalOnBackPressedDispatcherOwner.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentBack by rememberUpdatedState(onBack)
    val callback = remember {
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                currentBack()
                isEnabled = currentEnabled()
            }
        }
    }
    // Spatial surfaces outside an Activity may have no dispatcher.
    DisposableEffect(owner) {
        owner?.onBackPressedDispatcher?.addCallback(owner, callback)
        onDispose { callback.remove() }
    }
    val active = enabled()
    SideEffect { callback.isEnabled = active }
    return {
        focus.clearFocus(force = true)
        keyboard?.hide()
        callback.isEnabled = true
    }
}

@Composable
private fun ColumnScope.ModalBody(
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val glass = LocalBiliPalette.current.floatingGlass
    Column(
        Modifier.fillMaxWidth().weight(1f, fill = false)
            .drawWithCache {
                val fade = Brush.verticalGradient(
                    listOf(Color.Transparent, glass),
                    startY = size.height - 28.dp.toPx(), endY = size.height,
                )
                onDrawWithContent {
                    drawContent()
                    if (scroll.canScrollForward) drawRect(fade)
                }
            }
            .verticalScroll(scroll)
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

/**
 * Window-level modal host so dialogs triggered from child panes (Settings, LocalHistory) can cover
 * the navigation rail and top bar instead of leaving them clickable behind a partial scrim.
 */
@Stable
internal class WindowOverlayHost {
    internal var active by mutableStateOf<Pair<String, @Composable () -> Unit>?>(null)
        private set

    fun show(key: String, content: @Composable () -> Unit) {
        active = key to content
    }

    fun clear(key: String) {
        if (active?.first == key) active = null
    }
}

internal val LocalWindowOverlayHost = staticCompositionLocalOf<WindowOverlayHost?> { null }

/**
 * Renders [content] in the enclosing [WindowOverlayHost] when present, or inline when a pane is
 * mounted standalone (e.g. unit tests or previews).
 */
@Composable
internal fun WindowOverlayPortal(key: String, content: @Composable () -> Unit) {
    val host = LocalWindowOverlayHost.current
    if (host == null) {
        content()
        return
    }
    val contentState = remember { mutableStateOf(content) }
    contentState.value = content
    DisposableEffect(host, key) {
        host.show(key) { contentState.value() }
        onDispose { host.clear(key) }
    }
}

private val ModalKeyboardDirections = setOf(
    FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down,
    FocusDirection.Next, FocusDirection.Previous,
)

/**
 * Acquires focus when a modal opens (even after [rememberOverlayBackHandler] cleared focus), traps
 * keyboard traversal inside the modal, closes on Escape release, forwards nested Back presses to
 * [LocalOnBackPressedDispatcherOwner] before Compose's FocusDirection.Exit can swallow them, and
 * optionally scrolls [scroll] on D-pad Up/Down and Page Up/Down.
 */
@Composable
internal fun Modifier.modalFocusAndEscape(
    onDismiss: () -> Unit,
    scroll: ScrollState? = null,
    stepDp: Dp = 180.dp,
    pageDp: Dp = 360.dp,
    requester: FocusRequester = remember { FocusRequester() },
): Modifier {
    val backOwner = LocalOnBackPressedDispatcherOwner.current
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestScroll by rememberUpdatedState(scroll)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val stepPx = remember(density, stepDp) { with(density) { stepDp.toPx() } }
    val pagePx = remember(density, pageDp) { with(density) { pageDp.toPx() } }
    var hasFocus by remember { mutableStateOf(false) }
    var escapeDown by remember { mutableStateOf(false) }
    var backDown by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(windowFocused) {
        if (!windowFocused) {
            escapeDown = false
            backDown = false
            return@LaunchedEffect
        }
        if (!hasFocus) runCatching { requester.requestFocus() }
    }

    return onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        when (native.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> {
                if (native.action == KeyEvent.ACTION_DOWN) {
                    if (native.repeatCount == 0) escapeDown = true
                } else if (native.action == KeyEvent.ACTION_UP) {
                    val shouldDismiss = escapeDown && !native.isCanceled
                    escapeDown = false
                    if (shouldDismiss) latestDismiss()
                }
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                // Compose maps KEYCODE_BACK on a nested focusTarget to FocusDirection.Exit and
                // consumes it to move focus up to an enclosing focusTarget (e.g. PlayerKeyShortcuts).
                // Dispatch through the host back stack directly so system Back always closes the modal.
                if (native.action == KeyEvent.ACTION_DOWN) {
                    if (native.repeatCount == 0) backDown = true
                } else if (native.action == KeyEvent.ACTION_UP) {
                    val shouldDispatch = backDown && !native.isCanceled
                    backDown = false
                    if (shouldDispatch) {
                        val dispatcher = backOwner?.onBackPressedDispatcher
                        if (dispatcher != null && dispatcher.hasEnabledCallbacks()) {
                            dispatcher.onBackPressed()
                        } else {
                            latestDismiss()
                        }
                    }
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP -> {
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val targetScroll = latestScroll ?: return@onPreviewKeyEvent false
                val delta = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (targetScroll.canScrollForward) stepPx else 0f
                    KeyEvent.KEYCODE_DPAD_UP -> if (targetScroll.canScrollBackward) -stepPx else 0f
                    KeyEvent.KEYCODE_PAGE_DOWN -> if (targetScroll.canScrollForward) pagePx else 0f
                    KeyEvent.KEYCODE_PAGE_UP -> if (targetScroll.canScrollBackward) -pagePx else 0f
                    else -> 0f
                }
                if (delta == 0f) false else {
                    scope.launch { targetScroll.animateScrollBy(delta) }
                    true
                }
            }
            else -> false
        }
    }.focusRequester(requester).onFocusChanged {
        hasFocus = it.hasFocus
    }.focusProperties {
        onExit = { if (requestedFocusDirection in ModalKeyboardDirections) cancelFocusChange() }
    }.focusTarget()
}

@Composable
internal fun GestureGuideModal(onDismiss: () -> Unit) {
    val palette = LocalBiliPalette.current
    val scroll = rememberScrollState()
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = .48f))
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val singleColumn = maxWidth < 680.dp
        val cardPadding = if (singleColumn) 18.dp else 26.dp
        Column(
            Modifier.widthIn(max = 900.dp).fillMaxWidth()
                .modalFocusAndEscape(onDismiss = onDismiss, scroll = scroll)
                .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, elevation = 18.dp)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(cardPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BiliIcon(R.drawable.ic_bili_spark_tv, tint = palette.primaryInk, size = 32.dp)
                Spacer(Modifier.width(14.dp))
                Text("MR 手势与操作指南", style = BiliType.pageTitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
                SpatialTooltipIconButton("关闭指南", R.drawable.ic_bili_close, onDismiss, cue = BiliCue.Close)
            }
            ModalBody(scroll = scroll) {
                val guideItems = listOf(
                    Triple(R.drawable.ic_bili_pause, "画布双击", "左区后退 10 秒，右区快进 10 秒。\n双击中区播放或暂停。"),
                    Triple(R.drawable.ic_bili_speed, "画布长按", "按住加速至 2.0x，原速 ≥ 2.0x 时加速至 3.0x，松手恢复。\n加速时上下滑动，每档微调 0.25x。"),
                    Triple(R.drawable.ic_bili_forward, "横向拖动", "拖动精准定位，查看雪碧图帧预览。\n上滑松手，回到原进度。"),
                    Triple(R.drawable.ic_bili_tune, "纵向拖动", "左侧调节画面亮度，右侧调节播放器音量。\n上滑提高，下滑降低。"),
                    Triple(R.drawable.ic_bili_like, "长按点赞", "按住点赞按钮，确认后一键三连。\n同时点赞、投币并收藏。"),
                    Triple(R.drawable.ic_bili_cinema, "影院双手捏合", "调整幕布时双手捏合，松开吸附到最近一档。\n可拖动播控、双手转向或点按回中。"),
                    Triple(R.drawable.ic_bili_qr, "手机扫码接力", "点底栏「更多」里的扫码接力，手机扫码续播。\n关闭携带进度即可分享整集。"),
                    Triple(R.drawable.ic_bili_ab_loop, "A-B 区间复读", "在「更多」里点 A-B 标记起点，再点设 B 循环。\n再次点击即可关闭复读。"),
                )
                if (singleColumn) {
                    guideItems.forEach { (icon, title, hint) ->
                        GuideCard(Modifier.fillMaxWidth(), icon, title, hint)
                    }
                } else {
                    guideItems.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            pair.forEach { (icon, title, hint) ->
                                GuideCard(Modifier.weight(1f), icon, title, hint)
                            }
                        }
                    }
                }
                GuideCard(
                    Modifier.fillMaxWidth(), R.drawable.ic_bili_3d, "双版本说明",
                    "空间版享独立 3D 影院。3D 兼容版可在 PICO 6.4 底部菜单开启实时转 3D。",
                    highlight = true,
                )
                ShortcutGuide(singleColumn = singleColumn)
            }
        }
    }
}

@Composable
private fun ShortcutGuide(singleColumn: Boolean = false) {
    val palette = LocalBiliPalette.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.padding(start = 4.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "键盘与手柄快捷键",
                style = BiliType.title(),
                color = palette.primaryInk,
                modifier = Modifier.semantics { heading() },
            )
            Text("在视频播放窗中使用", style = BiliType.meta(), color = palette.secondaryInk)
        }
        if (singleColumn) {
            playerShortcutHints.forEach { ShortcutCard(it, Modifier.fillMaxWidth()) }
        } else {
            playerShortcutHints.chunked(2).forEach { pair ->
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    pair.forEach { ShortcutCard(it, Modifier.weight(1f).fillMaxHeight()) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Text(PlayerShortcutNote, style = BiliType.meta(), color = palette.secondaryInk,
            modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutCard(hint: PlayerShortcutHint, modifier: Modifier) {
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(BiliTokens.CardRadius)
    val cap = RoundedCornerShape(8.dp)
    Column(
        modifier.background(palette.controlFill, shape).border(1.dp, palette.hairline, shape)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            hint.keys.forEach { key ->
                // Latin and Chinese labels differ in line height. The caps should not.
                Box(
                    Modifier.heightIn(min = 32.dp).background(palette.insetSurface, cap)
                        .border(1.dp, palette.secondaryInk.copy(alpha = .45f), cap)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(key, style = BiliType.mono(), color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(hint.effect, style = BiliType.meta(), color = palette.secondaryInk)
    }
}

@Composable
private fun GuideCard(modifier: Modifier, icon: Int, title: String, hint: String, highlight: Boolean = false) {
    val palette = LocalBiliPalette.current
    val shape = RoundedCornerShape(BiliTokens.CardRadius)
    Row(
        modifier.background(if (highlight) palette.blueSoft else palette.controlFill, shape)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(42.dp).background(palette.controlFill, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            BiliIcon(icon, tint = if (highlight) palette.blueInk else palette.primaryInk, size = 24.dp)
        }
        Column {
            Text(title, style = BiliType.subtitle(), color = palette.primaryInk)
            Spacer(Modifier.height(5.dp))
            Text(hint, style = BiliType.meta(), color = palette.secondaryInk, minLines = if (highlight) 1 else 2)
        }
    }
}

internal fun buildBiliShareUrl(
    bvid: String,
    page: Int,
    totalPages: Int,
    includeTimestamp: Boolean,
    positionMs: Long,
): String {
    val params = buildList {
        if (totalPages > 1 && page > 1) add("p=$page")
        if (includeTimestamp && positionMs >= 1_000L) add("t=${positionMs / 1000L}")
    }
    val base = "https://www.bilibili.com/video/$bvid"
    return if (params.isEmpty()) base else base + params.joinToString("&", prefix = "?")
}

internal fun copyToClipboard(context: android.content.Context, title: String, text: String): Boolean {
    return try {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
        true
    } catch (_: RuntimeException) {
        false
    }
}

@Composable
internal fun ShareVideoModal(
    bvid: String,
    title: String,
    page: Int,
    totalPages: Int,
    snapshotPositionMs: Long,
    onDismiss: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val context = LocalContext.current
    val scroll = rememberScrollState()
    var includeTime by remember(bvid, page, snapshotPositionMs) { mutableStateOf(snapshotPositionMs >= 1_000L) }
    val url = buildBiliShareUrl(bvid, page, totalPages, includeTime, snapshotPositionMs)
    var copied by remember(url) { mutableStateOf<Boolean?>(null) }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = .48f))
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth()
                .modalFocusAndEscape(onDismiss = onDismiss, scroll = scroll)
                .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, elevation = 18.dp)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("手机接力 / 扫码分享", style = BiliType.pageTitle(), color = palette.primaryInk)
                    Spacer(Modifier.height(6.dp))
                    Text(title, style = BiliType.meta(), color = palette.secondaryInk, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                SpatialTooltipIconButton("关闭分享", R.drawable.ic_bili_close, onDismiss, cue = BiliCue.Close)
            }
            ModalBody(scroll = scroll) {
                // Never leave the old QR scannable while the timestamp choice is changing.
                key(url) { ShareQrCode(url) }
                Text(if (totalPages > 1) "$bvid  ·  P$page" else bvid, style = BiliType.mono(), color = palette.secondaryInk)
                Row(
                    Modifier.height(BiliTokens.HitCompact)
                        .background(if (includeTime) palette.blueSoft else palette.controlFill, CircleShape)
                        .semantics { toggleableState = ToggleableState(includeTime) }
                        .biliClickable(BiliTokens.PillRadius, role = Role.Switch) { includeTime = !includeTime }
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("携带当前进度 ${formatPlaybackTime(snapshotPositionMs)}", style = BiliType.mono(),
                        color = if (includeTime) palette.blueInk else palette.secondaryInk)
                    Box(Modifier.size(36.dp, 22.dp)
                        .background(if (includeTime) palette.blue else palette.tertiaryInk, CircleShape).padding(3.dp),
                        contentAlignment = if (includeTime) Alignment.CenterEnd else Alignment.CenterStart) {
                        Box(Modifier.size(16.dp).background(Color.White, CircleShape))
                    }
                }
                Text(url, style = BiliType.meta(), color = palette.secondaryInk)
                BiliTextButton(when (copied) {
                    true -> "已复制 ✓"
                    false -> "复制失败，点击重试"
                    null -> "复制链接"
                }, onClick = {
                    copied = copyToClipboard(context, title, url)
                }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ShareQrCode(url: String) {
    var qr by remember { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    // The dispatcher must stay responsive even on the first cold QR encode.
    LaunchedEffect(url) {
        qr = withContext(Dispatchers.Default) { generateBiliQrBitmap(url) }
        loading = false
    }
    Box(
        Modifier.size(260.dp).background(Color.White, RoundedCornerShape(24.dp)).padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        val image = qr
        when {
            loading -> BiliSpinner(size = 44.dp)
            image != null -> Image(image, "分享二维码", Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
            else -> Text("二维码生成失败，请复制链接", color = Color.Black, style = BiliType.meta())
        }
    }
}

@Composable
internal fun LocalFilterField(
    query: String,
    placeholder: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier.height(BiliTokens.HitCompact).background(palette.controlFill, CircleShape).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BiliIcon(R.drawable.ic_bili_search, tint = palette.secondaryInk, size = 20.dp)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query, onValueChange = onChange, singleLine = true,
            textStyle = BiliType.meta().copy(color = palette.primaryInk),
            cursorBrush = SolidColor(palette.pinkInk),
            modifier = Modifier.weight(1f).height(BiliTokens.HitCompact)
                .semantics { contentDescription = placeholder },
            decorationBox = { input ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(placeholder, style = BiliType.meta(), color = palette.secondaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
            },
        )
        if (query.isNotEmpty()) {
            Box(Modifier.size(BiliTokens.HitCompact).semantics { contentDescription = "清空筛选" }
                .biliClickable(BiliTokens.PillRadius) { onChange("") }, contentAlignment = Alignment.Center) {
                Text("×", style = BiliType.title(), color = palette.primaryInk)
            }
        }
    }
}
