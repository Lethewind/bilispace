package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.PlayerUiState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Flat windows have no PICO system glow, so hover, press and focus must come from BiliSpace itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InteractionFeedbackTest : VisualWindowTest() {
    private val themes = listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)

    private fun pixels(area: Rect): IntArray {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff566478.toInt())
        view.draw(Canvas(bitmap))
        val w = area.width.toInt()
        val h = area.height.toInt()
        return IntArray(w * h).also {
            bitmap.getPixels(it, 0, w, area.left.toInt(), area.top.toInt(), w, h)
            bitmap.recycle()
        }
    }

    private fun changed(before: IntArray, after: IntArray) = before.indices.count { before[it] != after[it] }

    /** Robolectric windows start in touch mode, where Compose refuses D-pad focus. */
    private object KeyboardMode : InputModeManager {
        override val inputMode = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
    }

    private class SwitchableInputMode(initial: InputMode) : InputModeManager {
        override var inputMode by mutableStateOf(initial)
        override fun requestInputMode(inputMode: InputMode): Boolean {
            this.inputMode = inputMode
            return true
        }
    }

    private fun rawTouch(start: Long, action: Int, point: Offset, settleMs: Long) {
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        try {
            assertTrue("Unhandled touch at $point", view.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
        settle(settleMs)
    }

    private fun awaitIdle(timeoutMs: Long = 5_000L, condition: () -> Boolean = { true }) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        assertTrue("Condition was not met within ${timeoutMs}ms", condition())
        settle()
        while (animating && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        assertFalse("Animation did not settle within ${timeoutMs}ms", animating)
    }

    private fun targets(mode: UiAppearanceMode, keyboard: Boolean = false, verify: () -> Unit) = window({
        val input = if (keyboard) KeyboardMode else LocalInputModeManager.current
        CompositionLocalProvider(LocalInputModeManager provides input) { BiliSpatialTheme(mode) {
            Row(Modifier.fillMaxSize().padding(40.dp)) {
                Box(
                    Modifier.size(160.dp, 80.dp).background(LocalBiliPalette.current.controlFill)
                        .semantics { contentDescription = "自绘控件" }.biliClickable {},
                )
                Box(Modifier.padding(start = 60.dp)) {
                    BiliIconButton(R.drawable.ic_bili_play, "系统按钮", onClick = {})
                }
            }
        } }
    }, verify)

    @Test fun customAndPicoTargetsAnswerHoverAndPressInBothThemes() {
        for (mode in themes) targets(mode) {
            for (label in listOf("自绘控件", "系统按钮")) {
                val area = icon(label).boundsInRoot
                val rest = pixels(area)
                hover(MotionEvent.ACTION_HOVER_ENTER, area.center)
                val hovered = pixels(area)
                assertTrue("$mode $label hover", changed(rest, hovered) > 100)
                // PICO buttons can tint themselves yet miss the rim. The top edge must differ from the fill.
                val width = area.width.toInt()
                val edge = hovered[width + width / 2]
                val fill = hovered[width * 12 + width / 2]
                assertNotEquals("$mode $label rim", fill, edge)
                hover(MotionEvent.ACTION_HOVER_EXIT, Offset(4f, 4f))
                assertArrayEquals("$mode $label leaves no hover behind", rest, pixels(area))

                // A bare pinch never hovers first. It still needs a visible answer.
                val start = SystemClock.uptimeMillis()
                touch(start, MotionEvent.ACTION_DOWN, area.center)
                settle(160)
                val pressed = pixels(area)
                assertTrue("$mode $label press", changed(rest, pressed) > 100)
                touch(start, MotionEvent.ACTION_UP, area.center)
                settle()
                assertArrayEquals("$mode $label releases", rest, pixels(area))
            }
        }
    }

    @Test fun directionalFocusDrawsARing() {
        for (mode in themes) targets(mode, keyboard = true) {
            val area = icon("自绘控件").boundsInRoot
            val rest = pixels(area)
            val node = icon("自绘控件")
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!())
            settle()
            assertTrue(icon("自绘控件").config[SemanticsProperties.Focused])
            assertTrue("$mode focus ring", changed(rest, pixels(area)) > 200)
        }
    }

    @Test fun rayClickWithoutFocusPreservesLaterDirectionalFocusRing() {
        for (mode in themes) {
            val input = SwitchableInputMode(InputMode.Touch)
            window({
                CompositionLocalProvider(LocalInputModeManager provides input) {
                    BiliSpatialTheme(mode) {
                        Box(Modifier.fillMaxSize().padding(40.dp)) {
                            Box(
                                Modifier.size(160.dp, 80.dp).background(LocalBiliPalette.current.controlFill)
                                    .semantics { contentDescription = "自绘控件" }.biliClickable {},
                            )
                        }
                    }
                }
            }) {
                val area = icon("自绘控件").boundsInRoot
                val rest = pixels(area)
                hover(MotionEvent.ACTION_HOVER_ENTER, area.center)
                tap(area.center)
                hover(MotionEvent.ACTION_HOVER_EXIT, Offset(4f, 4f))
                assertNotEquals(true, icon("自绘控件").config.getOrNull(SemanticsProperties.Focused))
                input.inputMode = InputMode.Keyboard
                settle(32)
                assertTrue(icon("自绘控件").config[SemanticsActions.RequestFocus].action!!())
                settle()
                assertTrue(icon("自绘控件").config[SemanticsProperties.Focused])
                assertTrue("$mode focus ring after unfocused ray click", changed(rest, pixels(area)) > 200)
            }
        }
    }

    @Test fun rapidDoublePinchCancelsPreviousReleaseAnimation() {
        for (mode in themes) targets(mode) {
            val area = icon("自绘控件").boundsInRoot
            val rest = pixels(area)

            // Reference full-depth press pixels.
            val refStart = SystemClock.uptimeMillis()
            touch(refStart, MotionEvent.ACTION_DOWN, area.center)
            settle(160)
            val fullPress = pixels(area)
            assertTrue("$mode reference press", changed(rest, fullPress) > 100)
            touch(refStart, MotionEvent.ACTION_UP, area.center)
            settle()
            assertArrayEquals("$mode reference release", rest, pixels(area))

            // Quick release + re-press within PressMs (~70ms): the pending release job must be cancelled.
            val first = SystemClock.uptimeMillis()
            rawTouch(first, MotionEvent.ACTION_DOWN, area.center, settleMs = 16)
            rawTouch(first, MotionEvent.ACTION_UP, area.center, settleMs = 16)
            val second = SystemClock.uptimeMillis()
            rawTouch(second, MotionEvent.ACTION_DOWN, area.center, settleMs = 320)
            val held = pixels(area)
            assertArrayEquals("$mode second pinch must stay pressed", fullPress, held)

            rawTouch(second, MotionEvent.ACTION_UP, area.center, settleMs = 400)
            assertArrayEquals("$mode second pinch releases cleanly", rest, pixels(area))
        }
    }

    @Test fun hoveringACardNeverRecomposesTheGrid() = browse {
        settle(1_000)
        // Title area: outside the cover's own watch-later tooltip.
        val title = text(data.cards.first().title).boundsInRoot
        val rest = pixels(title)
        val before = recompositions
        hover(MotionEvent.ACTION_HOVER_ENTER, title.center)
        assertTrue("Card must visibly lift", changed(rest, pixels(title)) > 100)
        hover(MotionEvent.ACTION_HOVER_EXIT, Offset(1f, 1f))
        assertEquals("Hover animation leaked into composition", before, recompositions)
        assertArrayEquals(rest, pixels(title))
    }

    @Test fun scrollingShowsTheFirstDecodedFrameWithoutFadingOrReplayingOnStop() {
        val url = "https://example.invalid/scrolling.jpg"
        val cover = Bitmap.createBitmap(64, 40, Bitmap.Config.RGB_565)
        cover.eraseColor(android.graphics.Color.RED)
        var scrolling by mutableStateOf(true)
        val release = java.util.concurrent.CountDownLatch(1)
        BiliImageCache.coverDecoder = {
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            cover.asImageBitmap()
        }
        try {
            window({
                BiliSpatialTheme {
                    Box(Modifier.fillMaxSize()) {
                        BiliCoverImage(url, Modifier.size(160.dp, 100.dp), "滚动封面", scrolling = { scrolling })
                    }
                }
            }) {
                assertTrue(animating)
                release.countDown()
                val deadline = System.nanoTime() + 5_000_000_000L
                while (nodes.none { it.describes("滚动封面") } && System.nanoTime() < deadline) {
                    Thread.sleep(5)
                    settle(16)
                }
                val area = icon("滚动封面").boundsInRoot
                val frame = pixels(area)
                assertEquals(android.graphics.Color.RED, frame[frame.size / 2])
                scrolling = false
                settle(64)
                assertArrayEquals(frame, pixels(area))
                assertFalse(animating)
            }
        } finally {
            release.countDown()
            BiliImageCache.resetCoverDecoder()
        }
    }

    @Test fun shimmerSharesOneClockAcrossTilesAndStopsAfterTheLastSubscriber() {
        var count by mutableStateOf(3)
        val clocks = mutableListOf<State<Float>>()
        window({
            BiliSpatialTheme {
                repeat(count) {
                    val shimmer = rememberBiliShimmer()
                    SideEffect { clocks += shimmer.progress }
                    Box(Modifier.size(100.dp).biliShimmer(shimmer))
                }
            }
        }) {
            assertTrue(clocks.size >= 3)
            assertTrue(clocks.all { it === clocks.first() })
            val first = clocks.first().value
            count = 1
            settle(160)
            assertNotEquals(first, clocks.first().value)
            count = 0
            settle()
            assertFalse(animating)
        }
    }

    @Test fun skeletonAndRefreshSpinWithoutRecomposing() {
        data.browse = data.browse.copy(recommendItems = emptyList(), recommendLoading = true)
        browse {
            settle(500)
            val area = Rect(0f, 0f, view.width.toFloat(), view.height.toFloat())
            val first = pixels(area)
            val before = recompositions
            settle(480)
            assertTrue("Skeleton must keep moving", changed(first, pixels(area)) > 1_000)
            assertEquals("Loading animation leaked into composition", before, recompositions)
        }
    }

    @Test fun deadCoverShowsAPlaceholderAndStopsAnimating() {
        val dead = data.cards.first().copy(coverUrl = "not a url")
        val blank = data.cards[1].copy(coverUrl = "")
        data.browse = data.browse.copy(recommendItems = listOf(dead, blank))
        browse {
            // The decoder answers from an IO thread.
            val deadline = System.nanoTime() + 5_000_000_000L
            while (animating && System.nanoTime() < deadline) {
                Thread.sleep(10)
                settle(32)
            }
            icon(dead.title)
            icon(blank.title)
            assertFalse("A failed cover must not shimmer forever", animating)
        }
    }

    @Test fun failedCoverRetriesOnRefreshButtonClick() {
        val allow = AtomicBoolean(false)
        val attempts = AtomicInteger(0)
        val card = data.cards.first().copy(coverUrl = "https://example.invalid/retry-refresh.jpg")
        data.browse = data.browse.copy(recommendItems = listOf(card))
        val coverBitmap = Bitmap.createBitmap(64, 40, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF22CC88.toInt())
        }.asImageBitmap()
        BiliImageCache.coverDecoder = { url ->
            if (url.startsWith("https://example.invalid/retry-refresh.jpg")) {
                attempts.incrementAndGet()
                if (allow.get()) coverBitmap else null
            } else null
        }
        try {
            browse {
                awaitIdle { attempts.get() == 1 }
                val coverArea = icon(card.title).boundsInRoot
                val placeholder = pixels(coverArea)
                assertEquals(1, attempts.get())

                allow.set(true)
                tap(icon("刷新").boundsInRoot.center)
                val normalized = BiliImageCache.normalizeUrl(card.coverUrl)
                awaitIdle { attempts.get() >= 2 && BiliImageCache.peek(normalized) != null }
                val loaded = pixels(coverArea)
                assertTrue("Cover must render decoded bitmap after refresh", changed(placeholder, loaded) > 100)
                assertNotNull(BiliImageCache.peek(normalized))
            }
        } finally {
            BiliImageCache.resetCoverDecoder()
        }
    }

    @Test fun failedCoverRetriesAutomaticallyOnNetworkRecovery() {
        val allow = AtomicBoolean(false)
        val attempts = AtomicInteger(0)
        val url = "https://example.invalid/retry-network.jpg"
        val coverBitmap = Bitmap.createBitmap(64, 40, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFEE4499.toInt())
        }.asImageBitmap()
        BiliImageCache.coverDecoder = { requested ->
            if (requested == url) {
                attempts.incrementAndGet()
                if (allow.get()) coverBitmap else null
            } else null
        }
        try {
            window({
                BiliSpatialTheme(UiAppearanceMode.DARK) {
                    Box(Modifier.fillMaxSize().padding(40.dp)) {
                        BiliCoverImage(
                            url = url,
                            modifier = Modifier.size(160.dp, 100.dp),
                            contentDescription = "网络恢复封面",
                            aspectRatio = null,
                        )
                    }
                }
            }) {
                awaitIdle { attempts.get() == 1 }
                val coverArea = icon("网络恢复封面").boundsInRoot
                val placeholder = pixels(coverArea)

                val cm = view.context.applicationContext.getSystemService(ConnectivityManager::class.java)
                val callbacks = shadowOf(cm).networkCallbacks.toList()
                assertTrue("Network observer must be registered", callbacks.isNotEmpty())
                val active = checkNotNull(cm.activeNetwork)

                // Initial/redundant onAvailable for the already-active network must not loop dead covers.
                callbacks.forEach { it.onAvailable(active) }
                settle(128)
                assertEquals(1, attempts.get())
                assertFalse("Dead cover must stay idle without real recovery", animating)

                // Dropping and regaining network triggers automatic retry and renders the decoded cover.
                allow.set(true)
                callbacks.forEach {
                    it.onLost(active)
                    it.onAvailable(active)
                }
                awaitIdle { attempts.get() >= 2 && BiliImageCache.peek(url) != null }
                val loaded = pixels(coverArea)
                assertTrue("Cover must render decoded bitmap after network recovery", changed(placeholder, loaded) > 100)
                assertNotNull(BiliImageCache.peek(url))
            }
        } finally {
            BiliImageCache.resetCoverDecoder()
        }
    }

    /** Every composition of the page asks its list whether it is empty. */
    private class CountingList<T>(private val items: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size: Int get() { reads++; return items.size }
        override fun get(index: Int): T = items[index]
    }

    @Test fun playbackTicksSkipTheBrowseTree() {
        val items = CountingList(data.cards)
        val live = PlayerUiState(isOpen = true, isPlaying = true, durationMs = 600_000)
        data.browse = data.browse.copy(recommendItems = items, player = live)
        browse {
            settle(500)
            val before = items.reads
            assertTrue(before > 0)
            repeat(10) { second ->
                val cue = "第 $second 句字幕"
                data.browse = data.browse.copy(
                    player = live.copy(positionMs = second * 1_000L, bufferedMs = second * 3_000L, subtitleText = cue),
                )
                data.extra = data.extra.copy(player = data.extra.player.copy(subtitleText = cue))
                settle(64)
            }
            assertEquals("Browse page recomposed during playback", before, items.reads)
            data.browse = data.browse.copy(errorBanner = "网络不可用")
            settle()
            text("网络不可用")
            assertTrue("Real browse changes must still get through", items.reads > before)
        }
    }
}
