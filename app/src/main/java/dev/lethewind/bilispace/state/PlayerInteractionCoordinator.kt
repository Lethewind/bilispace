package dev.lethewind.bilispace.state

import android.os.SystemClock
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Coordinates player social interactions (like/coin/triple/favorite picker/follow),
 * relation synchronization, danmaku posting, comments delegation, and related-video retries.
 */
internal class PlayerInteractionCoordinator(
    private val api: BiliApiClient,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val windowScope: () -> CoroutineScope?,
    private val playbackPositionMs: StateFlow<Long>,
    private val libraryActions: LibraryActions,
    private val onInvalidateFavoriteFolders: (List<FavoriteFolderOption>, Set<Long>) -> Unit,
    private val onOpenQrLogin: () -> Unit,
    private val onAppendSelfDanmaku: (DanmakuItem) -> Unit,
) {
    private var relationJob: Job? = null
    private var relatedJob: Job? = null
    private var sendJob: Job? = null
    private var pickerJob: Job? = null
    private var saveFoldersJob: Job? = null
    private var commentsScope: CoroutineScope? = null
    private var videoComments: VideoComments? = null
    private val pending = mutableMapOf<String, Job>()
    private var tripleAllowedAt = 0L
    private var tripleSession = -1L

    private val current get() = state.value.player
    private fun player(change: PlayerUiState.() -> PlayerUiState) {
        state.update { it.copy(player = it.player.change()) }
    }

    fun cancelAccountJobs() {
        pending.values.toList().forEach { it.cancel() }
        pending.clear()
        pickerJob?.cancel()
        saveFoldersJob?.cancel()
        sendJob?.cancel()
    }

    fun resetPart() {
        sendJob?.cancel()
    }

    fun resetVideo() {
        videoComments = null
        commentsScope = null
        pending.clear()
        relationJob = null
        relatedJob = null
        sendJob = null
        pickerJob = null
        saveFoldersJob = null
    }

    fun startComments(aid: Long) {
        commentsScope?.cancel()
        val parent = windowScope() ?: return
        val child = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
        commentsScope = child
        videoComments = VideoComments(child, state, api, aid).also { it.reload(current.commentSortMode) }
    }

    fun setCommentSortMode(mode: CommentSortMode) {
        if (mode != current.commentSortMode) videoComments?.reload(mode)
    }

    fun loadMoreComments() { videoComments?.more() }
    fun retryComments() { videoComments?.reload(current.commentSortMode) }
    fun openCommentThread(comment: CommentItem) { videoComments?.openThread(comment) }
    fun closeCommentThread() { videoComments?.closeThread() }
    fun loadMoreCommentReplies() { videoComments?.moreReplies() }
    fun toggleCommentLike(rpid: Long) { videoComments?.like(rpid) }
    fun postComment(message: String, rootRpid: Long?) { videoComments?.post(message, rootRpid) }

    fun retryRelated() {
        val bvid = current.detail?.bvid ?: return
        if (relatedJob?.isActive == true) return
        // A child of the video window, so opening another video cancels it.
        relatedJob = windowScope()?.launch {
            player { copy(relatedLoading = true) }
            try {
                val related = api.fetchRelated(bvid)
                player { if (related.isEmpty()) withToast("暂无相关推荐") else copy(relatedVideos = related) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                player { withToast("相关推荐加载失败") }
            } finally {
                if (isActive) player { copy(relatedLoading = false) }
            }
        }
    }

    fun sendDanmaku(message: String, mode: DanmakuMode, colorRgb: Int) {
        if (current.danmakuSending) return
        val text = message.trim()
        val error = when {
            state.value.user == null -> "请先登录再发弹幕"
            text.isEmpty() -> "弹幕不能为空"
            text.codePointCount(0, text.length) > 100 -> "弹幕不能超过100字"
            else -> null
        }
        if (error != null) {
            player { withToast(error) }
            return
        }
        val cid = current.detail?.parts?.getOrNull(current.currentPartIndex)?.cid ?: return
        val sendPosition = playbackPositionMs.value.coerceAtLeast(0)
        player { copy(danmakuSending = true) }
        sendJob = windowScope()?.launch {
            try {
                api.postDanmaku(cid, sendPosition, text, mode, colorRgb)
                val echoPosition = maxOf(sendPosition, playbackPositionMs.value.coerceAtLeast(0))
                val item = DanmakuItem(
                    -System.nanoTime(), echoPosition, mode, 25, colorRgb and 0xFFFFFF, text, isSelf = true
                )
                onAppendSelfDanmaku(item)
                player { copy(danmakuSent = danmakuSent + 1).withToast("弹幕已发送") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { withToast(e.uiMessage()) }
            } finally {
                if (isActive) player { copy(danmakuSending = false) }
            }
        }
    }

    fun refreshRelation() {
        val video = current.detail ?: return
        if (state.value.user == null) return
        relationJob?.cancel()
        relationJob = windowScope()?.launch {
            try {
                val changedFollowing = libraryActions.trackFollowWrites(video.authorMid)
                val relation = api.fetchRelation(video.bvid)
                val updated = changedFollowing()?.let { relation.copy(following = it) } ?: relation
                player { copy(detail = detail?.let(updated::applyTo)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("relation", e)
            }
        }
    }

    private fun interact(action: String, request: suspend (VideoDetail) -> Unit) {
        val detail = current.detail ?: return
        if (state.value.user == null) {
            player { withToast("请先登录") }
            onOpenQrLogin()
            return
        }
        val session = current.gestureSession
        val account = state.value.user?.mid
        val resource = if (action == "follow") detail.authorMid.toString() else detail.bvid
        val key = "$action:$resource"
        val cinema = windowScope() ?: return
        cinema.launch {
            if (key in pending) return@launch
            val owner = coroutineContext.job
            pending[key] = owner
            try {
                relationJob?.join()
                val latest = current.detail ?: return@launch
                if (current.gestureSession != session || latest.bvid != detail.bvid ||
                    state.value.user?.mid != account || state.value.qrLogin.visible
                ) return@launch
                request(latest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { withToast(e.uiMessage()) }
            } finally {
                pending.remove(key, owner)
            }
        }
    }

    fun toggleLike() = interact("like") { video ->
        val like = !video.isLiked
        api.likeVideo(video.bvid, like)
        player {
            copy(detail = detail?.let {
                it.copy(isLiked = like, likeCount = (it.likeCount + if (like) 1 else -1).coerceAtLeast(0))
            }).withToast(if (like) "已点赞" else "已取消点赞")
        }
    }

    fun giveCoin() = interact("coin") { video ->
        api.giveCoin(video.bvid)
        player {
            copy(detail = detail?.let { it.copy(isCoined = true, coinCount = it.coinCount + 1) }).withToast("投币成功")
        }
    }

    fun openFavoritePicker() {
        val user = state.value.user
        if (user == null) {
            player { withToast("请先登录再收藏") }
            onOpenQrLogin()
            return
        }
        val aid = current.detail?.aid ?: return
        if (current.favoritePickerVisible || saveFoldersJob?.isActive == true) return
        player { copy(favoritePickerVisible = true, favoritePickerLoading = true, favoritePickerFolders = emptyList()) }
        pickerJob = windowScope()?.launch {
            try {
                val folders = api.fetchFavoritePickerFolders(aid, user.mid)
                player { copy(favoritePickerFolders = folders, favoritePickerLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { copy(favoritePickerVisible = false, favoritePickerLoading = false).withToast(e.uiMessage()) }
            }
        }
    }

    fun dismissFavoritePicker() {
        pickerJob?.cancel()
        player { copy(favoritePickerVisible = false, favoritePickerLoading = false) }
    }

    fun saveFavoriteSelection(selectedFolderIds: Set<Long>) {
        if (!current.favoritePickerVisible || current.favoritePickerLoading || state.value.user == null) return
        val detail = current.detail ?: return
        val aid = detail.aid
        val folders = current.favoritePickerFolders
        val old = folders.filter { it.containsVideo }.map { it.id }.toSet()
        val selected = selectedFolderIds.intersect(folders.map { it.id }.toSet())
        val add = selected - old
        val remove = old - selected
        if (add.isEmpty() && remove.isEmpty()) return dismissFavoritePicker()
        player { copy(favoritePickerLoading = true) }
        saveFoldersJob = windowScope()?.launch {
            try {
                relationJob?.join()
                try {
                    api.updateVideoFavorites(aid, add, remove)
                } finally {
                    api.invalidateVideoDetailCache(detail.bvid)
                }
                val updated = folders.map {
                    val delta = when (it.id) {
                        in add -> 1
                        in remove -> -1
                        else -> 0
                    }
                    it.copy(containsVideo = it.id in selected, mediaCount = (it.mediaCount + delta).coerceAtLeast(0))
                }
                player {
                    copy(detail = this.detail?.favorited(selected.isNotEmpty()), favoritePickerFolders = updated,
                        favoritePickerVisible = false, favoritePickerLoading = false).withToast("收藏夹已更新")
                }
                onInvalidateFavoriteFolders(updated, add + remove)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { copy(favoritePickerLoading = false).withToast(e.uiMessage()) }
            }
        }
    }

    fun toggleFavorite() = interact("fav") { video ->
        val add = api.toggleDefaultFavorite(video.aid, checkNotNull(state.value.user).mid, video.isFavorited)
        api.invalidateVideoDetailCache(video.bvid)
        player { copy(detail = detail?.favorited(add)).withToast(if (add) "已收藏" else "已取消默认收藏") }
    }

    fun toggleFollowUp() = interact("follow") { video ->
        require(video.authorMid > 0)
        val up = FollowedUploader(video.authorMid, video.authorName, video.authorFaceUrl)
        libraryActions.changeFollowing(up, !video.isFollowing)
    }

    fun tripleAction() = interact("triple") { video ->
        val now = SystemClock.uptimeMillis()
        if (tripleSession == current.gestureSession && now < tripleAllowedAt) return@interact
        tripleSession = current.gestureSession
        tripleAllowedAt = now + 2_000L
        api.tripleVideo(video.bvid)
        player {
            copy(detail = detail?.let {
                it.copy(isLiked = true, isCoined = true, likeCount = it.likeCount + if (it.isLiked) 0 else 1,
                    coinCount = it.coinCount + if (it.isCoined) 0 else 1).favorited(true)
            }).withToast("已完成三连")
        }
    }
}

/** The star and the number beside it always move together. */
private fun VideoDetail.favorited(value: Boolean) = if (isFavorited == value) this else
    copy(isFavorited = value, favoriteCount = (favoriteCount + if (value) 1 else -1).coerceAtLeast(0))
