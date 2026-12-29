package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.HistorySearchPage
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Reads and writes of the same list commit in order, even across player changes. */
internal class LibraryActions(
    private val scope: CoroutineScope,
    private val api: BiliApiClient,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val notify: (String) -> Unit,
    private val forgetProgress: (String) -> Unit = {},
) {
    private val watchLater = Mutex()
    private val history = Mutex()
    private val following = Mutex()
    private val pending = mutableMapOf<String, Job>()

    // Only a write that finished after a read started may override that response.
    private class FollowWrite(val following: Boolean)
    private val lastFollowWrite = mutableMapOf<Long, FollowWrite>()

    fun trackFollowWrites(mid: Long): () -> Boolean? {
        val before = lastFollowWrite[mid]
        return { lastFollowWrite[mid]?.takeUnless { it === before }?.following }
    }

    fun reset() {
        pending.values.toList().forEach { it.cancel() }
        pending.clear()
        lastFollowWrite.clear()
    }

    suspend fun loadHistory(max: Long, viewAt: Long) = history.withLock {
        api.fetchHistory(max, viewAt)
    }

    suspend fun searchHistory(keyword: String, page: Int): HistorySearchPage = history.withLock {
        api.searchHistory(keyword, page)
    }

    suspend fun loadWatchLater() = watchLater.withLock { refreshWatchLater() }

    private suspend fun refreshWatchLater(message: String? = null) {
        val items = api.fetchWatchLater()
        message?.let(notify)
        state.update { it.withWatchLater(items) }
    }

    private fun write(key: String, lock: Mutex, banner: Boolean = false, action: suspend () -> Unit) {
        fun failure(message: String) {
            if (banner) state.update { it.copy(errorBanner = message) } else notify(message)
        }
        if (state.value.user == null || state.value.qrLogin.visible) return failure("请先登录")
        if (key in pending) return
        if (banner) state.update { it.copy(errorBanner = null) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                lock.withLock {
                    if (!state.value.qrLogin.visible) action()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e.uiMessage())
            } finally {
                pending.remove(key, coroutineContext.job)
            }
        }
        pending[key] = job
        job.start()
    }

    suspend fun loadFollowings(mid: Long, page: Int, append: Boolean) = following.withLock {
        val items = api.fetchFollowings(mid, page)
        val previous = if (append) state.value.followingUploaders else emptyList()
        val merged = (previous + items).distinctBy { it.mid }
        state.update { it.copy(followingUploaders = merged) }
        items.isEmpty() || append && merged.size == previous.size
    }

    fun toggleFollowUpSpace() {
        val current = state.value
        if (current.user == null || current.qrLogin.visible) {
            state.update { it.copy(errorBanner = "请先登录后再关注 UP 主") }
            return
        }
        val profile = current.upSpaceProfile ?: return
        val uploader = FollowedUploader(profile.mid, profile.name, profile.faceUrl, profile.sign)
        changeFollowing(uploader, !profile.isFollowing, fromSpace = true)
    }

    fun changeFollowing(uploader: FollowedUploader, follow: Boolean, fromSpace: Boolean = false) =
        write("follow:${uploader.mid}", following, banner = fromSpace) {
            api.followUp(uploader.mid, follow)
            lastFollowWrite[uploader.mid] = FollowWrite(follow)
            state.update { it.withFollowing(uploader, follow) }
            if (!fromSpace) notify(if (follow) "已关注" else "已取消关注")
        }

    private fun MainBrowseUiState.withFollowing(up: FollowedUploader, follow: Boolean): MainBrowseUiState {
        val others = followingUploaders.filterNot { it.mid == up.mid }
        val detail = player.detail
        return copy(
            followingUploaders = if (follow) listOf(up) + others else others,
            upSpaceProfile = if (upSpaceProfile?.mid == up.mid) upSpaceProfile.withFollowing(follow) else upSpaceProfile,
            player = if (detail?.authorMid == up.mid) player.copy(detail = detail.copy(isFollowing = follow)) else player,
        )
    }

    private suspend fun syncBeforeToggle(wasSynced: Boolean): Boolean {
        if (wasSynced && state.value.watchLaterSynced) return false
        if (!state.value.watchLaterSynced) refreshWatchLater()
        notify("稍后再看已同步，请确认后再操作")
        return true
    }

    fun addOrToggle(toggle: Boolean) {
        val video = state.value.player.detail ?: return
        val wasSynced = state.value.watchLaterSynced
        write("later:${video.bvid}", watchLater) {
            if (syncBeforeToggle(wasSynced)) return@write
            val player = state.value.player
            if (player.detail?.bvid != video.bvid) return@write
            if (player.isInWatchLater) {
                if (toggle) removeVideo(video.aid, video.bvid)
                return@write
            }
            val card = VideoCard(video.bvid, video.aid, title = video.title, coverUrl = video.coverUrl,
                authorName = video.authorName, authorFaceUrl = video.authorFaceUrl, authorMid = video.authorMid,
                durationSec = video.parts.sumOf { it.durationSec }, playCount = video.viewCount,
                danmakuCount = video.danmakuCount, pubDateSec = video.pubDateSec)
            addVideo(card)
        }
    }

    fun toggleCardWatchLater(card: VideoCard) {
        val wasSynced = state.value.watchLaterSynced
        write("later:${card.bvid}", watchLater, banner = true) {
            if (syncBeforeToggle(wasSynced)) return@write
            val existing = state.value.watchLaterItems.firstOrNull { it.bvid == card.bvid }
            if (existing == null) return@write addVideo(card)
            val aid = resolveAid(existing.aid.takeIf { it > 0 } ?: card.aid, card.bvid)
            removeVideo(aid, card.bvid)
        }
    }

    // Some feeds supply only a BVID. The delete endpoints require the numeric aid.
    private suspend fun resolveAid(aid: Long, bvid: String): Long {
        if (aid > 0L) return aid
        if (bvid.isBlank()) return 0L
        val current = state.value
        return current.watchLaterItems.firstOrNull { it.bvid == bvid && it.aid > 0L }?.aid
            ?: current.historyItems.firstOrNull { it.bvid == bvid && it.aid > 0L }?.aid
            ?: current.player.detail?.takeIf { it.bvid == bvid && it.aid > 0L }?.aid
            ?: api.fetchVideoDetail(bvid).takeIf { it.bvid == bvid }?.aid
            ?: 0L
    }

    private suspend fun addVideo(card: VideoCard) {
        api.addToWatchLater(card.bvid)
        state.update { it.withWatchLater(listOf(card) + it.watchLaterItems) }
        notify("已加入稍后再看")
    }

    fun removeFromWatchLater(aid: Long, bvid: String) {
        val id = bvid.ifBlank { state.value.watchLaterItems.firstOrNull { it.aid == aid }?.bvid ?: aid.toString() }
        write("later:$id", watchLater) {
            removeVideo(resolveAid(aid, bvid), bvid)
        }
    }

    private suspend fun removeVideo(aid: Long, bvid: String) {
        if (aid <= 0) return notify("视频信息不完整")
        api.removeFromWatchLater(aid)
        // Publish the list last so a cancelled countdown can give the more specific toast.
        notify("已移出稍后再看")
        state.update { it.withWatchLater(it.watchLaterItems.without(aid, bvid), synced = it.watchLaterSynced) }
    }

    fun clearWatchLater() = write("clear-all", watchLater, banner = true) {
        api.clearWatchLater()
        state.update { it.withWatchLater(emptyList()) }
        notify("已清空稍后再看")
    }

    fun clearWatchedFromWatchLater() = write("clear", watchLater) {
        api.clearWatchedFromWatchLater()
        // Keep the independent completion flag even when resume progress has been reset.
        try {
            refreshWatchLater("已清除看完的视频")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostic("watch later refresh", e)
            notify("已清除看完的视频，请刷新列表")
            state.update { s ->
                s.withWatchLater(s.watchLaterItems.filterNot {
                    it.watched || it.progressSec < 0 || it.durationSec > 0 && it.progressSec >= it.durationSec
                }, synced = false)
            }
        }
    }

    fun removeHistoryItem(aid: Long, bvid: String) {
        val id = bvid.ifBlank { aid.toString() }
        write("history:$id", history) {
            val resolvedAid = resolveAid(aid, bvid)
            if (resolvedAid <= 0) return@write notify("视频信息不完整")
            api.removeHistoryItem(resolvedAid)
            val removed = bvid.ifBlank { state.value.historyItems.firstOrNull { it.aid == resolvedAid }?.bvid.orEmpty() }
            forgetProgress(removed)
            state.update { it.copy(
                historyItems = it.historyItems.without(resolvedAid, removed),
                historyMatches = it.historyMatches.without(resolvedAid, removed),
            ) }
            notify("已删除该条历史记录")
        }
    }

    private fun List<VideoCard>.without(aid: Long, bvid: String) =
        filterNot { it.aid == aid || bvid.isNotBlank() && it.bvid == bvid }
}

internal fun UpSpaceProfile.withFollowing(follow: Boolean?): UpSpaceProfile {
    if (follow == null || isFollowing == follow) return this
    return copy(
        isFollowing = follow,
        followerCount = if (follow) followerCount + 1 else (followerCount - 1).coerceAtLeast(0),
    )
}
