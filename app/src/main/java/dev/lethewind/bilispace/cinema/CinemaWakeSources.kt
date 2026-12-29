package dev.lethewind.bilispace.cinema

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Which ray targets the scene managed to install. They appear after the first composition, so they
 * are snapshot state: the controls must notice them without waiting for an unrelated player update.
 */
internal class CinemaWakeSources {
    var screen by mutableStateOf(false)
    var background by mutableStateOf(false)
    val canWake get() = screen || background
}
