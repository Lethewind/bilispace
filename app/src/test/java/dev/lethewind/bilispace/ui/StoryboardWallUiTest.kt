package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.SubtitleCue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoryboardWallUiTest : VisualWindowTest() {
    private val jumps = mutableListOf<Long>()
    private var cueRequests = 0
    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun jumpToTimestamp(positionMs: Long) { jumps += positionMs }
        override fun requestSubtitleCues() { cueRequests++ }
    }
    private val cues = listOf(
        SubtitleCue(12_000, 14_000, "先看看云海"),
        SubtitleCue(203_000, 206_000, "这张票的价格是八十元"),
        SubtitleCue(431_000, 433_000, "山脊上的风很大"),
    )

    private fun player(content: () -> Unit) {
        data.player = data.player.copy(chapters = chapters, subtitleCues = cues)
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = { Box(it) },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
        }, content)
    }

    private fun all(predicate: (SemanticsNode) -> Boolean) =
        (view.getChildAt(0) as androidx.compose.ui.node.RootForTest).semanticsOwner.rootSemanticsNode.walk()
            .filter(predicate)

    private fun described(prefix: String) = all { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(prefix) } == true
    }

    private val wallOpen get() = described("摊开看画面墙").any { it.config.contains(SemanticsProperties.ContentDescription) }
    private fun cards() = described("画面 ")
    private fun lit() = cards().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }

    private fun click(node: SemanticsNode) {
        assertTrue(node.config[SemanticsActions.OnClick].action!!())
        settle()
    }

    private fun key(code: Int) {
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        settle()
    }

    private fun awaitSearchSettled() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (texts("搜索中…").isNotEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        settle(64)
    }

    private fun type(text: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(text)))
        settle()
        awaitSearchSettled()
    }

    @Test fun keyGOpensAndClosesTheWall() = player {
        assertFalse(wallOpen)
        key(KeyEvent.KEYCODE_G)
        assertTrue(wallOpen)
        assertEquals(1, cueRequests)
        assertTrue("A wall of frames", cards().size >= 12)
        assertTrue("The transport bar steps aside", described("摊开看（G）").isEmpty())
        capture("storyboard_wall", view.height, view.width)
        key(KeyEvent.KEYCODE_G)
        settle(600)
        assertFalse(wallOpen)
        key(KeyEvent.KEYCODE_G)
        assertTrue(wallOpen)
        key(KeyEvent.KEYCODE_ESCAPE)
        settle(600)
        assertFalse(wallOpen)
    }

    @Test fun askingLightsTheFrameAndJumpsToTheSentence() = player {
        click(described("摊开看（G）").first())
        assertTrue(lit().isEmpty())
        type("他在哪讲了价格")
        assertEquals(1, lit().size)
        assertTrue(lit().single().config[SemanticsProperties.ContentDescription].single().contains("价格是八十元"))
        capture("storyboard_hit", view.height, view.width)
        val whole = cards().size
        click(all { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "只看命中" } == true }.first())
        assertEquals(1, cards().size)
        assertTrue(whole > 1)
        click(lit().single())
        settle(600)
        assertEquals(listOf(203_000L), jumps)
        assertFalse("A jump closes the wall", wallOpen)
        // Reopening continues the same search.
        key(KeyEvent.KEYCODE_G)
        awaitSearchSettled()
        assertEquals(1, lit().size)
    }

    @Test fun pendingQueryCannotJumpToThePreviousHit() = player {
        key(KeyEvent.KEYCODE_G)
        type("价格")
        assertEquals(1, lit().size)
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("另一个主题")))
        settle(32)
        assertTrue(lit().isEmpty())
        click(cards().first())
        assertTrue(jumps.isEmpty())
        assertTrue(wallOpen)
    }

    @Test fun anOrdinaryFrameJumpsToItsOwnTimeAndMayKeepTheWall() = player {
        key(KeyEvent.KEYCODE_G)
        click(all { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "跳转后保留" } == true }.first())
        click(cards()[1])
        assertEquals(1, jumps.size)
        assertTrue(jumps.single() > 0)
        assertTrue(wallOpen)
    }

    @Test fun typingGDoesNotCloseTheWall() = player {
        key(KeyEvent.KEYCODE_G)
        assertTrue(field().config[SemanticsActions.RequestFocus].action!!())
        settle()
        key(KeyEvent.KEYCODE_G)
        assertTrue(wallOpen)
    }

    @Test fun missingThumbnailsAndSubtitlesStillGiveCards() {
        data.player = data.player.copy(chapters = chapters, subtitleCues = emptyList())
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = { Box(it) },
                v2 = data.cinema.copy(videoshot = null, hostMode = UiPlayerHostMode.EMBEDDED))
        }) {
            key(KeyEvent.KEYCODE_G)
            assertTrue(cards().isNotEmpty())
            assertTrue(texts("这个视频没有字幕，只能按章节标题搜").isNotEmpty())
            capture("storyboard_plain", view.height, view.width)
            type("第一缕阳光")
            assertEquals(1, lit().size)
        }
    }

    @Test fun theArcIsSymmetricAndFlatInTheMiddle() {
        assertEquals(ArcTransform(0f, 1f), arcTransform(0, 1))
        val left = arcTransform(0, 5)
        val right = arcTransform(4, 5)
        assertEquals(left.rotationY, -right.rotationY, 0f)
        assertEquals(left.scale, right.scale, 0f)
        assertEquals(0f, arcTransform(2, 5).rotationY, 0f)
        assertTrue(arcTransform(2, 5).scale < left.scale)
    }

    @Test fun keycodeBackClosesWallOnFirstPressEvenFromSearchField() = player {
        key(KeyEvent.KEYCODE_G)
        assertTrue(wallOpen)
        // First KEYCODE_BACK while wall holds focus must close immediately, not merely move focus.
        key(KeyEvent.KEYCODE_BACK)
        settle(600)
        assertFalse("First KEYCODE_BACK must close Storyboard wall", wallOpen)

        // Open again and focus search input -> single KEYCODE_BACK must still close immediately.
        key(KeyEvent.KEYCODE_G)
        assertTrue(wallOpen)
        assertTrue(field().config[SemanticsActions.RequestFocus].action!!())
        settle()
        key(KeyEvent.KEYCODE_BACK)
        settle(600)
        assertFalse("First KEYCODE_BACK from focused search field must close Storyboard wall", wallOpen)
    }

    @Test fun resettingCuesToNullWhileWallIsOpenAutomaticallyReRequestsCues() {
        var requests = 0
        var liveCues by mutableStateOf<List<SubtitleCue>?>(cues)
        var partKey by mutableStateOf("BV1:0")
        val session = StoryboardSession()
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                StoryboardWallPanel(
                    durationMs = 600_000L,
                    chapters = chapters,
                    energy = emptyList(),
                    cues = liveCues,
                    videoshot = null,
                    session = session,
                    onRequestCues = { requests++ },
                    onJump = {},
                    onClose = {},
                    partKey = partKey,
                )
            }
        }) {
            assertEquals(1, requests)
            // Part switch resets subtitleCues to null while subtitles are disabled -> wall must auto re-request.
            partKey = "BV1:1"
            liveCues = null
            settle()
            assertEquals("Wall must re-request subtitle cues when reset to null on part switch", 2, requests)
        }
    }

    @Test fun spriteFailureShowsPlaceholderWithSubtitleSummaryAndRecoversOnRetry() {
        val sheetUrl = "https://i0.hdslb.com/bfs/videoshot/test_retry_sheet.jpg"
        val videoshot = UiVideoshotInfo(
            imageUrls = listOf(sheetUrl),
            imgXLen = 2,
            imgYLen = 2,
            imgXSize = 160,
            imgYSize = 90,
            indexSec = listOf(0, 12, 203, 431),
            durationSec = 600,
        )
        var allowDecode = false
        val validSheet = Bitmap.createBitmap(320, 180, Bitmap.Config.RGB_565).asImageBitmap()
        BiliImageCache.clearMemory()
        BiliImageCache.sheetDecoder = { if (allowDecode) validSheet else null }
        try {
            data.player = data.player.copy(chapters = chapters, subtitleCues = cues)
            window({
                PlayerCinemaWindow(
                    data.player,
                    actions,
                    videoSurface = { Box(it) },
                    v2 = data.cinema.copy(videoshot = videoshot, hostMode = UiPlayerHostMode.EMBEDDED),
                )
            }) {
                key(KeyEvent.KEYCODE_G)
                // Wait for async sprite load attempt to settle into failed state.
                val deadline = System.nanoTime() + 5_000_000_000L
                while (texts("缩略图加载失败").isEmpty() && System.nanoTime() < deadline) {
                    Thread.sleep(10)
                    settle(32)
                }
                assertTrue("Failed sprite must show clear placeholder", texts("缩略图加载失败").isNotEmpty())
                assertTrue("Failed sprite card must keep subtitle summary visible",
                    texts("先看看云海").isNotEmpty() || texts("这张票的价格是八十元").isNotEmpty())
                assertTrue("Retry chip must be offered on sprite failure", texts("重试缩略图").isNotEmpty())

                // Enable decoder and trigger retry -> placeholder disappears.
                allowDecode = true
                tap("重试缩略图")
                val recoverDeadline = System.nanoTime() + 5_000_000_000L
                while (texts("缩略图加载失败").isNotEmpty() && System.nanoTime() < recoverDeadline) {
                    Thread.sleep(10)
                    settle(32)
                }
                assertTrue("Retry must recover failed sprite thumbnails", texts("缩略图加载失败").isEmpty())
            }
        } finally {
            BiliImageCache.resetSheetDecoder()
            BiliImageCache.clearMemory()
        }
    }

    @Test fun searchAndTopicsRunOffMainThreadWithDebounce() {
        val ranOffMain = AtomicBoolean(false)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                if (Looper.myLooper() != Looper.getMainLooper()) ranOffMain.set(true)
                runnable.run()
            }, "storyboard-search-test")
        }
        val previous = storyboardSearchDispatcher
        storyboardSearchDispatcher = executor.asCoroutineDispatcher()
        try {
            player {
                key(KeyEvent.KEYCODE_G)
                // Rapid consecutive edits before debounce expires -> final query resolves off main thread.
                assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("价")))
                settle(32)
                assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("价格")))
                settle()
                awaitSearchSettled()
                assertTrue("Storyboard search/topics must execute off main thread", ranOffMain.get())
                assertEquals(1, lit().size)
            }
        } finally {
            storyboardSearchDispatcher = previous
            executor.shutdownNow()
        }
    }
}
