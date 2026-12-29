package dev.lethewind.bilispace

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.core.content.edit
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.player.BiliVideoSurface
import dev.lethewind.bilispace.player.observePlaybackPress
import dev.lethewind.bilispace.state.WindowLocals
import dev.lethewind.bilispace.state.trimImageCache
import dev.lethewind.bilispace.ui.BiliSpatialTheme
import dev.lethewind.bilispace.ui.BiliWindowClass
import dev.lethewind.bilispace.ui.LocalBiliWindowClass
import dev.lethewind.bilispace.ui.LocalPlayerCovered
import dev.lethewind.bilispace.ui.MainBrowseWindow
import dev.lethewind.bilispace.ui.PlayerCinemaWindow
import dev.lethewind.bilispace.ui.PlayerHostKeys
import dev.lethewind.bilispace.ui.QrLoginModal

class Compat3dActivity : ComponentActivity() {
    private val controller get() = (application as Compat3dApp).controller
    private val keys by lazy {
        PlayerHostKeys({ controller.state.value }, controller) { onBackPressedDispatcher.onBackPressed() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller.backLayers.attach(this)
        bindVideoDeepLinks(savedInstanceState, controller::openLink)
        setContentView(ComposeView(this).apply {
            setContent {
                controller.WindowLocals {
                    val state by controller.state.collectAsState()
                    Content(state)
                }
            }
        })
    }

    @Composable
    private fun Content(state: MainBrowseUiState) {
        // The independent cinema preference expands the player inside this same Android window.
        val prefs = remember { getPreferences(MODE_PRIVATE) }
        var expanded by remember { mutableStateOf(prefs.getBoolean("expanded", false)) }
        val actions = remember {
            Compat3dActions(controller.windowActions) { enabled ->
                if (enabled != expanded) {
                    expanded = enabled
                    prefs.edit { putBoolean("expanded", enabled) }
                    if (enabled) Toast.makeText(this, "3D版将在当前窗口全屏播放", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val callbacks = remember(actions) { actions.compatCallbacks() }
        val fullscreen = expanded
        val extra = remember(state, fullscreen) { state.compatExtra(fullscreen) }
        var loginMethod by remember(extra.loginMethod) { mutableStateOf(extra.loginMethod) }
        val engine = controller.media?.takeIf { state.player.isOpen }
        if (engine != null && state.player.theaterDimming) {
            DisposableEffect(window) {
                val previous = window.attributes.dimAmount
                val hadFlag = window.attributes.flags and FLAG_DIM_BEHIND != 0
                window.setDimAmount(0.65f)
                window.addFlags(FLAG_DIM_BEHIND)
                onDispose {
                    window.setDimAmount(previous)
                    if (!hadFlag) window.clearFlags(FLAG_DIM_BEHIND)
                }
            }
        }
        // Embedded host renders the integrated details sidebar directly inside this flat window.
        val player = state.player.forFlatWindow()
        val systemDensity = LocalDensity.current
        val metrics = resources.displayMetrics
        var sizePx by remember { mutableStateOf(IntSize(metrics.widthPixels, metrics.heightPixels)) }
        val adaptedDensity = remember(sizePx, systemDensity) {
            computeCompat3dDensity(
                widthPx = sizePx.width,
                heightPx = sizePx.height,
                systemDensity = systemDensity.density,
                fontScale = systemDensity.fontScale,
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .onSizeChanged { if (it.width > 0 && it.height > 0) sizePx = it }
                .observePlaybackPress(engine),
        ) {
            CompositionLocalProvider(LocalDensity provides adaptedDensity) {
                if (engine != null && fullscreen) {
                    BiliSpatialTheme(appearanceMode = extra.settings.appearanceMode) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            CompositionLocalProvider(
                                LocalBiliWindowClass provides BiliWindowClass.of(maxWidth, maxHeight),
                                LocalPlayerCovered provides state.qrLogin.visible,
                            ) {
                                PlayerCinemaWindow(
                                    player,
                                    actions,
                                    { BiliVideoSurface(engine, it) },
                                    Modifier.fillMaxSize(),
                                    extra.player,
                                    callbacks,
                                )
                                QrLoginModal(
                                    state = state.qrLogin,
                                    onRefresh = actions::refreshQrCode,
                                    onDismiss = actions::dismissQrLogin,
                                    loginMethod = loginMethod,
                                    onLoginMethodChange = { method ->
                                        loginMethod = method
                                        callbacks.onLoginMethodChange(method)
                                    },
                                    webLoginUrl = extra.webLoginUrl,
                                    onWebCookiesCaptured = callbacks.onWebCookiesCaptured,
                                    lanCompanionUrl = extra.lanCompanionUrl,
                                    lanCompanionLoading = extra.lanCompanionLoading,
                                    onRefreshLanCompanion = callbacks.onRefreshLanCompanion,
                                )
                            }
                        }
                    }
                } else {
                    MainBrowseWindow(
                        state = state.copy(player = player),
                        actions = actions,
                        modifier = Modifier.fillMaxSize(),
                        v2 = extra,
                        v2Callbacks = callbacks,
                        embeddedVideoSurface = if (engine == null) null else { modifier -> BiliVideoSurface(engine, modifier) },
                    )
                }
            }
        }
    }

    // Compose consumes playback keys first, wherever the player is shown. These only see the rest.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        keys.handle(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        keys.handle(event) || super.onKeyUp(keyCode, event)

    override fun onStop() {
        keys.clear()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimImageCache(level)
    }

    override fun onDestroy() {
        if (isFinishing) {
            controller.dismissQrLogin()
            controller.closePlayer()
        }
        super.onDestroy()
    }
}

private const val COMPAT3D_TARGET_LANDSCAPE_WIDTH_DP = 1240f
private const val COMPAT3D_TARGET_LANDSCAPE_HEIGHT_DP = 700f
private const val COMPAT3D_TARGET_PORTRAIT_WIDTH_DP = 760f
private const val COMPAT3D_MIN_DENSITY = 1.0f
private const val COMPAT3D_MIN_SCALE_RATIO = 0.50f

/**
 * Normalizes logical density for PICO OS 6.4 2D compatibility containers (which often launch at
 * high Android DPI like 1920x1080@440dpi = 698x393dp) so the spatial-sized UI keeps balanced
 * desktop proportions (~1240x700dp in landscape for 4 crisp columns, ~760dp wide in portrait)
 * without ever enlarging large windows or blurring below 1.0x pixel density.
 */
internal fun computeCompat3dDensity(
    widthPx: Int,
    heightPx: Int,
    systemDensity: Float,
    fontScale: Float,
): Density {
    val safeFontScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    if (widthPx <= 0 || heightPx <= 0 || !systemDensity.isFinite() || systemDensity <= 0f) {
        return Density(systemDensity.takeIf { it.isFinite() && it > 0f } ?: 1f, safeFontScale)
    }
    val desired = if (widthPx >= heightPx) {
        maxOf(widthPx / COMPAT3D_TARGET_LANDSCAPE_WIDTH_DP, heightPx / COMPAT3D_TARGET_LANDSCAPE_HEIGHT_DP)
    } else {
        widthPx / COMPAT3D_TARGET_PORTRAIT_WIDTH_DP
    }
    val floor = maxOf(COMPAT3D_MIN_DENSITY, systemDensity * COMPAT3D_MIN_SCALE_RATIO)
    val ceiling = maxOf(floor, systemDensity)
    return Density(desired.coerceIn(floor, ceiling), safeFontScale)
}
