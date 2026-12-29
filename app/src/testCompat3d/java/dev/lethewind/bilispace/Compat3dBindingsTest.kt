package dev.lethewind.bilispace

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.*
import org.junit.Assert.*
import org.junit.Test

class Compat3dBindingsTest {
    private class StubActions : BiliSpaceActions {
        var settings = AppSettings()
        val events = mutableListOf<String>()

        override fun updateSettings(transform: (AppSettings) -> AppSettings) {
            settings = transform(settings)
            events += "settings"
        }

        override fun resetSettingsToDefault() {
            settings = AppSettings()
            events += "reset"
        }

        override fun toggleTheaterDimming() { events += "dimming" }
        override fun toggleSponsorBlock() { events += "sponsor" }
        override fun skipSponsorSegment() { events += "skipSponsor" }
        override fun enterCinemaStage() { events += "stage" }
        override fun setVideo3dMode(mode: Video3dMode) { events += "3d:${mode.name}" }
        override fun selectMainTab(tab: MainNavTab) = Unit
        override fun refreshCurrentTab() = Unit
        override fun loadMoreCurrentTab() = Unit
        override fun updateSearchQuery(query: String) = Unit
        override fun submitSearch(query: String) = Unit
        override fun selectLibrarySubTab(tab: LibrarySubTab) = Unit
        override fun selectFavFolder(folderId: Long) = Unit
        override fun openQrLogin() = Unit
        override fun dismissQrLogin() = Unit
        override fun refreshQrCode() = Unit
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

    @Test fun compatExtraKeepsFlatOverridesAndPropagatesVipAccountState() {
        val state = MainBrowseUiState(
            user = UserProfile(mid = 88L, name = "大会员", faceUrl = "", isVip = true),
            settings = AppSettings(detachedPlayerWindow = false),
            player = PlayerUiState(
                video3dMode = Video3dMode.SIDE_BY_SIDE,
                theaterStageActive = true,
            ),
        )
        val extra = state.compatExtra(expanded = true)
        assertTrue(extra.settings.standaloneCinemaWindow)
        assertEquals(UiPlayerHostMode.EMBEDDED, extra.player.hostMode)
        assertEquals(UiVideo3dMode.MONO, extra.player.video3dMode)
        assertFalse(extra.player.theaterStageActive)
        assertTrue(extra.player.userLoggedIn)
        assertTrue(extra.player.userIsVip)

        val guestExtra = state.copy(user = null).compatExtra(expanded = false)
        assertFalse(guestExtra.settings.standaloneCinemaWindow)
        assertFalse(guestExtra.player.userLoggedIn)
        assertFalse(guestExtra.player.userIsVip)
    }

    @Test fun compatCallbacksMapCinemaButtonToDimmingAndKeep3dNoOp() {
        val delegate = StubActions()
        var expanded = false
        val compat = Compat3dActions(delegate) { expanded = it }
        val callbacks = compat.compatCallbacks()

        callbacks.onSettingsChange(UiAppSettings(standaloneCinemaWindow = true, gridColumns = 3))
        assertTrue(expanded)
        assertFalse(delegate.settings.detachedPlayerWindow)
        assertEquals(3, delegate.settings.gridColumns)

        callbacks.onEnterCinemaStage()
        callbacks.onVideo3dModeChange(UiVideo3dMode.SIDE_BY_SIDE)
        callbacks.onSkipSponsorSegment()
        assertEquals(listOf("settings", "dimming", "skipSponsor"), delegate.events)
    }

    @Test fun resetClearsLegacyExpansionAndSubmitsSettingsOnce() {
        val delegate = StubActions()
        delegate.settings = AppSettings(gridColumns = 3)
        val layouts = mutableListOf<Boolean>()
        val compat = Compat3dActions(delegate) { layouts += it }
        compat.resetSettingsToDefault()
        assertEquals(listOf(false), layouts)
        assertEquals(listOf("reset"), delegate.events)
        assertEquals(AppSettings(), delegate.settings)
    }

    @Test fun flatWindowHelperProtectsSubtitlesFromDanmakuOverlap() {
        val p = PlayerUiState(
            subtitlesEnabled = true,
            subtitleAvailable = true,
            danmakuSettings = DanmakuSettings(displayAreaFraction = 1.0f, showBottom = true),
        ).forFlatWindow()
        assertEquals(0.75f, p.danmakuSettings.displayAreaFraction, 0f)
        assertFalse(p.danmakuSettings.showBottom)
    }
}
