package dev.lethewind.bilispace.state

import android.os.SystemClock
import dev.lethewind.bilispace.api.ArchiveRelation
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
    private var pendingTripleRead = false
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
        relationJob?.cancel()
        pending.values.toList().forEach { it.cancel() }
        pending.clear()
        pickerJob?.cancel()
        commentsScope?.cancel()
        videoComments = null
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
        pendingTripleRead = false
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
        if (current.danmakuSending || state.value.qrLogin.visible) return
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
        val cid = current.currentPart?.cid?.takeIf { it > 0 } ?: return player { withToast("请先重试加载视频") }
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
        val mid = state.value.user?.mid ?: return
        if (pending.isNotEmpty() || current.favoritePickerVisible) return
        relationJob?.cancel()
        player { copy(relationStatus = RelationStatus.LOADING, defaultFavorite = null) }
        relationJob = windowScope()?.launch {
            readRelation(video, mid)
        }
    }

    private suspend fun readRelation(video: VideoDetail, mid: Long) = coroutineScope {
        val changedFollowing = libraryActions.trackFollowWrites(video.authorMid)
        val membership = async {
            try {
                api.fetchFavoritePickerFolders(video.aid, mid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("favorite membership", e)
                emptyList()
            }
        }
        val result = try {
            api.fetchRelation(video.bvid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostic("relation", e)
            null
        }
        val folders = membership.await()
        ensureActive()
        if (state.value.user?.mid != mid || current.detail?.bvid != video.bvid) return@coroutineScope
        player {
            val base = copy(defaultFavorite = folders.defaultFolder())
            if (result == null) {
                val message = if (pendingTripleRead) "三连已提交，互动待同步" else "互动待同步，请重试"
                return@player base.copy(relationStatus = RelationStatus.RETRY).withToast(message)
            }
            val latest = detail ?: return@player this
            val relation = changedFollowing()?.let { result.copy(following = it) } ?: result
            val updated = if (pendingTripleRead) latest.afterTriple(relation) else relation.applyTo(latest)
            val ready = base.copy(detail = updated, relationStatus = RelationStatus.READY)
            if (!pendingTripleRead) ready
            else if (updated.isLiked && updated.isCoined && updated.isFavorited) ready.withToast("已完成三连")
            else ready.withToast("已同步互动状态")
        }
        if (result != null) pendingTripleRead = false
    }

    private fun interact(action: String, saving: Boolean = false, request: suspend (VideoDetail) -> Unit) {
        val detail = current.detail ?: return
        if (state.value.user == null) {
            player { withToast("请先登录") }
            onOpenQrLogin()
            return
        }
        if (state.value.qrLogin.visible) return
        val session = current.gestureSession
        val account = state.value.user?.mid
        val resource = if (action == "follow") detail.authorMid.toString() else detail.bvid
        val key = "$action:$resource"
        val cinema = windowScope() ?: return
        cinema.launch {
            if (key in pending) return@launch
            // Triple owns the same three writes as the individual actions, but not follow.
            if (action != "follow" && "triple:$resource" in pending) return@launch
            if (action == "triple" && listOf("like", "coin", "fav").any { "$it:$resource" in pending }) return@launch
            if ((action == "triple" || action == "fav") && current.favoritePickerVisible && !saving) return@launch
            val owner = coroutineContext.job
            pending[key] = owner
            if (saving) player { copy(favoriteSaving = true, favoritePickerLoading = true) }
            try {
                relationJob?.join()
                val latest = current.detail ?: return@launch
                if (current.gestureSession != session || latest.bvid != detail.bvid ||
                    state.value.user?.mid != account || state.value.qrLogin.visible
                ) return@launch
                if (action != "fav" && current.relationStatus != RelationStatus.READY) {
                    player { withToast("互动待同步，请先刷新") }
                    return@launch
                }
                request(latest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { withToast(e.uiMessage()) }
            } finally {
                if (pending.remove(key, owner) && saving) {
                    player { copy(favoriteSaving = false, favoritePickerLoading = false) }
                }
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
        if (!video.canGiveCoin) return@interact player { withToast(video.coinLabel) }
        api.giveCoin(video.bvid, multiply = 1)
        player {
            copy(detail = detail?.let {
                it.copy(isCoined = true, coinsGiven = it.coinsGiven + 1, coinCount = it.coinCount + 1)
            }).withToast("投币成功 · 已投 ${video.coinsGiven + 1} 枚")
        }
    }

    private fun favoriteBusy(bvid: String) = "fav:$bvid" in pending || "triple:$bvid" in pending

    fun openFavoritePicker() {
        if (state.value.qrLogin.visible) return
        val user = state.value.user ?: return onOpenQrLogin()
        val video = current.detail ?: return
        if (current.favoritePickerVisible || favoriteBusy(video.bvid)) return
        player { copy(favoritePickerVisible = true, favoritePickerLoading = true, favoritePickerFolders = emptyList()) }
        pickerJob = windowScope()?.launch {
            try {
                relationJob?.join()
                val folders = api.fetchFavoritePickerFolders(video.aid, user.mid)
                showFolders(folders)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { copy(favoritePickerVisible = false, favoritePickerLoading = false).withToast(e.uiMessage()) }
            }
        }
    }

    private fun showFolders(folders: List<FavoriteFolderOption>) = player {
        copy(favoritePickerVisible = true, favoritePickerFolders = folders, favoritePickerLoading = false,
            defaultFavorite = folders.defaultFolder())
    }

    fun dismissFavoritePicker() {
        if (current.favoriteSaving) return
        pickerJob?.cancel()
        player { copy(favoritePickerVisible = false, favoritePickerLoading = false) }
    }

    fun saveFavoriteSelection(selectedFolderIds: Set<Long>) {
        val video = current.detail ?: return
        if (!current.favoritePickerVisible || current.favoritePickerLoading || state.value.user == null ||
            state.value.qrLogin.visible || favoriteBusy(video.bvid)) return
        val folders = current.favoritePickerFolders
        val selected = selectedFolderIds.intersect(folders.map { it.id }.toSet())
        if (selected == folders.selectedIds()) return dismissFavoritePicker()
        interact("fav", saving = true) {
            saveFolders(it, folders, selected, "收藏夹已更新")
        }
    }

    fun toggleFavorite() {
        if (current.favoritePickerVisible) return
        val expected = current.defaultFavorite ?: return openFavoritePicker()
        interact("fav") { video ->
            val mid = state.value.user?.mid ?: return@interact
            val folders = api.fetchFavoritePickerFolders(video.aid, mid)
            if (state.value.qrLogin.visible) return@interact
            val folder = folders.defaultFolder()
            if (folder == null || folder.id != expected.id || folder.containsVideo != expected.containsVideo) {
                showFolders(folders)
                return@interact
            }
            val old = folders.selectedIds()
            if (folder.containsVideo) saveFolders(video, folders, old - folder.id, "已移出默认收藏夹")
            else saveFolders(video, folders, old + folder.id, "已加入默认收藏夹")
        }
    }

    private fun List<FavoriteFolderOption>.selectedIds() = filter { it.containsVideo }.map { it.id }.toSet()

    private suspend fun saveFolders(
        video: VideoDetail, folders: List<FavoriteFolderOption>, selected: Set<Long>, message: String,
    ) {
        val old = folders.selectedIds()
        val add = selected - old
        val remove = old - selected
        try {
            api.updateVideoFavorites(video.aid, add, remove)
        } finally {
            api.invalidateVideoDetailCache(video.bvid)
        }
        val updated = folders.map {
            val delta = when (it.id) {
                in add -> 1
                in remove -> -1
                else -> 0
            }
            it.copy(containsVideo = it.id in selected, mediaCount = (it.mediaCount + delta).coerceAtLeast(0),
                membershipKnown = it.membershipKnown || delta != 0)
        }
        player {
            copy(detail = detail?.favorited(selected.isNotEmpty()), favoritePickerFolders = updated,
                defaultFavorite = updated.defaultFolder(), favoritePickerVisible = false).withToast(message)
        }
        onInvalidateFavoriteFolders(updated, add + remove)
    }

    fun toggleFollowUp() = interact("follow") { video ->
        if (video.authorMid <= 0) return@interact
        val up = FollowedUploader(video.authorMid, video.authorName, video.authorFaceUrl)
        libraryActions.changeFollowing(up, !video.isFollowing)
    }

    fun tripleAction() = interact("triple") { video ->
        val now = SystemClock.uptimeMillis()
        if (tripleSession == current.gestureSession && now < tripleAllowedAt) return@interact
        tripleSession = current.gestureSession
        tripleAllowedAt = now + 2_000L
        api.tripleVideo(video.bvid)
        // Closing the player can cancel the relation read, but the write has already succeeded.
        onInvalidateFavoriteFolders(emptyList(), emptySet())
        pendingTripleRead = true
        player { copy(relationStatus = RelationStatus.LOADING, defaultFavorite = null) }
        readRelation(video, checkNotNull(state.value.user).mid)
    }
}

private fun VideoDetail.afterTriple(relation: ArchiveRelation): VideoDetail =
    relation.applyTo(this).copy(
        likeCount = likeCount + if (relation.liked && !isLiked) 1 else 0,
        coinCount = coinCount + (relation.coinsGiven - coinsGiven).coerceAtLeast(0),
        isFavorited = isFavorited,
    ).favorited(relation.favorited)

/** The star and the number beside it always move together. */
private fun VideoDetail.favorited(value: Boolean) = if (isFavorited == value) this else
    copy(isFavorited = value, favoriteCount = (favoriteCount + if (value) 1 else -1).coerceAtLeast(0))
