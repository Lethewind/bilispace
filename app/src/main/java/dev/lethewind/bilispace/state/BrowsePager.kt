package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private fun List<VideoCard>.mergePage(page: List<VideoCard>, append: Boolean) =
    (if (append) this + page else page).distinctBy { it.bvid }

private fun MainBrowseUiState.loading(tab: MainNavTab, value: Boolean) = when (tab) {
    MainNavTab.RECOMMEND -> copy(recommendLoading = value)
    MainNavTab.POPULAR -> copy(popularLoading = value)
    MainNavTab.SEARCH -> copy(searchLoading = value)
    MainNavTab.DYNAMIC -> copy(dynamicLoading = value)
    MainNavTab.LIBRARY -> copy(libraryLoading = value)
}

internal fun MainBrowseUiState.withWatchLater(cards: List<VideoCard>, synced: Boolean = true): MainBrowseUiState {
    val items = cards.distinctBy { it.bvid }
    val bvid = player.detail?.bvid
    return copy(watchLaterItems = items, watchLaterCount = items.size, watchLaterSynced = synced,
        player = player.copy(watchLaterSynced = synced, isInWatchLater = items.any { it.bvid == bvid }))
}

/** Each tab can finish in the background. A new refresh supersedes its own in-flight page. */
internal class BrowsePager(
    private val scope: CoroutineScope,
    private val api: BiliApiClient,
    private val state: MutableStateFlow<MainBrowseUiState>,
    notify: (String) -> Unit = {},
    forgetProgress: (String) -> Unit = {},
) {
    val libraryActions = LibraryActions(scope, api, state, notify, forgetProgress)
    private val jobs = mutableMapOf<MainNavTab, Job>()
    private data class Feed(
        val tab: MainNavTab,
        val library: LibrarySubTab?,
        val folderId: Long? = null,
        val category: VideoCategory? = null,
        val searchOrder: SearchOrder? = null,
        val searchDuration: SearchDuration? = null,
        val historySearch: Boolean = false,
    )
    private val folderItems = mutableMapOf<Long, List<VideoCard>>()
    private var allDynamics = emptyList<VideoCard>()
    private val pages = mutableMapOf<Feed, Int>()
    private val exhausted = mutableSetOf<Feed>()
    private var fresh = 0
    private var offset = ""
    private var historyMax = 0L
    private var viewAt = 0L
    private var submittedQuery = ""

    private var watchLaterJob: Job? = null

    // Prime the membership and count even if the account never opens the library.
    fun preloadWatchLater() {
        val current = state.value
        if (current.user == null) return
        if (current.activeTab == MainNavTab.LIBRARY && current.librarySubTab == LibrarySubTab.WATCH_LATER) return
        watchLaterJob?.cancel()
        watchLaterJob = scope.launch {
            try {
                libraryActions.loadWatchLater()
                pages[Feed(MainNavTab.LIBRARY, LibrarySubTab.WATCH_LATER)] = 1
                exhausted.add(Feed(MainNavTab.LIBRARY, LibrarySubTab.WATCH_LATER))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("watch later", e)
                state.update { it.withWatchLater(it.watchLaterItems, synced = false) }
            }
        }
    }

    private var spaceJob: Job? = null
    private var profileJob: Job? = null
    private var spacePage = 0
    private var spaceExhausted = false

    fun closeSpace() {
        profileJob?.cancel()
        spaceJob?.cancel()
        spacePage = 0
        spaceExhausted = false
        state.update {
            it.copy(upSpaceMid = null, upSpaceName = "", upSpaceQuery = "",
                upSpaceProfile = null, upProfileFailed = false, upSpaceOrder = UpSpaceOrder.PUBDATE,
                upSpaceItems = emptyList(), upSpaceLoading = false,
                errorBanner = if (it.upSpaceMid == null) it.errorBanner else null)
        }
    }

    fun openSpace(mid: Long, name: String) {
        if (mid <= 0) return
        closeSpace()
        state.update { it.copy(upSpaceMid = mid, upSpaceName = name, errorBanner = null) }
        loadUpProfile(mid, forceRefresh = false)
        loadSpace(mid, append = false)
    }

    private fun loadUpProfile(mid: Long, forceRefresh: Boolean) {
        profileJob?.cancel()
        state.update { it.copy(upProfileFailed = false) }
        profileJob = scope.launch {
            val changedFollowing = libraryActions.trackFollowWrites(mid)
            val profile = api.fetchUpProfile(mid, forceRefresh = forceRefresh)
            state.update {
                if (it.upSpaceMid == mid) it.copy(upSpaceProfile = profile?.withFollowing(changedFollowing()), upProfileFailed = profile == null) else it
            }
        }
    }

    fun retryUpProfile() {
        state.value.upSpaceMid?.let { loadUpProfile(it, forceRefresh = true) }
    }

    fun refresh() {
        val mid = state.value.upSpaceMid
        if (mid != null) {
            loadUpProfile(mid, forceRefresh = true)
            loadSpace(mid, append = false)
            return
        }
        load(append = false, refreshFolders = true, forceRefresh = true)
    }

    fun searchUpSpace(query: String) = restartSpace(query.trim(), state.value.upSpaceOrder)

    fun selectUpSpaceOrder(order: UpSpaceOrder) {
        if (order != state.value.upSpaceOrder) restartSpace(state.value.upSpaceQuery, order)
    }

    private fun restartSpace(query: String, order: UpSpaceOrder) {
        val mid = state.value.upSpaceMid ?: return
        spacePage = 0
        spaceExhausted = false
        state.update { it.copy(upSpaceQuery = query, upSpaceOrder = order, upSpaceItems = emptyList(), errorBanner = null) }
        loadSpace(mid, append = false)
    }

    private fun loadSpace(mid: Long, append: Boolean) {
        if (append && (spacePage == 0 || spaceExhausted || spaceJob?.isActive == true)) return
        spaceJob?.cancel()
        val keyword = state.value.upSpaceQuery
        val order = state.value.upSpaceOrder
        val page = if (append) spacePage + 1 else 1
        state.update { it.copy(upSpaceLoading = true, errorBanner = null) }
        spaceJob = scope.launch {
            try {
                val items = api.fetchUpSpace(mid, page, keyword, order)
                val merged = state.value.upSpaceItems.mergePage(items, append)
                spaceExhausted = items.isEmpty() || append && merged.size == state.value.upSpaceItems.size
                spacePage = page
                diagnostic("space count=${items.size}")
                state.update { it.copy(upSpaceItems = merged, errorBanner = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(errorBanner = e.uiMessage()) }
            } finally {
                if (isActive) state.update { it.copy(upSpaceLoading = false) }
            }
        }
    }

    fun cancelSearch() {
        jobs.remove(MainNavTab.SEARCH)?.cancel()
        state.update { it.copy(searchLoading = false) }
    }

    fun reset() {
        libraryActions.reset()
        watchLaterJob?.cancel()
        closeSpace()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        allDynamics = emptyList()
        offset = ""
        folderItems.clear()
        pages.clear()
        exhausted.clear()
        state.update { old ->
            MainNavTab.entries.fold(old.copy(followingUploaders = emptyList())) { s, tab -> s.loading(tab, false) }
        }
    }

    fun selectDynamicUploader(mid: Long?) {
        state.update { it.copy(selectedDynamicUploaderMid = mid, dynamicItems = dynamicsFor(mid)) }
    }

    private fun dynamicsFor(mid: Long?) =
        if (mid == null) allDynamics else allDynamics.filter { it.authorMid == mid }

    fun invalidateFavoriteFolders(folders: List<FavoriteFolderOption>, changed: Set<Long>) {
        val invalidateAll = folders.isEmpty()
        val invalidated = if (invalidateAll) folderItems.keys.toSet() else changed
        for (id in invalidated) {
            folderItems.remove(id)
            val feed = Feed(MainNavTab.LIBRARY, LibrarySubTab.FAVORITES, id)
            pages.remove(feed)
            exhausted.remove(feed)
        }
        val current = state.value
        val favorites = current.librarySubTab == LibrarySubTab.FAVORITES
        val affected = invalidateAll || current.selectedFavFolderId == null || current.selectedFavFolderId in changed
        if (favorites && affected) leaveLibrarySection()
        val updated = folders.map { FavoriteFolder(it.id, it.title, it.mediaCount) }
        state.update { it.copy(favFolders = updated, favItems = if (affected) emptyList() else it.favItems) }
        if (favorites && affected && current.activeTab == MainNavTab.LIBRARY && current.upSpaceMid == null) {
            load(refreshFolders = false)
        }
    }

    fun selectFavoriteFolder(id: Long) {
        if (state.value.selectedFavoriteFolderId == id) return
        leaveLibrarySection()
        state.update { it.copy(selectedFavFolderId = id, favItems = folderItems[id].orEmpty()) }
    }

    fun leaveLibrarySection() {
        jobs.remove(MainNavTab.LIBRARY)?.cancel()
        state.update { it.copy(libraryLoading = false, libraryAppendFailed = false, libraryHasMore = false, historyKeyword = "", historyMatches = emptyList()) }
    }

    fun searchHistory(keyword: String) {
        val query = keyword.trim()
        val current = state.value
        if (current.activeTab != MainNavTab.LIBRARY || current.librarySubTab != LibrarySubTab.HISTORY ||
            current.user == null || current.historyKeyword == query) return
        leaveLibrarySection()
        if (query.isEmpty()) {
            state.update { it.copy(errorBanner = null) }
            return loadIfEmpty()
        }
        state.update { it.copy(historyKeyword = query) }
        load()
    }

    private fun skipGuestTab(current: MainBrowseUiState): Boolean {
        val tab = current.activeTab
        if (current.user != null || (tab != MainNavTab.DYNAMIC && tab != MainNavTab.LIBRARY)) return false
        jobs.remove(tab)?.cancel()
        state.update { it.loading(tab, false).copy(errorBanner = null) }
        return true
    }

    // Startup can finish after a navigation or even a manual refresh.
    fun loadIfEmpty() {
        val current = state.value
        if (current.upSpaceMid != null || skipGuestTab(current) || jobs[current.activeTab]?.isActive == true) return
        if (current.activeTab == MainNavTab.LIBRARY && current.librarySubTab == LibrarySubTab.FAVORITES &&
            current.selectedFavoriteFolderId in folderItems) {
            val feed = Feed(MainNavTab.LIBRARY, LibrarySubTab.FAVORITES, current.selectedFavFolderId)
            state.update { it.copy(libraryHasMore = feed !in exhausted) }
            return
        }
        if (current.activeTab == MainNavTab.LIBRARY && current.librarySubTab == LibrarySubTab.BANGUMI) {
            val feed = Feed(MainNavTab.LIBRARY, LibrarySubTab.BANGUMI)
            state.update { it.copy(libraryHasMore = feed in pages && feed !in exhausted) }
        }
        val needsSync = current.activeTab == MainNavTab.LIBRARY &&
            current.librarySubTab in setOf(LibrarySubTab.HISTORY, LibrarySubTab.BANGUMI, LibrarySubTab.WATCH_LATER) &&
            pages.keys.none { it.library == current.librarySubTab && !it.historySearch }
        if (current.items().isEmpty() || needsSync) load(refreshFolders = false)
    }

    private fun MainBrowseUiState.items() = when (activeTab) {
        MainNavTab.RECOMMEND -> recommendItems
        MainNavTab.POPULAR -> popularItems
        MainNavTab.DYNAMIC -> allDynamics
        MainNavTab.SEARCH -> searchResults
        MainNavTab.LIBRARY -> when (librarySubTab) {
            LibrarySubTab.HISTORY -> if (historyKeyword.isBlank()) historyItems else historyMatches
            LibrarySubTab.BANGUMI -> followedSeasons
            LibrarySubTab.WATCH_LATER -> watchLaterItems
            LibrarySubTab.FAVORITES -> favItems
            LibrarySubTab.FOLLOWINGS -> followingUploaders
        }
    }

    fun load(append: Boolean = false, refreshFolders: Boolean = !append, forceRefresh: Boolean = false) {
        val current = state.value
        current.upSpaceMid?.let { return loadSpace(it, append) }
        if (skipGuestTab(current)) return
        val tab = current.activeTab
        val library = current.librarySubTab.takeIf { tab == MainNavTab.LIBRARY }
        var feed = Feed(
            tab = tab,
            library = library,
            historySearch = library == LibrarySubTab.HISTORY && current.historyKeyword.isNotBlank(),
            folderId = current.selectedFavoriteFolderId.takeIf { library == LibrarySubTab.FAVORITES },
            category = current.selectedCategory.takeIf { tab == MainNavTab.POPULAR },
            searchOrder = current.searchOrder.takeIf { tab == MainNavTab.SEARCH },
            searchDuration = current.searchDuration.takeIf { tab == MainNavTab.SEARCH },
        )
        // An append must never fall back to replacing page one.
        if (append && (jobs[tab]?.isActive == true || feed in exhausted ||
                feed !in pages || current.items().isEmpty())) return
        val page = if (append) pages.getValue(feed) + 1 else 1
        val keyword = current.searchQuery.trim()
        if (tab == MainNavTab.SEARCH && (!current.searchSubmitted || keyword.isEmpty() || append && submittedQuery != keyword)) return
        jobs[tab]?.cancel()
        state.update { it.loading(tab, true).copy(errorBanner = null) }
        jobs[tab] = scope.launch {
            try {
                var lastPage = false
                when (tab) {
                    MainNavTab.RECOMMEND -> {
                        val items = api.fetchRecommend(++fresh)
                        diagnostic("recommend count=${items.size}")
                        state.update { it.copy(recommendItems = it.recommendItems.mergePage(items, append)) }
                    }
                    MainNavTab.POPULAR -> {
                        val ranked = current.selectedCategory != VideoCategory.ALL
                        val items = if (ranked) api.fetchRanking(current.selectedCategory) else api.fetchPopular(page)
                        lastPage = ranked || items.isEmpty()
                        diagnostic("popular rid=${current.selectedCategory.rid} count=${items.size}")
                        state.update { it.copy(popularItems = it.popularItems.mergePage(items, append)) }
                    }
                    MainNavTab.SEARCH -> {
                        val items = api.searchVideos(keyword, page, current.searchOrder, current.searchDuration)
                        submittedQuery = keyword
                        if (items.isEmpty()) lastPage = true
                        state.update { it.copy(searchResults = it.searchResults.mergePage(items, append)) }
                    }
                    MainNavTab.DYNAMIC -> {
                        val cursor = if (append) offset else ""
                        val result = api.fetchDynamicVideos(cursor)
                        offset = result.offset
                        if (offset.isBlank() || offset == cursor) lastPage = true
                        allDynamics = allDynamics.mergePage(result.items, append)
                        val uploaders = allDynamics.distinctBy { it.authorMid }.filter { it.authorMid > 0 }
                            .map { DynamicUploaderChip(it.authorMid, it.authorName, it.authorFaceUrl) }
                        state.update { latest ->
                            val mid = latest.selectedDynamicUploaderMid?.takeIf { id -> uploaders.any { it.mid == id } }
                            latest.copy(dynamicItems = dynamicsFor(mid), dynamicUploaders = uploaders,
                                selectedDynamicUploaderMid = mid)
                        }
                    }
                    MainNavTab.LIBRARY -> when (current.librarySubTab) {
                        LibrarySubTab.HISTORY -> {
                            if (feed.historySearch) {
                                if (!append) delay(300)
                                val result = libraryActions.searchHistory(current.historyKeyword, page)
                                val merged = state.value.historyMatches.mergePage(result.items, append)
                                lastPage = !result.hasMore || append && merged.size == current.historyMatches.size
                                state.update { it.copy(historyMatches = merged) }
                            } else {
                                val result = libraryActions.loadHistory(if (append) historyMax else 0, if (append) viewAt else 0)
                                val merged = state.value.historyItems.mergePage(result.items, append)
                                lastPage = result.max == 0L || result.items.isEmpty() ||
                                    append && (result.max == historyMax && result.viewAt == viewAt ||
                                        merged.size == state.value.historyItems.size)
                                historyMax = result.max
                                viewAt = result.viewAt
                                state.update { it.copy(historyItems = merged) }
                            }
                        }
                        LibrarySubTab.BANGUMI -> {
                            val mid = current.user?.mid ?: error("请先登录")
                            val rows = api.fetchFollowedSeasons(mid, page)
                            val existing = state.value.followedSeasons
                            val previous = if (append) existing else emptyList()
                            val local = existing.associateBy { it.id }
                            val refreshed = rows.map { it.withLocalProgress(local[it.id]) }
                            val merged = (previous + refreshed).distinctBy { it.id }
                            lastPage = rows.isEmpty() || append && previous.size == merged.size
                            state.update { it.copy(followedSeasons = merged) }
                        }
                        LibrarySubTab.WATCH_LATER -> {
                            watchLaterJob?.cancel()
                            libraryActions.loadWatchLater()
                            lastPage = true
                        }
                        LibrarySubTab.FAVORITES -> {
                            val mid = current.user?.mid ?: error("请先登录")
                            val folders = if (refreshFolders || current.favoriteFolders.isEmpty()) {
                                api.fetchFavoriteFolders(mid, forceRefresh = forceRefresh)
                            } else current.favoriteFolders
                            val folder = current.selectedFavoriteFolderId?.takeIf { id -> folders.any { it.id == id } }
                                ?: folders.firstOrNull()?.id
                            feed = feed.copy(folderId = folder)
                            val items = folder?.let { api.fetchFavoriteFolderItems(it, page) }.orEmpty()
                            val merged = folderItems[folder].orEmpty().mergePage(items, append)
                            lastPage = items.isEmpty() || append && merged.size == folderItems[folder]?.size
                            if (refreshFolders) folderItems.keys.retainAll(folders.map { it.id }.toSet())
                            if (folder != null) folderItems[folder] = merged
                            state.update {
                                // A write to another folder can update counts while this page loads.
                                val latest = if (it.favFolders === current.favFolders) folders else it.favFolders
                                it.copy(favFolders = latest, selectedFavFolderId = folder, favItems = merged)
                            }
                        }
                        LibrarySubTab.FOLLOWINGS -> {
                            val mid = current.user?.mid ?: error("请先登录")
                            lastPage = libraryActions.loadFollowings(mid, page, append)
                        }
                    }
                }
                if (lastPage) exhausted.add(feed) else exhausted.remove(feed)
                pages[feed] = page
                if (library != null) state.update { it.copy(libraryHasMore = !lastPage, libraryAppendFailed = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update {
                    if (it.activeTab == tab && it.upSpaceMid == null) it.copy(errorBanner = e.uiMessage(),
                        libraryAppendFailed = if (library != null) append else it.libraryAppendFailed) else it
                }
            } finally {
                if (isActive) state.update { it.loading(tab, false) }
            }
        }
    }
}
