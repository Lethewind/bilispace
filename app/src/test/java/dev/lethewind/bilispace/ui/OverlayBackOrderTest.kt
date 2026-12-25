package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import dev.lethewind.bilispace.state.PlaybackControllerFixture
import dev.lethewind.bilispace.state.WindowLocals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OverlayBackOrderTest : PlaybackControllerFixture() {
    private fun ComponentActivity.installOverlay(visible: MutableState<Boolean>) {
        val view = ComposeView(this)
        setContentView(view)
        view.setContent {
            controller.WindowLocals {
                val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
                assertSame(controller.backLayers.dispatcher, owner.onBackPressedDispatcher)
                rememberOverlayBackHandler({ visible.value }) { visible.value = false }
            }
        }
        clock.idleFor(Duration.ofMillis(100))
    }

    @Test fun backClosesLastRegisteredWindowOverlayThenFirstThenSettings() {
        createController()
        controller.openSettings()
        val guideOpen = mutableStateOf(true)
        val playerMenuOpen = mutableStateOf(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { main ->
            val host = main.get()
            controller.backLayers.attach(host)
            host.installOverlay(guideOpen)
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { player ->
                player.get().installOverlay(playerMenuOpen)
                val dispatcher = host.onBackPressedDispatcher

                dispatcher.onBackPressed()
                assertFalse(playerMenuOpen.value)
                assertTrue(guideOpen.value)
                assertTrue(controller.state.value.settingsOpen)

                // No intervening frame: the dismissed menu must yield Back immediately.
                dispatcher.onBackPressed()
                assertFalse(playerMenuOpen.value)
                assertFalse(guideOpen.value)
                assertTrue(controller.state.value.settingsOpen)

                dispatcher.onBackPressed()
                assertFalse(controller.state.value.settingsOpen)
                assertFalse(dispatcher.hasEnabledCallbacks())
            }
        }
    }
}
