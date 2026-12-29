package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.*

/** The engine survives host changes. Only the detached host needs an SDK window. */
internal class PlayerWindows(
    private val open: () -> Unit,
    private val close: () -> Unit,
) {
    var detached = false
        private set

    var switching = false
        private set

    fun sync(player: PlayerUiState) {
        val target = player.isOpen && !player.inMainWindow
        if (target == detached || switching) return
        switching = true
        try {
            if (target) open() else close()
            detached = target
        } finally {
            switching = false
        }
    }

    fun disposed() {
        detached = false
    }
}

internal fun PlayerUiState.nextPart(settings: AppSettings): Int? {
    if (!settings.autoPlayNextPart) return null
    val next = currentPartIndex + 1
    return next.takeIf { detail?.parts?.getOrNull(it) != null }
}
