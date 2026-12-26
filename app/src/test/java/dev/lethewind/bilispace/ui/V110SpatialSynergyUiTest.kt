package dev.lethewind.bilispace.ui

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.VideoNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V110SpatialSynergyUiTest : VisualWindowTest() {
    private val cues = listOf(
        SubtitleCue(12_000L, 14_000L, "先看看云海"),
        SubtitleCue(203_000L, 206_000L, "这张票的价格是八十元"),
        SubtitleCue(431_000L, 433_000L, "山脊上的风很大"),
    )

    private fun all(predicate: (SemanticsNode) -> Boolean) =
        (view.getChildAt(0) as androidx.compose.ui.node.RootForTest).semanticsOwner.rootSemanticsNode.walk()
            .filter(predicate)

    private fun described(prefix: String) = all { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(prefix) } == true
    }

    private val wallOpen get() = described("摊开看画面墙").isNotEmpty()
    private fun cards() = described("画面 ")
    private fun lit() = cards().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }

    private fun key(code: Int) {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        settle(300)
    }

    private fun pressBack() {
        (view.context as ComponentActivity).onBackPressedDispatcher.onBackPressed()
        settle(300)
    }

    private fun type(text: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
        settle()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (texts("搜索中…").isNotEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        settle(64)
    }

    private fun click(node: SemanticsNode) {
        assertTrue(node.config[SemanticsActions.OnClick].action!!())
        settle(300)
    }

    @Test
    fun audioModeAndStoryboardWallCoordinateCleanlyWithJumpAndBackOrder() {
        val jumps = mutableListOf<Long>()
        var closedCount = 0
        data.player = data.player.copy(
            isPlaying = true,
            positionMs = 12_000L,
            durationMs = 600_000L,
            chapters = chapters,
            subtitleCues = cues,
            audioOnlyMode = false,
        )
        val actions = object : BiliSpaceActions by data {
            override fun toggleAudioOnlyMode() {
                data.player = data.player.copy(audioOnlyMode = !data.player.audioOnlyMode)
            }
            override fun setAudioOnlyMode(enabled: Boolean) {
                data.player = data.player.copy(audioOnlyMode = enabled)
            }
            override fun jumpToTimestamp(positionMs: Long) {
                jumps += positionMs
                data.player = data.player.copy(positionMs = positionMs)
            }
            override fun closePlayer() {
                closedCount++
                data.player = data.player.copy(isOpen = false)
            }
        }
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = actions,
                videoSurface = { Box(it) },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            // 1. Shortcut 'A' enters ambient audio mode cleanly.
            key(KeyEvent.KEYCODE_A)
            assertTrue(data.player.audioOnlyMode)
            assertFalse(wallOpen)
            text("躺平听播")

            // 2. Shortcut 'G' opens Storyboard wall cleanly in front of ambient audio stage.
            key(KeyEvent.KEYCODE_G)
            assertTrue(wallOpen)
            assertTrue(data.player.audioOnlyMode)

            // 3. Search in Storyboard wall and click hit -> jumps and closes wall, returning to ambient audio.
            type("他在哪讲了价格")
            assertEquals(1, lit().size)
            click(lit().single())
            assertEquals(listOf(203_000L), jumps)
            assertFalse("Clicking a frame closes Storyboard wall", wallOpen)
            assertTrue("Ambient audio mode stays active after storyboard jump", data.player.audioOnlyMode)
            text("这张票的价格是八十元")

            // 4. Open Storyboard wall via the ambient top bar icon, then test Back hierarchy via Gamepad B / system back.
            tap(icon("打开画面墙").boundsInRoot.center)
            settle(300)
            assertTrue(wallOpen)

            // Back #1: closes Storyboard wall (does NOT exit audio mode).
            pressBack()
            assertFalse("First Back closes Storyboard wall", wallOpen)
            assertTrue("First Back keeps ambient audio active", data.player.audioOnlyMode)

            // Verify keys are NOT dead after Back closes the wall: 'G' still opens wall again.
            key(KeyEvent.KEYCODE_G)
            assertTrue("Shortcut G still works after Back closes wall", wallOpen)

            // Gamepad B #1 closes wall, #2 exits ambient audio, #3 closes player.
            key(KeyEvent.KEYCODE_BUTTON_B)
            assertFalse(wallOpen)
            assertTrue(data.player.audioOnlyMode)

            key(KeyEvent.KEYCODE_BUTTON_B)
            assertFalse("Second Back exits ambient audio mode", data.player.audioOnlyMode)
            assertEquals(0, closedCount)

            key(KeyEvent.KEYCODE_BUTTON_B)
            assertEquals("Third Back closes player", 1, closedCount)
        }
    }

    @Test
    fun enteringAudioModeAutoCollapsesStoryboardWallAndMoreMenuWhileTypingAStaysInSearch() {
        data.player = data.player.copy(
            isPlaying = false,
            positionMs = 203_000L,
            durationMs = 600_000L,
            chapters = chapters,
            subtitleCues = cues,
            audioOnlyMode = false,
        )
        val actions = object : BiliSpaceActions by data {
            override fun toggleAudioOnlyMode() {
                data.player = data.player.copy(audioOnlyMode = !data.player.audioOnlyMode)
            }
            override fun setAudioOnlyMode(enabled: Boolean) {
                data.player = data.player.copy(audioOnlyMode = enabled)
            }
            override fun captureSubtitleNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?) {
                val pos = positionMsOverride ?: data.player.positionMs
                val note = VideoNote(
                    id = "note-${data.player.videoNotes.size + 1}",
                    bvid = data.player.detail!!.bvid,
                    positionMs = pos,
                    subtitleExcerpt = subtitleOverride ?: "这张票的价格是八十元",
                    remark = remark,
                    createdAtMs = 1L,
                )
                data.player = data.player.copy(videoNotes = listOf(note) + data.player.videoNotes)
            }
            override fun toggleCompanion(tab: CompanionTab?) {
                val open = if (tab == null) !data.player.companionOpen else !(data.player.companionOpen && data.player.companionTab == tab)
                data.player = data.player.copy(companionOpen = open, companionTab = tab ?: data.player.companionTab)
            }
        }
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = actions,
                videoSurface = { Box(it) },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            // 1. Open More menu -> tap "躺平听播" -> menu collapses & audio mode activates.
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap("躺平听播")
            settle(300)
            assertTrue(data.player.audioOnlyMode)
            assertTrue("More menu must collapse when entering audio mode", texts("画面与工具").isEmpty())

            // Return to video mode.
            key(KeyEvent.KEYCODE_A)
            assertFalse(data.player.audioOnlyMode)

            // 2. Open Storyboard wall, focus search field -> pressing 'A' must NOT trigger audio mode.
            key(KeyEvent.KEYCODE_G)
            assertTrue(wallOpen)
            assertTrue(field().config[SemanticsActions.RequestFocus].action!!())
            settle()
            key(KeyEvent.KEYCODE_A)
            assertFalse("Typing A in Storyboard search box must not toggle audio mode", data.player.audioOnlyMode)
            assertTrue(wallOpen)

            // 3. Reopen wall without focusing search input -> pressing 'A' closes wall and enters audio mode.
            key(KeyEvent.KEYCODE_ESCAPE)
            assertFalse(wallOpen)
            key(KeyEvent.KEYCODE_G)
            assertTrue(wallOpen)
            key(KeyEvent.KEYCODE_A)
            assertFalse("Entering audio mode via A closes Storyboard wall", wallOpen)
            assertTrue("Audio mode is now active", data.player.audioOnlyMode)

            // 4. Coexistence: capture subtitle note in ambient mode & verify in Notes drawer alongside Storyboard search.
            tap("记一句笔记")
            assertEquals(1, data.player.videoNotes.size)
            tap("笔记 (1)")
            settle(300)
            text("这张票的价格是八十元")
        }
    }
}
