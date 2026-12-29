package dev.lethewind.bilispace.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.model.VideoCard

// =====================================================================================
//  BiliSpace v0.3 incremental UI contract.
//
//  Everything here is additive and defaulted, so the v0.1 call sites
//  `MainBrowseWindow(state, actions, modifier)` / `PlayerCinemaWindow(state, actions, videoSurface, modifier)`
//  keep compiling unchanged. When the backend branch lands, the host only needs to map its real State
//  onto [UiV2BrowseExtra] / [UiV2PlayerExtra] and its handlers onto [UiV2Callbacks]:
//
//  ```kotlin
//  MainBrowseWindow(
//      state = state, actions = controller, modifier = modifier,
//      v2 = UiV2BrowseExtra(settings = state.settings.toUi(), searchSuggestions = state.suggestions, ...),
//      v2Callbacks = UiV2Callbacks(onSettingsChange = controller::updateSettings, ...),
//      embeddedVideoSurface = { m -> BiliVideoSurface(engine, m) },
//  )
//  ```
//
//  Until then the UI keeps an optimistic local mirror (appearance, columns, search order, login tab, popular
//  category) so this branch is fully interactive on its own.
// =====================================================================================

/** Window appearance. Fully decoupled from cinema "theater dimming" (that only darkens the player backdrop). */
enum class UiAppearanceMode(val label: String, val hint: String) {
    SYSTEM("跟随系统", "随 PICO 系统深浅色自动切换"),
    LIGHT("浅色通透", "珍珠雾面玻璃，明亮客厅透视下最清爽"),
    DARK("深色影院", "烟熏影院玻璃，默认推荐，久看不刺眼"),
}

/** Login methods offered by the three-tab login modal (all "免摘头显" except none). */
enum class UiLoginMethod(val label: String) {
    WEB_LOGIN("网页登录（推荐）"),
    LAN_COMPANION("手机局域网辅助"),
    HEADSET_QR("头显二维码"),
}

/** Search result ordering, [apiValue] maps 1:1 onto `x/web-interface/wbi/search/type?order=`. */
enum class UiSearchOrder(val label: String, val apiValue: String) {
    TOTALRANK("综合排序", "totalrank"),
    CLICK("最多播放", "click"),
    PUBDATE("最新发布", "pubdate"),
}

/** Where the cinema is hosted: inside the main browse window, or the independent giant-screen window. */
enum class UiPlayerHostMode { EMBEDDED, STANDALONE }

enum class UiVideo3dMode(val label: String) {
    MONO("2D"),
    SIDE_BY_SIDE("左右 3D"),
    TOP_AND_DOWN("上下 3D"),
}

/**
 * One located frame inside a videoshot sprite sheet, in the sheet's DECLARED pixel space
 * (`img_x_len * img_x_size` × `img_y_len * img_y_size`).
 */
@Immutable
data class UiVideoshotFrame(
    val sheetUrl: String,
    val srcX: Int,
    val srcY: Int,
    val srcWidth: Int,
    val srcHeight: Int,
    /** Declared full sheet size, used to rescale when the decoded bitmap was down-sampled. */
    val sheetWidth: Int,
    val sheetHeight: Int,
) {
    /** Maps this rect onto a decoded bitmap of [bitmapWidth]×[bitmapHeight] (handles inSampleSize / CDN variants). */
    fun scaledTo(bitmapWidth: Int, bitmapHeight: Int): UiVideoshotFrame {
        if (sheetWidth <= 0 || sheetHeight <= 0 || (bitmapWidth == sheetWidth && bitmapHeight == sheetHeight)) return this
        val sx = bitmapWidth.toDouble() / sheetWidth
        val sy = bitmapHeight.toDouble() / sheetHeight
        val x = (srcX * sx).toInt().coerceIn(0, (bitmapWidth - 1).coerceAtLeast(0))
        val y = (srcY * sy).toInt().coerceIn(0, (bitmapHeight - 1).coerceAtLeast(0))
        val w = (srcWidth * sx).toInt().coerceIn(1, (bitmapWidth - x).coerceAtLeast(1))
        val h = (srcHeight * sy).toInt().coerceIn(1, (bitmapHeight - y).coerceAtLeast(1))
        return copy(srcX = x, srcY = y, srcWidth = w, srcHeight = h, sheetWidth = bitmapWidth, sheetHeight = bitmapHeight)
    }
}

/**
 * `x/player/videoshot` (index=1) payload: [imageUrls] are sprite sheets of [imgXLen]×[imgYLen] frames,
 * each frame [imgXSize]×[imgYSize] px (480×270 on the HD variant); [indexSec] = start second of every frame.
 */
@Immutable
data class UiVideoshotInfo(
    val imageUrls: List<String>,
    val imgXLen: Int,
    val imgYLen: Int,
    val imgXSize: Int,
    val imgYSize: Int,
    val indexSec: List<Int> = emptyList(),
    /** Fallback for an empty [indexSec]: frames are spread evenly over the video. */
    val durationSec: Int = 0,
) {
    val framesPerSheet: Int get() = (imgXLen * imgYLen).coerceAtLeast(0)
    val totalFrames: Int get() = framesPerSheet * imageUrls.size

    /** Frame shown for [timeMs]; null when the payload is unusable. */
    fun locateFrame(timeMs: Long): UiVideoshotFrame? {
        val perSheet = framesPerSheet
        if (imageUrls.isEmpty() || perSheet <= 0 || imgXSize <= 0 || imgYSize <= 0) return null
        val sec = (timeMs.coerceAtLeast(0L) / 1000L).toInt()
        val raw = when {
            indexSec.isNotEmpty() -> {
                // Last frame whose start second <= sec (binary search, index is ascending).
                var lo = 0
                var hi = indexSec.size - 1
                var found = 0
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (indexSec[mid] <= sec) {
                        found = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                found
            }
            durationSec > 0 -> ((sec.toLong() * totalFrames) / durationSec).toInt()
            else -> 0
        }
        val frame = raw.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
        val sheet = frame / perSheet
        val local = frame % perSheet
        val col = local % imgXLen
        val row = local / imgXLen
        return UiVideoshotFrame(
            sheetUrl = imageUrls[sheet],
            srcX = col * imgXSize,
            srcY = row * imgYSize,
            srcWidth = imgXSize,
            srcHeight = imgYSize,
            sheetWidth = imgXLen * imgXSize,
            sheetHeight = imgYLen * imgYSize,
        )
    }
}

/** One quick filter chip on the 热门 page. [rid] = Bilibili partition id (0 = 全站). */
@Immutable
data class UiPopularCategory(val rid: Int, val label: String)

val DefaultPopularCategories: List<UiPopularCategory> = listOf(
    UiPopularCategory(0, "全部"),
    UiPopularCategory(188, "科技"),
    UiPopularCategory(36, "知识"),
    UiPopularCategory(4, "游戏"),
    UiPopularCategory(1, "动画"),
    UiPopularCategory(3, "音乐"),
    UiPopularCategory(181, "影视"),
    UiPopularCategory(211, "美食"),
)

/** Persisted user preferences rendered by [SettingsView]. All defaults = the v0.3 product defaults. */
@Immutable
data class UiAppSettings(
    // 外观与显示
    val appearanceMode: UiAppearanceMode = UiAppearanceMode.DARK,
    /** Browse grid density, clamped to 3..5 by the UI. */
    val gridColumns: Int = 4,
    // 播放与窗口
    /** false (default) = play inside the main window; true = open the independent giant-screen cinema window. */
    val standaloneCinemaWindow: Boolean = false,
    val defaultQualityQn: Int = 80,
    val preferHevc: Boolean = true,
    val autoPlayNextPart: Boolean = true,
    val defaultPlaybackSpeed: Float = 1.0f,
    val sponsorBlockAutoSkip: Boolean = true,
    // 弹幕与字幕
    val danmakuEnabledByDefault: Boolean = true,
    val danmakuOpacity: Float = 0.85f,
    val danmakuFontScale: Float = 1.0f,
    val danmakuDisplayArea: Float = 0.5f,
    val danmakuSpeed: Float = 1.0f,
    val subtitleEnabledByDefault: Boolean = true,
    val alwaysShowPlayerControls: Boolean = false,
    val preferHiResAudio: Boolean = false,
) {
    val safeGridColumns: Int get() = gridColumns.coerceIn(3, 5)
}

/** Uploader (UP 主) contribution space shown inside the main window. */
@Immutable
data class UiUploaderSpace(
    val mid: Long,
    val name: String,
    val faceUrl: String = "",
    val sign: String = "",
    val followerCount: Long = 0L,
    val videoCount: Int = 0,
    val videos: List<VideoCard> = emptyList(),
    val loading: Boolean = false,
    val searchQuery: String = "",
    val isFollowing: Boolean = false,
    val profileLoaded: Boolean = true,
)

/** v0.3 extra state for the cinema (standalone or embedded). */
@Immutable
data class UiV2PlayerExtra(
    val hostMode: UiPlayerHostMode = UiPlayerHostMode.STANDALONE,
    /** null = follow whatever the main browse window last resolved (see [SpatialUiSession]). */
    val appearanceMode: UiAppearanceMode? = null,
    /** Scrub preview sprite sheets from `x/player/videoshot`; null = no thumbnail, timestamp pill only. */
    val videoshot: UiVideoshotInfo? = null,
    val subtitleAvailable: Boolean = false,
    val subtitleEnabled: Boolean = false,
    /** Current AI / CC cue text (already resolved for `positionMs` by the backend). */
    val subtitleText: String = "",
    val subtitleLabel: String = "",
    val sponsorBlockAutoSkip: Boolean = true,
    /** True while the playhead sits inside a SponsorBlock segment that can be skipped. */
    val sponsorSegmentActive: Boolean = false,
    val isFavorited: Boolean = false,
    val isInWatchLater: Boolean = false,
    val alwaysShowControls: Boolean = false,
    val video3dMode: UiVideo3dMode = UiVideo3dMode.MONO,
    val theaterStageActive: Boolean = false,
    val watchLaterCount: Long? = null,
    val userLoggedIn: Boolean = false,
    val userIsVip: Boolean = false,
)

/** v0.3 extra state for the main browse window. */
@Immutable
data class UiV2BrowseExtra(
    val settings: UiAppSettings = UiAppSettings(),
    // Search
    val searchSuggestions: List<String> = emptyList(),
    val searchSubmitted: Boolean = false,
    val searchOrder: UiSearchOrder = UiSearchOrder.TOTALRANK,
    // Popular
    val popularCategories: List<UiPopularCategory> = DefaultPopularCategories,
    val selectedPopularRid: Int = 0,
    // Login
    val loginMethod: UiLoginMethod = UiLoginMethod.WEB_LOGIN,
    val webLoginUrl: String = "https://passport.bilibili.com/login",
    /** e.g. `http://192.168.1.23:8765`; blank = companion server not started yet. */
    val lanCompanionUrl: String = "",
    val lanCompanionLoading: Boolean = false,
    // Uploader space (null = hidden)
    val uploaderSpace: UiUploaderSpace? = null,
    // Storage
    /** Persistent + memory image cache size; < 0 = let the UI read the in-memory LRU size itself. */
    val imageCacheBytes: Long = -1L,
    val appVersionName: String = BuildConfig.VERSION_NAME,
    // Embedded cinema
    val player: UiV2PlayerExtra = UiV2PlayerExtra(hostMode = UiPlayerHostMode.EMBEDDED),
)

/**
 * v0.3 callbacks. Every member is defaulted; nullable members have a sensible UI fallback when the backend
 * has not wired them yet (documented per member).
 */
@Immutable
data class UiV2Callbacks(
    /** Any settings mutation (appearance, columns, playback, danmaku…). UI mirrors locally until upstream updates. */
    val onSettingsChange: (UiAppSettings) -> Unit = {},
    val onSearchOrderChange: (UiSearchOrder) -> Unit = {},
    /** Fallback: `actions.updateSearchQuery(s)` + `actions.submitSearch(s)`. */
    val onSuggestionPick: ((String) -> Unit)? = null,
    val onPopularCategorySelect: (UiPopularCategory) -> Unit = {},
    val onLoginMethodChange: (UiLoginMethod) -> Unit = {},
    /** Raw `Cookie` header captured from the embedded passport WebView (contains SESSDATA / bili_jct). */
    val onWebCookiesCaptured: (String) -> Unit = {},
    val onRefreshLanCompanion: () -> Unit = {},
    /** Fallback: clears the in-memory [BiliImageCache]. */
    val onClearImageCache: (() -> Unit)? = null,
    /** Fallback: `actions.openQrLogin()`. */
    val onSwitchAccount: (() -> Unit)? = null,
    val onOpenUploaderSpace: (mid: Long, name: String) -> Unit = { _, _ -> },
    val onCloseUploaderSpace: () -> Unit = {},
    val onLoadMoreUploaderVideos: () -> Unit = {},
    // Player
    val onToggleSubtitle: () -> Unit = {},
    val onSkipSponsorSegment: () -> Unit = {},
    val onToggleFavorite: () -> Unit = {},
    val onEnterCinemaStage: () -> Unit = {},
    val onVideo3dModeChange: (UiVideo3dMode) -> Unit = {},
    val onSearchUploaderSpace: (String) -> Unit = {},
)

/**
 * Process-wide snapshot state shared by the main and cinema windows (both live in the same process),
 * so an appearance chosen in Settings re-themes the standalone cinema instantly even before the backend
 * persists it.
 */
object SpatialUiSession {
    var alwaysShowPlayerControls by mutableStateOf(false)
    var appearanceMode: UiAppearanceMode by mutableStateOf(UiAppearanceMode.DARK)
}
