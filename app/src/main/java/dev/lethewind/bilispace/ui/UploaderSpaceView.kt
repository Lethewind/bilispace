package dev.lethewind.bilispace.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.UpSpaceOrder

// =====================================================================================
// UP 主投稿空间 (entered from the cinema companion detail card)
// =====================================================================================

@Composable
internal fun UploaderSpaceView(
    space: UiUploaderSpace,
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    columns: Int,
    onBack: () -> Unit,
    onSearch: (String) -> Unit,
    onOpenUploader: (Long, String) -> Unit,
    onLoadMore: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var query by remember(space.mid, space.searchQuery) { mutableStateOf(space.searchQuery) }
    var submitted by remember(space.mid, space.searchQuery) { mutableStateOf(space.searchQuery) }
    val submit = {
        keyboard?.hide()
        focusManager.clearFocus()
        submitted = query.trim()
        onSearch(submitted)
    }
    val clear = {
        query = ""
        submit()
    }
    // Hosts without server-side uploader search can still filter this uploader's loaded page.
    val videos = remember(space.mid, space.videos, space.searchQuery, submitted) {
        val localFilter = submitted.isNotBlank() && submitted != space.searchQuery
        space.videos.filter { card ->
            (card.authorMid <= 0L || card.authorMid == space.mid) &&
                (!localFilter || card.title.contains(submitted, ignoreCase = true))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowClass = LocalBiliWindowClass.current
        val short = windowClass.height == BiliWindowHeightClass.Short
        // Measure available content width so 760-840 dp windows (including compat3d portrait) never crush the search input.
        val narrow = maxWidth < BiliBreakpoints.LibraryBarInline
        val fieldWidth = compactFieldWidth(maxWidth)
        Column(Modifier.fillMaxSize()) {
            UploaderHeader(space, compact = short || narrow, onBack = onBack,
                profileFailed = state.upProfileFailed,
                onFollow = if (state.upProfileFailed) actions::retryUpProfile else actions::toggleFollowUpSpace)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = if (short) 8.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val orders: @Composable (ScrollState?) -> Unit = { strip ->
                    UpSpaceOrder.entries.forEach { order ->
                        val active = order == state.upSpaceOrder
                        BiliChoiceChip(
                            label = order.label,
                            selected = active,
                            modifier = Modifier.revealWhen(active, strip),
                            onClick = { if (!active) actions.selectUpSpaceOrder(order) },
                        )
                    }
                }
                if (narrow) {
                    ChipStrip(Modifier.weight(1f)) { orders(it) }
                    CenteredSearchField(
                        value = query,
                        onValueChange = { query = it },
                        onSubmit = submit,
                        onClear = clear,
                        placeholder = "搜索 TA 的投稿…",
                        modifier = Modifier.width(fieldWidth),
                        fieldModifier = Modifier.focusRequester(focus),
                        // The button beside a narrow field already shows the same icon.
                        leadingIcon = false,
                    )
                } else {
                    orders(null)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        CenteredSearchField(
                            value = query,
                            onValueChange = { query = it },
                            onSubmit = submit,
                            onClear = clear,
                            placeholder = "搜索 TA 的投稿…",
                            modifier = Modifier.widthIn(max = 424.dp).fillMaxWidth(),
                            fieldModifier = Modifier.focusRequester(focus),
                            leadingIcon = true,
                        )
                    }
                }
                SpatialTooltipIconButton(
                    label = "搜索 TA 的投稿",
                    icon = R.drawable.ic_bili_search,
                    onClick = { if (query.isBlank() && submitted.isBlank()) focus.requestFocus() else submit() },
                )
            }
            if (videos.isNotEmpty() || space.loading) {
                ErrorBanner(message = state.errorBanner, onDismiss = actions::dismissErrorBanner)
            }
            Box(Modifier.fillMaxSize()) {
                when {
                    space.loading && videos.isEmpty() -> SkeletonGrid(columns)
                    videos.isEmpty() && state.errorBanner != null -> EmptyState(
                        icon = R.drawable.ic_bili_warning,
                        title = "暂时无法加载投稿列表",
                        hint = state.errorBanner,
                        actionLabel = "重试",
                        onAction = {
                            if (submitted != space.searchQuery) {
                                onSearch(submitted)
                            } else {
                                actions.refreshCurrentTab()
                            }
                        },
                    )
                    videos.isEmpty() && submitted.isNotBlank() -> EmptyState(
                        icon = R.drawable.ic_bili_search,
                        title = "没有找到匹配的投稿",
                        hint = "试试其他关键词",
                        actionLabel = "清空搜索",
                        onAction = clear,
                    )
                    videos.isEmpty() -> EmptyState(
                        icon = R.drawable.ic_bili_up_badge,
                        title = "这位 UP 主还没有公开投稿",
                        hint = "去看看其他推荐吧",
                        actionLabel = "返回",
                        onAction = onBack,
                    )
                    else -> {
                        val gridState = remember(space.mid, submitted, state.upSpaceOrder) { LazyGridState() }
                        VideoGrid(
                            items = videos,
                            columns = columns,
                            loadingMore = space.loading,
                            showProgress = false,
                            gridState = gridState,
                            watchLaterItems = state.watchLaterItems,
                            watchLaterSynced = state.user == null || state.watchLaterSynced,
                            actions = actions,
                            onOpenUploader = onOpenUploader,
                            onLoadMore = { if (submitted == space.searchQuery) onLoadMore() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UploaderHeader(
    space: UiUploaderSpace, compact: Boolean, onBack: () -> Unit, profileFailed: Boolean, onFollow: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .biliThemedGlass(palette.railGlass, BiliTokens.WindowRadius)
            .padding(
                start = if (compact) 8.dp else 14.dp, end = if (compact) 12.dp else 24.dp,
                top = if (compact) 6.dp else 18.dp, bottom = if (compact) 6.dp else 18.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp),
    ) {
        SpatialTooltipIconButton(label = "返回", icon = R.drawable.ic_bili_back, onClick = onBack, cue = BiliCue.Close)
        BiliAvatarImage(
            url = space.faceUrl, name = space.name, size = if (compact) 48.dp else 84.dp,
            modifier = Modifier.border(2.dp, palette.rimLight, CircleShape),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 6.dp)) {
            Text(
                space.name, style = if (compact) BiliType.subtitle() else BiliType.pageTitle(),
                color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp)) {
                val style = if (compact) BiliType.caption() else BiliType.tooltip()
                if (space.followerCount > 0) {
                    Text("粉丝 ${formatBiliCount(space.followerCount)}", style = style, color = palette.primaryInk, maxLines = 1)
                }
                Text("投稿 ${space.videoCount}", style = style, color = palette.secondaryInk, maxLines = 1)
            }
            if (!compact && space.sign.isNotBlank()) {
                Text(space.sign, style = BiliType.meta(), color = palette.secondaryInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        BiliTextButton(
            text = when {
                profileFailed -> "资料失败 · 重试"
                !space.profileLoaded -> "资料加载中"
                space.isFollowing -> "已关注"
                else -> "+ 关注"
            },
            icon = if (space.isFollowing) R.drawable.ic_bili_check else null,
            primary = !space.isFollowing,
            enabled = space.profileLoaded || profileFailed,
            onClick = onFollow,
        )
    }
}
