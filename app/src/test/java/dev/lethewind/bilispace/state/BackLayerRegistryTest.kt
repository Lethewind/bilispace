package dev.lethewind.bilispace.state

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.addCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import dev.lethewind.bilispace.cinema.CinemaStagePanel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackLayerRegistryTest : PlaybackControllerFixture() {
    private class Host : OnBackPressedDispatcherOwner {
        override val lifecycle = LifecycleRegistry(this)
        var exits = 0
        override val onBackPressedDispatcher = OnBackPressedDispatcher { exits++ }

        fun back() = onBackPressedDispatcher.onBackPressed()
    }

    private fun host() = Host().also {
        controller.backLayers.attach(it)
        it.lifecycle.currentState = Lifecycle.State.RESUMED
    }

    @Test fun oneBackPerLayerThenSystemFallback() {
        createController()
        val host = host()
        controller.openUpSpace(42, "up")
        controller.openSettings()
        controller.openVideo(card)
        awaitStream()
        controller.toggleCompanion()
        controller.openQrLogin()
        val order = mutableListOf<String>()
        val layers = controller.backLayers.dispatcher
        layers.addCallback { order += "menu"; remove() }
        layers.addCallback { order += "guide"; remove() }
        layers.addCallback(enabled = false) { fail("inactive layer") }
        host.back()
        assertEquals(listOf("guide"), order)
        host.back()
        assertEquals(listOf("guide", "menu"), order)
        assertTrue(controller.state.value.qrLogin.visible)
        host.back()
        assertFalse(controller.state.value.qrLogin.visible)
        assertTrue(ui.companionOpen)
        host.back()
        assertFalse(ui.companionOpen)
        assertTrue(ui.isOpen)
        host.back()
        assertFalse(ui.isOpen)
        assertTrue(controller.state.value.settingsOpen)
        host.back()
        assertFalse(controller.state.value.settingsOpen)
        assertEquals(42L, controller.state.value.upSpaceMid)
        host.back()
        assertNull(controller.state.value.upSpaceMid)
        assertEquals(0, host.exits)
        host.back()
        assertEquals(1, host.exits)
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test fun enablingRegisteredCallbackImmediatelyEnablesHostAndOneBackDismissesOverlay() {
        createController()
        val host = host()
        var overlayOpen = true
        val overlay = controller.backLayers.dispatcher.addCallback(enabled = false) {
            overlayOpen = false
            isEnabled = false
        }
        assertFalse(host.onBackPressedDispatcher.hasEnabledCallbacks())
        overlay.isEnabled = true
        assertTrue(host.onBackPressedDispatcher.hasEnabledCallbacks())
        assertTrue(overlayOpen)
        host.back()
        assertFalse(overlayOpen)
        assertEquals(0, host.exits)
        assertFalse(host.onBackPressedDispatcher.hasEnabledCallbacks())
        host.back()
        assertEquals(1, host.exits)
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test fun cinemaStagePanelSharesBackStackAndPlaybackClockWithWindows() {
        createController()
        val host = host()
        controller.openSettings()
        var dismissals = 0
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { window ->
            val view = ComposeView(window.get())
            window.get().setContentView(view)
            view.setContent {
                CinemaStagePanel(controller) {
                    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
                    assertSame(controller.backLayers.dispatcher, owner.onBackPressedDispatcher)
                    assertSame(controller.playbackPositionMs, LocalPlaybackPositionMs.current)
                    BackHandler { dismissals++ }
                }
            }
            clock.idleFor(Duration.ofMillis(100))
            host.back()
            assertEquals(1, dismissals)
            assertTrue(controller.state.value.settingsOpen)
            view.disposeComposition()
            host.back()
            assertEquals(1, dismissals)
            assertFalse(controller.state.value.settingsOpen)
            assertEquals(0, host.exits)
        }
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test fun twoWindowsShareHostBackOrderForPlayerOverlayClearConfirmationAndFilter() {
        start()
        val host = host()
        var filter by mutableStateOf("clip")
        var clearConfirmation by mutableStateOf(true)
        var playerOverlay by mutableStateOf(true)
        var appliedOverlay: Boolean? = null
        val frames = BroadcastFrameClock()
        var frameTime = 0L

        fun ComponentActivity.windowView(): ComposeView {
            val recomposer = Recomposer(lifecycleScope.coroutineContext + frames)
            lifecycleScope.launch(frames) { recomposer.runRecomposeAndApplyChanges() }
            return ComposeView(this).also {
                it.setParentCompositionContext(recomposer)
                setContentView(it)
            }
        }

        // Idling the looper alone doesn't apply BackHandler's enabled flag in these windows.
        fun advanceFrame() {
            Snapshot.sendApplyNotifications()
            clock.idleFor(Duration.ofMillis(16))
            frameTime += 16_000_000L
            frames.sendFrame(frameTime)
            clock.idle()
        }

        fun backAndAssert(overlay: Boolean, confirmation: Boolean, query: String) {
            host.back()
            advanceFrame()
            assertEquals(overlay, playerOverlay)
            assertEquals("overlay state applied by Compose", overlay, appliedOverlay)
            assertEquals(confirmation, clearConfirmation)
            assertEquals(query, filter)
            assertTrue(ui.isOpen)
            assertTrue(ui.isPlaying)
            assertEquals(0, host.exits)
        }

        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { mainWindow ->
            val mainView = mainWindow.get().windowView()
            mainView.setContent {
                controller.WindowLocals {
                    BackHandler(enabled = filter.isNotEmpty()) { filter = "" }
                    BackHandler(enabled = clearConfirmation) { clearConfirmation = false }
                }
            }
            advanceFrame()
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { playerWindow ->
                val playerView = playerWindow.get().windowView()
                playerView.setContent {
                    CinemaStagePanel(controller) {
                        val enabled = playerOverlay
                        BackHandler(enabled = enabled) { playerOverlay = false }
                        SideEffect { appliedOverlay = enabled }
                    }
                }
                advanceFrame()

                backAndAssert(overlay = false, confirmation = true, query = "clip")
                backAndAssert(overlay = false, confirmation = false, query = "clip")
                backAndAssert(overlay = false, confirmation = false, query = "")

                // Dispose with enabled handlers so a leaked registration would consume Back.
                filter = "clip"
                clearConfirmation = true
                playerOverlay = true
                advanceFrame()
                assertEquals(true, appliedOverlay)
                playerView.disposeComposition()
                mainView.disposeComposition()
                host.back()
                assertFalse(ui.isOpen)
                assertEquals(0, host.exits)
                host.back()
                assertEquals(1, host.exits)
            }
        }
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test fun separateWindowBackHandlerAloneEnablesHostAndIsRemovedOnDisposal() {
        createController()
        val host = host()
        var dismissed = false
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { window ->
            val view = ComposeView(window.get())
            window.get().setContentView(view)
            view.setContent {
                controller.WindowLocals {
                    BackHandler { dismissed = true }
                }
            }
            clock.idleFor(Duration.ofMillis(100))
            host.back()
            assertTrue(dismissed)
            assertEquals(0, host.exits)
            view.disposeComposition()
            host.back()
            assertEquals(1, host.exits)
        }
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
    }
}
