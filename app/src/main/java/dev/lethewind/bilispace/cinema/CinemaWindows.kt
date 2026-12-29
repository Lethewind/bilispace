package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.state.diagnostic

internal enum class CinemaWindow { Main, Player }

/** The SDK only accepts visibility changes while a Stage is open. Keep the original containers alive. */
internal class CinemaWindows(
    private val detached: Boolean,
    private val setVisible: (CinemaWindow, Boolean) -> Boolean,
    private val onHidden: (Boolean) -> Unit,
    private val onRestoreFailure: (CinemaWindow) -> Unit,
) {
    private val hidden = mutableListOf<CinemaWindow>()

    fun takeOver() {
        if (hidden.isNotEmpty()) return
        try {
            if (detached) minimize(CinemaWindow.Player)
            minimize(CinemaWindow.Main)
            onHidden(true)
        } catch (error: Exception) {
            restore()
            throw error
        }
    }

    private fun minimize(window: CinemaWindow) {
        check(setVisible(window, false)) { "Cannot minimize $window" }
        hidden.add(window)
    }

    fun restore() {
        if (hidden.isEmpty()) return
        val targets = hidden.reversed()
        hidden.clear()
        onHidden(false)
        for (window in targets) {
            val restored = runCatching { setVisible(window, true) }
                .onFailure { diagnostic("cinema window restore failed window=$window", it) }
            if (!restored.getOrDefault(false)) onRestoreFailure(window)
        }
    }
}
