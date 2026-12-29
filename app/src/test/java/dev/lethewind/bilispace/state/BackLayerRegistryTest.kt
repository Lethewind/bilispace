package dev.lethewind.bilispace.state

import android.app.Application
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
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
        assertFalse(controller.state.value.qrLogin.visible)
        assertTrue(order.isEmpty())
        host.back()
        assertEquals(listOf("guide"), order)
        host.back()
        assertEquals(listOf("guide", "menu"), order)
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

    @Test fun guestLikeAndFavoriteReturnFromLoginBeforeThePlayerMenu() {
        start()
        val host = host()
        var menuDismissals = 0
        controller.backLayers.dispatcher.addCallback { menuDismissals++ }
        for (action in listOf(controller::toggleLike, controller::toggleFavorite)) {
            action()
            assertTrue(controller.state.value.qrLogin.visible)
            host.back()
            assertFalse(controller.state.value.qrLogin.visible)
            assertEquals(0, menuDismissals)
        }
        host.back()
        assertEquals(1, menuDismissals)
        assertTrue(ui.isOpen)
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

    @Test fun backExitsCinemaStageBeforeClosingCompanionOrPlayer() {
        val events = mutableListOf<String>()
        val backing = kotlinx.coroutines.flow.MutableStateFlow(
            dev.lethewind.bilispace.model.MainBrowseUiState(
                player = dev.lethewind.bilispace.model.PlayerUiState(
                    isOpen = true,
                    companionOpen = true,
                    theaterStageActive = true,
                ),
            ),
        )
        val actions = object : dev.lethewind.bilispace.model.BiliSpaceActions {
            override fun exitCinemaStage() {
                events += "exitCinemaStage"
                backing.value = backing.value.copy(player = backing.value.player.copy(theaterStageActive = false))
            }
            override fun toggleCompanion(tab: dev.lethewind.bilispace.model.CompanionTab?) {
                events += "toggleCompanion"
                backing.value = backing.value.copy(player = backing.value.player.copy(companionOpen = false))
            }
            override fun closePlayer() {
                events += "closePlayer"
                backing.value = backing.value.copy(player = backing.value.player.copy(isOpen = false))
            }
            override fun selectMainTab(tab: dev.lethewind.bilispace.model.MainNavTab) = Unit
            override fun refreshCurrentTab() = Unit
            override fun loadMoreCurrentTab() = Unit
            override fun updateSearchQuery(query: String) = Unit
            override fun submitSearch(query: String) = Unit
            override fun selectLibrarySubTab(tab: dev.lethewind.bilispace.model.LibrarySubTab) = Unit
            override fun selectFavFolder(folderId: Long) = Unit
            override fun openQrLogin() = Unit
            override fun dismissQrLogin() = Unit
            override fun refreshQrCode() = Unit
            override fun logout() = Unit
            override fun openVideo(card: dev.lethewind.bilispace.model.VideoCard) = Unit
            override fun selectPart(index: Int) = Unit
            override fun selectQuality(qn: Int) = Unit
            override fun setPlaybackSpeed(speed: Float) = Unit
            override fun togglePlayPause() = Unit
            override fun seekTo(positionMs: Long) = Unit
            override fun seekRelative(deltaMs: Long) = Unit
            override fun toggleTheaterDimming() = Unit
            override fun updateDanmakuSettings(transform: (dev.lethewind.bilispace.model.DanmakuSettings) -> dev.lethewind.bilispace.model.DanmakuSettings) = Unit
            override fun toggleLike() = Unit
            override fun giveCoin() = Unit
            override fun addToWatchLater() = Unit
            override fun dismissToast(sequence: Long?) = Unit
            override fun dismissErrorBanner() = Unit
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        val registry = BackLayerRegistry(scope, backing, actions)
        val host = Host().also {
            registry.attach(it)
            it.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        try {
            host.back()
            assertEquals(listOf("exitCinemaStage"), events)
            assertTrue("Exiting 3D cinema must keep the player open", backing.value.player.isOpen)
            assertTrue("Exiting 3D cinema must leave companion state intact", backing.value.player.companionOpen)

            host.back()
            assertEquals(listOf("exitCinemaStage", "toggleCompanion"), events)

            host.back()
            assertEquals(listOf("exitCinemaStage", "toggleCompanion", "closePlayer"), events)
        } finally {
            host.lifecycle.currentState = Lifecycle.State.DESTROYED
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test fun scopedAttachRefCountsAndOnBackInvokedDispatcherForwardsToSharedBackStack() {
        createController()
        val host = Host().also { it.lifecycle.currentState = Lifecycle.State.RESUMED }
        val unbindA = controller.backLayers.attachScoped(host)
        val unbindB = controller.backLayers.attachScoped(host)

        val registered = mutableListOf<OnBackInvokedCallback>()
        val fakeInvoked = object : OnBackInvokedDispatcher {
            override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
                registered += callback
            }
            override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
                registered.remove(callback)
            }
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        val detachInvoked = bindOnBackInvokedDispatcher(fakeInvoked, controller.backLayers, scope)
        try {
            // Initially no back layer enabled -> not registered.
            assertTrue(registered.isEmpty())

            // Opening settings enables back layers -> registers OnBackInvokedCallback.
            controller.openSettings()
            assertEquals(1, registered.size)

            // Unbinding first ref keeps host attached while second ref lives.
            unbindA()
            assertTrue(host.onBackPressedDispatcher.hasEnabledCallbacks())

            // Invoking OnBackInvokedCallback forwards into shared BackLayerRegistry and closes settings.
            registered.single().onBackInvoked()
            assertFalse(controller.state.value.settingsOpen)
            assertTrue("Callback unregisters when stack becomes empty", registered.isEmpty())

            // Re-enable and verify unbinding last ref cleanly detaches from host Activity.
            controller.openSettings()
            assertEquals(1, registered.size)
            unbindB()
            assertFalse("Host bridge removed when last scoped binding exits", host.onBackPressedDispatcher.hasEnabledCallbacks())
            detachInvoked()
            assertTrue("OnBackInvokedCallback unregistered cleanly on exit", registered.isEmpty())
        } finally {
            detachInvoked()
            unbindA()
            unbindB()
            host.lifecycle.currentState = Lifecycle.State.DESTROYED
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
