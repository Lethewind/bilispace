package dev.lethewind.bilispace.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.SearchDuration
import dev.lethewind.bilispace.model.VideoCard

// =====================================================================================
// Search — centered 60 dp field · live suggestions · sort chips · hot board only when idle
// =====================================================================================

/** Hot search is ONLY for the idle state: no text typed, no results, nothing submitted. */
internal fun shouldShowHotSearch(query: String, results: List<VideoCard>, submitted: Boolean): Boolean =
    query.isBlank() && results.isEmpty() && !submitted

@Composable
internal fun SearchSection(
    topRequest: Int,
    grids: BrowseGridStates,
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    v2: UiV2BrowseExtra,
    v2Callbacks: UiV2Callbacks,
    columns: Int,
    searchOrder: UiSearchOrder,
    onSearchOrderChange: (UiSearchOrder) -> Unit,
    modifier: Modifier = Modifier,
    /** The search bar is the page header, so the account sits at its end. */
    account: (@Composable () -> Unit)? = null,
) {
    var localSubmittedQuery by remember { mutableStateOf<String?>(null) }
    var suggestionsCollapsed by remember { mutableStateOf(false) }
    var searchButtonWidth by remember { mutableIntStateOf(0) }
    val trimmedQuery = state.searchQuery.trim()
    val localSubmitted = localSubmittedQuery != null && trimmedQuery.isNotEmpty() && localSubmittedQuery == trimmedQuery
    val submitted = state.searchSubmitted || v2.searchSubmitted || localSubmitted
    val density = LocalDensity.current
    // The system keyboard stays up for as long as the field holds the caret. Every submit releases both,
    // so the sort strip and the results are never left under the keyboard window.
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val releaseKeyboard: () -> Unit = {
        keyboard?.hide()
        focus.clearFocus()
    }

    val submit: (String) -> Unit = { query ->
        val clean = query.trim()
        if (clean.isNotEmpty()) {
            releaseKeyboard()
            localSubmittedQuery = clean
            suggestionsCollapsed = true
            actions.submitSearch(query)
        }
    }
    val pickSuggestion: (String) -> Unit = { raw ->
        val keyword = stripSuggestionMarkup(raw)
        releaseKeyboard()
        localSubmittedQuery = keyword.trim().takeIf { it.isNotEmpty() }
        suggestionsCollapsed = true
        val custom = v2Callbacks.onSuggestionPick
        if (custom != null) {
            custom(keyword)
        } else {
            actions.updateSearchQuery(keyword)
            actions.submitSearch(keyword)
        }
    }
    val showSuggestions = state.searchQuery.isNotBlank() && v2.searchSuggestions.isNotEmpty() && !suggestionsCollapsed
    val browseBackSuppressed = LocalBrowseBackSuppressed.current
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(enabled = !browseBackSuppressed && showSuggestions) {
            suggestionsCollapsed = true
            releaseKeyboard()
        }
    }
    val showHot = shouldShowHotSearch(state.searchQuery, state.searchResults, submitted)
    val showSort = submitted || state.searchResults.isNotEmpty()

    if (state.searchResults.isEmpty()) SideEffect { grids.forgetSearch() }

    BoxWithConstraints(modifier) {
        val showResultLabel = maxWidth >= BiliBreakpoints.SearchResultLabel && state.searchResults.isNotEmpty()
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CenteredSearchField(
                    value = state.searchQuery,
                    onValueChange = { text ->
                        // Edited text has not been searched yet, so it cannot have "no results" either.
                        localSubmittedQuery = null
                        suggestionsCollapsed = false
                        actions.updateSearchQuery(text)
                    },
                    onSubmit = { submit(state.searchQuery) },
                    onClear = {
                        localSubmittedQuery = null
                        suggestionsCollapsed = false
                        actions.updateSearchQuery("")
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(BiliTokens.GapMin))
                Row(
                    Modifier.onSizeChanged { searchButtonWidth = it.width },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BiliTextButton(
                        text = "搜索",
                        icon = R.drawable.ic_bili_search,
                        enabled = state.searchQuery.isNotBlank(),
                        onClick = { submit(state.searchQuery) },
                    )
                    if (account != null) {
                        Spacer(Modifier.width(BiliTokens.GapCozy))
                        account()
                    }
                }
            }
            if (showSort) {
                Spacer(Modifier.height(BiliTokens.GapCozy))
                val filters = rememberScrollState()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(filters),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UiSearchOrder.entries.forEach { order ->
                            BiliChoiceChip(
                                label = order.label,
                                selected = order == searchOrder,
                                onClick = { if (order != searchOrder) onSearchOrderChange(order) },
                            )
                        }
                        Box(Modifier.padding(horizontal = 8.dp).size(1.dp, 24.dp).background(LocalBiliPalette.current.hairline))
                        SearchDuration.entries.forEach { duration ->
                            val active = duration == state.searchDuration
                            val requester = remember { BringIntoViewRequester() }
                            if (active) {
                                LaunchedEffect(filters.viewportSize) {
                                    if (filters.viewportSize > 0) requester.bringIntoView()
                                }
                            }
                            BiliChoiceChip(
                                label = duration.label,
                                selected = active,
                                accent = LocalBiliPalette.current.blue,
                                minHeight = 48.dp,
                                modifier = Modifier.bringIntoViewRequester(requester),
                                onClick = { if (!active) actions.selectSearchDuration(duration) },
                            )
                        }
                    }
                    if (showResultLabel) {
                        Text(
                            text = "「${state.searchQuery.ifBlank { "全部" }}」相关视频",
                            style = BiliType.meta(),
                            color = LocalBiliPalette.current.tertiaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 360.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(BiliTokens.GapCozy))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    showHot -> HotSearchBoard(
                        topRequest = topRequest,
                        keywords = state.hotKeywords,
                        loading = state.hotKeywordsLoading, failed = state.hotKeywordsFailed,
                        history = state.searchHistory,
                        actions = actions,
                        onHistoryPick = submit,
                    ) { keyword ->
                        actions.updateSearchQuery(keyword)
                        submit(keyword)
                    }
                    state.searchLoading && state.searchResults.isEmpty() -> SkeletonGrid(columns)
                    state.searchResults.isNotEmpty() -> {
                        val gridState = grids.ofSearch(state.searchQuery, searchOrder, state.searchDuration)
                        ScrollToTopOnReselect(gridState, topRequest)
                        VideoGrid(
                            items = state.searchResults,
                            columns = columns,
                            loadingMore = state.searchLoading,
                            showProgress = false,
                            gridState = gridState,
                            watchLaterItems = state.watchLaterItems,
                            watchLaterSynced = state.user == null || state.watchLaterSynced,
                            actions = actions,
                            onOpenUploader = v2Callbacks.onOpenUploaderSpace,
                            onLoadMore = actions::loadMoreCurrentTab,
                        )
                    }
                    submitted && state.errorBanner != null -> LoadFailedState { submit(state.searchQuery) }
                    submitted -> EmptyState(
                        icon = R.drawable.ic_bili_search,
                        title = "没有找到相关视频",
                        hint = "换个关键词，或切换排序方式试试",
                        actionLabel = "重新搜索",
                        onAction = { submit(state.searchQuery) },
                    )
                    !showSuggestions -> SearchIdleHint(text = "按「搜索」或捏合联想词即可查看结果", hint = "已为你隐藏热搜，专注当前输入")
                }
            }
        }
        // Suggestions float over the results (never push layout), matching the field width.
        AnimatedVisibility(
            visible = showSuggestions,
            enter = fadeIn(tween(160)) + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut(tween(120)) + shrinkVertically(shrinkTowards = Alignment.Top),
            modifier = Modifier
                .zIndex(5f)
                .padding(top = BiliTokens.HitMin + 8.dp, end = with(density) { searchButtonWidth.toDp() } + BiliTokens.GapMin),
        ) {
            SuggestionList(
                query = state.searchQuery,
                suggestions = v2.searchSuggestions,
                onPick = pickSuggestion,
            )
        }
    }
}

/**
 * Strictly vertically-centered 60 dp search capsule.
 *
 * v0.1 used PICO `TextField` inside a 60 dp row: the design-system field brings its own container min-height
 * and asymmetric top inset (reserved for a floating label), and the placeholder used a different line height
 * (25 sp body) than the input text → glyphs and caret sat visibly low/high. v0.2 draws the capsule itself and
 * uses `BasicTextField` with ONE shared [TextStyle] whose line box is trimmed and centered
 * ([LineHeightStyle.Alignment.Center] + [LineHeightStyle.Trim.Both]); both the placeholder and the inner field
 * live in a `Box(contentAlignment = CenterStart)` inside a `Row(verticalAlignment = CenterVertically)`.
 */
@Composable
internal fun CenteredSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索视频、UP 主或番剧",
    fieldModifier: Modifier = Modifier,
    leadingIcon: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    val textStyle = BiliType.body().copy(
        color = palette.primaryInk,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        lineHeightStyle = LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.Both),
    )
    Row(
        modifier = modifier
            .height(BiliTokens.HitMin)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(palette.controlFill)
            .padding(start = 22.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon) {
            BiliIcon(R.drawable.ic_bili_search, tint = palette.tertiaryInk, size = 22.dp)
            Spacer(Modifier.width(12.dp))
        }
        // Only request focus after an explicit pinch.
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier.weight(1f),
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = SolidColor(palette.pink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(text = placeholder, style = textStyle.copy(color = palette.tertiaryInk), maxLines = 1)
                    }
                    inner()
                }
            },
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            SpatialTooltipIconButton(
                label = "清空",
                icon = R.drawable.ic_bili_close,
                onClick = onClear,
                container = Color.Transparent,
                iconSize = 20.dp,
                cue = BiliCue.Close,
            )
        }
    }
}

/** Bilibili `suggest` returns `<em class="suggest_high_light">` markup; render plain text only. */
internal fun stripSuggestionMarkup(raw: String): String = raw.replace(Regex("<[^>]+>"), "").trim()

/** Highlights every case-insensitive occurrence of [query] inside [text]. */
private fun highlightMatches(text: String, query: String, highlight: SpanStyle): AnnotatedString = buildAnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) {
        append(text)
        return@buildAnnotatedString
    }
    var cursor = 0
    while (cursor < text.length) {
        val hit = text.indexOf(needle, startIndex = cursor, ignoreCase = true)
        if (hit < 0) {
            append(text.substring(cursor))
            break
        }
        append(text.substring(cursor, hit))
        withStyle(highlight) { append(text.substring(hit, hit + needle.length)) }
        cursor = hit + needle.length
    }
}

@Composable
private fun SuggestionList(query: String, suggestions: List<String>, onPick: (String) -> Unit) {
    val palette = LocalBiliPalette.current
    val highlight = SpanStyle(color = palette.pinkInk, fontWeight = FontWeight.Bold)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .biliThemedGlass(
                fill = palette.suggestionFill,
                radius = BiliTokens.CardRadius + 4.dp,
                elevation = 10.dp,
            )
            // Absorb taps on gaps/padding so clicks never leak through to cards underneath.
            .pointerInput(Unit) { detectTapGestures {} }
            // Eight rows are taller than a short window.
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        suggestions.take(8).forEach { raw ->
            val keyword = stripSuggestionMarkup(raw)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BiliTokens.HitCompact)
                    .biliClickable(radius = BiliTokens.ControlRadius) { onPick(keyword) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BiliIcon(R.drawable.ic_bili_search, tint = palette.tertiaryInk, size = 18.dp)
                Spacer(Modifier.width(14.dp))
                androidx.compose.foundation.text.BasicText(
                    text = highlightMatches(keyword, query, highlight),
                    style = BiliType.body().copy(color = palette.primaryInk),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                BiliIcon(R.drawable.ic_bili_chevron_right, tint = palette.tertiaryInk, size = 16.dp)
            }
        }
    }
}

@Composable
private fun SearchIdleHint(text: String, hint: String) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 260.dp
        Column(
            Modifier
                .fillMaxSize()
                // Inside the hot search grid the height is unbounded, and a nested scroll would crash.
                .then(if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(top = if (compact) 20.dp else 64.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(if (compact) 52.dp else 72.dp).clip(CircleShape).background(palette.controlFill),
                contentAlignment = Alignment.Center,
            ) {
                BiliIcon(R.drawable.ic_bili_search, tint = palette.secondaryInk, size = if (compact) 24.dp else 32.dp)
            }
            Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
            Text(text = text, style = BiliType.subtitle(), color = palette.primaryInk)
            Spacer(Modifier.height(6.dp))
            Text(text = hint, style = BiliType.meta(), color = palette.tertiaryInk)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentSearches(history: List<String>, actions: BiliSpaceActions, onPick: (String) -> Unit) {
    val palette = LocalBiliPalette.current
    Column(Modifier.fillMaxWidth().padding(bottom = BiliTokens.GapMin)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BiliIcon(R.drawable.ic_bili_history, tint = palette.secondaryInk, size = 22.dp)
            Spacer(Modifier.width(8.dp))
            Text(text = "最近搜索", style = BiliType.subtitle(), color = palette.primaryInk, modifier = Modifier.weight(1f))
            BiliTextButton(text = "清空", primary = false, onClick = actions::clearSearchHistory)
        }
        Spacer(Modifier.height(BiliTokens.DestructiveGap))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(BiliTokens.DestructiveGap),
            verticalArrangement = Arrangement.spacedBy(BiliTokens.GapMin),
        ) {
            history.forEach { kw ->
                Row(
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .background(palette.controlFill, CircleShape),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .biliHitTarget()
                            .biliClickable(radius = BiliTokens.PillRadius) { onPick(kw) }
                            .padding(start = 20.dp, end = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = kw,
                            style = BiliType.body(),
                            color = palette.primaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(Modifier.width(BiliTokens.DestructiveGap), contentAlignment = Alignment.Center) {
                        Spacer(Modifier.width(1.dp).height(22.dp).background(palette.hairline))
                    }
                    Box(
                        modifier = Modifier
                            .size(BiliTokens.HitMin)
                            .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Close) {
                                actions.removeSearchHistory(kw)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        BiliIcon(
                            R.drawable.ic_bili_close,
                            tint = palette.secondaryInk,
                            size = 20.dp,
                            contentDescription = "删除搜索记录 $kw",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HotSearchBoard(
    topRequest: Int,
    keywords: List<String>,
    loading: Boolean,
    failed: Boolean,
    history: List<String>,
    actions: BiliSpaceActions,
    onHistoryPick: (String) -> Unit,
    onPick: (String) -> Unit,
) {
    val palette = LocalBiliPalette.current
    val gridState = remember { LazyGridState() }
    ScrollToTopOnReselect(gridState, topRequest)
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(top = 4.dp, bottom = 32.dp, start = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GridGapH),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (history.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                RecentSearches(history, actions, onHistoryPick)
            }
        }
        if (keywords.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    loading -> SearchIdleHint(text = "输入关键词开始搜索", hint = "正在加载热搜榜")
                    failed -> BiliTextButton("热搜加载失败，点击重试", actions::refreshCurrentTab)
                    else -> SearchIdleHint(text = "输入关键词开始搜索", hint = "暂无热搜")
                }
            }
            return@LazyVerticalGrid
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)) {
                BiliIcon(R.drawable.ic_bili_popular, tint = palette.pink, size = 22.dp)
                Spacer(Modifier.width(8.dp))
                Text(text = "bilibili 热搜", style = BiliType.subtitle(), color = palette.primaryInk)
                Spacer(Modifier.width(12.dp))
                Text(text = "注视并捏合即可搜索", style = BiliType.meta(), color = palette.tertiaryInk)
            }
        }
        itemsIndexed(keywords, key = { index, kw -> "hot-$index-$kw" }) { index, keyword ->
            val rank = index + 1
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BiliTokens.HitMin)
                    .biliReadingSurface(palette.tileSurface, BiliTokens.CardRadius)
                    .biliClickable(radius = BiliTokens.CardRadius) { onPick(keyword) }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The leader carries the brand colour. The rest are plain numerals.
                Text(
                    text = "$rank",
                    style = BiliType.subtitle().copy(fontWeight = FontWeight.Bold),
                    color = when {
                        rank == 1 -> palette.pinkInk
                        rank <= 3 -> palette.primaryInk
                        else -> palette.tertiaryInk
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(30.dp),
                )
                Spacer(Modifier.width(14.dp))
                Text(text = keyword, style = BiliType.body(), color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                BiliIcon(R.drawable.ic_bili_chevron_right, tint = palette.tertiaryInk, size = 18.dp)
            }
        }
    }
}
