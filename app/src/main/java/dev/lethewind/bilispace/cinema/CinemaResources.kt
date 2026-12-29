package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.state.diagnostic
import kotlinx.coroutines.CancellationException

/** Undo a partially installed optional layer without unwinding the video and controls. */
internal inline fun <T> cinemaOptional(
    name: String,
    cleanup: () -> Unit = {},
    create: () -> T,
): T? {
    val started = System.nanoTime()
    return try {
        create().also {
            diagnostic("cinema $name ready elapsedMs=${(System.nanoTime() - started) / 1_000_000}")
        }
    } catch (e: Exception) {
        runCatching { cleanup() }.onFailure(e::addSuppressed)
        if (e is CancellationException) throw e
        diagnostic("cinema $name unavailable", e)
        null
    }
}

internal enum class CinemaHit { Screen, Background, Controls, Danmaku, Unknown }

internal val CinemaHit.canWake get() = this == CinemaHit.Screen || this == CinemaHit.Background || this == CinemaHit.Danmaku
