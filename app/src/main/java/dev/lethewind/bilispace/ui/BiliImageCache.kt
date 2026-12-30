package dev.lethewind.bilispace.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import dev.lethewind.bilispace.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Tracks network connectivity transitions so only real recovery (offline -> online, network switch,
 * or gaining validation) triggers image retries — never the initial callback of an already-online network.
 */
internal class NetworkRecoveryTracker(
    initialConnected: Boolean,
    initialValidated: Boolean = initialConnected,
    initialNetwork: Any? = null,
) {
    private var connected = initialConnected
    private var validated = initialValidated
    private var activeNetwork = initialNetwork

    fun onAvailable(network: Any?): Boolean {
        val recovered = !connected || (network != null && activeNetwork != null && network != activeNetwork)
        connected = true
        if (network != null && network != activeNetwork) {
            validated = false
            activeNetwork = network
        }
        return recovered
    }

    fun onCapabilitiesChanged(network: Any?, hasInternet: Boolean, isValidated: Boolean): Boolean {
        val switched = network != null && activeNetwork != null && network != activeNetwork
        val regainedInternet = !connected && hasInternet
        val becameValidated = !validated && hasInternet && isValidated
        connected = hasInternet
        validated = hasInternet && isValidated
        if (network != null) activeNetwork = network
        return switched || regainedInternet || becameValidated
    }

    fun onLost(network: Any?) {
        if (network == null || activeNetwork == null || activeNetwork == network) {
            connected = false
            validated = false
            activeNetwork = null
        }
    }
}

/**
 * Asynchronous cover / avatar cache for the spatial UI.
 *
 * - OkHttp with `Referer: https://www.bilibili.com/` + desktop UA (hdslb CDN rejects bare requests)
 *   and an optional bounded 64 MiB HTTP disk cache (`bilispace_image_http_cache`).
 * - Server-side resize via Bilibili image suffix (`@{w}w_{h}h_1c.webp`) to save bandwidth.
 * - Power-of-two sampling caps cover and sprite dimensions before decoding.
 * - 48 MiB cover and 32 MiB sprite LRUs (by `allocationByteCount`), separate decode concurrency
 *   caps (6 covers, 2 sprite sheets), and in-flight request de-duplication.
 */
object BiliImageCache {
    const val MAX_DECODE_DIMENSION_PX = 800
    const val MEMORY_BUDGET_BYTES = 48 * 1024 * 1024
    const val DISK_CACHE_BUDGET_BYTES = 64L * 1024L * 1024L
    const val COVER_DECODE_CONCURRENCY = 6
    const val SHEET_DECODE_CONCURRENCY = 2
    internal const val DISK_CACHE_DIR_NAME = "bilispace_image_http_cache"
    private const val REFERER = "https://www.bilibili.com/"
    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36 BiliSpace/0.1"

    @Volatile
    private var baseClientInitialized = false

    private val baseClient: OkHttpClient by lazy {
        baseClientInitialized = true
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    private val diskLock = Any()

    @Volatile
    private var diskCache: Cache? = null

    @Volatile
    private var diskCacheDir: File? = null

    @Volatile
    private var cachedClient: OkHttpClient? = null

    @Volatile
    private var lastKnownDiskBytes: Long = 0L

    private fun httpClient(): OkHttpClient = cachedClient ?: baseClient

    private fun bitmapCache(budget: Int) = object : LruCache<String, ImageBitmap>(budget) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bitmap = value.asAndroidBitmap()
            return bitmap.allocationByteCount.takeIf { it > 0 } ?: bitmap.byteCount
        }
    }

    const val SHEET_MAX_EDGE_PX = 2048
    private const val SHEET_BUDGET_BYTES = 32 * 1024 * 1024
    private val memory = bitmapCache(MEMORY_BUDGET_BYTES)
    private val sheets = bitmapCache(SHEET_BUDGET_BYTES)
    private val coverPermits = Semaphore(COVER_DECODE_CONCURRENCY)
    private val sheetPermits = Semaphore(SHEET_DECODE_CONCURRENCY)

    /** One download and decode with everyone waiting for it. Guarded by [lock]. */
    private class SharedRequest {
        lateinit var job: Deferred<ImageBitmap?>
        var waiters = 0
        var decoding = false
    }

    // Recycled cells can cancel their await without aborting a shared download. When the last one leaves,
    // a decode that has not started yet is dropped; the bytes still reach the disk cache.
    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val generation = AtomicLong()
    private val inFlight = mutableMapOf<String, SharedRequest>()
    private val sheetInFlight = mutableMapOf<String, SharedRequest>()
    private val retrySignal = MutableStateFlow(0L)
    private var networkManager: WeakReference<ConnectivityManager>? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var retryWaiters = 0

    @Volatile
    private var customCoverDecoder: ((String) -> ImageBitmap?)? = null

    @Volatile
    private var customSheetDecoder: ((String) -> ImageBitmap?)? = null

    internal var coverDecoder: (String) -> ImageBitmap?
        get() = customCoverDecoder ?: { fetchAndDecode(it, expectedToken = generation.get()) }
        set(value) {
            customCoverDecoder = value
        }

    internal var sheetDecoder: ((String) -> ImageBitmap?)?
        get() = customSheetDecoder
        set(value) {
            customSheetDecoder = value
        }

    internal fun resetCoverDecoder() {
        customCoverDecoder = null
    }

    internal fun resetSheetDecoder() {
        customSheetDecoder = null
    }

    /**
     * Thread-safe, idempotent initialization of the bounded OkHttp HTTP disk cache.
     * Silently degrades to pure-memory caching when [cacheDir] cannot be created or written.
     */
    fun initDiskCache(cacheDir: File, maxSizeBytes: Long = DISK_CACHE_BUDGET_BYTES): Boolean {
        if (maxSizeBytes <= 0L) return false
        return synchronized(diskLock) {
            val target = runCatching { cacheDir.canonicalFile }.getOrElse { cacheDir.absoluteFile }
            if (diskCache != null && diskCacheDir == target && target.isDirectory) {
                return@synchronized true
            }
            if (!isWritableDirectory(target)) {
                return@synchronized false
            }
            var candidate: Cache? = null
            val initialized = runCatching {
                val created = Cache(target, maxSizeBytes)
                candidate = created
                created.initialize()
                true
            }.getOrDefault(false)
            if (!initialized || candidate == null) {
                runCatching { candidate?.close() }
                return@synchronized false
            }
            val previous = diskCache
            diskCache = candidate
            diskCacheDir = target
            cachedClient = baseClient.newBuilder().cache(candidate).build()
            lastKnownDiskBytes = runCatching { candidate.size().coerceAtLeast(0L) }.getOrDefault(0L)
            if (previous != null && previous !== candidate) {
                runCatching { previous.close() }
            }
            true
        }
    }

    /**
     * Lazily attaches the default HTTP disk cache under `appContext.cacheDir/bilispace_image_http_cache`.
     * Idempotent once attached; safely no-ops if [context] has no writable cache directory.
     */
    fun ensureDiskCache(context: Context): Boolean {
        if (diskCache != null && diskCacheDir?.isDirectory == true) return true
        val appContext = context.applicationContext ?: context
        val baseDir = runCatching { appContext.cacheDir }.getOrNull() ?: return false
        val target = File(baseDir, DISK_CACHE_DIR_NAME)
        return synchronized(diskLock) {
            if (diskCache != null && diskCacheDir?.isDirectory == true) return@synchronized true
            initDiskCache(target, DISK_CACHE_BUDGET_BYTES)
        }
    }

    private fun isWritableDirectory(dir: File): Boolean = runCatching {
        if (dir.exists() && !dir.isDirectory) return false
        if (!dir.exists() && !dir.mkdirs()) return false
        if (!dir.isDirectory || !dir.canWrite()) return false
        val probe = File(dir, ".write_probe_${System.nanoTime()}")
        if (!probe.createNewFile()) return false
        probe.delete()
        true
    }.getOrDefault(false)

    private fun evictDiskCache() {
        synchronized(diskLock) {
            val cache = diskCache ?: run {
                lastKnownDiskBytes = 0L
                return
            }
            runCatching { cache.evictAll() }.onFailure {
                diskCacheDir?.let(::clearDirectoryContents)
            }
            lastKnownDiskBytes = 0L
        }
    }

    private fun clearDirectoryContents(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            runCatching {
                if (child.isDirectory) child.deleteRecursively() else child.delete()
            }
        }
    }

    internal fun clearMemoryOnlyForTest() {
        synchronized(lock) {
            memory.evictAll()
            sheets.evictAll()
        }
    }

    internal fun resetDiskCacheForTest() {
        synchronized(diskLock) {
            val old = diskCache
            diskCache = null
            diskCacheDir = null
            cachedClient = null
            lastKnownDiskBytes = 0L
            runCatching { old?.close() }
        }
    }

    /** Normalizes protocol-relative / http URLs and appends Bilibili CDN resize suffix when supported. */
    fun normalizeUrl(raw: String, targetWidthPx: Int = 0, targetHeightPx: Int = 0): String {
        var url = raw.trim()
        if (url.isEmpty()) return url
        if (url.startsWith("//")) url = "https:$url"
        if (url.startsWith("http://")) url = "https://" + url.removePrefix("http://")
        val isBiliCdn = url.contains("hdslb.com") || url.contains("biliimg.com")
        // Never append a resize suffix after query/fragment parameters (e.g. signed auth_key URLs).
        if (isBiliCdn && !url.contains('@') && !url.contains('?') && !url.contains('#') && targetWidthPx > 0) {
            val w = bucket(targetWidthPx)
            url += if (targetHeightPx > 0) {
                val h = (targetHeightPx.toLong() * w / targetWidthPx.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                "@${w}w_${h}h_1c.webp"
            } else {
                "@${w}w.webp"
            }
        }
        return url
    }

    private val widths = intArrayOf(64, 128, 240, 360, 480, 640, MAX_DECODE_DIMENSION_PX)

    // Keep the current CDN size across a few pixels of jitter at a bucket midpoint.
    internal fun bucket(px: Int, previous: Int = 0): Int {
        val width = px.coerceIn(widths.first(), widths.last())
        val nearest = widths.minBy { abs(it - width) }
        return if (previous > 0 && abs(previous - width) <= abs(nearest - width) + 16) previous else nearest
    }

    fun peek(url: String): ImageBitmap? = if (url.isBlank()) null else memory.get(url)

    suspend fun load(url: String): ImageBitmap? {
        val custom = customCoverDecoder
        return if (custom != null) {
            loadDecoded(url, sheet = false) { custom(url) }
        } else {
            loadRemote(url, sheet = false, maxEdge = MAX_DECODE_DIMENSION_PX, config = Bitmap.Config.RGB_565)
        }
    }

    /** Nudges settled-but-missing [rememberBiliImage] slots to retry loading without touching cached bitmaps. */
    fun retryFailed() {
        retrySignal.update { it + 1 }
    }

    internal fun retryVersion(): Long = retrySignal.value

    internal fun ensureNetworkObserver(context: Context) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        var stale: Pair<ConnectivityManager, ConnectivityManager.NetworkCallback>? = null
        val registration = synchronized(lock) {
            if (networkManager?.get() === cm && networkCallback != null) return
            val prevManager = networkManager?.get()
            val prevCallback = networkCallback
            if (prevManager != null && prevCallback != null) stale = prevManager to prevCallback
            networkManager = null
            networkCallback = null
            val current = runCatching { cm.activeNetwork }.getOrNull()
            val caps = current?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            val isValidated = current != null && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val tracker = NetworkRecoveryTracker(
                initialConnected = current != null,
                initialValidated = isValidated,
                initialNetwork = current,
            )
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val recovered = synchronized(tracker) { tracker.onAvailable(network) }
                    if (recovered) retryFailed()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val internet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val recovered = synchronized(tracker) {
                        tracker.onCapabilitiesChanged(network, internet, validated)
                    }
                    if (recovered) retryFailed()
                }

                override fun onLost(network: Network) {
                    synchronized(tracker) { tracker.onLost(network) }
                }
            }
            networkManager = WeakReference(cm)
            networkCallback = callback
            callback
        }
        stale?.let { (manager, callback) ->
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
        val registered = runCatching { cm.registerDefaultNetworkCallback(registration) }.isSuccess
        if (!registered) {
            synchronized(lock) {
                if (networkCallback === registration) {
                    networkManager = null
                    networkCallback = null
                }
            }
        }
    }

    internal suspend fun awaitRetry(context: Context, after: Long): Long {
        ensureNetworkObserver(context)
        synchronized(lock) { retryWaiters++ }
        return try {
            retrySignal.first { it > after }
        } finally {
            synchronized(lock) { retryWaiters = (retryWaiters - 1).coerceAtLeast(0) }
        }
    }

    /** Never apply CDN resize suffixes to sprite sheets. Frames use UiVideoshotFrame.scaledTo. */
    fun normalizeSheetUrl(raw: String): String = normalizeUrl(raw)

    fun peekSheet(url: String): ImageBitmap? {
        val key = normalizeSheetUrl(url)
        return if (key.isBlank()) null else sheets.get(key)
    }

    suspend fun loadSheet(url: String): ImageBitmap? {
        val key = normalizeSheetUrl(url)
        val custom = customSheetDecoder
        return if (custom != null) {
            loadDecoded(key, sheet = true) { custom(key) }
        } else {
            loadRemote(key, sheet = true, maxEdge = SHEET_MAX_EDGE_PX, config = Bitmap.Config.RGB_565)
        }
    }

    /**
     * Fetches bytes without occupying decode permits so slow or scrolled-past network downloads
     * cannot starve visible covers, then gates only BitmapFactory decoding behind [coverPermits] / [sheetPermits].
     */
    private suspend fun loadRemote(
        key: String,
        sheet: Boolean,
        maxEdge: Int,
        config: Bitmap.Config,
    ): ImageBitmap? = loadShared(key, sheet, absorbSharedCancel = true) { token, gate ->
        if (token != generation.get()) return@loadShared null
        val bytes = fetchBytes(key, expectedToken = token) ?: return@loadShared null
        if (token != generation.get()) return@loadShared null
        gate { if (token != generation.get()) null else decodeBytes(bytes, maxEdge, config) }
    }

    internal suspend fun loadDecoded(key: String, sheet: Boolean, decode: () -> ImageBitmap?): ImageBitmap? =
        loadShared(key, sheet, absorbSharedCancel = false) { token, gate ->
            gate { if (token != generation.get()) null else decode() }
        }

    private suspend fun loadShared(
        key: String,
        sheet: Boolean,
        absorbSharedCancel: Boolean,
        produce: suspend (token: Long, gate: suspend (() -> ImageBitmap?) -> ImageBitmap?) -> ImageBitmap?,
    ): ImageBitmap? {
        if (key.isBlank()) return null
        val cache = if (sheet) sheets else memory
        val pending = if (sheet) sheetInFlight else inFlight
        val request = synchronized(lock) {
            cache.get(key)?.let { return it }
            val shared = pending[key] ?: run {
                val entry = SharedRequest()
                val token = generation.get()
                val permits = if (sheet) sheetPermits else coverPermits
                val job = loaderScope.async(start = CoroutineStart.LAZY) {
                    val image = try {
                        produce(token) { decode ->
                            permits.withPermit {
                                synchronized(lock) {
                                    // An uncontended permit does not check for cancellation by itself.
                                    this@async.ensureActive()
                                    entry.decoding = true
                                }
                                decode()
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    // Blocking decoders may finish after cancellation. Compare and publish atomically with clear.
                    synchronized(lock) {
                        if (token == generation.get() && image != null) cache.put(key, image)
                    }
                    image
                }
                entry.job = job
                pending[key] = entry
                job.invokeOnCompletion {
                    synchronized(lock) { pending.remove(key, entry) }
                }
                entry
            }
            shared.waiters++
            shared
        }
        return try {
            request.job.await()
        } catch (cancelled: CancellationException) {
            // Distinguish cache-clear cancellation of the shared job from caller-scope cancellation:
            // keep active UI slots alive so they settle cleanly and can recover on retry.
            if (absorbSharedCancel && currentCoroutineContext().isActive) null else throw cancelled
        } finally {
            val abandoned = synchronized(lock) {
                (--request.waiters == 0 && !request.decoding && !request.job.isCompleted)
                    .also { if (it) pending.remove(key, request) }
            }
            if (abandoned) request.job.cancel()
        }
    }

    /** Clears decoded memory LRUs and cancels older in-flight work without touching the HTTP disk cache. */
    fun clearMemory() {
        clearMemoryInternal()
    }

    /** Clears both memory LRUs and the persisted OkHttp HTTP disk cache synchronously. */
    fun clear() {
        clearMemoryInternal()
        evictDiskCache()
    }

    internal fun evictDiskCacheOnly() {
        evictDiskCache()
    }

    private fun clearMemoryInternal(): Long {
        var stale: Pair<ConnectivityManager, ConnectivityManager.NetworkCallback>? = null
        val newToken: Long
        val cancelled = synchronized(lock) {
            newToken = generation.incrementAndGet()
            val requests = inFlight.values + sheetInFlight.values
            inFlight.clear()
            sheetInFlight.clear()
            memory.evictAll()
            sheets.evictAll()
            if (retryWaiters == 0) {
                val prevManager = networkManager?.get()
                val prevCallback = networkCallback
                if (prevManager != null && prevCallback != null) stale = prevManager to prevCallback
                networkManager = null
                networkCallback = null
            }
            requests
        }
        stale?.let { (manager, callback) ->
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
        cancelled.forEach { it.job.cancel() }
        cancelCallsOlderThan(newToken)
        return newToken
    }

    private class GenerationTag(val token: Long)

    /** Cancels only OkHttp calls tagged with an older generation so newer requests are never aborted. */
    private fun cancelCallsOlderThan(newToken: Long) {
        if (!baseClientInitialized) return
        runCatching {
            val dispatcher = baseClient.dispatcher
            for (call in dispatcher.queuedCalls()) {
                val callToken = call.request().tag(GenerationTag::class.java)?.token
                if (callToken == null || callToken < newToken) call.cancel()
            }
            for (call in dispatcher.runningCalls()) {
                val callToken = call.request().tag(GenerationTag::class.java)?.token
                if (callToken == null || callToken < newToken) call.cancel()
            }
        }
    }

    /** Actual decoded allocations retained by both LRUs. */
    fun memoryBytes(): Long = memory.size().toLong() + sheets.size().toLong()

    /** Current bytes retained in the OkHttp HTTP disk cache (0 when uninitialized or cleared). */
    fun diskCacheBytes(): Long = synchronized(diskLock) {
        val cache = diskCache ?: run {
            lastKnownDiskBytes = 0L
            return 0L
        }
        runCatching { cache.size().coerceAtLeast(0L) }.getOrDefault(0L).also { lastKnownDiskBytes = it }
    }

    /** Combined memory LRU + HTTP disk cache footprint. */
    fun totalCacheBytes(): Long = memoryBytes() + diskCacheBytes()

    /** Lock-free UI fallback snapshot combining current memory LRU + last observed disk cache size. */
    fun cachedTotalBytesSnapshot(): Long = memoryBytes() + lastKnownDiskBytes

    private fun fetchBytes(url: String, expectedToken: Long): ByteArray? {
        if (generation.get() != expectedToken) return null
        val request = Request.Builder()
            .url(url)
            .tag(GenerationTag::class.java, GenerationTag(expectedToken))
            .header("Referer", REFERER)
            .header("User-Agent", USER_AGENT)
            .build()
        val call = httpClient().newCall(request)
        if (generation.get() != expectedToken) {
            call.cancel()
            return null
        }
        val bytes = call.execute().use { response ->
            if (!response.isSuccessful) return null
            if (generation.get() != expectedToken) return null
            response.body?.bytes() ?: return null
        }
        return if (bytes.isEmpty() || generation.get() != expectedToken) null else bytes
    }

    private fun decodeBytes(
        bytes: ByteArray,
        maxEdge: Int,
        config: Bitmap.Config,
    ): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
            inPreferredConfig = config
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        if (bitmap.width > maxEdge || bitmap.height > maxEdge) {
            bitmap.recycle()
            return null
        }
        return bitmap.asImageBitmap()
    }

    private fun fetchAndDecode(
        url: String,
        expectedToken: Long = generation.get(),
        maxEdge: Int = MAX_DECODE_DIMENSION_PX,
        config: Bitmap.Config = Bitmap.Config.RGB_565,
    ): ImageBitmap? {
        val bytes = fetchBytes(url, expectedToken) ?: return null
        if (generation.get() != expectedToken) return null
        return decodeBytes(bytes, maxEdge, config)
    }

    /** Power-of-two sampling so the decoded image never exceeds [maxDimension] on either axis. */
    fun computeSampleSize(width: Int, height: Int, maxDimension: Int = MAX_DECODE_DIMENSION_PX): Int {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return 1
        var sample = 1
        val edge = maxOf(width, height)
        while (edge > maxDimension.toLong() * sample && sample < (1 shl 30)) {
            sample *= 2
        }
        return sample
    }
}

/** [settled] separates "still loading" from "there is nothing to show", so a dead cover stops shimmering. */
private data class RemoteImage(val bitmap: ImageBitmap?, val settled: Boolean)

@Composable
private fun rememberBiliImage(url: String, targetWidthPx: Int, targetHeightPx: Int): RemoteImage {
    val resolved = BiliImageCache.normalizeUrl(url, targetWidthPx, targetHeightPx)
    fun cached() = BiliImageCache.peek(resolved).let { RemoteImage(it, settled = it != null || resolved.isBlank()) }
    val context = LocalContext.current
    val image by produceState(initialValue = cached(), resolved) {
        // Reset immediately on URL change so a recycled cell never flashes the previous cover.
        value = cached()
        if (value.settled) return@produceState
        withContext(Dispatchers.IO) { BiliImageCache.ensureDiskCache(context) }
        BiliImageCache.ensureNetworkObserver(context)
        var attempt = BiliImageCache.retryVersion()
        while (true) {
            val loaded = BiliImageCache.load(resolved)
            if (loaded != null) {
                value = RemoteImage(loaded, settled = true)
                return@produceState
            }
            value = RemoteImage(null, settled = true)
            attempt = BiliImageCache.awaitRetry(context, after = attempt)
            val hit = BiliImageCache.peek(resolved)
            if (hit != null) {
                value = RemoteImage(hit, settled = true)
                return@produceState
            }
            value = RemoteImage(null, settled = false)
        }
    }
    return image
}

/**
 * 16:10 video cover: shimmer while loading, a 220 ms fade-in once decoded, a quiet placeholder when it fails.
 * Pass `aspectRatio = null` to fill the incoming constraints instead.
 * [scrolling] is only sampled when a cover arrives: it then appears at once, without a fade.
 * A caller that knows its [width] saves the subcomposition that would measure it.
 */
@Composable
fun BiliCoverImage(
    url: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    aspectRatio: Float? = 16f / 10f,
    scrolling: () -> Boolean = NotScrolling,
    width: Dp = Dp.Unspecified,
) {
    val sized = if (aspectRatio != null) modifier.fillMaxWidth().aspectRatio(aspectRatio) else modifier
    if (width.isSpecified) {
        val maxWidth = with(LocalDensity.current) { width.roundToPx() }
        Box(sized) { CoverContent(url, maxWidth, aspectRatio ?: (16f / 10f), contentDescription, scrolling) }
    } else BoxWithConstraints(sized) {
        val ratio = aspectRatio ?: if (constraints.hasBoundedHeight && constraints.maxHeight > 0) {
            constraints.maxWidth.toFloat() / constraints.maxHeight
        } else 16f / 10f
        CoverContent(url, constraints.maxWidth, ratio, contentDescription, scrolling)
    }
}

private val NotScrolling = { false }

@Composable
private fun CoverContent(url: String, maxWidthPx: Int, ratio: Float, contentDescription: String?, scrolling: () -> Boolean) {
    var previous by remember(url) { mutableIntStateOf(BiliImageCache.bucket(maxWidthPx)) }
    val widthPx = BiliImageCache.bucket(maxWidthPx, previous)
    if (widthPx != previous) SideEffect { previous = widthPx }
    val image = rememberBiliImage(url, widthPx, (widthPx / ratio).toInt().coerceAtLeast(1))
    val loaded = image.bitmap != null
    val waited = remember { booleanArrayOf(false) }
    if (!loaded) waited[0] = true
    // Decided once per arrival, so neither a scroll start nor a stop recomposes or replays anything.
    val fade = remember(loaded) {
        if (loaded && waited[0] && !Snapshot.withoutReadObservation(scrolling)) Animatable(0f) else null
    }
    if (fade != null) LaunchedEffect(fade) { fade.animateTo(1f, tween(BiliMotion.CoverFadeMs)) }
    if (image.bitmap == null) {
        if (image.settled) CoverPlaceholder(contentDescription)
        else Box(Modifier.fillMaxSize().biliShimmer(rememberBiliShimmer()))
    } else {
        val layer = if (fade != null) Modifier.graphicsLayer { alpha = fade.value } else Modifier
        Image(
            bitmap = image.bitmap,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize().then(layer),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun CoverPlaceholder(contentDescription: String?) {
    val palette = LocalBiliPalette.current
    Box(
        Modifier.fillMaxSize().background(palette.insetSurface).background(palette.controlFill),
        contentAlignment = Alignment.Center,
    ) {
        BiliIcon(
            R.drawable.ic_bili_spark_tv, tint = palette.tertiaryInk.copy(alpha = .5f), size = 32.dp,
            contentDescription = contentDescription,
        )
    }
}

/** Circular avatar with deterministic gradient + first-character fallback. */
@Composable
fun BiliAvatarImage(
    url: String,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val density = LocalDensity.current
    val px = with(density) { size.toPx() }.toInt().coerceIn(48, 360)
    val image = rememberBiliImage(url, px, px).bitmap
    val initial = name.trim().firstOrNull()?.toString() ?: "B"
    val hue = abs(name.hashCode() % 2)
    val gradient = if (hue == 0) {
        Brush.linearGradient(BiliGradients.AvatarPink)
    } else {
        Brush.linearGradient(BiliGradients.AvatarBlue)
    }
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(gradient),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                text = initial,
                color = Color.White,
                style = BiliType.subtitle().copy(fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold),
            )
        }
    }
}
