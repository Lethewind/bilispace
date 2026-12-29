package dev.lethewind.bilispace.state

import android.content.Context
import com.pico.spatial.ui.platform.containers.closeWindowContainer
import com.pico.spatial.ui.platform.containers.openWindowContainer

internal fun createPlayerWindows(context: Context) = PlayerWindows(
    open = { context.openWindowContainer(id = PLAYER_WINDOW_ID, tag = PLAYER_WINDOW_TAG) },
    close = { context.closeWindowContainer(id = PLAYER_WINDOW_ID, tag = PLAYER_WINDOW_TAG) },
)
