package dev.lethewind.bilispace

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.*
import org.junit.Assert.*
import org.junit.Test

class HostBindingsTest {
    private class RecordingActions : BiliSpaceActions {
        var settings = AppSettings()
        val events = mutableListOf<String>()

        override fun updateSettings(transform: (AppSettings) -> AppSettings) {
            settings = transform(settings)
            events += "settings"
        }

        override fun selectSearchOrder(order: SearchOrder) { events += "order:${order.name}" }
        override fun submitSearch(query: String) { events += "search:$query" }
        override fun selectCategory(category: VideoCategory) { events += "cat:${category.rid}" }
        override fun selectLoginMethod(method: LoginMethod) { events += "login:${method.name}" }
        override fun completeWebLoginFromCookies(rawCookieHeader: String) { events += "cookies:$rawCookieHeader" }
        override fun refreshQrCode() { events += "refreshQr" }
        override fun clearImageCache() { events += "clearCache" }
        override fun openQrLogin() { events += "openQr" }
        override fun openUpSpace(mid: Long, name: String) { events += "up:$mid:$name" }
        override fun closeUpSpace() { events += "closeUp" }
        override fun loadMoreCurrentTab() { events += "loadMore" }
        override fun toggleSubtitles() { events += "subtitle" }
        override fun toggleSponsorBlock() { events += "sponsorToggle" }
        override fun toggleFavorite() { events += "favorite" }
        override fun enterCinemaStage() { events += "enterStage" }
        override fun toggleTheaterDimming() { events += "dimming" }
        override fun setVideo3dMode(mode: Video3dMode) { events += "3d:${mode.name}" }
        override fun searchUpSpace(query: String) { events += "upSearch:$query" }
        override fun selectMainTab(tab: MainNavTab) = Unit
        override fun refreshCurrentTab() = Unit
        override fun updateSearchQuery(query: String) = Unit
        override fun selectLibrarySubTab(tab: LibrarySubTab) = Unit
        override fun selectFavFolder(folderId: Long) = Unit
        override fun dismissQrLogin() = Unit
        override fun logout() = Unit
        override fun openVideo(card: VideoCard) = Unit
        override fun closePlayer() = Unit
        override fun selectPart(index: Int) = Unit
        override fun selectQuality(qn: Int) = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun togglePlayPause() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun seekRelative(deltaMs: Long) = Unit
        override fun toggleCompanion(tab: CompanionTab?) = Unit
        override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) = Unit
        override fun toggleLike() = Unit
        override fun giveCoin() = Unit
        override fun addToWatchLater() = Unit
        override fun dismissToast(sequence: Long?) = Unit
        override fun dismissErrorBanner() = Unit
    }

    @Test fun settingsRoundTripRespectsDetachedWindowPolicyAndColumnClamping() {
        val original = AppSettings(
            appearanceMode = AppearanceMode.DARK,
            gridColumns = 5,
            detachedPlayerWindow = true,
            defaultQualityQn = 116,
            preferHevc = false,
            autoPlayNextPart = false,
            defaultSpeed = 1.5f,
            danmakuSettings = DanmakuSettings(
                enabled = false,
                opacity = 0.55f,
                fontScale = 1.25f,
                displayAreaFraction = 0.75f,
                speedMultiplier = 1.35f,
                showTop = false,
                maxOnScreen = 96,
            ),
            subtitlesEnabled = false,
            sponsorBlockEnabled = false,
            alwaysShowPlayerControls = true,
            preferHiResAudio = true,
        )

        val spatialUi = original.toUi()
        assertTrue(spatialUi.standaloneCinemaWindow)
        assertEquals(UiAppearanceMode.DARK, spatialUi.appearanceMode)
        assertEquals(original, spatialUi.applyTo(original))

        // Out-of-range gridColumns clamps to 3..5 while preserving untouched fields in current AppSettings.
        val clamped = spatialUi.copy(gridColumns = 9).applyTo(original)
        assertEquals(5, clamped.gridColumns)
        assertFalse(clamped.danmakuSettings.showTop)
        assertEquals(96, clamped.danmakuSettings.maxOnScreen)

        // Flat / compat3d host overrides standaloneCinemaWindow display and forbids detachedPlayerWindow persistence.
        val flatUi = original.toUi(standaloneCinemaWindow = false)
        assertFalse(flatUi.standaloneCinemaWindow)
        val flatApplied = spatialUi.copy(standaloneCinemaWindow = true).applyTo(original, allowDetachedPlayerWindow = false)
        assertFalse(flatApplied.detachedPlayerWindow)
    }

    @Test fun browseAndPlayerExtrasPropagateAccountStateAndVariantCapabilities() {
        val vipUser = UserProfile(mid = 1001L, name = "大会员用户", faceUrl = "", isVip = true)
        val regularUser = UserProfile(mid = 1002L, name = "普通用户", faceUrl = "", isVip = false)
        val baseState = MainBrowseUiState(
            settings = AppSettings(
                appearanceMode = AppearanceMode.LIGHT,
                detachedPlayerWindow = true,
                alwaysShowPlayerControls = true,
            ),
            watchLaterCount = 7,
            player = PlayerUiState(
                durationMs = 120_000L,
                video3dMode = Video3dMode.SIDE_BY_SIDE,
                theaterStageActive = true,
                subtitleAvailable = true,
                subtitlesEnabled = true,
                subtitleText = "字幕",
                isInWatchLater = true,
                detail = VideoDetail(
                    bvid = "BV1xx", aid = 1L, title = "t", description = "", coverUrl = "",
                    authorName = "u", authorFaceUrl = "", authorMid = 2L, pubDateSec = 0L,
                    viewCount = 0L, danmakuCount = 0L, likeCount = 0L, coinCount = 0L,
                    favoriteCount = 0L, shareCount = 0L, parts = emptyList(), isFavorited = true,
                ),
            ),
        )

        // Guest
        val guestExtra = baseState.toUiV2Extra()
        assertFalse(guestExtra.player.userLoggedIn)
        assertFalse(guestExtra.player.userIsVip)
        assertEquals(UiPlayerHostMode.EMBEDDED, guestExtra.player.hostMode)
        assertEquals(UiVideo3dMode.SIDE_BY_SIDE, guestExtra.player.video3dMode)
        assertTrue(guestExtra.player.theaterStageActive)
        assertTrue(guestExtra.settings.standaloneCinemaWindow)

        // Logged-in non-VIP standalone player
        val regularStandalone = baseState.player.toUiV2Extra(
            settings = baseState.settings,
            hostMode = UiPlayerHostMode.STANDALONE,
            watchLaterCount = baseState.watchLaterCount,
            user = regularUser,
        )
        assertTrue(regularStandalone.userLoggedIn)
        assertFalse(regularStandalone.userIsVip)
        assertEquals(UiPlayerHostMode.STANDALONE, regularStandalone.hostMode)
        assertEquals(UiVideo3dMode.SIDE_BY_SIDE, regularStandalone.video3dMode)
        assertTrue(regularStandalone.theaterStageActive)

        // VIP user on non-spatial (compat3d) host keeps VIP state while stripping spatial-only modes.
        val compatVip = baseState.copy(user = vipUser).toUiV2Extra(
            standaloneCinemaWindow = true,
            spatialCapabilities = false,
        )
        assertTrue(compatVip.settings.standaloneCinemaWindow)
        assertEquals(UiPlayerHostMode.EMBEDDED, compatVip.player.hostMode)
        assertEquals(UiVideo3dMode.MONO, compatVip.player.video3dMode)
        assertFalse(compatVip.player.theaterStageActive)
        assertTrue(compatVip.player.userLoggedIn)
        assertTrue(compatVip.player.userIsVip)
        assertEquals(7L, compatVip.player.watchLaterCount)
        assertTrue(compatVip.player.isFavorited)
    }

    @Test fun callbacksPreserveSpatialAndFlatHostDifferences() {
        val spatialActions = RecordingActions()
        val spatialCallbacks = spatialActions.toUiV2Callbacks(
            onSkipSponsorSegment = { spatialActions.events += "sponsorSkipOrToggle" },
        )
        spatialCallbacks.onSettingsChange(UiAppSettings(standaloneCinemaWindow = true, gridColumns = 3))
        assertTrue(spatialActions.settings.detachedPlayerWindow)
        assertEquals(3, spatialActions.settings.gridColumns)
        spatialCallbacks.onEnterCinemaStage()
        spatialCallbacks.onVideo3dModeChange(UiVideo3dMode.TOP_AND_DOWN)
        spatialCallbacks.onSkipSponsorSegment()
        spatialCallbacks.onPopularCategorySelect(UiPopularCategory(188, "科技"))
        spatialCallbacks.onPopularCategorySelect(UiPopularCategory(9999, "未知"))
        assertEquals(
            listOf("settings", "enterStage", "3d:TOP_AND_DOWN", "sponsorSkipOrToggle", "cat:188", "cat:0"),
            spatialActions.events,
        )

        val flatActions = RecordingActions()
        val expandedHistory = mutableListOf<Boolean>()
        val flatCallbacks = flatActions.toUiV2Callbacks(
            onSettingsBeforeUpdate = { expandedHistory += it.standaloneCinemaWindow },
            allowDetachedPlayerWindow = false,
            onSkipSponsorSegment = flatActions::toggleSponsorBlock,
            onEnterCinemaStage = flatActions::toggleTheaterDimming,
            onVideo3dModeChange = {},
        )
        flatCallbacks.onSettingsChange(UiAppSettings(standaloneCinemaWindow = true, gridColumns = 5))
        assertEquals(listOf(true), expandedHistory)
        assertFalse(flatActions.settings.detachedPlayerWindow)
        assertEquals(5, flatActions.settings.gridColumns)
        flatCallbacks.onEnterCinemaStage()
        flatCallbacks.onVideo3dModeChange(UiVideo3dMode.SIDE_BY_SIDE)
        flatCallbacks.onSkipSponsorSegment()
        assertEquals(listOf("settings", "dimming", "sponsorToggle"), flatActions.events)
    }

    @Test fun subtitleSafeDanmakuClampsOnlyWhenSubtitlesAreEnabledAndAvailable() {
        val original = PlayerUiState(
            subtitlesEnabled = true,
            subtitleAvailable = true,
            danmakuSettings = DanmakuSettings(displayAreaFraction = 1.0f, showBottom = true),
        )
        val safe = original.withSubtitleSafeDanmaku()
        assertEquals(0.75f, safe.danmakuSettings.displayAreaFraction, 0f)
        assertFalse(safe.danmakuSettings.showBottom)

        val noSub = original.copy(subtitleAvailable = false)
        assertSame(noSub, noSub.withSubtitleSafeDanmaku())
        val disabledSub = original.copy(subtitlesEnabled = false)
        assertSame(disabledSub, disabledSub.withSubtitleSafeDanmaku())
    }
}
