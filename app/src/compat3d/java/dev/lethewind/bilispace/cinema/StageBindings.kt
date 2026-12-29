package dev.lethewind.bilispace.cinema

import android.content.Context
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope

// The flat host has no system stage. Even a direct call must leave the embedded player available.
internal fun createStageHost(context: Context, scope: CoroutineScope, finished: (Boolean) -> Unit) =
    CinemaStageHost(scope, finished, open = { CinemaOpenResult.NotAllowed }, close = {})

internal fun Modifier.panelRotation(gesture: CinemaScaleGesture, session: Long): Modifier = this
