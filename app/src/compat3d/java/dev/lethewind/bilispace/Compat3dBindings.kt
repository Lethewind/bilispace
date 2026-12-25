package dev.lethewind.bilispace

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.*

// Both player layouts stay in this Activity, including calls through the shared actions interface.
internal class Compat3dActions(private val delegate: BiliSpaceActions) : BiliSpaceActions by delegate {
    override fun updateSettings(transform: (AppSettings) -> AppSettings) {
        delegate.updateSettings { transform(it).copy(detachedPlayerWindow = false) }
    }

    override fun enterCinemaStage() = Unit
    override fun exitCinemaStage() = Unit
    override fun setVideo3dMode(mode: Video3dMode) = Unit
    override fun setCinemaEnvironment(env: CinemaEnvironment) = Unit
    override fun setCinemaScreenScale(scale: Float) = Unit
}

// Reuse the shared host mapping while keeping flat-window preferences and non-spatial capabilities isolated.
internal fun MainBrowseUiState.compatExtra(expanded: Boolean): UiV2BrowseExtra =
    toUiV2Extra(standaloneCinemaWindow = expanded, spatialCapabilities = false)

internal fun Compat3dActions.compatCallbacks(onExpand: (Boolean) -> Unit): UiV2Callbacks =
    toUiV2Callbacks(
        onSettingsBeforeUpdate = { next -> onExpand(next.standaloneCinemaWindow) },
        allowDetachedPlayerWindow = false,
        // The shared cinema button controls FLAG_DIM_BEHIND in the current Android window.
        onEnterCinemaStage = ::toggleTheaterDimming,
        onVideo3dModeChange = { /* Flat playback only. */ },
    )

internal fun PlayerUiState.forFlatWindow(): PlayerUiState = withSubtitleSafeDanmaku()
