package dev.lethewind.bilispace.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FollowedUploader
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.LibraryViewMode
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard

/**
 * BiliSpace main spatial browse window (v0.2).
 *
 * ```
 * ┌──────┐┌────────────────────────────────────────────────────────────┐
 * │ Rail ││ 标题  [说明 | 热门分区 | 关注 UP | 我的子标签 · 筛选 · 视图]  [⟳] (账号) │  ← one 72 dp bar
 * │ 推荐 ││ [收藏夹]  only under 我的 · 收藏夹                        │
 * │ 热门 ││ ┌────┐┌────┐┌────┐┌────┐  default 4 columns (3/4/5)       │
 * │ 动态 ││ └────┘└────┘└────┘└────┘  16:10 cover · 2-line title      │
 * │ 搜索 ││ ┌────┐┌────┐┌────┐┌────┐  14 dp column / 16 dp row gaps   │
 * │ 我的 ││ └────┘└────┘└────┘└────┘                                  │
 * │ ⚙设置││                                                            │
 * │ (👤) ││  …or Settings / UP 主空间 in this slot                     │
 * └──────┘└────────────────────────────────────────────────────────────┘
 * ```
 * v0.1 call sites stay 100 % source compatible; v0.2 data comes in through the defaulted [v2] /
 * [v2Callbacks] / [embeddedVideoSurface] parameters (see `SpatialV2Contract.kt`).
 *
 * @param embeddedVideoSurface when non-null, `state.player.isOpen` and the user has NOT enabled the
 *   standalone giant-screen window, the cinema renders inside this window (with a "返回列表" button).
 */
@Composable
fun MainBrowseWindow(
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    modifier: Modifier = Modifier,
    v2: UiV2BrowseExtra = UiV2BrowseExtra(),
    v2Callbacks: UiV2Callbacks = UiV2Callbacks(),
    embeddedVideoSurface: (@Composable (Modifier) -> Unit)? = null,
) {
    // The host republishes one big state on every playback second, subtitle cue and buffering change.
    // Structural keys hand the browse tree the same instance until something it shows really changes.
    val browseState = remember(state.copy(player = IdlePlayer)) { state.copy(player = IdlePlayer) }
    val browseExtra = remember(v2.copy(player = IdlePlayerExtra)) { v2.copy(player = IdlePlayerExtra) }

    // Optimistic local mirrors: instant UI response, re-synced whenever upstream emits a new value.
    // Keep the new preference across unrelated updates from hosts that still map only v0.2 fields.
    var pinned by remember(v2.settings.alwaysShowPlayerControls) {
        mutableStateOf(v2.settings.alwaysShowPlayerControls)
    }
    var localSettings by remember(v2.settings) { mutableStateOf(v2.settings) }
    val settings = localSettings.copy(alwaysShowPlayerControls = pinned)
    var loginMethod by remember(v2.loginMethod) { mutableStateOf(v2.loginMethod) }

    SideEffect {
        SpatialUiSession.appearanceMode = settings.appearanceMode
        SpatialUiSession.alwaysShowPlayerControls = pinned
    }

    val updateSettings: (UiAppSettings) -> Unit = { next ->
        localSettings = next.copy(standaloneCinemaWindow = v2.settings.standaloneCinemaWindow)
        pinned = next.alwaysShowPlayerControls
        v2Callbacks.onSettingsChange(next)
    }
    BiliSpatialTheme(appearanceMode = settings.appearanceMode) {
        val palette = LocalBiliPalette.current
        val embeddedSurface = embeddedVideoSurface?.takeIf { state.player.isOpen && !settings.standaloneCinemaWindow }
        val embeddedPlayer = embeddedSurface != null
        val overlayHost = remember { WindowOverlayHost() }
        BoxWithConstraints(modifier.fillMaxSize().biliCinemaCanvas(palette)) {
            val windowClass = BiliWindowClass.of(maxWidth, maxHeight)
            CompositionLocalProvider(
                LocalBiliWindowClass provides windowClass,
                LocalWindowOverlayHost provides overlayHost,
            ) {
                SuppressBrowseTooltipsWhenCovered(
                    overlayHost = overlayHost,
                    covered = embeddedPlayer || state.qrLogin.visible,
                    playerOpen = state.player.isOpen,
                ) {
                    BrowseTree(
                        short = windowClass.dropsPageHeader,
                        state = browseState,
                        actions = actions,
                        v2 = browseExtra,
                        v2Callbacks = v2Callbacks,
                        settings = settings,
                        onSettingsChange = updateSettings,
                        hidden = embeddedPlayer,
                    )
                }
                if (!embeddedPlayer) {
                    WindowOverlayLayer(overlayHost)
                }
            }
            if (embeddedSurface != null) {
                CompositionLocalProvider(LocalPlayerCovered provides state.qrLogin.visible) {
                    PlayerCinemaWindow(
                        state = state.player,
                        actions = actions,
                        videoSurface = embeddedSurface,
                        modifier = Modifier.fillMaxSize(),
                        v2 = v2.player.copy(
                            hostMode = UiPlayerHostMode.EMBEDDED,
                            appearanceMode = settings.appearanceMode,
                            alwaysShowControls = pinned || v2.player.alwaysShowControls,
                        ),
                        v2Callbacks = v2Callbacks,
                    )
                }
            }
            QrLoginModal(
                state = state.qrLogin,
                onRefresh = actions::refreshQrCode,
                onDismiss = actions::dismissQrLogin,
                loginMethod = loginMethod,
                onLoginMethodChange = { method ->
                    loginMethod = method
                    v2Callbacks.onLoginMethodChange(method)
                },
                webLoginUrl = v2.webLoginUrl,
                onWebCookiesCaptured = v2Callbacks.onWebCookiesCaptured,
                lanCompanionUrl = v2.lanCompanionUrl,
                lanCompanionLoading = v2.lanCompanionLoading,
                onRefreshLanCompanion = v2Callbacks.onRefreshLanCompanion,
            )
        }
    }
}

private val IdlePlayer = PlayerUiState()
private val IdlePlayerExtra = UiV2PlayerExtra()

internal val LocalBrowseBackSuppressed = compositionLocalOf { false }

/**
 * Isolated wrapper so reading [WindowOverlayHost.active] only updates the tooltip and back-handler
 * suppression CompositionLocals for leaf readers without recomposing [BrowseTree].
 */
@Composable
private fun SuppressBrowseTooltipsWhenCovered(
    overlayHost: WindowOverlayHost,
    covered: Boolean,
    playerOpen: Boolean,
    content: @Composable () -> Unit,
) {
    val suppressed = covered || overlayHost.active != null
    CompositionLocalProvider(
        LocalSpatialTooltipsSuppressed provides suppressed,
        LocalBrowseBackSuppressed provides (suppressed || playerOpen),
        content = content,
    )
}

@Composable
private fun WindowOverlayLayer(host: WindowOverlayHost) {
    val active = host.active ?: return
    Box(Modifier.fillMaxSize()) {
        active.second()
    }
}

/**
 * Navigation rail + active page. Takes no player data, so playback ticks skip it entirely.
 *
 * [short] is the only window step the tree itself needs. Reading [LocalBiliWindowClass] here would recompose
 * the whole page at every other step too, so only the parts that use those steps read it.
 */
@Composable
private fun BrowseTree(
    short: Boolean,
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    v2: UiV2BrowseExtra,
    v2Callbacks: UiV2Callbacks,
    settings: UiAppSettings,
    onSettingsChange: (UiAppSettings) -> Unit,
    hidden: Boolean,
) {
    var searchOrder by remember(v2.searchOrder) { mutableStateOf(v2.searchOrder) }
    var popularRid by remember(v2.selectedPopularRid) { mutableIntStateOf(v2.selectedPopularRid) }
    var topRequest by remember(state.activeTab, state.settingsOpen, v2.uploaderSpace?.mid) { mutableIntStateOf(0) }
    val grids = remember(state.user?.mid) { BrowseGridStates() }
    // A refresh replaces the list. Staying deep in the old one would land at the end of the new one.
    val toTop: () -> Unit = { topRequest++ }
    val leaveOverlays: () -> Unit = {
        actions.closeSettings()
        if (v2.uploaderSpace != null) v2Callbacks.onCloseUploaderSpace()
    }
    Row(
        // Keep the grid measured at its original size without placing or hit-testing it.
        modifier = Modifier.fillMaxSize().layout { measurable, constraints ->
            val browse = measurable.measure(constraints)
            layout(browse.width, browse.height) {
                if (!hidden) browse.place(0, 0)
            }
        }.padding(horizontal = 16.dp, vertical = if (short) 10.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapMin),
    ) {
        NavRail(
            state = state,
            inUploaderSpace = v2.uploaderSpace != null && !state.settingsOpen,
            onSelectTab = { tab ->
                if (tab == state.activeTab && !state.settingsOpen && v2.uploaderSpace == null) {
                    topRequest++
                } else {
                    leaveOverlays()
                    if (tab != state.activeTab) actions.selectMainTab(tab)
                }
            },
            onOpenSettings = {
                if (v2.uploaderSpace != null) v2Callbacks.onCloseUploaderSpace()
                if (state.settingsOpen) topRequest++ else actions.openSettings()
            },
            onLogin = actions::openQrLogin,
        )
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            when {
                state.settingsOpen -> {
                    BrowseTopBar(
                        title = "设置",
                        subtitle = "外观 · 播放 · 弹幕 · 账号",
                        compact = short,
                        loading = false,
                        showRefresh = false,
                        showAccount = state.user != null,
                        user = state.user,
                        actions = actions,
                    )
                    SettingsView(
                        topRequest = topRequest,
                        settings = settings,
                        appSettings = state.settings,
                        actions = actions,
                        user = state.user,
                        onSettingsChange = onSettingsChange,
                        onLogin = actions::openQrLogin,
                        onSwitchAccount = v2Callbacks.onSwitchAccount ?: actions::openQrLogin,
                        onLogout = actions::logout,
                        imageCacheBytes = v2.imageCacheBytes,
                        onClearImageCache = v2Callbacks.onClearImageCache ?: { BiliImageCache.clear() },
                        appVersionName = v2.appVersionName,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
                v2.uploaderSpace != null -> UploaderSpaceView(
                    space = v2.uploaderSpace,
                    state = state,
                    actions = actions,
                    columns = settings.safeGridColumns,
                    onBack = v2Callbacks.onCloseUploaderSpace,
                    onSearch = v2Callbacks.onSearchUploaderSpace,
                    onOpenUploader = v2Callbacks.onOpenUploaderSpace,
                    onLoadMore = v2Callbacks.onLoadMoreUploaderVideos,
                )
                else -> {
                    val isLoggedOutGate = state.user == null &&
                        (state.activeTab == MainNavTab.LIBRARY || state.activeTab == MainNavTab.DYNAMIC)
                    val showRefresh = state.activeTab != MainNavTab.SEARCH && !isLoggedOutGate
                    val library = state.activeTab == MainNavTab.LIBRARY && state.user != null
                    // The search field is its own header. On short windows so is the guest history.
                    val hasOwnHeader = state.activeTab == MainNavTab.SEARCH ||
                        (short && state.activeTab == MainNavTab.LIBRARY && state.user == null)
                    var query by remember(state.activeTab, state.librarySubTab, state.selectedFavoriteFolderId, state.user?.mid) {
                        mutableStateOf(state.historyKeyword)
                    }
                    fun filterLibrary(value: String) {
                        query = value
                        if (state.librarySubTab == LibrarySubTab.HISTORY) actions.searchHistory(value)
                    }
                    var favViewMode by remember(state.user?.mid) { mutableStateOf(LibraryViewMode.GRID) }
                    if (library) {
                        val focus = LocalFocusManager.current
                        val browseBackSuppressed = LocalBrowseBackSuppressed.current
                        if (LocalOnBackPressedDispatcherOwner.current != null) {
                            BackHandler(enabled = !browseBackSuppressed && query.isNotEmpty()) {
                                filterLibrary("")
                                focus.clearFocus()
                            }
                        }
                        LibraryHeader(
                            state = state,
                            actions = actions,
                            query = query,
                            onChange = ::filterLibrary,
                            barHeight = if (short) 60.dp else BiliTokens.TopBarHeight,
                            favViewMode = favViewMode,
                            onFavViewModeChange = { favViewMode = it },
                        ) {
                            RefreshButton(state.isActiveTabLoading(), actions, toTop)
                            AccountCapsule(state.user, actions::openQrLogin, actions::logout, avatarOnly = true)
                        }
                    } else if (!hasOwnHeader) {
                        val filters: (@Composable (Modifier) -> Unit)? = when {
                            state.activeTab == MainNavTab.POPULAR && v2.popularCategories.isNotEmpty() -> { slot ->
                                PopularCategoryRow(
                                    categories = v2.popularCategories,
                                    selectedRid = popularRid,
                                    onSelect = { category ->
                                        if (category.rid != popularRid) {
                                            popularRid = category.rid
                                            v2Callbacks.onPopularCategorySelect(category)
                                        }
                                    },
                                    modifier = slot,
                                )
                            }
                            state.activeTab == MainNavTab.DYNAMIC && state.user != null && state.dynamicUploaders.isNotEmpty() -> { slot ->
                                DynamicUploaderRow(state, actions, slot)
                            }
                            else -> null
                        }
                        BrowseTopBar(
                            title = state.activeTab.label,
                            subtitle = if (state.activeTab == MainNavTab.LIBRARY) {
                                "本机观看历史 · 登录后解锁云端同步"
                            } else {
                                tabSubtitle(state.activeTab)
                            },
                            compact = short,
                            loading = state.isActiveTabLoading(),
                            showRefresh = showRefresh,
                            showAccount = !isLoggedOutGate,
                            user = state.user,
                            actions = actions,
                            filters = filters,
                            onRefresh = toTop,
                        )
                    }
                    ErrorBanner(message = state.errorBanner, onDismiss = actions::dismissErrorBanner)
                    when (state.activeTab) {
                        MainNavTab.SEARCH -> SearchSection(
                            topRequest = topRequest,
                            grids = grids,
                            state = state,
                            actions = actions,
                            v2 = v2,
                            v2Callbacks = v2Callbacks,
                            columns = settings.safeGridColumns,
                            searchOrder = searchOrder,
                            onSearchOrderChange = { order ->
                                searchOrder = order
                                v2Callbacks.onSearchOrderChange(order)
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            account = if (short) null else ({
                                AccountCapsule(state.user, actions::openQrLogin, actions::logout, avatarOnly = true)
                            }),
                        )
                        MainNavTab.LIBRARY -> if (state.user == null) {
                            LocalHistorySection(
                                state = state,
                                actions = actions,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                onRestoreEntry = actions::restoreLocalHistory,
                                topRequest = topRequest,
                            )
                        } else {
                            if (query.isNotBlank() && state.librarySubTab in listOf(LibrarySubTab.FAVORITES, LibrarySubTab.BANGUMI)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("仅筛选已加载的内容", style = BiliType.meta(), color = LocalBiliPalette.current.secondaryInk)
                                    if (state.libraryHasMore) {
                                        BiliTextButton(if (state.libraryAppendFailed) "重试加载" else "继续加载",
                                            actions::loadMoreCurrentTab, enabled = !state.libraryLoading)
                                    }
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                BrowseContent(topRequest, grids, state, actions, settings.safeGridColumns, v2Callbacks.onOpenUploaderSpace,
                                    libraryQuery = query, clearFilter = { filterLibrary("") }, favViewMode = favViewMode)
                            }
                        }
                        else -> Box(Modifier.weight(1f).fillMaxWidth()) {
                            BrowseContent(topRequest, grids, state, actions, settings.safeGridColumns, v2Callbacks.onOpenUploaderSpace,
                                keySuffix = if (state.activeTab == MainNavTab.POPULAR) "-$popularRid" else "")
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================================
// Navigation rail (+ settings entry) — every item carries a gaze tooltip
// =====================================================================================

@DrawableRes
private fun navIcon(tab: MainNavTab): Int = when (tab) {
    MainNavTab.RECOMMEND -> R.drawable.ic_bili_recommend
    MainNavTab.POPULAR -> R.drawable.ic_bili_popular
    MainNavTab.DYNAMIC -> R.drawable.ic_bili_dynamic
    MainNavTab.SEARCH -> R.drawable.ic_bili_search
    MainNavTab.LIBRARY -> R.drawable.ic_bili_library
}

private fun navTooltip(tab: MainNavTab): String = when (tab) {
    MainNavTab.RECOMMEND -> "首页推荐"
    MainNavTab.POPULAR -> "全站热门"
    MainNavTab.DYNAMIC -> "关注动态"
    MainNavTab.SEARCH -> "搜索"
    MainNavTab.LIBRARY -> "我的"
}

@Composable
private fun NavRail(
    state: MainBrowseUiState,
    /** An uploader's page covers the active tab. No tab is highlighted then, and any of them closes the page. */
    inUploaderSpace: Boolean,
    onSelectTab: (MainNavTab) -> Unit,
    onOpenSettings: () -> Unit,
    onLogin: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(
        modifier = Modifier
            .width(BiliTokens.RailWidth)
            .fillMaxHeight()
            // No clipping: gaze tooltips must be able to float above rail items.
            .biliThemedGlass(fill = palette.railGlass, radius = BiliTokens.WindowRadius, clipContent = false),
    ) {
        val tight = maxHeight < BiliBreakpoints.RailRegular
        val showBrand = maxHeight >= BiliBreakpoints.RailBrand
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (tight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(vertical = if (tight) 8.dp else 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (tight) 3.dp else 8.dp),
        ) {
            if (showBrand) {
                BrandMark(compact = tight)
                Spacer(Modifier.height(2.dp))
            }
            MainNavTab.entries.forEach { tab ->
                val active = !state.settingsOpen && state.activeTab == tab
                val origin = active && inUploaderSpace
                NavRailItem(
                    icon = navIcon(tab),
                    label = tab.label,
                    tooltip = if (origin) "返回${navTooltip(tab)}" else navTooltip(tab),
                    selected = active && !origin,
                    origin = origin,
                    compact = tight,
                    onClick = { onSelectTab(tab) },
                )
            }
            if (!tight) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(4.dp))
            NavRailItem(
                icon = R.drawable.ic_bili_settings,
                label = "设置",
                tooltip = "设置",
                selected = state.settingsOpen,
                compact = tight,
                onClick = onOpenSettings,
            )
            // The top bar already carries the account. A half-cut avatar at the bottom only adds noise.
            if (state.user != null && showBrand) {
                RailAccountEntry(user = state.user, onLogin = onLogin, onOpenLibrary = { onSelectTab(MainNavTab.LIBRARY) })
            }
        }
    }
}

@Composable
private fun BrandMark(compact: Boolean = false) {
    val palette = LocalBiliPalette.current
    Box(
        modifier = Modifier
            .size(if (compact) 42.dp else 46.dp)
            .clip(RoundedCornerShape(BiliTokens.ControlRadius))
            .background(palette.controlFill),
        contentAlignment = Alignment.Center,
    ) {
        BiliIcon(R.drawable.ic_bili_spark_tv, tint = palette.primaryInk, size = if (compact) 22.dp else 26.dp, contentDescription = "哔哩空间")
    }
}

@Composable
private fun NavRailItem(
    @DrawableRes icon: Int,
    label: String,
    tooltip: String,
    selected: Boolean,
    origin: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val selection by animateFloatAsState(if (selected) 1f else 0f, BiliCalmSpring, label = "rail-selection")
    SpatialTooltipBox(label = tooltip) {
        Column(
            modifier = Modifier
                .size(width = 72.dp, height = if (compact) 52.dp else 62.dp)
                .clip(RoundedCornerShape(18.dp))
                .drawBehind {
                    if (selection == 0f) return@drawBehind
                    drawRect(palette.selectFill, alpha = selection)
                    // The only brand colour in the rail: a lit dot beside the active icon.
                    drawCircle(palette.pink, 3.dp.toPx(), Offset(size.width - 13.dp.toPx(), 13.dp.toPx()), alpha = selection)
                }
                .semantics {
                    this.selected = selected
                    if (origin) stateDescription = "正在浏览 UP 主空间，点按返回"
                }
                .biliClickable(radius = 18.dp, cue = BiliCue.Select, role = Role.Tab, onClick = onClick),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BiliIcon(icon, tint = if (selected) palette.primaryInk else palette.secondaryInk, size = 24.dp, contentDescription = label)
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = BiliType.caption().copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold),
                color = if (selected) palette.primaryInk else palette.secondaryInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RailAccountEntry(user: UserProfile?, onLogin: () -> Unit, onOpenLibrary: () -> Unit) {
    val palette = LocalBiliPalette.current
    SpatialTooltipBox(label = if (user != null) "我的账号" else "登录") {
        Column(
            modifier = Modifier
                .width(72.dp)
                .biliClickable(radius = 20.dp, onClick = if (user != null) onOpenLibrary else onLogin)
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (user != null) {
                BiliAvatarImage(
                    url = user.faceUrl,
                    name = user.name,
                    size = 42.dp,
                )
                Spacer(Modifier.height(3.dp))
                Text(text = user.name, style = BiliType.caption(), color = palette.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Box(
                    modifier = Modifier.size(42.dp).clip(CircleShape).background(palette.blueSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    BiliIcon(R.drawable.ic_bili_qr, tint = palette.blue, size = 22.dp, contentDescription = "登录")
                }
                Spacer(Modifier.height(3.dp))
                Text(text = "登录", style = BiliType.caption(), color = palette.blueInk, maxLines = 1)
            }
        }
    }
}

// =====================================================================================
// Compact top bar: title · subtitle ··· [搜索] [刷新] (账号)
// =====================================================================================

// The PICO drag handle intercepts x=182..300 dp in the first 104 dp of the window.
// Reserve the space over the title so even the first scrolled tab clears the handle.
internal val tabTitleWidth = if (BuildConfig.FLAVOR == "spatial") {
    308.dp - 16.dp - BiliTokens.RailWidth - BiliTokens.GapMin - BiliTokens.GapCozy
} else 0.dp

private fun tabSubtitle(tab: MainNavTab): String = when (tab) {
    MainNavTab.RECOMMEND -> "为你精选 · 首页推荐"
    MainNavTab.POPULAR -> "全站热门 · 分区精选"
    MainNavTab.DYNAMIC -> "关注的 UP 主最新投稿"
    MainNavTab.SEARCH -> "输入即联想 · 注视热搜一键直达"
    MainNavTab.LIBRARY -> LibrarySubTab.entries.joinToString(" · ") { it.label }
}

private fun MainBrowseUiState.isActiveTabLoading(): Boolean = when (activeTab) {
    MainNavTab.RECOMMEND -> recommendLoading
    MainNavTab.POPULAR -> popularLoading
    MainNavTab.DYNAMIC -> dynamicLoading
    MainNavTab.SEARCH -> searchLoading
    MainNavTab.LIBRARY -> libraryLoading
}

@Composable
private fun BrowseTopBar(
    title: String,
    subtitle: String,
    loading: Boolean,
    showRefresh: Boolean,
    showAccount: Boolean = true,
    compact: Boolean = false,
    user: UserProfile?,
    actions: BiliSpaceActions,
    /** Page filters. They take the place of the subtitle, so a page never needs a second bar. */
    filters: (@Composable (Modifier) -> Unit)? = null,
    onRefresh: () -> Unit = {},
) {
    val palette = LocalBiliPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 64.dp else BiliTokens.TopBarHeight)
            .padding(start = 6.dp, end = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (filters != null) {
            Text(
                text = title, style = BiliType.pageTitle(), color = palette.primaryInk, maxLines = 1,
                modifier = Modifier.widthIn(min = tabTitleWidth),
            )
            filters(Modifier.weight(1f).padding(horizontal = BiliTokens.GapMin))
        } else Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            Text(text = title, style = BiliType.pageTitle(), color = palette.primaryInk, maxLines = 1)
            Spacer(Modifier.width(14.dp))
            Text(
                text = subtitle,
                style = BiliType.meta(),
                color = palette.tertiaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(bottom = 3.dp),
            )
        }
        if (showRefresh) RefreshButton(loading, actions, onRefresh)
        if (showAccount) {
            if (showRefresh) Spacer(Modifier.width(BiliTokens.GapCozy))
            AccountCapsule(user = user, onLogin = actions::openQrLogin, onLogout = actions::logout, avatarOnly = filters != null)
        }
    }
}

@Composable
private fun RefreshButton(loading: Boolean, actions: BiliSpaceActions, onRefresh: () -> Unit) {
    // Keep the State itself. Reading the angle here would recompose the whole bar every frame.
    val angle = if (loading) {
        rememberInfiniteTransition(label = "refresh-spin").animateFloat(
            0f, 360f, infiniteRepeatable(tween(BiliMotion.SpinMs, easing = LinearEasing)), label = "refresh-angle",
        )
    } else null
    SpatialTooltipIconButton(
        label = if (loading) "正在刷新" else "刷新",
        icon = R.drawable.ic_bili_refresh,
        onClick = {
            BiliImageCache.retryFailed()
            onRefresh()
            actions.refreshCurrentTab()
        },
        enabled = !loading,
        iconRotation = angle?.let { { it.value } },
    )
}

@Composable
private fun AccountCapsule(
    user: UserProfile?,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    /** Bars that also carry filters keep the avatar alone. It still opens "退出登录". */
    avatarOnly: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    if (user == null) {
        if (avatarOnly && tabTitleWidth > 0.dp && LocalBiliWindowClass.current.width == BiliWindowWidthClass.Compact) {
            SpatialTooltipIconButton("登录", R.drawable.ic_bili_qr, onLogin)
        } else {
            BiliTextButton(text = "登录", icon = R.drawable.ic_bili_qr, onClick = onLogin, accent = palette.pink)
        }
        return
    }
    var expanded by remember(user.mid) { mutableStateOf(false) }
    val logoutTransition = remember(user.mid) { MutableTransitionState(false) }
    logoutTransition.targetState = expanded
    val logoutVisible = expanded || logoutTransition.currentState || !logoutTransition.isIdle
    val windowClass = LocalBiliWindowClass.current
    // Beside "退出登录" a narrow bar has no room for the whole capsule. The avatar alone still folds it back.
    val iconOnly = avatarOnly || (logoutVisible && windowClass.foldsAccount)
    // In compact widths (< 760 dp), drop secondary level/VIP badges on the collapsed capsule so the page title stays whole.
    val compactCapsule = windowClass.width == BiliWindowWidthClass.Compact
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .heightIn(min = BiliTokens.HitMin)
                .clip(RoundedCornerShape(BiliTokens.PillRadius))
                .background(palette.controlFill)
                .semantics {
                    if (iconOnly) contentDescription = user.name
                    stateDescription = if (expanded) "账号操作已展开" else "账号操作已收起"
                }
                .biliClickable(radius = BiliTokens.PillRadius) { expanded = !expanded }
                .padding(start = 8.dp, end = if (iconOnly) 8.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BiliAvatarImage(url = user.faceUrl, name = user.name, size = 42.dp)
            if (iconOnly) return@Row
            Spacer(Modifier.width(10.dp))
            Text(
                text = user.name,
                style = BiliType.body().copy(fontWeight = FontWeight.SemiBold),
                color = palette.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (compactCapsule) 92.dp else 140.dp),
            )
            if (!compactCapsule) AccountBadges(user)
        }
        AnimatedVisibility(
            visibleState = logoutTransition,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally(),
        ) {
            Row {
                // Destructive action keeps >= 24 dp distance from the capsule (mis-pinch guard).
                Spacer(Modifier.width(BiliTokens.DestructiveGap))
                BiliTextButton(
                    text = "退出登录",
                    icon = R.drawable.ic_bili_logout,
                    primary = false,
                    cue = BiliCue.Close,
                    onClick = {
                        expanded = false
                        onLogout()
                    },
                )
            }
        }
    }
}

// =====================================================================================
// Error banner
// =====================================================================================

@Composable
internal fun ErrorBanner(message: String?, onDismiss: () -> Unit) {
    val palette = LocalBiliPalette.current
    var lastMessage by remember { mutableStateOf("") }
    if (message != null) lastMessage = message
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = BiliTokens.GapCozy)
                .biliGlassSurface(fill = palette.dangerContainer, rim = palette.danger.copy(alpha = 0.45f), radius = BiliTokens.CardRadius, clipContent = false)
                .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BiliIcon(R.drawable.ic_bili_warning, tint = palette.danger, size = 22.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                text = lastMessage,
                style = BiliType.body(),
                color = palette.primaryInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(BiliTokens.GapMin))
            SpatialTooltipIconButton(label = "关闭提示", icon = R.drawable.ic_bili_close, onClick = onDismiss, cue = BiliCue.Close, container = Color.Transparent)
        }
    }
}

// =====================================================================================
// Content router (推荐 / 热门 / 动态 / 我的)
// =====================================================================================

private data class TabContent(
    val key: String,
    val items: List<VideoCard>,
    val loading: Boolean,
    val showProgress: Boolean,
    val emptyTitle: String,
    val emptyHint: String,
    @DrawableRes val emptyIcon: Int,
    val creators: List<FollowedUploader> = emptyList(),
)

private fun MainBrowseUiState.resolveContent(): TabContent = when (activeTab) {
    MainNavTab.RECOMMEND -> TabContent("recommend", recommendItems, recommendLoading, false, "暂时没有推荐", "刷新一下，换一批好看的", R.drawable.ic_bili_recommend)
    MainNavTab.POPULAR -> TabContent("popular", popularItems, popularLoading, false, "热门列表为空", "稍后再来看看全站热点", R.drawable.ic_bili_popular)
    MainNavTab.DYNAMIC -> TabContent("dynamic-$selectedDynamicUploaderMid", dynamicItems, dynamicLoading, false, "关注的 UP 主还没有新投稿", "去推荐页发现更多宝藏 UP 主吧", R.drawable.ic_bili_dynamic)
    MainNavTab.SEARCH -> TabContent("search", searchResults, searchLoading, false, "没有找到相关视频", "换个关键词试试", R.drawable.ic_bili_search)
    MainNavTab.LIBRARY -> when (librarySubTab) {
        LibrarySubTab.BANGUMI -> TabContent("bangumi", emptyList(), libraryLoading, true,
            "还没有追番", "追过的番剧和国创会出现在这里", R.drawable.ic_bili_spark_tv)
        LibrarySubTab.HISTORY -> TabContent("history", if (historyKeyword.isBlank()) historyItems else historyMatches, libraryLoading, true, "还没有观看记录", "看过的视频会出现在这里，并记住进度", R.drawable.ic_bili_history)
        LibrarySubTab.WATCH_LATER -> TabContent("later", watchLaterItems, libraryLoading, true, "稍后再看是空的", "播放时点一下「稍后再看」即可收藏到这里", R.drawable.ic_bili_watch_later)
        LibrarySubTab.FAVORITES -> TabContent(
            "fav-${selectedFavoriteFolderId ?: favoriteFolders.firstOrNull()?.id ?: 0L}",
            favItems,
            libraryLoading,
            false,
            if (favoriteFolders.isEmpty()) "还没有收藏夹" else "这个收藏夹是空的",
            "在哔哩哔哩 App 中收藏的视频会同步到这里",
            R.drawable.ic_bili_star,
        )
        LibrarySubTab.FOLLOWINGS -> TabContent("followings", emptyList(), libraryLoading, false, "还没有关注的 UP 主", "关注喜欢的创作者后，会出现在这里", R.drawable.ic_bili_dynamic, followingUploaders)
    }
}

@Composable
private fun BrowseContent(
    topRequest: Int,
    grids: BrowseGridStates,
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    columns: Int,
    onOpenUploader: (Long, String) -> Unit,
    keySuffix: String = "",
    libraryQuery: String = "",
    clearFilter: () -> Unit = {},
    favViewMode: LibraryViewMode = LibraryViewMode.GRID,
) {
    val requiresLogin = state.user == null && (state.activeTab == MainNavTab.DYNAMIC || state.activeTab == MainNavTab.LIBRARY)
    if (requiresLogin) {
        LoginRequiredState(tab = state.activeTab, onLogin = actions::openQrLogin)
        return
    }
    val content = state.resolveContent()
    val filtering = libraryQuery.isNotBlank()
    val historySearch = content.key == "history" && state.historyKeyword.isNotBlank()
    val videos = remember(content.items, libraryQuery, historySearch) {
        if (historySearch) content.items else filterLibraryVideos(content.items, libraryQuery)
    }
    val gridState = if (filtering) remember(content.key, libraryQuery) { LazyGridState() }
        else grids.of(content.key + keySuffix)
    if (content.key == "bangumi" && state.followedSeasons.isNotEmpty()) {
        ScrollToTopOnReselect(gridState, topRequest)
        BangumiGrid(state, gridState, libraryQuery, actions, clearFilter)
        return
    }
    if (content.items.isEmpty() && content.creators.isEmpty()) SideEffect { grids.forget(content.key + keySuffix) }
    ScrollToTopOnReselect(gridState, topRequest)
    when {
        content.creators.isNotEmpty() -> FollowingGrid(
            content.creators, content.loading, gridState, actions,
        )
        content.loading && content.items.isEmpty() -> SkeletonGrid(columns)
        filtering && videos.isEmpty() && state.errorBanner == null -> EmptyState(
            icon = R.drawable.ic_bili_search,
            title = "没有匹配的视频",
            hint = "试试其他标题或 UP 主",
            actionLabel = "清空筛选",
            onAction = clearFilter,
        )
        content.items.isEmpty() && state.errorBanner != null -> LoadFailedState {
            BiliImageCache.retryFailed()
            actions.refreshCurrentTab()
        }
        content.items.isEmpty() -> EmptyState(
            icon = content.emptyIcon,
            title = content.emptyTitle,
            hint = content.emptyHint,
            actionLabel = "刷新",
            onAction = {
                BiliImageCache.retryFailed()
                actions.refreshCurrentTab()
            },
        )
        state.activeTab == MainNavTab.LIBRARY &&
            state.librarySubTab == LibrarySubTab.FAVORITES &&
            favViewMode == LibraryViewMode.VINYL -> {
            VinylRecordShelf(
                items = videos,
                topRequest = topRequest,
                appendFailed = !filtering && state.libraryAppendFailed,
                loadingMore = content.loading,
                onWatch = actions::openVideo,
                onListenAudioOnly = actions::openVideoAudioOnly,
                onOpenUploader = onOpenUploader,
                onLoadMore = { if (!filtering) actions.loadMoreCurrentTab() },
            )
        }
        else -> {
            VideoGrid(
                items = videos,
                removal = if (state.activeTab != MainNavTab.LIBRARY) null else when (state.librarySubTab) {
                    LibrarySubTab.WATCH_LATER -> CardRemoval("移出稍后再看", actions::removeFromWatchLater)
                    LibrarySubTab.HISTORY -> CardRemoval("删除记录", actions::removeHistoryItem)
                    else -> null
                },
                columns = columns,
                loadingMore = content.loading,
                showProgress = content.showProgress,
                gridState = gridState,
                watchLaterItems = state.watchLaterItems,
                watchLaterSynced = state.user == null || state.watchLaterSynced,
                actions = actions,
                onOpenUploader = onOpenUploader,
                onOpen = if (state.activeTab == MainNavTab.LIBRARY && state.librarySubTab == LibrarySubTab.WATCH_LATER)
                    actions::openWatchLaterVideo else actions::openVideo,
                onLoadMore = { if (!filtering || historySearch) actions.loadMoreCurrentTab() },
            )
        }
    }
}
