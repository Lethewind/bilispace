package dev.lethewind.bilispace

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import dev.lethewind.bilispace.cinema.CinemaControls
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaControlsTest {
    private val clock = BroadcastFrameClock()
    private var time = System.nanoTime()
    private lateinit var view: ComposeView

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        time += 16_000_000
        clock.sendFrame(time)
        // A synthetic frame has no platform draw pass to lay out newly composed children.
        (view.getChildAt(0) as? RootForTest)?.measureAndLayoutForTest()
    }

    private fun render(content: @Composable () -> Unit, verify: () -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            view = ComposeView(host.get())
            val scope = CoroutineScope(Dispatchers.Main.immediate + clock)
            val recomposer = Recomposer(scope.coroutineContext)
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            view.setParentCompositionContext(recomposer)
            host.get().setContentView(view)
            try {
                view.setContent(content)
                frames(12)
                verify()
            } finally {
                view.disposeComposition()
                recomposer.cancel()
                scope.cancel()
                BiliImageCache.clear()
            }
        }
    }

    private fun SemanticsNode.tree(): List<SemanticsNode> = listOf(this) + children.flatMap { it.tree() }

    private fun nodes() = (view.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode.tree()
        .filterNot { it.boundsInRoot.isEmpty }

    private fun labels() = nodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    @Test fun playbackHidesTransportAfterFourSecondsButKeepsCuesAndHonorsPin() {
        val data = VisualFixtures()
        val wake = mutableIntStateOf(0)
        var pinned by mutableStateOf(false)
        val p = data.player.copy(subtitleText = "字幕")
        render({ BiliSpatialTheme { CinemaControls(p, pinned, data, wake) } }) {
            // Presets, 3D modes and rooms wait in the settings tray.
            val expected = listOf("暂停", "退出影院", "收起", "影院设置", "弹幕开")
            assertTrue(labels().toString(), labels().containsAll(expected))
            frames(215)
            assertTrue(labels().contains("退出影院"))
            frames(45)
            assertFalse(labels().contains("退出影院"))
            assertTrue(labels().contains("字幕"))
            wake.intValue++
            frames(6)
            assertTrue(labels().contains("退出影院"))
            pinned = true
            frames(270)
            assertTrue(labels().contains("退出影院"))
        }
    }

    @Test fun uploaderSearchClickDoesNotLeaveSpaceOrSelectSiteSearch() {
        val data = VisualFixtures()
        data.seedImages()
        var closed = false
        val searched = mutableListOf<String>()
        val extra = data.extra.copy(
            uploaderSpace = UiUploaderSpace(42, "UP", videos = data.cards, searchQuery = "列车"),
        )
        render({
            MainBrowseWindow(
                data.browse,
                data,
                v2 = extra,
                v2Callbacks = data.callbacks.copy(
                    onCloseUploaderSpace = { closed = true },
                    onSearchUploaderSpace = { searched += it },
                ),
            )
        }) {
            val button = nodes().first {
                "搜索 TA 的投稿" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            frames(6)
            assertFalse(closed)
            assertEquals(MainNavTab.RECOMMEND, data.browse.activeTab)
            assertEquals(listOf("列车"), searched)
        }
    }
}
