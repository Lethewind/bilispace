package dev.lethewind.bilispace

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import dev.lethewind.bilispace.cinema.cinemaPosition
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.player.Playback
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import dev.lethewind.bilispace.state.PlaybackUpdates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CinemaClockTest {
    @Test fun subsecondTicksReachCinemaWhileUnprovidedClockKeepsSnapshot() = runTest {
        val state = MutableStateFlow(MainBrowseUiState())
        val updates = PlaybackUpdates(state)
        updates.publish(Playback(positionMs = 1000))
        val snapshot = state.value.player
        val frames = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + frames)
        val runner = launch(frames) { recomposer.runRecomposeAndApplyChanges() }
        // Runtime-only composition, no Activity or UI nodes.
        val composition = Composition(object : AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index: Int, instance: Unit) = Unit
            override fun insertBottomUp(index: Int, instance: Unit) = Unit
            override fun remove(index: Int, count: Int) = Unit
            override fun move(from: Int, to: Int, count: Int) = Unit
            override fun onClear() = Unit
        }, recomposer)
        var live = -1L
        var fallback = -1L
        try {
            composition.setContent {
                fallback = snapshot.cinemaPosition().value
                CompositionLocalProvider(LocalPlaybackPositionMs provides updates.positionMs) {
                    live = snapshot.cinemaPosition().value
                }
            }
            testScheduler.runCurrent()
            for (ms in 1060L..1960L step 60L) {
                updates.publish(Playback(positionMs = ms))
                testScheduler.runCurrent()
                Snapshot.sendApplyNotifications()
                testScheduler.runCurrent()
                frames.sendFrame(ms * 1_000_000)
                testScheduler.runCurrent()
                assertSame(snapshot, state.value.player)
                assertEquals(1000L, fallback)
                assertEquals(ms, live)
            }
        } finally {
            composition.dispose()
            recomposer.cancel()
            runner.cancel()
        }
    }
}
