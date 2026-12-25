package dev.lethewind.bilispace.state

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

/** High-frequency (~60ms) playback position stream for scrubbers, gestures and stage controls. */
val LocalPlaybackPositionMs = staticCompositionLocalOf<StateFlow<Long>?> { null }
