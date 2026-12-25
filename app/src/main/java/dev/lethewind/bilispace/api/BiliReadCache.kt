package dev.lethewind.bilispace.api

import android.os.SystemClock
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.UpSpaceProfile
import dev.lethewind.bilispace.model.VideoDetail
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun defaultReadCacheClockMs(): Long = try {
    SystemClock.elapsedRealtime()
} catch (_: RuntimeException) {
    System.nanoTime() / 1_000_000L
}

/**
 * Lightweight, thread-safe, bounded-LRU short-TTL memory cache for high-frequency read-only
 * Bilibili endpoints. Supports single-flight coalescing for concurrent misses on the same key,
 * forceRefresh bypass, global account invalidation, and targeted write invalidation without
 * allowing stale in-flight fetches to repopulate invalidated entries.
 */
class BiliReadCache(
    private val clockMs: () -> Long = ::defaultReadCacheClockMs,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    companion object {
        const val HOT_KEYWORDS_TTL_MS = 120_000L
        const val UP_PROFILE_TTL_MS = 90_000L
        const val VIDEO_DETAIL_TTL_MS = 60_000L
        const val FAVORITE_FOLDERS_TTL_MS = 60_000L
        const val DEFAULT_MAX_ENTRIES = 128
    }

    internal sealed interface Key {
        data object HotKeywords : Key
        data class UpProfile(val mid: Long) : Key
        data class VideoDetailKey(val bvid: String) : Key
        data class FavoriteFolders(val mid: Long) : Key
    }

    private data class Entry(
        val value: Any,
        val expiresAtMs: Long,
        val seq: Long,
    )

    private class KeyLock {
        val mutex = Mutex()
        var waiters = 0
    }

    private val lock = Any()
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private val keyLocks = HashMap<Key, KeyLock>()
    private var seqCounter = 0L
    private var inFlightCount = 0
    private var globalInvalidatedSeq = 0L
    private var favoriteFoldersInvalidatedSeq = 0L
    private val keyInvalidatedSeq = HashMap<Key, Long>()
    private val aidInvalidatedSeq = HashMap<Long, Long>()

    suspend fun getHotKeywords(
        forceRefresh: Boolean = false,
        fetcher: suspend () -> List<String>,
    ): List<String> = getOrFetch(
        key = Key.HotKeywords,
        ttlMs = HOT_KEYWORDS_TTL_MS,
        forceRefresh = forceRefresh,
        shouldCache = { it.isNotEmpty() },
        fetcher = fetcher,
    )

    suspend fun getUpProfile(
        mid: Long,
        forceRefresh: Boolean = false,
        fetcher: suspend () -> UpSpaceProfile?,
    ): UpSpaceProfile? = getOrFetch(
        key = Key.UpProfile(mid),
        ttlMs = UP_PROFILE_TTL_MS,
        forceRefresh = forceRefresh,
        shouldCache = { it != null },
        fetcher = fetcher,
    )

    suspend fun getVideoDetail(
        bvid: String,
        forceRefresh: Boolean = false,
        fetcher: suspend () -> VideoDetail,
    ): VideoDetail = getOrFetch(
        key = Key.VideoDetailKey(bvid),
        ttlMs = VIDEO_DETAIL_TTL_MS,
        forceRefresh = forceRefresh,
        shouldCache = { it.bvid.isNotBlank() },
        fetcher = fetcher,
    )

    suspend fun getFavoriteFolders(
        mid: Long,
        forceRefresh: Boolean = false,
        fetcher: suspend () -> List<FavoriteFolder>,
    ): List<FavoriteFolder> = getOrFetch(
        key = Key.FavoriteFolders(mid),
        ttlMs = FAVORITE_FOLDERS_TTL_MS,
        forceRefresh = forceRefresh,
        shouldCache = { it.isNotEmpty() },
        fetcher = fetcher,
    )

    internal suspend fun <T> getOrFetch(
        key: Key,
        ttlMs: Long,
        forceRefresh: Boolean = false,
        shouldCache: (T) -> Boolean = { it != null },
        fetcher: suspend () -> T,
    ): T {
        if (!forceRefresh) {
            getIfFresh<T>(key)?.let { return it }
            val keyLock = acquireKeyLock(key)
            try {
                return keyLock.mutex.withLock {
                    getIfFresh<T>(key)?.let { return@withLock it }
                    fetchAndStore(key, ttlMs, shouldCache, fetcher)
                }
            } finally {
                releaseKeyLock(key, keyLock)
            }
        }
        return fetchAndStore(key, ttlMs, shouldCache, fetcher)
    }

    private suspend fun <T> fetchAndStore(
        key: Key,
        ttlMs: Long,
        shouldCache: (T) -> Boolean,
        fetcher: suspend () -> T,
    ): T {
        val startSeq = synchronized(lock) {
            inFlightCount++
            ++seqCounter
        }
        try {
            val result = fetcher()
            if (result != null && ttlMs > 0L && shouldCache(result)) {
                storeIfFresh(key, result, ttlMs, startSeq)
            }
            return result
        } finally {
            synchronized(lock) {
                inFlightCount--
                if (inFlightCount == 0) {
                    keyInvalidatedSeq.clear()
                    aidInvalidatedSeq.clear()
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getIfFresh(key: Key): T? = synchronized(lock) {
        val entry = entries[key] ?: return null
        val now = clockMs()
        if (now >= entry.expiresAtMs) {
            entries.remove(key)
            return null
        }
        entry.value as T
    }

    private fun storeIfFresh(key: Key, value: Any, ttlMs: Long, startSeq: Long) {
        synchronized(lock) {
            if (startSeq <= globalInvalidatedSeq) return
            if (key is Key.FavoriteFolders && startSeq <= favoriteFoldersInvalidatedSeq) return
            val keySeq = keyInvalidatedSeq[key]
            if (keySeq != null && startSeq <= keySeq) return
            if (value is VideoDetail && value.aid > 0L) {
                val aidSeq = aidInvalidatedSeq[value.aid]
                if (aidSeq != null && startSeq <= aidSeq) return
            }
            val existing = entries[key]
            if (existing != null && startSeq < existing.seq) return

            val now = clockMs()
            if (entries.size >= maxEntries && key !in entries) {
                pruneExpiredLocked(now)
                while (entries.size >= maxEntries) {
                    val eldest = entries.entries.iterator()
                    if (!eldest.hasNext()) break
                    eldest.next()
                    eldest.remove()
                }
            }
            entries[key] = Entry(value = value, expiresAtMs = now + ttlMs, seq = startSeq)
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            if (now >= iterator.next().value.expiresAtMs) {
                iterator.remove()
            }
        }
    }

    private fun acquireKeyLock(key: Key): KeyLock = synchronized(lock) {
        keyLocks.getOrPut(key) { KeyLock() }.also { it.waiters++ }
    }

    private fun releaseKeyLock(key: Key, keyLock: KeyLock) = synchronized(lock) {
        keyLock.waiters--
        if (keyLock.waiters <= 0 && keyLocks[key] === keyLock) {
            keyLocks.remove(key)
        }
    }

    fun invalidateAll() = synchronized(lock) {
        entries.clear()
        globalInvalidatedSeq = ++seqCounter
        favoriteFoldersInvalidatedSeq = globalInvalidatedSeq
        keyInvalidatedSeq.clear()
        aidInvalidatedSeq.clear()
    }

    fun invalidateHotKeywords() = invalidateKey(Key.HotKeywords)

    fun invalidateUpProfile(mid: Long) = invalidateKey(Key.UpProfile(mid))

    fun invalidateVideoDetail(bvid: String) = invalidateKey(Key.VideoDetailKey(bvid))

    fun invalidateVideoDetailByAid(aid: Long) {
        if (aid <= 0L) return
        synchronized(lock) {
            val seq = ++seqCounter
            if (inFlightCount > 0) aidInvalidatedSeq[aid] = seq
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val (key, entry) = iterator.next()
                val detail = entry.value as? VideoDetail
                if (detail != null && detail.aid == aid) {
                    iterator.remove()
                    if (inFlightCount > 0) keyInvalidatedSeq[key] = seq
                }
            }
        }
    }

    fun invalidateFavoriteFolders(mid: Long) = invalidateKey(Key.FavoriteFolders(mid))

    fun invalidateAllFavoriteFolders() = synchronized(lock) {
        val seq = ++seqCounter
        favoriteFoldersInvalidatedSeq = seq
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next().key
            if (key is Key.FavoriteFolders) {
                iterator.remove()
                if (inFlightCount > 0) keyInvalidatedSeq[key] = seq
            }
        }
    }

    private fun invalidateKey(key: Key) = synchronized(lock) {
        entries.remove(key)
        if (inFlightCount > 0) {
            keyInvalidatedSeq[key] = ++seqCounter
        }
    }

    internal fun size(): Int = synchronized(lock) { entries.size }
}
