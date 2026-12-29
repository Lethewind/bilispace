package dev.lethewind.bilispace

import android.content.Context
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The expanded flat player has no second window, so it must make room for the login dialog itself. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], qualifiers = "zh-rCN-w1360dp-h820dp-land-xhdpi",
    shadows = [OfflineCall::class],
    // The extra package gives this class its own sandbox. Compose's frame dispatcher is static and stays
    // bound to the first Activity's looper, so a second Activity test in one sandbox never draws.
    instrumentedPackages = ["okhttp3.internal.connection", "dev.lethewind.bilispace.isolated"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V101CompatLoginTest {
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    /** Loading crosses background threads, so a loaded machine needs more than one settle. */
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            assertTrue(what, System.nanoTime() < deadline)
            Thread.sleep(10)
            settle()
        }
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    @Test fun expandedPlayerShowsTheLoginDialogAndReturnsToFullscreen() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val built = Robolectric.buildActivity(Compat3dActivity::class.java)
        built.get().getPreferences(Context.MODE_PRIVATE).edit().putBoolean("expanded", true).commit()
        built.setup().use { lifecycle ->
            val activity = lifecycle.get()
            val controller = (activity.application as Compat3dApp).controller
            val decor = activity.window.decorView as ViewGroup
            fun nodes() = decor.descendants.filterIsInstance<RootForTest>().onEach { it.measureAndLayoutForTest() }.first()
                .semanticsOwner.unmergedRootSemanticsNode.walk()
            fun has(label: String) = nodes().any {
                !it.boundsInRoot.isEmpty && (it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
            }
            fun loginShown() = nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "登录哔哩哔哩" }

            settle()
            lifecycle.windowFocusChanged(true)
            settle()
            await("The offline feed loads") { controller.state.value.recommendItems.isNotEmpty() }
            val card = controller.state.value.recommendItems.first()
            controller.openVideo(card)
            await("The expanded player fills the window") { has("更多功能") && !has("推荐") }
            val media = controller.media

            controller.openQrLogin()
            settle()
            assertTrue(controller.state.value.qrLogin.visible)
            await("A login request must be visible", ::loginShown)
            assertTrue("Fullscreen player stays mounted behind the login modal", has("更多功能"))
            assertFalse("Browse page is not recreated while logging in from fullscreen", has("推荐"))

            controller.dismissQrLogin()
            await("Back to the fullscreen player") { !loginShown() && has("更多功能") && !has("推荐") }
            assertSame("Playback survives the round trip", media, controller.media)
            controller.closePlayer()
            settle()
        }
    }
}
