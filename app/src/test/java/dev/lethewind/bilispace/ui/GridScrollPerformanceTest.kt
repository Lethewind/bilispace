package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.graphics.asImageBitmap
import dev.lethewind.bilispace.model.VideoCard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GridScrollPerformanceTest : VisualWindowTest() {
    private val grid = LazyGridState()

    private fun cards(count: Int, cover: (Int) -> String = { "" }) = List(count) {
        VideoCard("BVscroll$it", title = "滚动视频 $it", coverUrl = cover(it), authorName = "UP$it",
            playCount = 1, danmakuCount = 7_654, durationSec = 90)
    }

    private fun show(items: List<VideoCard>, columns: Int = 4, verify: () -> Unit) = window({
        BiliSpatialTheme {
            VideoGrid(items, columns, loadingMore = false, showProgress = false, gridState = grid,
                watchLaterItems = emptyList(), actions = data, onOpenUploader = { _, _ -> }, onLoadMore = {})
        }
    }, verify)

    @Test fun startingAndStoppingAScrollRecomposesNothing() = show(cards(60)) {
        settle()
        val before = recompositions
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        try {
            repeat(5) {
                val drag = scope.launch { grid.scroll(MutatePriority.UserInput) { awaitCancellation() } }
                settle(64)
                assertTrue(grid.isScrollInProgress)
                drag.cancel()
                settle(64)
                assertFalse(grid.isScrollInProgress)
            }
        } finally {
            scope.cancel()
        }
        println("scroll start/stop x5 composition changes=${recompositions - before}")
        assertEquals("Scroll state leaked into composition", before, recompositions)
    }

    private fun assertStatRowMatchesTileWidth() = show(cards(12)) {
        val tile = nodes.first { it.describes("打开视频") }.boundsInRoot
        val density = view.resources.displayMetrics.density
        val fits = tile.width / density - 24f >= 188f
        assertEquals("tile=${tile.width / density}dp", fits, texts(formatBiliCount(7_654)).isNotEmpty())
        assertTrue(texts(formatBiliCount(1)).isNotEmpty())
    }

    @Test fun wideTilesShowTheDanmakuCount() = assertStatRowMatchesTileWidth()

    @Test @Config(qualifiers = "zh-rCN-w430dp-h800dp-port-mdpi")
    fun narrowTilesDropTheDanmakuCount() = assertStatRowMatchesTileWidth()

    @Test fun flingPastBlockedCoversDecodesOnlyWhatIsStillOnScreen() {
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        BiliImageCache.coverDecoder = {
            decodes.incrementAndGet()
            check(release.await(20, TimeUnit.SECONDS))
            Bitmap.createBitmap(16, 10, Bitmap.Config.RGB_565).asImageBitmap()
        }
        try {
            show(cards(240) { "https://example.invalid/fling-$it.jpg" }) {
                val scope = CoroutineScope(Dispatchers.Main.immediate)
                repeat(40) {
                    scope.launch { grid.scrollBy(600f) }
                    settle(32)
                }
                scope.cancel()
                val passed = grid.firstVisibleItemIndex
                assertTrue("Fling covered $passed cards", passed > 60)
                // Each lane keeps the one decode it had already started.
                assertTrue(decodes.get() <= BiliImageCache.COVER_DECODE_CONCURRENCY)
                release.countDown()
                repeat(20) { Thread.sleep(10); settle(32) }
                // Visible rows, plus rows the lazy grid keeps ready around them.
                val live = grid.layoutInfo.visibleItemsInfo.size + grid.layoutInfo.maxSpan * 3
                println("fling passed=$passed decodes=${decodes.get()} live=$live")
                assertTrue("decodes=${decodes.get()} live=$live",
                    decodes.get() <= BiliImageCache.COVER_DECODE_CONCURRENCY + live)
            }
        } finally {
            release.countDown()
            BiliImageCache.resetCoverDecoder()
        }
    }

    @Test fun abandonedCoverIsNeverDecodedButASharedOneSurvives() = runBlocking {
        val full = CountDownLatch(BiliImageCache.COVER_DECODE_CONCURRENCY)
        val release = CountDownLatch(1)
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.RGB_565).asImageBitmap()
        val busy = List(BiliImageCache.COVER_DECODE_CONCURRENCY) { i ->
            launch(Dispatchers.IO) {
                BiliImageCache.loadDecoded("busy-$i", false) { full.countDown(); release.await(10, TimeUnit.SECONDS); image }
            }
        }
        val abandoned = AtomicInteger()
        val shared = AtomicInteger()
        try {
            assertTrue(full.await(5, TimeUnit.SECONDS))
            fun wait(key: String, count: AtomicInteger) = launch(start = CoroutineStart.UNDISPATCHED) {
                BiliImageCache.loadDecoded(key, false) { count.incrementAndGet(); image }
            }
            val gone = List(30) { wait("gone-$it", abandoned) }
            val first = wait("shared", shared)
            val second = wait("shared", shared)
            (gone + first).forEach { it.cancel(); it.join() }
            release.countDown()
            second.join()
            busy.forEach { it.join() }
        } finally {
            release.countDown()
        }
        assertEquals(0, abandoned.get())
        assertEquals(1, shared.get())
        assertNotNull(BiliImageCache.peek("shared"))
        // Scrolling back starts over instead of joining the dropped request.
        assertNotNull(BiliImageCache.loadDecoded("gone-0", false) { image })
    }
}
