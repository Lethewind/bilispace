package dev.lethewind.bilispace.state

import android.content.Context
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.ui.BiliImageCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes async disk/memory image cache footprint queries and evictions off Main. */
internal class ImageCacheCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainBrowseUiState>,
) {
    private val cacheIoMutex = Mutex()
    private var cacheIoJob: Job? = null
    var dispatcher: CoroutineDispatcher = Dispatchers.IO

    fun openSettings() {
        val immediate = BiliImageCache.memoryBytes()
        state.update {
            it.copy(
                settingsOpen = true,
                imageCacheBytes = if (it.imageCacheBytes >= 0L) it.imageCacheBytes else immediate,
            )
        }
        scheduleRefresh()
    }

    fun refreshCacheSize(): Long {
        BiliImageCache.ensureDiskCache(context)
        val total = BiliImageCache.totalCacheBytes()
        state.update { it.copy(imageCacheBytes = total) }
        return total
    }

    fun scheduleRefresh() {
        val previous = cacheIoJob
        cacheIoJob = scope.launch(dispatcher) {
            previous?.join()
            val total = cacheIoMutex.withLock {
                BiliImageCache.ensureDiskCache(context)
                BiliImageCache.totalCacheBytes()
            }
            state.update { it.copy(imageCacheBytes = total) }
        }
    }

    fun clearImageCache() {
        BiliImageCache.clearMemory()
        state.update { it.copy(imageCacheBytes = 0L) }
        val previous = cacheIoJob
        cacheIoJob = scope.launch(dispatcher) {
            previous?.join()
            val total = cacheIoMutex.withLock {
                BiliImageCache.ensureDiskCache(context)
                BiliImageCache.evictDiskCacheOnly()
                BiliImageCache.totalCacheBytes()
            }
            state.update { it.copy(imageCacheBytes = total) }
        }
    }

    suspend fun awaitIoForTest() {
        cacheIoJob?.join()
    }
}
