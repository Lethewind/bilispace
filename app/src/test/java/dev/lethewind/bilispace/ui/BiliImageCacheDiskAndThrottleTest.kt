package dev.lethewind.bilispace.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.sun.net.httpserver.HttpServer
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.trimImageCache
import dev.lethewind.bilispace.toUiV2Extra
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BiliImageCacheDiskAndThrottleTest {
    private val cache = BiliImageCache
    private val tempDirs = mutableListOf<File>()
    private val servers = mutableListOf<HttpServer>()

    @Before
    fun setUp() {
        cache.resetCoverDecoder()
        cache.clear()
        cache.resetDiskCacheForTest()
    }

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.stop(0) } }
        servers.clear()
        cache.resetCoverDecoder()
        cache.clear()
        cache.resetDiskCacheForTest()
        tempDirs.forEach { dir ->
            runCatching {
                dir.setWritable(true)
                dir.deleteRecursively()
            }
        }
        tempDirs.clear()
    }

    private fun newTempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile().also { tempDirs += it }

    private fun encodeTestPng(width: Int = 64, height: Int = 40, color: Int = Color.MAGENTA): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun startImageServer(
        pngBytes: ByteArray,
        hitCounter: AtomicInteger,
        onBeforeResponse: (() -> Unit)? = null,
    ): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/img") { exchange ->
            hitCounter.incrementAndGet()
            onBeforeResponse?.invoke()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.responseHeaders.add("Cache-Control", "public, max-age=3600")
            runCatching {
                exchange.sendResponseHeaders(200, pngBytes.size.toLong())
                exchange.responseBody.use { it.write(pngBytes) }
            }
        }
        server.start()
        servers += server
        return "http://127.0.0.1:${server.address.port}/img"
    }

    @Test fun opaqueCoversDecodeAtMost800PixelsIn565AndTransparentImagesKeepAlpha() = runBlocking {
        val source = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.MAGENTA)
        val jpeg = ByteArrayOutputStream()
        assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 90, jpeg))
        source.recycle()
        val cover = cache.load(startImageServer(jpeg.toByteArray(), AtomicInteger()))!!.asAndroidBitmap()
        assertEquals(800, cover.width)
        assertEquals(500, cover.height)
        assertEquals(Bitmap.Config.RGB_565, cover.config)
        val png = encodeTestPng(color = Color.TRANSPARENT)
        val transparent = cache.load(startImageServer(png, AtomicInteger()))!!.asAndroidBitmap()
        assertTrue(transparent.hasAlpha())
        assertEquals(0, Color.alpha(transparent.getPixel(0, 0)))
    }

    @Test
    fun twentyFourConcurrentCoverDecodesCapActiveConcurrencyAtSixAndDoNotBlockSheets() = runBlocking {
        val sixStarted = CountDownLatch(BiliImageCache.COVER_DECODE_CONCURRENCY)
        val releaseCovers = CountDownLatch(1)
        val activeCovers = AtomicInteger(0)
        val peakCovers = AtomicInteger(0)
        val totalDecodes = AtomicInteger(0)
        val coverBitmap = Bitmap.createBitmap(32, 20, Bitmap.Config.ARGB_8888).asImageBitmap()
        val sheetBitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.RGB_565).asImageBitmap()

        val coverJobs = (0 until 24).map { idx ->
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.loadDecoded("cover-$idx", sheet = false) {
                    totalDecodes.incrementAndGet()
                    val current = activeCovers.incrementAndGet()
                    peakCovers.accumulateAndGet(current, ::maxOf)
                    sixStarted.countDown()
                    check(releaseCovers.await(10, TimeUnit.SECONDS))
                    activeCovers.decrementAndGet()
                    coverBitmap
                }
            }
        }

        try {
            assertTrue("Expected 6 cover decodes to start concurrently", sixStarted.await(5, TimeUnit.SECONDS))
            // Give remaining 18 queued coroutines a brief window to prove semaphore strictly enforces <= 6.
            Thread.sleep(50)
            assertTrue(
                "Active cover decode concurrency must stay <= 6 (actual=${activeCovers.get()}, peak=${peakCovers.get()})",
                activeCovers.get() <= BiliImageCache.COVER_DECODE_CONCURRENCY &&
                    peakCovers.get() <= BiliImageCache.COVER_DECODE_CONCURRENCY,
            )

            // While all 6 cover permits are occupied, 2 sprite sheet decodes must proceed immediately.
            val sheetJobs = (0 until 2).map { idx ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    cache.loadDecoded("sheet-isolated-$idx", sheet = true) { sheetBitmap }
                }
            }
            sheetJobs.awaitAll().forEach { assertSame(sheetBitmap, it) }
        } finally {
            releaseCovers.countDown()
        }

        coverJobs.awaitAll().forEach { assertSame(coverBitmap, it) }
        assertEquals(24, totalDecodes.get())
        assertEquals(BiliImageCache.COVER_DECODE_CONCURRENCY, peakCovers.get())
    }

    @Test
    fun diskCachePersistsServesAfterMemoryEvictionAndEvictsToZeroOnClear() = runBlocking {
        val dir = File(newTempDir("bilispace-disk-cache"), BiliImageCache.DISK_CACHE_DIR_NAME)
        assertTrue(cache.initDiskCache(dir))
        // Idempotent re-init on the same directory succeeds without error.
        assertTrue(cache.initDiskCache(dir))
        assertEquals(0L, cache.diskCacheBytes())
        assertEquals(0L, cache.totalCacheBytes())

        val hits = AtomicInteger(0)
        val url = startImageServer(encodeTestPng(), hits) + "/cover_1.png"

        val first = cache.load(url)
        assertNotNull("Initial HTTP image load must succeed", first)
        assertEquals(1, hits.get())
        assertTrue("Memory LRU should contain decoded cover", cache.memoryBytes() > 0L)
        assertTrue("Disk HTTP cache should hold cached response", cache.diskCacheBytes() > 0L)
        assertEquals(cache.memoryBytes() + cache.diskCacheBytes(), cache.totalCacheBytes())

        // Evict memory LRU only and re-request: must serve from OkHttp disk cache with 0 extra network hits.
        cache.clearMemoryOnlyForTest()
        assertNull(cache.peek(url))
        assertEquals(0L, cache.memoryBytes())
        assertTrue(cache.diskCacheBytes() > 0L)

        val fromDisk = cache.load(url)
        assertNotNull("Second load after memory eviction must hit disk cache", fromDisk)
        assertEquals("Disk cache hit must not trigger an upstream HTTP request", 1, hits.get())
        assertTrue(cache.memoryBytes() > 0L)

        // clear() synchronously empties both memory LRU and disk HTTP cache.
        cache.clear()
        assertEquals(0L, cache.memoryBytes())
        assertEquals(0L, cache.diskCacheBytes())
        assertEquals(0L, cache.totalCacheBytes())

        // Next load misses disk cache and fetches from upstream again (cache remains active after clear).
        val afterClear = cache.load(url)
        assertNotNull(afterClear)
        assertEquals(2, hits.get())
        assertTrue(cache.diskCacheBytes() > 0L)
    }

    @Test
    fun clearDuringInFlightHttpFetchPreventsDirtyWritebackToMemoryAndDisk() = runBlocking {
        val dir = File(newTempDir("bilispace-race-cache"), BiliImageCache.DISK_CACHE_DIR_NAME)
        assertTrue(cache.initDiskCache(dir))

        val requestArrived = CountDownLatch(1)
        val allowServerResponse = CountDownLatch(1)
        val hits = AtomicInteger(0)
        val slowUrl = startImageServer(encodeTestPng(), hits) {
            requestArrived.countDown()
            allowServerResponse.await(5, TimeUnit.SECONDS)
        } + "/slow_cover.png"

        val inFlightJob = async(start = CoroutineStart.UNDISPATCHED) {
            cache.load(slowUrl)
        }
        try {
            assertTrue("Expected in-flight HTTP request to reach local server", requestArrived.await(5, TimeUnit.SECONDS))
            cache.clear()
            assertEquals(0L, cache.memoryBytes())
            assertEquals(0L, cache.diskCacheBytes())
            assertEquals(0L, cache.totalCacheBytes())
        } finally {
            allowServerResponse.countDown()
        }

        val result = inFlightJob.await()
        assertNull("Cleared in-flight load must settle to null without killing active caller coroutine", result)
        assertFalse("Active caller coroutine must stay alive instead of dying on cancellation", inFlightJob.isCancelled)
        // Allow server handler thread to wind down and confirm neither memory nor disk was dirtied.
        Thread.sleep(60)
        assertNull("Cancelled in-flight load must not populate memory cache", cache.peek(slowUrl))
        assertEquals("Cancelled in-flight load must leave memory at 0", 0L, cache.memoryBytes())
        assertEquals("Cancelled in-flight load must leave disk cache at 0", 0L, cache.diskCacheBytes())
        assertEquals(0L, cache.totalCacheBytes())
    }

    @Test
    fun trimMemoryUiHiddenClearsMemoryOnlyAndPreservesDiskCache() = runBlocking {
        val dir = File(newTempDir("bilispace-trim-cache"), BiliImageCache.DISK_CACHE_DIR_NAME)
        assertTrue(cache.initDiskCache(dir))

        val hits = AtomicInteger(0)
        val url = startImageServer(encodeTestPng(80, 50, Color.GREEN), hits) + "/bg_trim.png"
        assertNotNull(cache.load(url))
        val diskBeforeTrim = cache.diskCacheBytes()
        assertTrue(cache.memoryBytes() > 0L)
        assertTrue(diskBeforeTrim > 0L)

        // Going to background triggers TRIM_MEMORY_UI_HIDDEN (20); disk cache must survive intact.
        trimImageCache(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("Background trim must free memory LRU", 0L, cache.memoryBytes())
        assertEquals("Background trim must preserve persisted disk cache", diskBeforeTrim, cache.diskCacheBytes())

        // Returning to foreground must serve from disk without upstream network hit.
        assertNotNull(cache.load(url))
        assertEquals("Disk cache must serve after background trim with zero extra network hits", 1, hits.get())
    }

    @Test
    fun slowNetworkDownloadsDoNotStarveFastCoverDecode() = runBlocking {
        val slowEntered = CountDownLatch(BiliImageCache.COVER_DECODE_CONCURRENCY)
        val releaseSlow = CountDownLatch(1)
        val slowHits = AtomicInteger(0)
        val fastHits = AtomicInteger(0)
        // Use two local ports (3 requests each = 6 total) so OkHttp's per-host limit (5) never queues the 6th slow call.
        val slowBaseA = startImageServer(encodeTestPng(32, 20, Color.RED), slowHits) {
            slowEntered.countDown()
            releaseSlow.await(5, TimeUnit.SECONDS)
        }
        val slowBaseB = startImageServer(encodeTestPng(32, 20, Color.RED), slowHits) {
            slowEntered.countDown()
            releaseSlow.await(5, TimeUnit.SECONDS)
        }
        val fastUrl = startImageServer(encodeTestPng(32, 20, Color.BLUE), fastHits) + "/fast_visible.png"

        val slowJobs = (0 until BiliImageCache.COVER_DECODE_CONCURRENCY).map { idx ->
            val base = if (idx < 3) slowBaseA else slowBaseB
            async(start = CoroutineStart.UNDISPATCHED) { cache.load("$base/slow_$idx.png") }
        }
        try {
            assertTrue("Expected 6 slow downloads to be in flight", slowEntered.await(5, TimeUnit.SECONDS))
            // Because coverPermits only gates BitmapFactory decoding, a fast visible cover completes immediately.
            val fast = cache.load(fastUrl)
            assertNotNull("Fast visible cover must not be starved by 6 stalled network downloads", fast)
            assertEquals(1, fastHits.get())
        } finally {
            releaseSlow.countDown()
        }
        slowJobs.awaitAll()
        Unit
    }

    @Test
    fun unwritableDiskCacheDirectoryDegradesGracefullyToMemoryOnly() = runBlocking {
        val root = newTempDir("bilispace-unwritable")
        val regularFile = File(root, "not_a_directory").apply { writeText("occupied") }
        assertFalse("File path cannot be used as disk cache directory", cache.initDiskCache(regularFile))
        assertEquals(0L, cache.diskCacheBytes())

        val readOnlyDir = File(root, "readonly_dir").apply {
            check(mkdirs())
            setWritable(false)
        }
        if (!readOnlyDir.canWrite()) {
            assertFalse("Read-only directory must degrade gracefully", cache.initDiskCache(readOnlyDir))
            assertEquals(0L, cache.diskCacheBytes())
        }

        val hits = AtomicInteger(0)
        val url = startImageServer(encodeTestPng(), hits) + "/memory_only.png"
        val loaded = cache.load(url)
        assertNotNull("Pure-memory fallback must still decode and cache covers", loaded)
        assertEquals(1, hits.get())
        assertEquals(0L, cache.diskCacheBytes())
        assertTrue(cache.memoryBytes() > 0L)
        assertEquals(cache.memoryBytes(), cache.totalCacheBytes())
    }

    @Test
    fun controllerTracksCombinedDiskAndMemoryCacheAndClearsToZero() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(cache.ensureDiskCache(app))

        val hits = AtomicInteger(0)
        val url = startImageServer(encodeTestPng(96, 60, Color.CYAN), hits) + "/controller_cover.png"
        assertNotNull(cache.load(url))
        val expectedMemory = cache.memoryBytes()
        val expectedDisk = cache.diskCacheBytes()
        val expectedTotal = cache.totalCacheBytes()
        assertTrue(expectedMemory > 0L)
        assertTrue(expectedDisk > 0L)
        assertEquals(expectedMemory + expectedDisk, expectedTotal)

        val stubHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"code":0,"data":{}}""".toResponseBody())
                .build()
        }.build()
        val controller = BiliSpaceController(app, apiFactory = { BiliApiClient(it, stubHttp) })

        controller.openSettings()
        controller.awaitCacheIoForTest()
        assertTrue(controller.state.value.settingsOpen)
        assertEquals(expectedTotal, controller.state.value.imageCacheBytes)
        assertEquals(expectedTotal, controller.state.value.toUiV2Extra().imageCacheBytes)

        // Background trim frees memory only; returning to foreground (onStart) refreshes settings cache size.
        trimImageCache(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        controller.onStart()
        controller.awaitCacheIoForTest()
        assertEquals(expectedDisk, controller.state.value.imageCacheBytes)

        // Evict memory only -> refreshCacheSize still reports the persisted disk cache footprint.
        cache.clearMemoryOnlyForTest()
        val diskOnlyReported = controller.refreshCacheSize()
        assertEquals(expectedDisk, diskOnlyReported)
        assertEquals(expectedDisk, controller.state.value.imageCacheBytes)

        // One-click clear empties memory immediately and evicts disk cache asynchronously to zero.
        controller.clearImageCache()
        assertEquals(0L, controller.state.value.imageCacheBytes)
        controller.awaitCacheIoForTest()
        assertEquals(0L, controller.state.value.imageCacheBytes)
        assertEquals(0L, controller.state.value.toUiV2Extra().imageCacheBytes)
        assertEquals(0L, cache.memoryBytes())
        assertEquals(0L, cache.diskCacheBytes())
        assertEquals(0L, cache.totalCacheBytes())
    }
}
