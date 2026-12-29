package dev.lethewind.bilispace.state

import android.content.Context

internal fun createPlayerWindows(context: Context) = PlayerWindows(open = {}, close = {})
