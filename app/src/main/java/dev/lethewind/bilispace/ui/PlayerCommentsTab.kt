package dev.lethewind.bilispace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentSortMode
import dev.lethewind.bilispace.model.CommentItem
import dev.lethewind.bilispace.model.PlayerUiState

@Composable
internal fun CommentsTab(state: PlayerUiState, actions: BiliSpaceActions, compact: Boolean = false) {
    val palette = LocalBiliPalette.current
    val thread = state.activeCommentThread
    if (thread == null && (state.detail?.aid ?: 0L) <= 0L) {
        DetailPending(state, actions)
        return
    }
    val root = thread?.root
    val comments = remember(state.comments) { state.comments.sortedByDescending { it.isPinned } }
    val mainList = rememberLazyListState()
    val gap = if (compact) 4.dp else 10.dp
    LaunchedEffect(state.commentSortMode) { mainList.scrollToItem(0) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (thread == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CommentSortMode.entries.forEach { mode ->
                    val active = state.commentSortMode == mode
                    BiliChoiceChip(mode.label, active, { actions.setCommentSortMode(mode) },
                        Modifier.weight(1f), minHeight = if (compact) 44.dp else BiliTokens.HitCompact)
                }
            }
        } else {
            val count = maxOf(thread.root.subReplyCount, thread.root.topReplies.size, thread.replies.size)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(48.dp).biliClickable(onClick = actions::closeCommentThread),
                    verticalAlignment = Alignment.CenterVertically) {
                    BiliIcon(R.drawable.ic_bili_back, tint = palette.primaryInk, size = 20.dp)
                    Text("返回热评 · $count 条回复", style = BiliType.meta(), color = palette.primaryInk, maxLines = 1)
                }
                SpatialTooltipIconButton(
                    label = "关闭详情", icon = R.drawable.ic_bili_close, modifier = Modifier.size(44.dp),
                    onClick = actions::closeCompanion, container = Color.Transparent,
                )
            }
        }
        val rows = thread?.replies ?: comments
        // Before the video itself has loaded, no comments only means they were not requested yet.
        val loading = thread?.loading ?: (state.commentsLoading || state.commentsLoadingMore || state.awaitingDetail)
        val more = thread?.hasMore ?: state.commentsHasMore
        // One viewport lets a long parent scroll away. Keep the hot list position on return.
        LazyColumn(
            state = if (root == null) mainList else key(root.rpid) { rememberLazyListState() },
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (root != null) item(key = "root") {
                CommentRow(root, actions, state.linkDurationSec, root = true, compact = compact)
            }
            items(rows, key = { it.rpid }) { comment ->
                CommentRow(comment, actions, state.linkDurationSec, showReplies = thread == null, compact = compact)
            }
            if (rows.isEmpty() && loading) item { CommentSkeleton() }
            else if (rows.isEmpty()) item {
                // More pages but no rows: the first request failed, or returned nothing usable.
                when {
                    thread == null && more -> CompanionEmpty("暂时没有加载到评论", state.retry(actions, actions::loadMoreComments))
                    thread == null -> CompanionEmpty("还没有评论，快来抢沙发", state.retry(actions, actions::retryComments))
                    more -> CompanionEmpty("暂时没有加载到回复", actions::loadMoreCommentReplies)
                    else -> CompanionEmpty("暂无回复") { actions.openCommentThread(thread.root) }
                }
            } else if (loading || more) item {
                if (loading) {
                    Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
                        BiliSpinner(Modifier.semantics { contentDescription = "正在加载更多" }, size = 26.dp)
                    }
                } else {
                    BiliTextButton(
                        if (thread == null) "加载更多评论" else "加载更多回复",
                        if (thread == null) actions::loadMoreComments else actions::loadMoreCommentReplies,
                        Modifier.fillMaxWidth(), primary = false,
                    )
                }
            }
        }
        // A half typed hot comment outlives a visit to a reply thread. Replies start empty.
        val mainDraft = remember(state.accountMid, state.detail?.bvid) { MessageDraft() }
        key(state.accountMid, state.detail?.bvid, root?.rpid) {
            val draft = if (root == null) mainDraft else remember { MessageDraft() }
            DraftDelivery(draft, state.commentsSent)
            MessageInput(if (root == null) "发一条友善的评论…" else "回复 @${root.authorName}…", state.commentSending,
                draft, state.commentsSent) {
                if (root != null) {
                    // Sending is only possible once the hot comment's request has ended. Settle it, then
                    // cancel any pending delivery expectation so this reply cannot erase a rejected hot comment.
                    mainDraft.onDelivered(state.commentsSent)
                    mainDraft.cancelPending()
                }
                actions.postComment(it, root?.rpid)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommentRow(
    comment: CommentItem,
    actions: BiliSpaceActions,
    maxDurationSec: Int,
    showReplies: Boolean = false,
    root: Boolean = false,
    compact: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    val liked = comment.isLiked
    val likeInk = if (liked) palette.pinkInk else palette.secondaryInk
    Column(
        Modifier.fillMaxWidth()
            .biliReadingSurface(if (root) palette.pinkSoft else palette.insetSurface, BiliTokens.CardRadius)
            .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = if (compact) 6.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BiliAvatarImage(url = comment.authorFaceUrl, name = comment.authorName, size = 36.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        comment.authorName,
                        style = BiliType.meta().copy(fontWeight = FontWeight.SemiBold),
                        color = palette.primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.authorLevel > 0) BiliLevelBadge(comment.authorLevel)
                }
                Text(formatRelativeTime(comment.ctimeSec), style = BiliType.caption(), color = palette.secondaryInk)
            }
            Row(
                Modifier.height(if (compact) 44.dp else BiliTokens.HitCompact)
                    .widthIn(min = if (compact) BiliTokens.CompactButtonMinWidth else 80.dp)
                    .background(if (liked) palette.pinkSoft else palette.controlFill, CircleShape)
                    .semantics { selected = liked }
                    .biliClickable(BiliTokens.PillRadius) { actions.toggleCommentLike(comment.rpid) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                BiliIcon(R.drawable.ic_bili_like, tint = likeInk, size = 20.dp,
                    contentDescription = if (liked) "取消评论点赞" else "点赞评论")
                Text(formatBiliCount(comment.likeCount), style = BiliType.meta(), color = likeInk)
            }
        }
        if (root || comment.isPinned || comment.isUpLiked) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (root || comment.isPinned) {
                    BiliPill(if (root) "主楼" else "置顶", container = palette.pinkSoft, content = palette.pinkInk, leadingIcon = R.drawable.ic_bili_pin)
                }
                if (comment.isUpLiked) BiliPill("UP主觉得很赞", container = palette.blueSoft, content = palette.blueInk)
            }
        }
        BiliLinkifiedText(comment.message, maxDurationSec, actions,
            BiliType.body().copy(fontWeight = FontWeight.Normal), palette.primaryInk)
        val total = maxOf(comment.subReplyCount, comment.topReplies.size)
        if (showReplies && total > 0) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = if (compact) 44.dp else BiliTokens.HitCompact)
                    .biliReadingSurface(palette.controlFill, 12.dp)
                    .semantics { onClick(label = "查看全部回复", action = null) }
                    .biliClickable(12.dp) { actions.openCommentThread(comment) }.padding(if (compact) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp, Alignment.CenterVertically),
            ) {
                comment.topReplies.take(if (compact) 2 else 3).forEach { reply ->
                    val badge = if (reply.isUpLiked) " · UP赞" else ""
                    BiliLinkifiedText(reply.message, maxDurationSec, actions, BiliType.meta(), palette.secondaryInk,
                        prefix = "${reply.authorName}$badge：", maxLines = 2, clickableLinks = !compact)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("共 $total 条回复", style = BiliType.meta(), color = palette.blueInk)
                    BiliIcon(R.drawable.ic_bili_chevron_right, tint = palette.blueInk, size = 16.dp)
                }
            }
        }
    }
}

@Composable
private fun CommentSkeleton() {
    val palette = LocalBiliPalette.current
    val shimmer = rememberBiliShimmer()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(5) {
            Row(Modifier.fillMaxWidth().biliReadingSurface(palette.insetSurface, BiliTokens.CardRadius).padding(14.dp)) {
                Box(Modifier.size(40.dp).clip(CircleShape).biliShimmer(shimmer))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.4f).height(14.dp).clip(RoundedCornerShape(6.dp)).biliShimmer(shimmer))
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(6.dp)).biliShimmer(shimmer))
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth(0.7f).height(16.dp).clip(RoundedCornerShape(6.dp)).biliShimmer(shimmer))
                }
            }
        }
    }
}
