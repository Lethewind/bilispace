package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** One video and account. Sorting replaces the read jobs without repeating a pending write. */
internal class VideoComments(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val api: BiliApiClient,
    private val aid: Long,
) {
    private var cursor = 0
    private var pageJob: Job? = null
    private var threadJob: Job? = null
    private val pendingLikes = mutableMapOf<Long, Boolean>()
    private val current get() = state.value.player

    private fun update(change: PlayerUiState.() -> PlayerUiState) {
        state.update { it.copy(player = it.player.change()) }
    }

    fun reload(mode: CommentSortMode) {
        pageJob?.cancel()
        threadJob?.cancel()
        cursor = 0
        update {
            copy(commentSortMode = mode, comments = emptyList(), activeCommentThread = null,
                commentsHasMore = false, commentsLoadingMore = false, commentsLoading = true)
        }
        loadPage(append = false)
    }

    fun more() {
        if (current.commentsHasMore && !current.commentsLoading && !current.commentsLoadingMore) {
            update { copy(commentsLoadingMore = true) }
            loadPage(append = true)
        }
    }

    private fun loadPage(append: Boolean) {
        val next = cursor
        val mode = current.commentSortMode
        pageJob = scope.launch {
            try {
                val page = api.fetchCommentsPage(aid, next, mode)
                cursor = page.nextCursor
                update {
                    // Keep posts that completed while page one was in flight, below any pins.
                    val merged = (comments + page.items).distinctBy { it.rpid }
                    copy(comments = if (append) merged else merged.sortedByDescending { it.isPinned },
                        commentsHasMore = !page.isEnd && cursor != next)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                update { copy(commentsHasMore = true).withToast("评论暂不可用") }
            } finally {
                if (isActive) update { copy(commentsLoading = false, commentsLoadingMore = false) }
            }
        }
    }

    fun openThread(comment: CommentItem) {
        threadJob?.cancel()
        val root = current.comments.find { it.rpid == comment.rpid } ?: comment
        update { copy(activeCommentThread = CommentThreadState(root, hasMore = true)) }
        moreReplies()
    }

    fun closeThread() {
        threadJob?.cancel()
        update { copy(activeCommentThread = null) }
    }

    fun moreReplies() {
        val thread = current.activeCommentThread ?: return
        if (thread.loading || !thread.hasMore) return
        update { copy(activeCommentThread = thread.copy(loading = true)) }
        threadJob = scope.launch {
            try {
                val page = api.fetchCommentReplies(aid, thread.root.rpid, thread.page + 1)
                update {
                    val live = activeCommentThread ?: return@update this
                    val replies = page.items.map { item ->
                        pendingLikes[item.rpid]?.let(item::liked) ?: item
                    }
                    copy(activeCommentThread = live.copy(
                        replies = (live.replies + replies).distinctBy { it.rpid },
                        page = page.nextPage - 1, hasMore = page.hasMore && page.nextPage > thread.page + 1,
                        loading = false,
                    ))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                update { copy(activeCommentThread = activeCommentThread?.copy(loading = false)).withToast("回复加载失败") }
            }
        }
    }

    fun like(rpid: Long) {
        if (state.value.qrLogin.visible) return
        if (state.value.user == null) {
            update { withToast("请先登录再点赞") }
            return
        }
        if (rpid in pendingLikes) return
        val target = current.findComment(rpid) ?: return
        // Detailed replies can have fresher counts than their inline previews.
        val reply = current.activeCommentThread?.replies?.find { it.rpid == rpid }
        val like = !target.isLiked
        pendingLikes[rpid] = like
        update { changeLike(rpid) { item, _ -> item.liked(like) } }
        scope.launch {
            try {
                api.likeComment(aid, rpid, like)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Restore only this vote. Other likes, replies and pagination may have finished.
                update {
                    changeLike(rpid) { item, inReplies ->
                        val old = if (inReplies && reply != null) reply else target
                        item.copy(isLiked = old.isLiked, likeCount = old.likeCount)
                    }.withToast(e.uiMessage())
                }
            } finally {
                pendingLikes.remove(rpid)
            }
        }
    }

    fun post(message: String, root: Long?) {
        if (state.value.qrLogin.visible) return
        val text = message.trim()
        if (current.commentSending) return
        if (state.value.user == null) {
            update { withToast("请先登录再发评论") }
            return
        }
        if (text.isEmpty()) {
            update { withToast("评论不能为空") }
            return
        }
        update { copy(commentSending = true) }
        scope.launch {
            try {
                val item = api.postComment(aid, text, root)
                update {
                    val next = if (item == null) this else insertComment(item, root)
                    next.copy(commentsSent = commentsSent + 1)
                        .withToast(if (root == null) "评论已发送" else "回复已发送")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { withToast(e.uiMessage()) }
            } finally {
                if (isActive) update { copy(commentSending = false) }
            }
        }
    }
}

private fun PlayerUiState.findComment(id: Long): CommentItem? {
    fun CommentItem.find() = takeIf { rpid == id } ?: topReplies.find { it.rpid == id }
    return comments.firstNotNullOfOrNull { it.find() } ?: activeCommentThread?.let { thread ->
        thread.root.find() ?: thread.replies.firstNotNullOfOrNull { it.find() }
    }
}

private fun CommentItem.liked(like: Boolean) = if (isLiked == like) this else
    copy(isLiked = like, likeCount = (likeCount + if (like) 1 else -1).coerceAtLeast(0))

private fun PlayerUiState.changeLike(id: Long, change: (CommentItem, Boolean) -> CommentItem): PlayerUiState {
    fun mapItem(item: CommentItem, inReplies: Boolean = false): CommentItem = when {
        item.rpid == id -> change(item, inReplies)
        item.topReplies.any { it.rpid == id } -> item.copy(topReplies = item.topReplies.map { mapItem(it, inReplies) })
        else -> item
    }
    return copy(comments = comments.map { mapItem(it) }, activeCommentThread = activeCommentThread?.let { thread ->
        thread.copy(root = mapItem(thread.root), replies = thread.replies.map { mapItem(it, inReplies = true) })
    })
}

private fun PlayerUiState.insertComment(item: CommentItem, root: Long?): PlayerUiState {
    if (root == null) {
        val others = comments.filterNot { it.rpid == item.rpid }
        val pins = others.takeWhile { it.isPinned }
        return copy(comments = pins + item + others.drop(pins.size))
    }
    fun withReply(comment: CommentItem) = if (comment.rpid != root || comment.topReplies.any { it.rpid == item.rpid }) {
        comment
    } else comment.copy(subReplyCount = comment.subReplyCount + 1, topReplies = listOf(item) + comment.topReplies)
    val thread = activeCommentThread
    return copy(comments = comments.map(::withReply), activeCommentThread = if (thread?.root?.rpid == root) {
        thread.copy(root = withReply(thread.root), replies = (listOf(item) + thread.replies).distinctBy { it.rpid })
    } else thread)
}
