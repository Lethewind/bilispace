package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.ConnectivityManager
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BiliImageCacheTest {
    private val cache = BiliImageCache

    @After fun clear() = cache.clear()

    @Test fun countsAllocatedBytesForReusedCoverAndArgbSheet() = runBlocking {
        val cover = Bitmap.createBitmap(128, 128, Bitmap.Config.RGB_565)
        cover.reconfigure(64, 64, Bitmap.Config.RGB_565)
        assertTrue(cover.allocationByteCount > cover.byteCount)
        val sheet = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        cache.loadDecoded("cover", false) { cover.asImageBitmap() }
        cache.loadDecoded("sheet", true) { sheet.asImageBitmap() }
        assertEquals(cover.allocationByteCount.toLong() + sheet.allocationByteCount, cache.memoryBytes())
        cache.clear()
        assertEquals(0L, cache.memoryBytes())
    }

    @Test fun coverBucketResistsLayoutJitterButResizesForAnotherColumnWidth() {
        val url = "https://i0.hdslb.com/bfs/archive/cover.jpg"
        assertEquals("$url@800w_500h_1c.webp", cache.normalizeUrl(url, 1280, 800))
        assertEquals(640, cache.bucket(719))
        assertEquals(640, cache.bucket(721, previous = 640))
        assertEquals(800, cache.bucket(719, previous = 800))
        assertEquals(800, cache.bucket(740, previous = 640))
        assertEquals(480, cache.bucket(490, previous = 800))
    }

    @Test fun samplingHandlesOddEdgesAndBothOrientations() {
        val limit = BiliImageCache.SHEET_MAX_EDGE_PX
        assertEquals(1, cache.computeSampleSize(limit, limit, limit))
        assertEquals(2, cache.computeSampleSize(1, limit + 1, limit))
        assertEquals(4, cache.computeSampleSize(limit * 2 + 1, 1, limit))
        assertEquals(4, cache.computeSampleSize(4800, 2700, limit))
    }

    @Test fun clearCancelsBothQueuesAndLateDecodesCannotOverwriteNewEntries() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val old = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).asImageBitmap()
        val fresh = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImageBitmap()
        val types = listOf(false, true)
        val requests = types.map { sheet ->
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.loadDecoded("same", sheet) {
                    started.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    old
                }
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            cache.clear()
            types.forEach { sheet ->
                assertSame(fresh, cache.loadDecoded("same", sheet) { fresh })
            }
        } finally {
            release.countDown()
        }
        requests.forEach {
            it.join()
            assertTrue(it.isCancelled)
        }
        assertSame(fresh, cache.peek("same"))
        assertSame(fresh, cache.peekSheet("same"))
    }

    @Test fun fiveSheetsShareTwoPermitsAndDuplicateLoadsCoalesce() = runBlocking {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val decodes = AtomicInteger()
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).asImageBitmap()
        val loads = (0 until 10).map { index ->
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.loadDecoded("sheet-${index % 5}", true) {
                    decodes.incrementAndGet()
                    peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    started.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    active.decrementAndGet()
                    image
                }
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
        loads.awaitAll().forEach { assertSame(image, it) }
        assertEquals(5, decodes.get())
        assertEquals(2, peak.get())
    }

    @Test fun networkRecoveryTrackerTriggersOnlyOnGenuineRecovery() {
        val online = NetworkRecoveryTracker(initialConnected = true, initialValidated = true, initialNetwork = "net1")
        assertFalse(online.onAvailable("net1"))
        assertFalse(online.onCapabilitiesChanged("net1", hasInternet = true, isValidated = true))

        online.onLost("net1")
        assertTrue(online.onAvailable("net1"))
        assertFalse(online.onAvailable("net1"))

        assertTrue(online.onAvailable("net2"))
        assertTrue(online.onCapabilitiesChanged("net2", hasInternet = true, isValidated = true))
        assertFalse(online.onCapabilitiesChanged("net2", hasInternet = true, isValidated = true))

        assertFalse(online.onCapabilitiesChanged("net2", hasInternet = true, isValidated = false))
        assertTrue(online.onCapabilitiesChanged("net2", hasInternet = true, isValidated = true))

        val offline = NetworkRecoveryTracker(initialConnected = false, initialValidated = false, initialNetwork = null)
        assertTrue(offline.onAvailable("net3"))
        assertFalse(offline.onAvailable("net3"))
    }

    @Test fun retryFailedAdvancesVersionWithoutEvictingCachedCovers() = runBlocking {
        val cover = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).asImageBitmap()
        cache.loadDecoded("cover", false) { cover }
        val before = cache.retryVersion()
        cache.retryFailed()
        assertEquals(before + 1, cache.retryVersion())
        assertSame(cover, cache.peek("cover"))
    }

    @Test fun clearUnregistersIdleNetworkObserver() {
        val app = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cache.ensureNetworkObserver(app)
        assertTrue(shadowOf(cm).networkCallbacks.isNotEmpty())
        cache.clear()
        assertTrue(shadowOf(cm).networkCallbacks.isEmpty())
    }
}
