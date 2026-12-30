package dev.lethewind.bilispace.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.KeyEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.QrLoginState
import dev.lethewind.bilispace.model.QrLoginStatus
import dev.lethewind.bilispace.player.isLoginOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** QR module pixel size; 1:1 module mapping is drawn with `FilterQuality.None` for razor-sharp edges. */
private const val QR_BITMAP_PX = 600

internal val LocalLoginWebViewFactory = staticCompositionLocalOf<(Context) -> WebView> { { WebView(it) } }
internal val LocalLoginQrRenderer = staticCompositionLocalOf<(String) -> ImageBitmap?> { { generateBiliQrBitmap(it) } }

/**
 * Generates a high-contrast (pure black on white, quiet zone = 1 module) QR [ImageBitmap] for [content].
 * Pure function, safe to call off the main thread.
 */
fun generateBiliQrBitmap(content: String, sizePx: Int = QR_BITMAP_PX): ImageBitmap? {
    if (content.isBlank()) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix.get(x, y)) 0xFF111318.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()
}

/**
 * v0.2 three-in-one login modal (renders nothing when `state.visible == false`).
 *
 * Tabs: 「网页登录（推荐）」embedded passport WebView (SMS code / password, never take the headset off)
 * · 「手机局域网辅助」phone opens the headset's LAN URL and scans there · 「头显二维码」classic ZXing QR.
 * The v0.1 signature `QrLoginModal(state, onRefresh, onDismiss)` still compiles; v0.2 inputs are defaulted.
 */
@Composable
fun QrLoginModal(
    state: QrLoginState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    loginMethod: UiLoginMethod = UiLoginMethod.WEB_LOGIN,
    onLoginMethodChange: (UiLoginMethod) -> Unit = {},
    webLoginUrl: String = "https://passport.bilibili.com/login",
    onWebCookiesCaptured: (String) -> Unit = {},
    lanCompanionUrl: String = "",
    lanCompanionLoading: Boolean = false,
    onRefreshLanCompanion: () -> Unit = {},
) {
    // Closing resets the host's login state while this card is still fading out. Showing that reset state would
    // switch to another tab, whose first code request opens the dialog again. Keep the last visible state instead.
    val live = LoginInputs(state, loginMethod, lanCompanionUrl, lanCompanionLoading)
    val last = remember { arrayOf(live) }
    if (state.visible) last[0] = live
    val shown = last[0]
    val visible by rememberUpdatedState(state.visible)
    val latestRefresh by rememberUpdatedState(onRefresh)
    val latestLanRefresh by rememberUpdatedState(onRefreshLanCompanion)
    val latestMethodChange by rememberUpdatedState(onLoginMethodChange)
    AnimatedVisibility(
        visible = state.visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(140)),
    ) {
        // Inherits the host window theme (Cloud Light / Obsidian Dark) — no nested theme reset.
        val palette = LocalBiliPalette.current
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.modalScrim)
                // Swallow pinches on the scrim so the grid underneath never receives them.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            contentAlignment = Alignment.Center,
        ) {
            // The regular card is about 690 dp tall. Below that, spend the height on the login content itself.
            val short = maxHeight < 660.dp
            // Short mode places the close button beside the tab bar (~72 dp), so switch tabs to compact earlier.
            val narrow = maxWidth < if (short) 700.dp else 640.dp
            AnimatedVisibility(
                visible = true,
                enter = scaleIn(initialScale = 0.94f) + fadeIn(),
                exit = scaleOut(targetScale = 0.94f) + fadeOut(),
            ) {
                LoginCard(
                    state = shown.state,
                    onRefresh = { if (visible) latestRefresh() },
                    onDismiss = onDismiss,
                    loginMethod = shown.method,
                    onLoginMethodChange = { if (visible) latestMethodChange(it) },
                    webLoginUrl = webLoginUrl,
                    onWebCookiesCaptured = onWebCookiesCaptured,
                    lanCompanionUrl = shown.lanUrl,
                    lanCompanionLoading = shown.lanLoading,
                    onRefreshLanCompanion = { if (visible) latestLanRefresh() },
                    short = short,
                    narrow = narrow,
                    open = state.visible,
                    modifier = Modifier.padding(if (short) 10.dp else 16.dp).widthIn(max = 780.dp).fillMaxWidth(),
                )
            }
        }
    }
}

/** Moves made with the keyboard. Focus requested by code or by the web page itself is none of these. */
private val KeyboardMoves = setOf(
    FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down, FocusDirection.Next, FocusDirection.Previous,
)

/**
 * Keys of the login card. It takes the focus when it opens, so the first arrow lands on the selected tab instead of
 * the page underneath, and arrows never leave it. Escape closes. Up and Down scroll [scroll] before they move on.
 */
@Composable
private fun Modifier.loginCardKeys(
    open: Boolean,
    browsing: Boolean,
    scroll: ScrollState?,
    selectedTab: FocusRequester,
    onDismiss: () -> Unit,
): Modifier {
    val card = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var cardItself by remember { mutableStateOf(false) }
    var escapeDown by remember { mutableStateOf(false) }
    val isOpen by rememberUpdatedState(open)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 120.dp.toPx() }
    LaunchedEffect(open, browsing, windowFocused) {
        if (!open || !windowFocused) {
            escapeDown = false
            return@LaunchedEffect
        }
        if (!hasFocus) card.requestFocus()
        // A button that disappears drops the focus. The web page manages its own, so never pull it back from there.
        if (!browsing) snapshotFlow { hasFocus }.collect { held -> if (!held) card.requestFocus() }
    }
    return onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        val down = native.action == KeyEvent.ACTION_DOWN
        when (native.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> {
                if (down) {
                    if (isOpen && native.repeatCount == 0) escapeDown = true
                } else if (native.action == KeyEvent.ACTION_UP) {
                    val shouldDismiss = escapeDown && isOpen && !native.isCanceled
                    escapeDown = false
                    if (shouldDismiss) onDismiss()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_TAB -> {
                val delta = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (scroll?.canScrollForward == true) step else 0f
                    KeyEvent.KEYCODE_DPAD_UP -> if (scroll?.canScrollBackward == true) -step else 0f
                    else -> 0f
                }
                when {
                    !down -> false
                    delta != 0f -> {
                        scope.launch { scroll?.animateScrollBy(delta) }
                        true
                    }
                    cardItself -> selectedTab.requestFocus()
                    else -> false
                }
            }
            else -> false
        }
    }.focusRequester(card).onFocusChanged {
        hasFocus = it.hasFocus
        cardItself = it.isFocused
    }.focusProperties {
        onExit = { if (isOpen && requestedFocusDirection in KeyboardMoves) cancelFocusChange() }
    }.focusTarget()
}

private class LoginInputs(
    val state: QrLoginState,
    val method: UiLoginMethod,
    val lanUrl: String,
    val lanLoading: Boolean,
)

@DrawableRes
private fun UiLoginMethod.icon(): Int = when (this) {
    UiLoginMethod.WEB_LOGIN -> R.drawable.ic_bili_globe
    UiLoginMethod.LAN_COMPANION -> R.drawable.ic_bili_phone
    UiLoginMethod.HEADSET_QR -> R.drawable.ic_bili_qr
}

@Composable
private fun LoginCard(
    state: QrLoginState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    loginMethod: UiLoginMethod,
    onLoginMethodChange: (UiLoginMethod) -> Unit,
    webLoginUrl: String,
    onWebCookiesCaptured: (String) -> Unit,
    lanCompanionUrl: String,
    lanCompanionLoading: Boolean,
    onRefreshLanCompanion: () -> Unit,
    short: Boolean,
    narrow: Boolean,
    open: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    var tab by remember(loginMethod) { mutableStateOf(loginMethod) }
    val latestRefresh by rememberUpdatedState(onRefresh)
    val latestLanRefresh by rememberUpdatedState(onRefreshLanCompanion)
    // Only auto-start when the host itself opened directly into an IDLE tab without a code/URL yet.
    // User tab switches already notify [onLoginMethodChange], and EXPIRED/ERROR/SUCCESS states must
    // never self-refresh away their status message.
    LaunchedEffect(tab, loginMethod) {
        if (tab != loginMethod) return@LaunchedEffect
        when (tab) {
            UiLoginMethod.HEADSET_QR ->
                if (state.qrUrl.isBlank() && state.status == QrLoginStatus.IDLE) latestRefresh()
            UiLoginMethod.LAN_COMPANION ->
                if (lanCompanionUrl.isBlank() && !lanCompanionLoading && state.status == QrLoginStatus.IDLE) latestLanRefresh()
            UiLoginMethod.WEB_LOGIN -> Unit
        }
    }
    val selectedTab = remember { FocusRequester() }
    val lanScroll = rememberScrollState()
    var webFailure by remember(open, tab, webLoginUrl, state.status) { mutableStateOf<String?>(null) }
    val webState = webFailure?.let { state.copy(status = QrLoginStatus.ERROR, message = it) } ?: state
    // Mirrors WebLoginPanel: these are the states that show a status page instead of the browser.
    val browsing = tab == UiLoginMethod.WEB_LOGIN && webState.status != QrLoginStatus.ERROR &&
        webState.status != QrLoginStatus.LOADING && webState.status != QrLoginStatus.SUCCESS
    val tabs: @Composable (Modifier) -> Unit = { slot ->
        Row(
            modifier = slot
                .clip(RoundedCornerShape(BiliTokens.PillRadius))
                .background(palette.controlFill)
                .padding(4.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            UiLoginMethod.entries.forEach { method ->
                LoginMethodTab(
                    method = method,
                    selected = tab == method,
                    showIcon = !narrow,
                    onClick = {
                        if (tab != method) {
                            tab = method
                            onLoginMethodChange(method)
                        }
                    },
                    // The recommended label is twice as long as the others.
                    modifier = Modifier.weight(if (narrow && method == UiLoginMethod.WEB_LOGIN) 1.3f else 1f)
                        .then(if (tab == method) Modifier.focusRequester(selectedTab) else Modifier),
                )
            }
        }
    }
    val close: @Composable () -> Unit = {
        SpatialTooltipIconButton(label = "关闭登录", icon = R.drawable.ic_bili_close, onClick = onDismiss, cue = BiliCue.Close)
    }
    Column(
        modifier = modifier
            // Short windows drop the visible title, so the card always carries its name itself.
            .semantics { paneTitle = "登录哔哩哔哩" }
            .loginCardKeys(open, browsing, lanScroll.takeIf { tab == UiLoginMethod.LAN_COMPANION }, selectedTab, onDismiss)
            .biliThemedGlass(
                fill = palette.modalFill,
                radius = BiliTokens.WindowRadius,
                elevation = 10.dp,
                clipContent = false,
            )
            .padding(
                start = if (short) 16.dp else 28.dp, end = if (short) 16.dp else 20.dp,
                top = if (short) 12.dp else 18.dp, bottom = if (short) 14.dp else 24.dp,
            ),
    ) {
        if (short) {
            // The tabs already say what this card is for.
            Row(verticalAlignment = Alignment.CenterVertically) {
                tabs(Modifier.weight(1f))
                Spacer(Modifier.width(BiliTokens.GapCozy))
                close()
            }
            Spacer(Modifier.height(10.dp))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "登录哔哩哔哩", style = BiliType.title(), color = palette.primaryInk,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(text = "三种方式任选 · 推荐网页登录，全程无需摘下头显", style = BiliType.meta(), color = palette.tertiaryInk)
                }
                Spacer(Modifier.width(BiliTokens.GapMin))
                close()
            }
            Spacer(Modifier.height(BiliTokens.GapMin))
            tabs(Modifier.padding(end = 8.dp).fillMaxWidth())
            Spacer(Modifier.height(BiliTokens.GapMin))
        }
        Box(
            Modifier.weight(1f, fill = false).padding(end = if (short) 0.dp else 8.dp)
                .fillMaxWidth().height(470.dp),
        ) {
            Crossfade(targetState = tab, animationSpec = tween(180), label = "login-tab") { method ->
                when (method) {
                    // Crossfade keeps the outgoing tab composed. Retire its browser immediately.
                    UiLoginMethod.WEB_LOGIN -> if (open && tab == method) {
                        WebLoginPanel(
                            url = webLoginUrl, state = webState, onCookies = onWebCookiesCaptured,
                            onFailure = { webFailure = it },
                            onRetry = {
                                webFailure = null
                                onRefresh()
                            },
                            showHint = !short,
                        )
                    }
                    UiLoginMethod.LAN_COMPANION -> LanCompanionPanel(
                        url = lanCompanionUrl,
                        loading = lanCompanionLoading,
                        status = state.status,
                        message = state.message,
                        short = short,
                        scroll = lanScroll,
                        onRefresh = onRefreshLanCompanion,
                    )
                    UiLoginMethod.HEADSET_QR -> HeadsetQrPanel(state, short, onRefresh)
                }
            }
        }
    }
}

private sealed interface LoginQrImage {
    data object Rendering : LoginQrImage
    data object Failed : LoginQrImage
    class Ready(val bitmap: ImageBitmap) : LoginQrImage
}

/** The code stays whole and as large as the window allows. Short windows move the status beside it. */
@Composable
private fun HeadsetQrPanel(state: QrLoginState, short: Boolean, onRefresh: () -> Unit) {
    val render = LocalLoginQrRenderer.current
    var attempt by remember(state.qrUrl, state.qrcodeKey) { mutableIntStateOf(0) }
    // Drop the previous image immediately, including when rebuilding the same code.
    val image by key(state.qrUrl, state.qrcodeKey, attempt) {
        produceState<LoginQrImage>(LoginQrImage.Rendering) {
            if (state.qrUrl.isBlank()) return@produceState
            val bitmap = withContext(Dispatchers.Default) { render(state.qrUrl) }
            value = if (bitmap == null) LoginQrImage.Failed else LoginQrImage.Ready(bitmap)
        }
    }
    val waiting = state.status == QrLoginStatus.WAITING_SCAN
    val shown = if (waiting && state.qrUrl.isBlank()) {
        state.copy(status = QrLoginStatus.ERROR, message = "未获取到二维码，请重新获取")
    } else state
    val imageFailed = waiting && image == LoginQrImage.Failed
    val code: @Composable (Dp) -> Unit = { side ->
        QrCodePanel(shown.status, image, side, onRefresh, onRebuild = { attempt++ })
    }
    if (short) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = minOf(320.dp, maxHeight, maxWidth * .52f)
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapSection, Alignment.CenterHorizontally),
            ) {
                code(side)
                Box(Modifier.weight(1f, fill = false)) { QrStatusLine(shown, imageFailed, beside = true) }
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            code(320.dp)
            Spacer(Modifier.height(BiliTokens.GapSection))
            QrStatusLine(shown, imageFailed)
        }
    }
}

@Composable
private fun LoginMethodTab(
    method: UiLoginMethod,
    selected: Boolean,
    showIcon: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = modifier
            .widthIn(min = BiliTokens.ButtonMinWidth)
            .height(BiliTokens.HitCompact)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(
                when {
                    !selected -> Color.Transparent
                    palette.isLight -> palette.cardSurfaceHover
                    // The dark card surface is darker than the track and would look pressed in.
                    else -> palette.controlFillHover
                },
            )
            .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (showIcon) {
            BiliIcon(method.icon(), tint = if (selected) palette.pink else palette.secondaryInk, size = 20.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = method.label,
            style = BiliType.meta().copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold),
            color = if (selected) palette.primaryInk else palette.secondaryInk,
            maxLines = 1,
        )
    }
}

// -------------------------------------------------------------------------------------
// 网页登录（推荐）— embedded passport WebView, cookies captured automatically
// -------------------------------------------------------------------------------------

private val BiliCookieDomains = listOf(
    "https://www.bilibili.com",
    "https://passport.bilibili.com",
    "https://api.bilibili.com",
)

/**
 * Reads the WebView cookie jar and returns a merged `Cookie` header once both `SESSDATA` and `bili_jct`
 * exist (= passport login finished), otherwise null.
 */
internal fun readBiliWebCookieHeader(manager: CookieManager = CookieManager.getInstance()): String? {
    val merged = LinkedHashMap<String, String>()
    BiliCookieDomains.forEach { domain ->
        manager.getCookie(domain)?.split(';')?.forEach { part ->
            val kv = part.trim()
            val eq = kv.indexOf('=')
            if (eq > 0) merged[kv.substring(0, eq)] = kv.substring(eq + 1)
        }
    }
    if (merged["SESSDATA"].isNullOrBlank() || merged["bili_jct"].isNullOrBlank()) return null
    return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

@Composable
private fun WebLoginPanel(
    url: String,
    state: QrLoginState,
    onCookies: (String) -> Unit,
    onFailure: (String) -> Unit,
    onRetry: () -> Unit,
    showHint: Boolean,
) {
    val palette = LocalBiliPalette.current
    // Only the host can confirm login. Leaving the browser composition also drops its capture flag.
    when (state.status) {
        QrLoginStatus.ERROR -> StatusNotice(
            iconRes = R.drawable.ic_bili_warning, iconBg = palette.danger,
            title = "网页登录失败", subtitle = state.message.ifBlank { "无法验证登录信息，请重新登录" },
            modifier = Modifier.webStatusSurface(palette),
            actionLabel = "重试", actionDescription = "重试网页登录", onAction = onRetry,
        )
        QrLoginStatus.SUCCESS -> StatusNotice(
            iconRes = R.drawable.ic_bili_check, iconBg = palette.success,
            title = "登录成功", subtitle = "正在同步你的动态、历史与收藏…",
            modifier = Modifier.webStatusSurface(palette),
        )
        QrLoginStatus.LOADING -> Column(
            Modifier.webStatusSurface(palette),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BiliSpinner()
            Spacer(Modifier.height(14.dp))
            Text(text = "正在验证登录信息…", style = BiliType.subtitle(), color = palette.primaryInk)
        }
        else -> key(url, state.status) { PassportBrowser(url, onCookies, onFailure, showHint) }
    }
}

/** Status pages replace the web page in the same frame, but follow the window theme. Changes are read aloud. */
private fun Modifier.webStatusSurface(palette: BiliSpatialPalette): Modifier {
    val shape = RoundedCornerShape(BiliTokens.CardRadius + 2.dp)
    return fillMaxSize().clip(shape).background(palette.cardSurface).border(1.dp, palette.hairline, shape)
        .semantics { liveRegion = LiveRegionMode.Polite }
}

@Composable
private fun PassportBrowser(url: String, onCookies: (String) -> Unit, onFailure: (String) -> Unit, showHint: Boolean) {
    val palette = LocalBiliPalette.current
    val createView = LocalLoginWebViewFactory.current
    val latestOnCookies by rememberUpdatedState(onCookies)
    val client = remember { PassportClient(url, onFailure) { latestOnCookies(it) } }
    // SMS / password login finishes via XHR on some flows (no navigation) → light polling as a safety net.
    LaunchedEffect(client) {
        do {
            delay(1_500L)
            client.capture()
        } while (client.active)
    }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(BiliTokens.CardRadius + 2.dp))
                .background(Color.White)
                .border(1.dp, palette.hairline, RoundedCornerShape(BiliTokens.CardRadius + 2.dp)),
        ) {
            AndroidView(
                factory = { context -> client.create(context, createView) },
                onRelease = client::release,
                modifier = Modifier.fillMaxSize(),
            )
            if (client.loading) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .clip(RoundedCornerShape(BiliTokens.PillRadius))
                        .background(BiliPassportColors.LoadingPill)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliSpinner(size = 18.dp, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(text = "正在打开哔哩哔哩登录页…", style = BiliType.caption(), color = Color.White)
                }
            }
        }
        // Next to an open keyboard every dp belongs to the login form.
        if (showHint) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(palette.blue))
            Spacer(Modifier.width(10.dp))
            Text(
                text = "支持短信验证码与账号密码 · 登录完成后自动进入，无需摘下头显",
                style = BiliType.meta(),
                color = palette.secondaryInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One browser attempt. Only the active view can load a page, report an error or hand off cookies. */
private class PassportClient(
    private val url: String,
    private val onFailure: (String) -> Unit,
    private val onCookies: (String) -> Unit,
) : WebViewClient() {
    private var browser: WebView? = null
    private var mainUrl = url
    val active get() = browser != null
    var loading by mutableStateOf(true)
        private set

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, createView: (Context) -> WebView): View {
        try {
            val view = createView(context)
            browser = view
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(view, false)
            view.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
            }
            view.setBackgroundColor(android.graphics.Color.WHITE)
            view.webViewClient = this
            cookies.removeAllCookies {
                if (browser === view && isLoginOrigin(url)) {
                    runCatching { view.loadUrl(url) }.onFailure { fail(view) }
                }
            }
            return view
        } catch (failure: Throwable) {
            browser?.let(::release)
            onFailure("网页组件不可用，请重试或切换到手机辅助、头显二维码")
            // AndroidView requires a view until the status card replaces it.
            return View(context)
        }
    }

    fun release(view: View) {
        browser = null
        if (view is WebView) {
            runCatching { view.stopLoading() }
            runCatching { view.destroy() }
        }
    }

    private fun fail(view: WebView) {
        if (browser !== view) return
        browser = null
        onFailure("登录页加载失败，请重试或切换到手机辅助、头显二维码")
    }

    fun capture() {
        val view = browser ?: return
        val header = runCatching {
            if (isLoginOrigin(view.url.orEmpty())) readBiliWebCookieHeader() else null
        }.getOrElse {
            fail(view)
            return
        } ?: return
        browser = null
        loading = false
        onCookies(header)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        request.isForMainFrame && !isLoginOrigin(request.url.toString())

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        if (browser !== view) return
        if (url != null) mainUrl = url
        loading = true
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (browser !== view) return
        loading = false
        capture()
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (browser === view) capture()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
        if (request.isForMainFrame) fail(view)
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
        if (request.isForMainFrame) fail(view)
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        if (error.url == mainUrl) fail(view)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        fail(view)
        return true
    }
}

// -------------------------------------------------------------------------------------
// 手机局域网辅助 — phone opens the headset's LAN page and scans there
// -------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanCompanionPanel(
    url: String,
    loading: Boolean,
    status: QrLoginStatus,
    message: String,
    short: Boolean,
    scroll: ScrollState,
    onRefresh: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    // An ended session has no address either. Without this it would look like one that is still starting.
    val ended = when (status) {
        QrLoginStatus.EXPIRED -> "地址已过期，点「刷新地址」重新获取"
        QrLoginStatus.ERROR -> message.ifBlank { "局域网服务启动失败" } + "，点「刷新地址」重试"
        else -> null
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = maxHeight
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = viewport).padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (!short) {
                Box(
                    Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(palette.blue.copy(alpha = 0.32f), palette.blue.copy(alpha = 0.06f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    BiliIcon(R.drawable.ic_bili_phone, tint = palette.blue, size = 36.dp)
                }
                Spacer(Modifier.height(14.dp))
            }
            Text(text = "用手机浏览器打开这个地址", style = BiliType.subtitle(), color = palette.primaryInk)
            Spacer(Modifier.height(if (short) 8.dp else 14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (short) 72.dp else 96.dp)
                    .clip(RoundedCornerShape(BiliTokens.CardRadius + 4.dp))
                    .background(palette.cardSurface)
                    .border(1.5.dp, palette.blue.copy(alpha = 0.45f), RoundedCornerShape(BiliTokens.CardRadius + 4.dp))
                    .padding(horizontal = if (short) 12.dp else 20.dp, vertical = if (short) 10.dp else 16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                contentAlignment = Alignment.Center,
            ) {
                if (ended != null) {
                    Text(ended, style = BiliType.body(), color = palette.primaryInk, textAlign = TextAlign.Center)
                } else if (url.isBlank() || loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BiliSpinner(size = 32.dp, strokeWidth = 3.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(text = "正在启动头显局域网服务…", style = BiliType.body(), color = palette.secondaryInk)
                    }
                } else {
                    LanAddress(url, largest = if (short) 30f else 38f)
                }
            }
            Spacer(Modifier.height(if (short) 10.dp else 18.dp))
            Text(
                text = "手机连同一 Wi-Fi，打开上方地址即可扫码确认",
                style = BiliType.body().copy(fontWeight = FontWeight.SemiBold),
                color = palette.primaryInk,
                textAlign = TextAlign.Center,
            )
            // The sentence above already covers the steps when there is no room for both.
            if (short) Spacer(Modifier.height(12.dp)) else {
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LanStep(1, "连同一 Wi-Fi")
                    LanStep(2, "浏览器打开地址")
                    LanStep(3, "手机上确认登录")
                }
                Spacer(Modifier.height(BiliTokens.GapSection))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val progress = when (status) {
                    QrLoginStatus.SCANNED_CONFIRM -> palette.blue to "已扫码，请在手机上确认"
                    QrLoginStatus.SUCCESS -> palette.success to "登录成功，正在同步你的内容"
                    else -> null
                }
                if (progress != null) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(progress.first))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = progress.second, style = BiliType.meta(), color = palette.primaryInk,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Spacer(Modifier.width(BiliTokens.GapSection))
                }
                BiliTextButton(text = "刷新地址", icon = R.drawable.ic_bili_refresh, primary = false, onClick = onRefresh)
            }
        }
    }
}

/** The viewer copies this by hand, so it stays on one line and shrinks to fit. Only an unusually long one wraps. */
@Composable
private fun LanAddress(url: String, largest: Float) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        // Monospace glyphs are 0.6 em wide.
        val fitting = with(LocalDensity.current) { maxWidth.toSp().value } / (url.length * .61f)
        val size = fitting.coerceIn(20f, largest)
        Text(
            text = url,
            style = BiliType.hero().copy(
                fontSize = size.sp,
                lineHeight = (size * 1.25f).sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            ),
            color = palette.blueInk,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LanStep(index: Int, text: String) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(palette.controlFill)
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(palette.blue), contentAlignment = Alignment.Center) {
            Text(text = "$index", style = BiliType.caption().copy(fontWeight = FontWeight.Bold), color = Color.White)
        }
        Spacer(Modifier.width(8.dp))
        Text(text = text, style = BiliType.meta(), color = palette.secondaryInk, maxLines = 1)
    }
}

@Composable
private fun QrCodePanel(
    status: QrLoginStatus,
    image: LoginQrImage,
    side: Dp,
    onRefresh: () -> Unit,
    onRebuild: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    Box(
        modifier = Modifier
            .size(side)
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White)
            // White on the light card has no visible edge of its own.
            .border(1.dp, palette.hairline, RoundedCornerShape(24.dp))
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (status == QrLoginStatus.WAITING_SCAN && image == LoginQrImage.Failed) {
            QrVeil(
                R.drawable.ic_bili_warning, palette.danger, "二维码图片生成失败",
                actionLabel = "重新生成图片", onAction = onRebuild,
            )
            return@Box
        }
        val preparing = status == QrLoginStatus.LOADING || status == QrLoginStatus.IDLE
        if (image is LoginQrImage.Ready && !preparing) {
            Image(
                bitmap = image.bitmap,
                // Under a status page the code can no longer be scanned.
                contentDescription = "登录二维码".takeIf { status == QrLoginStatus.WAITING_SCAN },
                modifier = Modifier.fillMaxSize(),
                filterQuality = FilterQuality.None,
            )
        } else if (preparing || status == QrLoginStatus.WAITING_SCAN) {
            // An expired or failed session has no code left. Nothing is loading behind its message.
            BiliSpinner(size = 56.dp)
        }
        // Status veil on top of the code.
        Crossfade(targetState = status, animationSpec = tween(180), label = "qr-veil") { page ->
            when (page) {
                QrLoginStatus.SCANNED_CONFIRM -> QrVeil(R.drawable.ic_bili_check, palette.blue, "扫码成功", "请在手机上确认登录")
                QrLoginStatus.EXPIRED -> QrVeil(
                    R.drawable.ic_bili_refresh, palette.pink, "二维码已过期", actionLabel = "刷新二维码", onAction = onRefresh,
                )
                QrLoginStatus.ERROR -> QrVeil(
                    R.drawable.ic_bili_warning, palette.danger, "获取二维码失败", actionLabel = "重新获取", onAction = onRefresh,
                )
                QrLoginStatus.SUCCESS -> QrVeil(R.drawable.ic_bili_check, palette.success, "登录成功", "欢迎来到哔哩空间")
                else -> Box(Modifier.fillMaxSize())
            }
        }
    }
}

/** Covers the code, which is white in both themes, so its inks are fixed too. */
@Composable
private fun QrVeil(
    @DrawableRes iconRes: Int,
    iconBg: Color,
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) = StatusNotice(
    iconRes, iconBg, title, subtitle,
    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(BiliPassportColors.Veil),
    ink = BiliPassportColors.Ink, secondaryInk = BiliPassportColors.SecondaryInk,
    actionLabel = actionLabel, onAction = onAction,
)

@Composable
private fun StatusNotice(
    @DrawableRes iconRes: Int,
    iconBg: Color,
    title: String,
    subtitle: String?,
    modifier: Modifier,
    ink: Color = LocalBiliPalette.current.primaryInk,
    secondaryInk: Color = LocalBiliPalette.current.secondaryInk,
    actionLabel: String? = null,
    actionDescription: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(64.dp).clip(CircleShape).background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            BiliIcon(iconRes, tint = Color.White, size = 32.dp)
        }
        Spacer(Modifier.height(14.dp))
        Text(text = title, style = BiliType.subtitle(), color = ink, textAlign = TextAlign.Center)
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(text = subtitle, style = BiliType.meta(), color = secondaryInk, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(BiliTokens.GapMin))
            BiliTextButton(
                text = actionLabel, icon = R.drawable.ic_bili_refresh, onClick = onAction,
                modifier = if (actionDescription == null) Modifier
                    else Modifier.semantics { contentDescription = actionDescription },
            )
        }
    }
}

/** [beside] the code the lines start at one edge. Below it they are centered. */
@Composable
private fun QrStatusLine(state: QrLoginState, imageFailed: Boolean, beside: Boolean = false) {
    val palette = LocalBiliPalette.current
    val (dot, text) = when (state.status) {
        QrLoginStatus.IDLE, QrLoginStatus.LOADING -> palette.tertiaryInk to "正在生成二维码…"
        QrLoginStatus.WAITING_SCAN -> if (imageFailed) palette.danger to "请重新生成图片，或切换登录方式"
            else palette.blue to "打开哔哩哔哩 App → 右上角「扫一扫」"
        QrLoginStatus.SCANNED_CONFIRM -> palette.blue to "已扫码，请在手机上点击「确认登录」"
        QrLoginStatus.EXPIRED -> palette.gold to "二维码已过期，刷新后重新扫码"
        QrLoginStatus.SUCCESS -> palette.success to "登录成功，正在同步你的内容"
        // The reason replaces the general advice instead of repeating it below.
        QrLoginStatus.ERROR -> palette.danger to state.message.ifBlank { "网络异常，请稍后重试" }
    }
    val align = if (beside) TextAlign.Start else TextAlign.Center
    Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        // Centered on the first line, also when the text wraps.
        val line = with(LocalDensity.current) { BiliType.body().lineHeight.toDp() }
        Box(Modifier.height(line), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = if (beside) Alignment.Start else Alignment.CenterHorizontally) {
            Text(text = text, style = BiliType.body(), color = palette.primaryInk, textAlign = align)
            if (!imageFailed && state.message.isNotBlank() && state.status != QrLoginStatus.ERROR) {
                Spacer(Modifier.height(6.dp))
                Text(text = state.message, style = BiliType.meta(), color = palette.secondaryInk, textAlign = align)
            }
        }
    }
}
