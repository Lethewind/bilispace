package dev.lethewind.bilispace

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.*

internal fun AppearanceMode.toUi(): UiAppearanceMode = when (this) {
    AppearanceMode.SYSTEM -> UiAppearanceMode.SYSTEM
    AppearanceMode.LIGHT -> UiAppearanceMode.LIGHT
    AppearanceMode.DARK -> UiAppearanceMode.DARK
}

internal fun UiAppearanceMode.toModel(): AppearanceMode = when (this) {
    UiAppearanceMode.SYSTEM -> AppearanceMode.SYSTEM
    UiAppearanceMode.LIGHT -> AppearanceMode.LIGHT
    UiAppearanceMode.DARK -> AppearanceMode.DARK
}

internal fun LoginMethod.toUi(): UiLoginMethod = when (this) {
    LoginMethod.WEB_LOGIN -> UiLoginMethod.WEB_LOGIN
    LoginMethod.LAN_COMPANION -> UiLoginMethod.LAN_COMPANION
    LoginMethod.HEADSET_QR -> UiLoginMethod.HEADSET_QR
}

internal fun UiLoginMethod.toModel(): LoginMethod = when (this) {
    UiLoginMethod.WEB_LOGIN -> LoginMethod.WEB_LOGIN
    UiLoginMethod.LAN_COMPANION -> LoginMethod.LAN_COMPANION
    UiLoginMethod.HEADSET_QR -> LoginMethod.HEADSET_QR
}

internal fun SearchOrder.toUi(): UiSearchOrder = when (this) {
    SearchOrder.TOTALRANK -> UiSearchOrder.TOTALRANK
    SearchOrder.CLICK -> UiSearchOrder.CLICK
    SearchOrder.PUBDATE -> UiSearchOrder.PUBDATE
}

internal fun UiSearchOrder.toModel(): SearchOrder = when (this) {
    UiSearchOrder.TOTALRANK -> SearchOrder.TOTALRANK
    UiSearchOrder.CLICK -> SearchOrder.CLICK
    UiSearchOrder.PUBDATE -> SearchOrder.PUBDATE
}

internal fun Video3dMode.toUi(): UiVideo3dMode = when (this) {
    Video3dMode.MONO -> UiVideo3dMode.MONO
    Video3dMode.SIDE_BY_SIDE -> UiVideo3dMode.SIDE_BY_SIDE
    Video3dMode.TOP_AND_DOWN -> UiVideo3dMode.TOP_AND_DOWN
}

internal fun UiVideo3dMode.toModel(): Video3dMode = when (this) {
    UiVideo3dMode.MONO -> Video3dMode.MONO
    UiVideo3dMode.SIDE_BY_SIDE -> Video3dMode.SIDE_BY_SIDE
    UiVideo3dMode.TOP_AND_DOWN -> Video3dMode.TOP_AND_DOWN
}

internal fun AppSettings.toUi(
    standaloneCinemaWindow: Boolean = detachedPlayerWindow,
): UiAppSettings = UiAppSettings(
    appearanceMode = appearanceMode.toUi(),
    gridColumns = gridColumns,
    standaloneCinemaWindow = standaloneCinemaWindow,
    defaultQualityQn = defaultQualityQn,
    preferHevc = preferHevc,
    autoPlayNextPart = autoPlayNextPart,
    defaultPlaybackSpeed = defaultSpeed,
    sponsorBlockAutoSkip = sponsorBlockEnabled,
    danmakuEnabledByDefault = danmakuSettings.enabled,
    danmakuOpacity = danmakuSettings.opacity,
    danmakuFontScale = danmakuSettings.fontScale,
    danmakuDisplayArea = danmakuSettings.displayAreaFraction,
    danmakuSpeed = danmakuSettings.speedMultiplier,
    subtitleEnabledByDefault = subtitlesEnabled,
    alwaysShowPlayerControls = alwaysShowPlayerControls,
    preferHiResAudio = preferHiResAudio,
)

internal fun UiAppSettings.applyTo(
    current: AppSettings,
    allowDetachedPlayerWindow: Boolean = true,
): AppSettings = current.copy(
    appearanceMode = appearanceMode.toModel(),
    gridColumns = safeGridColumns,
    detachedPlayerWindow = if (allowDetachedPlayerWindow) standaloneCinemaWindow else false,
    defaultQualityQn = defaultQualityQn,
    preferHevc = preferHevc,
    autoPlayNextPart = autoPlayNextPart,
    defaultSpeed = defaultPlaybackSpeed,
    sponsorBlockEnabled = sponsorBlockAutoSkip,
    subtitlesEnabled = subtitleEnabledByDefault,
    alwaysShowPlayerControls = alwaysShowPlayerControls,
    preferHiResAudio = preferHiResAudio,
    danmakuSettings = current.danmakuSettings.copy(
        enabled = danmakuEnabledByDefault,
        opacity = danmakuOpacity,
        fontScale = danmakuFontScale,
        displayAreaFraction = danmakuDisplayArea,
        speedMultiplier = danmakuSpeed,
    ),
)

internal fun VideoshotInfo.toUi(durationMs: Long): UiVideoshotInfo = UiVideoshotInfo(
    imageUrls = imageUrls,
    imgXLen = imgXLen,
    imgYLen = imgYLen,
    imgXSize = imgXSize,
    imgYSize = imgYSize,
    indexSec = indexSec,
    durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 } ?: durationSec,
)

internal fun PlayerUiState.toUiV2Extra(
    settings: AppSettings,
    hostMode: UiPlayerHostMode,
    watchLaterCount: Int,
    user: UserProfile? = null,
    spatialCapabilities: Boolean = true,
): UiV2PlayerExtra = UiV2PlayerExtra(
    hostMode = if (spatialCapabilities) hostMode else UiPlayerHostMode.EMBEDDED,
    appearanceMode = settings.appearanceMode.toUi(),
    videoshot = videoshot?.toUi(durationMs),
    subtitleAvailable = subtitleAvailable,
    subtitleEnabled = subtitlesEnabled,
    subtitleText = subtitleText,
    sponsorBlockAutoSkip = sponsorBlockEnabled,
    sponsorSegmentActive = sponsorSegmentActive,
    isInWatchLater = isInWatchLater,
    watchLaterCount = watchLaterCount.toLong(),
    isFavorited = detail?.isFavorited == true,
    alwaysShowControls = settings.alwaysShowPlayerControls,
    video3dMode = if (spatialCapabilities) video3dMode.toUi() else UiVideo3dMode.MONO,
    theaterStageActive = if (spatialCapabilities) theaterStageActive else false,
    userLoggedIn = user != null,
    userIsVip = user?.isVip == true,
)

internal fun MainBrowseUiState.toUiV2Extra(
    standaloneCinemaWindow: Boolean = settings.detachedPlayerWindow,
    spatialCapabilities: Boolean = true,
): UiV2BrowseExtra = UiV2BrowseExtra(
    settings = settings.toUi(standaloneCinemaWindow = standaloneCinemaWindow),
    searchSuggestions = searchSuggestions,
    searchSubmitted = searchSubmitted,
    searchOrder = searchOrder.toUi(),
    popularCategories = VideoCategory.entries.map { UiPopularCategory(it.rid, it.label) },
    selectedPopularRid = selectedCategory.rid,
    loginMethod = qrLogin.method.toUi(),
    lanCompanionUrl = qrLogin.lanUrl,
    lanCompanionLoading = qrLogin.method == LoginMethod.LAN_COMPANION && qrLogin.status == QrLoginStatus.LOADING,
    uploaderSpace = upSpaceMid?.let { mid ->
        val profile = upSpaceProfile?.takeIf { it.mid == mid }
        UiUploaderSpace(
            mid = mid,
            name = profile?.name?.ifBlank { null } ?: upSpaceName.ifBlank { "UP 主" },
            faceUrl = profile?.faceUrl.orEmpty(),
            sign = profile?.sign.orEmpty(),
            followerCount = profile?.followerCount ?: 0L,
            videoCount = (profile?.archiveCount ?: 0).takeIf { it > 0 } ?: upSpaceItems.size,
            videos = upSpaceItems,
            loading = upSpaceLoading,
            searchQuery = upSpaceQuery,
            isFollowing = profile?.isFollowing == true,
            profileLoaded = profile != null,
        )
    },
    imageCacheBytes = imageCacheBytes,
    appVersionName = BuildConfig.VERSION_NAME,
    player = player.toUiV2Extra(
        settings = settings,
        hostMode = UiPlayerHostMode.EMBEDDED,
        watchLaterCount = watchLaterCount,
        user = user,
        spatialCapabilities = spatialCapabilities,
    ),
)

internal fun BiliSpaceActions.toUiV2Callbacks(
    onSettingsBeforeUpdate: (UiAppSettings) -> Unit = {},
    allowDetachedPlayerWindow: Boolean = true,
    onSkipSponsorSegment: () -> Unit = ::skipSponsorOrToggle,
    onEnterCinemaStage: () -> Unit = ::enterCinemaStage,
    onVideo3dModeChange: (UiVideo3dMode) -> Unit = { mode -> setVideo3dMode(mode.toModel()) },
): UiV2Callbacks = UiV2Callbacks(
    onSettingsChange = { next ->
        onSettingsBeforeUpdate(next)
        updateSettings { current -> next.applyTo(current, allowDetachedPlayerWindow = allowDetachedPlayerWindow) }
    },
    onSearchOrderChange = { order -> selectSearchOrder(order.toModel()) },
    onSuggestionPick = ::submitSearch,
    onPopularCategorySelect = { category ->
        val matched = VideoCategory.entries.firstOrNull { it.rid == category.rid } ?: VideoCategory.ALL
        selectCategory(matched)
    },
    onLoginMethodChange = { method -> selectLoginMethod(method.toModel()) },
    onWebCookiesCaptured = ::completeWebLoginFromCookies,
    onRefreshLanCompanion = ::refreshQrCode,
    onClearImageCache = ::clearImageCache,
    onSwitchAccount = ::openQrLogin,
    onOpenUploaderSpace = ::openUpSpace,
    onCloseUploaderSpace = ::closeUpSpace,
    onLoadMoreUploaderVideos = ::loadMoreCurrentTab,
    onToggleSubtitle = ::toggleSubtitles,
    onSkipSponsorSegment = onSkipSponsorSegment,
    onToggleFavorite = ::toggleFavorite,
    onEnterCinemaStage = onEnterCinemaStage,
    onVideo3dModeChange = onVideo3dModeChange,
    onSearchUploaderSpace = ::searchUpSpace,
)

internal fun PlayerUiState.withSubtitleSafeDanmaku(): PlayerUiState =
    if (!subtitlesEnabled || !subtitleAvailable) this else copy(
        danmakuSettings = danmakuSettings.copy(
            displayAreaFraction = danmakuSettings.displayAreaFraction.coerceAtMost(0.75f),
            showBottom = false,
        ),
    )
