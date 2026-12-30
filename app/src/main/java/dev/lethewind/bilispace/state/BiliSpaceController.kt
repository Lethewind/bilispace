package dev.lethewind.bilispace.state

import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.lethewind.bilispace.VideoLink
import dev.lethewind.bilispace.cinema.createStageHost
import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.cinema.CinemaStageHost
import dev.lethewind.bilispace.cinema.CinemaWindow
import dev.lethewind.bilispace.cinema.CinemaWindows
import dev.lethewind.bilispace.cinema.StageSession
import dev.lethewind.bilispace.cinema.mixed
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.AvcFallbacks
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.player.QualitySwitchUnavailable
import dev.lethewind.bilispace.player.SpatialAudioSettings
import dev.lethewind.bilispace.ui.BiliImageCache
import dev.lethewind.bilispace.ui.qualityLabel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val PLAYER_WINDOW_ID = "bilispace_player_window"
const val PLAYER_WINDOW_TAG = "cinema"
private val bvidPattern = Regex("BV1[0-9A-Za-z]{9}")

internal fun Exception.uiMessage() = when (this) {
    is QualitySwitchUnavailable -> "新画质暂未就绪，请稍后重试"
    is BiliApiException -> message ?: "请求失败"
    is java.io.IOException -> "网络连接失败，请重试"
    else -> "数据加载失败，请重试"
}.also { diagnostic("request", this) }

/** Shared by the two window compositions. Actions and state transitions run on Main. */
class BiliSpaceController internal constructor(
    private val context: Context,
    private val mediaFactory: (Context, BiliCookieStore, () -> Unit) -> BiliMediaPlayerController =
        ::BiliMediaPlayerController,
    private val stageFactory: (Context, CoroutineScope, (Boolean) -> Unit) -> CinemaStageHost =
        ::createStageHost,
    private val windows: PlayerWindows = createPlayerWindows(context),
    apiFactory: (BiliCookieStore) -> BiliApiClient,
) : BiliSpaceActions {
    constructor(context: Context) : this(context, apiFactory = { BiliApiClient(it) }) {
        DiagnosticsHook.sink?.onState(state)
        if (context is Application) {
            val callbacks = AppPlaybackLifecycle(this)
            context.registerActivityLifecycleCallbacks(callbacks)
            context.registerComponentCallbacks(callbacks)
        }
    }

    private val cookies = BiliCookieStore(context)
    private val api = apiFactory(cookies)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = BiliSettingsStore(context)
    private val history = SearchHistoryStore(context)
    private val localHistory = LocalHistoryStore(context)
    private var notesStore = VideoNotesStore(context, deferInitialRead = true)
    private val notesMutex = Mutex()
    internal var notesIoDispatcher: CoroutineDispatcher = Dispatchers.IO
    private var notesLoadJob: Job? = null
    private val activeNotesJobs = mutableListOf<Job>()
    private val mutable = MutableStateFlow(store.load().let { saved ->
        // The first feed waits for the anonymous session. Until then the page is loading, not empty.
        MainBrowseUiState(settings = saved, searchHistory = history.load(), localHistory = localHistory.entries,
            recommendLoading = true,
            player = PlayerUiState(playbackLoopMode = saved.playbackLoopMode, videoAspectMode = saved.videoAspectMode))
    })
    val state = mutable.asStateFlow()
    internal val backLayers = BackLayerRegistry(scope, state, this)
    // Both existing player layouts use the add callback for the membership button.
    internal val windowActions = object : BiliSpaceActions by this {
        override fun addToWatchLater() = toggleWatchLater()
    }
    private val resumeStore = PlaybackResumeStore(context)
    private val libraryStore = LibraryStore(context)
    private val pager: BrowsePager = BrowsePager(scope, api, mutable, ::notifyUser, resumeStore::forgetVideo)
    private var seasonJob: Job? = null
    private var seasonGeneration = 0L
    private val imageCache: ImageCacheCoordinator = ImageCacheCoordinator(context, scope, mutable)
    private val suggestions = SearchSuggestions(scope, api::fetchSearchSuggestions) { items ->
        mutable.update { it.copy(searchSuggestions = items) }
    }
    private val login: LoginSession = LoginSession(scope, mutable, cookies, { LanLoginCompanionServer(context) },
        apiFactory) { user ->
        bootstrap?.cancel()
        changeAccount(user)
    }
    private var launchOwner: Any? = null
    private var finishAfterCinema = false
    private var reopenMainAfterCinema = false
    private val hiddenWindows = MutableStateFlow(false)
    internal val cinemaWindowsHidden = hiddenWindows.asStateFlow()
    private val stage = stageFactory(context, scope) { failed ->
        player {
            val next = copy(theaterStageActive = false, cinemaPending = false)
            if (failed && isOpen) next.withToast("影院切换失败") else next
        }
        val finishedWindow = finishAfterCinema
        finishAfterCinema = false
        if (reopenMainAfterCinema) {
            reopenMainAfterCinema = false
            runCatching {
                val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                diagnostic("cinema main window relaunched")
            }.onFailure { diagnostic("cinema main window relaunch failed", it) }
        } else if (finishedWindow && current.inMainWindow) {
            closePlayer()
        }
        runCatching { windows.sync(current) }.onFailure {
            diagnostic("restore window", it)
            if (current.isOpen) {
                val restored = store.save(settings.copy(detachedPlayerWindow = windows.detached))
                mutable.update { state ->
                    state.copy(settings = restored, player = state.player.copy(inMainWindow = !windows.detached))
                }
                notifyWindowFailure()
            }
        }
    }.also { host ->
        host.onStateChanged = { phase ->
            val presenting = phase == CinemaStageHost.State.Presenting
            player {
                if (!isOpen) this else copy(
                    theaterStageActive = presenting,
                    cinemaPending = !presenting && phase != CinemaStageHost.State.Idle,
                )
            }
        }
    }
    private val settings get() = state.value.settings
    private val playback = PlaybackUpdates(mutable)
    val playbackPositionMs: StateFlow<Long> = playback.positionMs
    private val timeline get() = playback.timeline
    private val foreground = ForegroundTracker()
    private val visibility = PlaybackVisibility()
    private val continuity = PlaybackContinuity(scope, mutable, resumeStore,
        { media?.playback?.value }, seek = { media?.seekTo(it) },
        // Autoplay is independent of the tab left visible behind the player.
        open = { card, continueWatchLater ->
            openVideo(
                card,
                fromWatchLater = false,
                allowContinueQueue = continueWatchLater,
                startAudioOnly = current.audioOnlyMode,
            )
        },
        pause = {
            visibility.reset()
            pauseOnLoad = current.loading
            media?.pause()
        },
        replay = {
            // A loop is not a manual seek. Keep the end guard until playback resumes.
            media?.seekTo(0)
            media?.resume()
        },
        onProgress = ::recordLocalProgress,
        onOutroReached = { controls.onPlaybackEnded() })
    private val partAssets: PlayerPartAssetsCoordinator = PlayerPartAssetsCoordinator(
        api = api,
        state = mutable,
        windowScope = { windowScope },
        playback = playback,
        playbackPositionMs = playbackPositionMs,
    )
    private val interactions: PlayerInteractionCoordinator = PlayerInteractionCoordinator(
        api = api,
        state = mutable,
        windowScope = { windowScope },
        playbackPositionMs = playbackPositionMs,
        libraryActions = pager.libraryActions,
        onInvalidateFavoriteFolders = pager::invalidateFavoriteFolders,
        onOpenQrLogin = ::openQrLogin,
        onAppendSelfDanmaku = partAssets::appendSelfDanmaku,
    )
    private val controls: PlayerControlsCoordinator = PlayerControlsCoordinator(
        state = mutable,
        playbackPositionMs = playbackPositionMs,
        playback = playback,
        visibility = visibility,
        continuity = continuity,
        media = { media },
        notifyUser = ::notifyUser,
        selectPart = ::selectPart,
    )
    private var pauseOnLoad = false
    private var historyPositionMs = 0L
    private var bootstrap: Job? = null
    private var windowScope: CoroutineScope? = null
    private var openedCard: VideoCard? = null
    private var openedLink: VideoLink? = null
    private var streamJob: Job? = null
    private var requestedQn = 0
    private var heartbeat: Job? = null
    private var sessionCounter = 0L
    internal var cacheIoDispatcher: CoroutineDispatcher
        get() = imageCache.dispatcher
        set(value) { imageCache.dispatcher = value }
    internal fun setNotesStoreForTest(store: VideoNotesStore) {
        notesStore = store
    }
    internal suspend fun awaitNotesIoForTest() {
        while (true) {
            val pending = activeNotesJobs.filter { it.isActive }
            if (pending.isEmpty()) break
            pending.joinAll()
        }
    }
    private val avcFallbacks = AvcFallbacks()
    var media: BiliMediaPlayerController? = null
        private set

    internal fun onForegroundTokenStarted(token: Any) {
        if (foreground.start(token)) onStart()
    }

    internal fun onForegroundTokenStopped(token: Any) {
        if (foreground.stop(token)) onStop()
    }

    internal fun onStart() {
        if (visibility.start() && current.isOpen) media?.resume()
        if (state.value.settingsOpen) imageCache.scheduleRefresh()
    }

    internal fun onStop() {
        visibility.stop()
        cancelUpNext()
        media?.let(visibility::pauseIfNeeded)
    }

    private val current get() = state.value.player
    private fun player(change: PlayerUiState.() -> PlayerUiState) {
        mutable.update { it.copy(player = it.player.change()) }
    }

    init {
        // The stored switch applies before the first decoder exists.
        SpatialAudioSettings.current = SpatialAudioSettings.current.copy(enabled = settings.spatialAudio)
        scope.launch {
            state.map { s ->
                s.user?.let { LibrarySnapshot(it.mid, s.historyItems, s.watchLaterItems, s.followedSeasons, s.librarySubTab) }
            }.distinctUntilChanged().filterNotNull().collect(libraryStore::save)
        }
        bootstrap = scope.launch {
            try {
                val user = api.bootstrapAnonymous()
                resumeStore.selectAccount(user?.mid)
                val initial = state.value.copy(user = user, player = current.copy(gestureSession = ++sessionCounter,
                    accountMid = user?.mid, watchLaterSynced = user == null))
                mutable.value = if (user == null) initial else libraryStore.restore(initial)
                interactions.refreshRelation()
                if (user != null && current.streamInfo != null) {
                    val video = current.detail
                    val part = current.currentPart
                    if (video != null && part != null) startHeartbeat(video.aid, part.cid)
                }
                pager.preloadWatchLater()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.update { if (it.upSpaceMid == null) it.copy(errorBanner = e.uiMessage()) else it }
            }
            pager.loadIfEmpty()
            // Nothing was requested for the feed if the viewer already moved on. Returning to it loads it.
            mutable.update {
                if (it.activeTab == MainNavTab.RECOMMEND && it.upSpaceMid == null) it else it.copy(recommendLoading = false)
            }
            loadKeywords()
        }
    }

    private var hotKeywordsJob: Job? = null

    private fun loadKeywords(forceRefresh: Boolean = false) {
        hotKeywordsJob?.cancel()
        mutable.update { it.copy(hotKeywordsLoading = true, hotKeywordsFailed = false) }
        hotKeywordsJob = scope.launch {
            try {
                val words = api.fetchHotKeywords(forceRefresh)
                mutable.update { it.copy(hotKeywords = words, hotKeywordsLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(hotKeywordsLoading = false, hotKeywordsFailed = true) }
            }
        }
    }

    override fun openSettings() {
        dismissSeason()
        imageCache.openSettings()
    }
    override fun closeSettings() = mutable.update { it.copy(settingsOpen = false) }
    fun refreshCacheSize(): Long = imageCache.refreshCacheSize()
    internal suspend fun awaitCacheIoForTest() = imageCache.awaitIoForTest()
    override fun clearImageCache() = imageCache.clearImageCache()

    override fun updateSettings(transform: (AppSettings) -> AppSettings) = applySettings(transform(settings))
    override fun resetSettingsToDefault() = applySettings(AppSettings(), reset = true)

    private fun applySettings(value: AppSettings, reset: Boolean = false) {
        val old = settings
        var windowFailed = false
        if (!stage.active && current.isOpen && current.inMainWindow == value.detachedPlayerWindow) {
            try {
                windows.sync(current.copy(inMainWindow = !value.detachedPlayerWindow))
            } catch (e: Exception) {
                diagnostic("window switch", e)
                windowFailed = true
            }
        }
        val next = store.save(if (windowFailed) value.copy(detachedPlayerWindow = windows.detached) else value)
        if (next.spatialAudio != old.spatialAudio) {
            val player = media
            if (player == null) {
                SpatialAudioSettings.current = SpatialAudioSettings.current.copy(enabled = next.spatialAudio)
            } else {
                player.setSpatialAudio(next.spatialAudio)
            }
        }
        if (next.playbackLoopMode != PlaybackLoopMode.AUTO_NEXT ||
            old.autoPlayRelated && !next.autoPlayRelated) cancelUpNext()
        val filtered = partAssets.filterDanmakuIfNeeded(old.danmakuSettings, next.danmakuSettings)
        val resetQuality = reset && (current.selectedQn != next.defaultQualityQn || streamJob?.isActive == true)
        mutable.update { it.copy(settings = next, player = it.player.copy(
            inMainWindow = !it.player.isOpen || !next.detachedPlayerWindow,
            playbackSpeed = if (reset) next.defaultSpeed else it.player.playbackSpeed,
            selectedQn = if (reset && it.player.streamInfo == null) next.defaultQualityQn else it.player.selectedQn,
            playbackLoopMode = next.playbackLoopMode,
            videoAspectMode = next.videoAspectMode,
            danmakuSettings = next.danmakuSettings, danmakuList = filtered,
            danmakuFilteredEmpty = partAssets.hasDanmaku && filtered.isEmpty(),
            subtitlesEnabled = next.subtitlesEnabled,
            subtitleText = timeline.text(playbackPositionMs.value, next.subtitlesEnabled),
            sponsorBlockEnabled = next.sponsorBlockEnabled,
            cinemaEnvironment = next.cinemaEnvironment, cinemaScreenScale = next.cinemaScreenScale,
        )) }
        if (reset) media?.setSpeed(next.defaultSpeed)
        if (resetQuality) {
            selectQuality(next.defaultQualityQn)
        } else if (old.streamPreferencesDiffer(next) && current.streamInfo != null) {
            // Preserve an in-flight quality choice; otherwise reuse the current DASH manifest.
            if (current.loading) selectQuality(requestedQn)
            else selectQuality(current.selectedQn, current.streamInfo)
        }
        if (reset || old.videoAspectMode != next.videoAspectMode) media?.setAspectMode(next.videoAspectMode)
        if (stage.active && old.cinemaEnvironment.mixed != next.cinemaEnvironment.mixed) {
            stage.switchStyle(next.cinemaEnvironment.mixed)
        }
        if (windowFailed) notifyWindowFailure()
        if (old.subtitlesEnabled != next.subtitlesEnabled || old.sponsorBlockEnabled != next.sponsorBlockEnabled) {
            partAssets.loadExtras()
        }
    }

    private fun notifyWindowFailure() =
        notifyUser(if (windows.detached) "窗口切换失败，当前为独立窗口" else "窗口切换失败，当前为内嵌窗口")

    override fun toggleStatsOverlay() = player { copy(statsOverlayVisible = !statsOverlayVisible) }

    override fun setVideoAspectMode(mode: VideoAspectMode) {
        updateSettings { it.copy(videoAspectMode = mode) }
        notifyUser("画面比例：${mode.label}")
    }

    override fun cycleVideoAspectMode() {
        val modes = VideoAspectMode.entries
        setVideoAspectMode(modes[(settings.videoAspectMode.ordinal + 1) % modes.size])
    }

    override fun setPlaybackLoopMode(mode: PlaybackLoopMode) {
        updateSettings { it.copy(playbackLoopMode = mode) }
        notifyUser("播放模式已切换为${mode.label}")
    }

    override fun cyclePlaybackLoopMode() = setPlaybackLoopMode(when (settings.playbackLoopMode) {
        PlaybackLoopMode.AUTO_NEXT -> PlaybackLoopMode.SINGLE_LOOP
        PlaybackLoopMode.SINGLE_LOOP -> PlaybackLoopMode.PAUSE_AFTER
        PlaybackLoopMode.PAUSE_AFTER -> PlaybackLoopMode.AUTO_NEXT
    })

    override fun setSleepTimer(option: SleepTimerOption) = continuity.setSleepTimer(option)

    private fun notifyUser(message: String) {
        if (current.isOpen) player { withToast(message) }
        else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    internal val hasCinemaSession get() = stage.active

    internal fun launchCreated(owner: Any) {
        launchOwner = owner
        finishAfterCinema = false
        reopenMainAfterCinema = false
    }

    internal fun launchFinished(owner: Any) {
        if (launchOwner !== owner) return
        launchOwner = null
        diagnostic("cinema launch destroy finishing=true active=${stage.active}")
        when {
            stage.current?.claimed == true || hiddenWindows.value -> reopenMainAfterCinema = true
            stage.active -> finishAfterCinema = true
            else -> closePlayer()
        }
    }

    internal fun prepareCinemaWindows(
        session: StageSession,
        owner: Any,
        setVisible: (CinemaWindow, Boolean) -> Boolean,
    ) {
        check(session === stage.current && session.owns(owner) && session.opened.isCompleted)
        session.windows = CinemaWindows(
            detached = windows.detached,
            setVisible = { window, visible ->
                val result = setVisible(window, visible)
                session.log("window visibility window=$window visible=$visible accepted=$result")
                result
            },
            onHidden = { hiddenWindows.value = it },
            onRestoreFailure = { window ->
                when (window) {
                    CinemaWindow.Main -> reopenMainAfterCinema = true
                    CinemaWindow.Player -> windows.disposed()
                }
            },
        )
    }

    internal fun logCinemaLifecycle(event: String) {
        stage.current?.log(event)
    }

    internal fun claimCinemaSession(id: String?, mixed: Boolean, owner: Any) =
        stage.claimSession(id, mixed, owner)

    override fun enterCinemaStage() = enterCinemaStageFrom(context)

    internal fun enterCinemaStageFrom(source: Context) {
        if (stage.active) {
            logCinemaLifecycle("enter busy phase=${stage.state}")
            notifyUser(when (stage.state) {
                CinemaStageHost.State.Presenting -> "已在影院中"
                CinemaStageHost.State.Closing, CinemaStageHost.State.Recovery -> "影院正在退出，请在影院内重试返回"
                else -> "影院正在打开，按返回键可取消"
            })
            return
        }
        if (media == null || !current.isOpen) {
            diagnostic("cinema enter unavailable")
            notifyUser("请先打开视频")
            return
        }
        diagnostic("cinema enter accepted mixed=${settings.cinemaEnvironment.mixed}")
        player { copy(audioOnlyMode = false).withToast("正在打开影院，按返回键可取消") }
        stage.show(settings.cinemaEnvironment.mixed, source)
    }

    override fun exitCinemaStage() = stage.exit()

    override fun setVideo3dMode(mode: Video3dMode) = player { copy(video3dMode = mode) }
    override fun setCinemaEnvironment(env: CinemaEnvironment) = updateSettings { it.copy(cinemaEnvironment = env) }
    override fun setCinemaScreenScale(scale: Float) = updateSettings { it.copy(cinemaScreenScale = scale) }
    override fun toggleSubtitles() = updateSettings { it.copy(subtitlesEnabled = !it.subtitlesEnabled) }
    override fun toggleSponsorBlock() {
        updateSettings { it.copy(sponsorBlockEnabled = !it.sponsorBlockEnabled) }
        notifyUser(if (settings.sponsorBlockEnabled) "已开启自动跳过恰饭" else "已关闭自动跳过恰饭")
    }

    override fun selectCategory(category: VideoCategory) {
        dismissSeason()
        diagnostic("category rid=${category.rid}")
        if (category == state.value.selectedCategory) return selectMainTab(MainNavTab.POPULAR)
        pager.closeSpace()
        mutable.update { it.copy(activeTab = MainNavTab.POPULAR, settingsOpen = false,
            selectedCategory = category, popularItems = emptyList()) }
        pager.load()
    }

    override fun openUpSpace(mid: Long, name: String) {
        if (mid <= 0) return
        dismissSeason()
        if (current.inMainWindow) closePlayer()
        pager.openSpace(mid, name)
    }

    override fun retryUpProfile() = pager.retryUpProfile()
    override fun searchUpSpace(query: String) = pager.searchUpSpace(query)
    override fun selectUpSpaceOrder(order: UpSpaceOrder) = pager.selectUpSpaceOrder(order)
    override fun toggleFollowUpSpace() = pager.libraryActions.toggleFollowUpSpace()
    override fun closeUpSpace() = pager.closeSpace()

    override fun selectMainTab(tab: MainNavTab) {
        if (tab != MainNavTab.LIBRARY) {
            dismissSeason()
            if (state.value.historyKeyword.isNotBlank()) pager.leaveLibrarySection()
        }
        pager.closeSpace()
        mutable.update { it.copy(activeTab = tab, settingsOpen = false, errorBanner = null) }
        if (tab == MainNavTab.SEARCH && !state.value.searchSubmitted && state.value.hotKeywords.isEmpty()) {
            loadKeywords()
        }
        pager.loadIfEmpty()
    }

    override fun refreshCurrentTab() {
        BiliImageCache.retryFailed()
        val snapshot = state.value
        if (snapshot.upSpaceMid == null && snapshot.activeTab == MainNavTab.SEARCH && !snapshot.searchSubmitted) {
            loadKeywords(forceRefresh = true)
        }
        pager.refresh()
    }

    override fun loadMoreCurrentTab() = pager.load(append = true)
    override fun updateSearchQuery(query: String) {
        pager.cancelSearch()
        mutable.update { it.copy(searchQuery = query, searchSubmitted = false, searchResults = emptyList()) }
        suggestions.update(query)
    }

    override fun selectSearchOrder(order: SearchOrder) {
        if (order == state.value.searchOrder) return
        mutable.update { it.copy(searchOrder = order) }
        if (state.value.searchSubmitted) submitSearch(state.value.searchQuery)
    }

    override fun selectSearchDuration(duration: SearchDuration) {
        if (duration == state.value.searchDuration) return
        mutable.update { it.copy(searchDuration = duration) }
        val search = state.value
        if (search.searchSubmitted && search.searchQuery.isNotBlank()) submitSearch(search.searchQuery)
    }

    override fun searchTag(tag: String) {
        val clean = tag.trim().ifEmpty { return }
        if (current.isOpen && current.inMainWindow) closePlayer()
        submitSearch(clean)
    }

    override fun submitSearch(query: String) {
        if (query.isBlank()) return
        dismissSeason()
        suggestions.cancel()
        pager.closeSpace()
        val entries = history.record(query)
        mutable.update { it.copy(activeTab = MainNavTab.SEARCH, settingsOpen = false, searchQuery = query.trim(),
            searchHistory = entries,
            searchSubmitted = true, searchSuggestions = emptyList(), searchResults = emptyList()) }
        pager.load()
    }

    override fun removeSearchHistory(keyword: String) {
        val entries = history.remove(keyword)
        mutable.update { it.copy(searchHistory = entries) }
    }

    override fun clearSearchHistory() {
        val entries = history.clear()
        mutable.update { it.copy(searchHistory = entries) }
    }

    override fun selectLibrarySubTab(tab: LibrarySubTab) {
        if (tab != state.value.librarySubTab) {
            dismissSeason()
            pager.leaveLibrarySection()
        }
        mutable.update { it.copy(librarySubTab = tab) }
        selectMainTab(MainNavTab.LIBRARY)
    }

    override fun searchHistory(keyword: String) = pager.searchHistory(keyword)

    override fun dismissSeason() {
        seasonGeneration++
        seasonJob?.cancel()
        seasonJob = null
        mutable.update { it.copy(selectedSeason = null, loadingSeasonId = null) }
    }

    override fun openSeason(season: FollowedSeason, resume: Boolean) {
        val mid = state.value.user?.mid ?: return
        dismissSeason()
        val generation = seasonGeneration
        val session = current.gestureSession
        val origin = state.value
        fun stillCurrent(): Boolean {
            val now = state.value
            return generation == seasonGeneration && now.user?.mid == mid && now.loadingSeasonId == season.id &&
                now.activeTab == origin.activeTab && now.librarySubTab == origin.librarySubTab &&
                !now.settingsOpen && now.upSpaceMid == null && session == current.gestureSession
        }
        mutable.update { it.copy(loadingSeasonId = season.id, errorBanner = null) }
        seasonJob = scope.launch {
            try {
                val detail = api.fetchSeason(season)
                ensureActive()
                if (!stillCurrent()) return@launch
                if (resume) {
                    val progress = detail.follow ?: season
                    val index = detail.episodes.indexOfFirst { it.episodeId == progress.episodeId }
                    val episode = if (progress.positionSec < 0) detail.episodes.getOrNull(index + 1)
                        ?: detail.episodes.last() else detail.episodes.getOrNull(index) ?: detail.episodes.first()
                    val seconds = if (episode.episodeId == progress.episodeId) progress.positionSec.coerceAtLeast(0) else 0
                    openVideo(detail.episodeCard(episode, seconds))
                } else {
                    mutable.update { it.copy(selectedSeason = detail) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stillCurrent()) mutable.update { it.copy(errorBanner = e.uiMessage()) }
            } finally {
                if (generation == seasonGeneration) mutable.update { it.copy(loadingSeasonId = null) }
            }
        }
    }

    override fun selectDynamicUploader(mid: Long?) = pager.selectDynamicUploader(mid)

    override fun selectFavFolder(folderId: Long) {
        pager.selectFavoriteFolder(folderId)
        selectLibrarySubTab(LibrarySubTab.FAVORITES)
    }

    override fun openQrLogin() = login.select(LoginMethod.WEB_LOGIN)
    override fun refreshQrCode() = login.select(state.value.qrLogin.method)
    override fun selectLoginMethod(method: LoginMethod) = login.select(method)
    override fun completeWebLoginFromCookies(rawCookieHeader: String) = login.webLogin(rawCookieHeader)
    override fun dismissQrLogin() = login.dismiss()

    private fun changeAccount(user: UserProfile?) {
        dismissSeason()
        val previous = current
        val reopen = openedCard?.copy(cid = previous.currentPart?.cid ?: 0L, progressSec = 0)
        // End and checkpoint the old source while its account still owns the resume store.
        if (previous.isOpen) {
            releaseSource()
            continuity.setSleepTimer(SleepTimerOption.OFF)
        }
        libraryStore.clear()
        resumeStore.selectAccount(user?.mid)
        suggestions.cancel()
        interactions.cancelAccountJobs()
        pager.reset()
        api.invalidateReadCache()
        mutable.update {
            MainBrowseUiState(
                user = user, activeTab = if (user == null) MainNavTab.RECOMMEND else it.activeTab,
                qrLogin = if (user == null) QrLoginState() else QrLoginState(status = QrLoginStatus.SUCCESS),
                player = PlayerUiState(gestureSession = ++sessionCounter, accountMid = user?.mid,
                    isOpen = reopen != null, inMainWindow = previous.inMainWindow,
                    companionOpen = previous.companionOpen, companionTab = previous.companionTab,
                    playbackLoopMode = it.settings.playbackLoopMode, videoAspectMode = it.settings.videoAspectMode),
                searchHistory = it.searchHistory, localHistory = it.localHistory,
                searchQuery = it.searchQuery, hotKeywords = it.hotKeywords,
                librarySubTab = it.librarySubTab, settings = it.settings, selectedCategory = it.selectedCategory,
                searchOrder = it.searchOrder, searchDuration = it.searchDuration, searchSubmitted = it.searchSubmitted,
                imageCacheBytes = it.imageCacheBytes,
            )
        }
        if (reopen != null && user != null) {
            openVideo(reopen, fromWatchLater = false, allowContinueQueue = false,
                forceRefreshDetail = true, awaitAccountPlay = true)
        }
        pager.load()
        pager.preloadWatchLater()
    }

    override fun logout() {
        bootstrap?.cancel()
        dismissQrLogin()
        closePlayer()
        cookies.logout()
        cookies.clearWebSession()
        changeAccount(null)
    }

    private fun publishLocalHistory() {
        mutable.update { it.copy(localHistory = localHistory.entries) }
    }

    override fun deleteLocalHistory(bvid: String) {
        if (localHistory.delete(bvid)) publishLocalHistory()
    }

    override fun restoreLocalHistory(entry: LocalHistoryEntry) {
        if (localHistory.restore(entry)) publishLocalHistory()
    }

    override fun clearLocalHistory() {
        if (localHistory.clear()) publishLocalHistory()
    }

    private fun recordLocalProgress(positionMs: Long?, durationMs: Long, force: Boolean) {
        val detail = current.detail ?: return
        val part = detail.parts.getOrNull(current.currentPartIndex) ?: return
        // A late checkpoint must not resurrect an entry deleted during playback.
        if (state.value.user != null) {
            if (positionMs != null) mutable.update {
                it.recordLibraryProgress(detail, part, positionMs, durationMs)
            }
            return
        }
        if (localHistory.entries.none { it.bvid == detail.bvid }) return
        val durationSec = if (durationMs > 0) (durationMs / 1_000).toInt() else part.durationSec
        val card = VideoCard(detail.bvid, cid = part.cid, title = detail.title,
            coverUrl = detail.coverUrl, authorName = detail.authorName, durationSec = durationSec)
        if (localHistory.record(card, positionMs, force)) publishLocalHistory()
    }

    override fun openVideoByBvid(bvid: String) = openLink(VideoLink(bvid.trim()))

    internal fun openLink(link: VideoLink) {
        val clean = link.bvid
        if (!bvidPattern.matches(clean)) return
        if (state.value.qrLogin.visible) dismissQrLogin()
        closeSettings()
        dismissSeason()
        if (current.detail?.bvid == clean) {
            if (current.audioOnlyMode) setAudioOnlyMode(false)
            cancelUpNext()
            if (current.watchLaterQueueActive) player { copy(watchLaterQueueActive = false) }
            if (link.page != null || link.positionMs != null) {
                val index = link.page?.let { page -> current.detail!!.parts.indexOfFirst { it.page == page } }
                    ?: 0
                if (index < 0) return notifyUser("指定分 P 不存在")
                pauseOnLoad = false
                loadPart(index, 0L, explicitStartMs = link.positionMs ?: 0L)
                return
            }
            if (current.awaitingAccountPlay) return togglePlayPause()
            if (current.error != null) retryPlayback()
            else if (!current.loading && media?.isActivelyPlaying() == false) media?.toggle()
            return notifyUser("已在播放该视频")
        }
        openVideo(VideoCard(bvid = clean, title = clean, coverUrl = "", authorName = ""),
            fromWatchLater = false, allowContinueQueue = false, link = link)
    }

    override fun openVideo(card: VideoCard) {
        val browse = state.value
        val fromWatchLater = !current.isOpen && browse.activeTab == MainNavTab.LIBRARY &&
            browse.librarySubTab == LibrarySubTab.WATCH_LATER && browse.upSpaceMid == null && !browse.settingsOpen
        openVideo(
            card,
            fromWatchLater,
            allowContinueQueue = true,
            startAudioOnly = current.isOpen && current.audioOnlyMode,
        )
    }

    override fun openVideoAudioOnly(card: VideoCard) {
        openVideo(card, fromWatchLater = false, allowContinueQueue = false, startAudioOnly = true)
    }

    override fun openWatchLaterVideo(card: VideoCard) =
        openVideo(card, fromWatchLater = true, allowContinueQueue = true)

    private fun openVideo(
        card: VideoCard,
        fromWatchLater: Boolean,
        allowContinueQueue: Boolean,
        forceRefreshDetail: Boolean = false,
        startAudioOnly: Boolean = false,
        awaitAccountPlay: Boolean = false,
        link: VideoLink? = null,
    ) {
        dismissSeason()
        val audioOnly = startAudioOnly
        val keepStage = !audioOnly && stage.active && !stage.isExiting
        if (keepStage) stage.invalidateVideo()
        val continueQueue = allowContinueQueue && current.watchLaterQueueActive &&
            state.value.watchLaterItems.any { it.bvid == card.bvid }
        val initial = settings.newPlayer().copy(gestureSession = ++sessionCounter, theaterDimming = current.theaterDimming,
            cinemaPending = keepStage,
            accountMid = state.value.user?.mid, awaitingAccountPlay = awaitAccountPlay,
            watchLaterSynced = state.value.user == null || state.value.watchLaterSynced,
            audioOnlyMode = audioOnly,
            videoNotes = notesStore.notesFor(card.bvid),
            watchLaterQueueActive = fromWatchLater || continueQueue, toastSequence = current.toastSequence,
            isMirrored = current.isMirrored && openedCard?.bvid == card.bvid,
            // Picking the next episode keeps the panel it was picked from.
            companionOpen = current.isOpen && current.companionOpen, companionTab = current.companionTab,
            isMuted = current.isMuted, playerVolume = current.playerVolume, sleepTimerOption = current.sleepTimerOption,
            sleepTimerRemainingSec = current.sleepTimerRemainingSec)
        diagnostic("player open embedded=${initial.inMainWindow} stage=$keepStage")
        releaseSource(exitStage = !keepStage)
        openedCard = card
        openedLink = link
        val cinema = CoroutineScope(SupervisorJob(scope.coroutineContext.job) + Dispatchers.Main.immediate)
        windowScope = cinema
        try {
            val engine = mediaFactory(context, cookies, controls::onPlaybackEnded)
            engine.avcFallbacks = avcFallbacks
            engine.streamRefresher = { request ->
                api.fetchPlayUrl(request.bvid, request.cid, request.quality, card.episodeId)
            }
            media = engine
            engine.setMuted(initial.isMuted)
            if (initial.playerVolume != 1f) engine.setPlayerVolume(initial.playerVolume)
            engine.setSpeed(initial.playbackSpeed)
            engine.setAspectMode(initial.videoAspectMode)
            player { initial }
            if (!keepStage) windows.sync(initial)
            refreshNotesForVideo(card.bvid)
            if (state.value.user == null && localHistory.record(card, force = true)) {
                publishLocalHistory()
            }
            cinema.launch {
                engine.playback.collect { p ->
                    if (current.awaitingAccountPlay) return@collect
                    if (visibility.pauseIfNeeded(engine)) return@collect
                    if (continuity.onPlayback(p)) return@collect
                    if (p.playing && controls.loopAtBoundary(p.positionMs)) return@collect
                    val skip = timeline.skip(p.positionMs, p.durationMs,
                        p.playing && current.sponsorBlockEnabled && current.abLoopEndMs == null)
                    if (skip != null) {
                        engine.seekTo(skip.toMs)
                        player { withToast(if (skip.category == "intro") "已跳过片头" else "已跳过恰饭片段") }
                    } else playback.publish(p)
                }
            }
        } catch (e: Exception) {
            diagnostic("player open", e)
            closePlayer()
            mutable.update { it.copy(errorBanner = "无法打开播放窗口") }
            return
        }
        cinema.launch {
            try {
                val detail = if (card.pgcSeason != null) card.episodeDetail()
                    else api.fetchVideoDetail(card.bvid, forceRefresh = forceRefreshDetail)
                val index = if (link?.page != null) {
                    detail.parts.indexOfFirst { it.page == link.page }.takeIf { it >= 0 }
                        ?: throw BiliApiException(-1, "指定分 P 不存在")
                } else detail.parts.indexOfFirst { it.cid == card.cid }.coerceAtLeast(0)
                player { copy(detail = detail, commentsLoading = true, relatedLoading = true,
                    videoNotes = notesStore.notesFor(detail.bvid, detail.parts),
                    isInWatchLater = state.value.watchLaterItems.any { it.bvid == detail.bvid }) }
                refreshNotesForVideo(detail.bvid, detail.parts)
                val matchesPart = card.cid <= 0 || card.cid == detail.parts.getOrNull(index)?.cid
                if (awaitAccountPlay) {
                    player { copy(currentPartIndex = index, loading = false, canSeek = false)
                        .withToast("已切换账号，点击播放使用当前账号续播") }
                } else {
                    val explicitStart = link?.positionMs ?: if (link?.page != null) 0L else null
                    loadPart(index, if (matchesPart) card.progressSec.coerceAtLeast(0) * 1000L else 0L, explicitStart)
                }
                // This child belongs to the video window, so releaseSource cancels it on replacement.
                cinema.launch {
                    val bvid = detail.bvid
                    val tags = api.fetchVideoTags(bvid)
                    if (current.detail?.bvid == bvid && tags.isNotEmpty()) {
                        player { copy(detail = this.detail?.copy(tags = tags)) }
                    }
                }
                interactions.refreshRelation()
                interactions.startComments(detail.aid)
                try {
                    val related = api.fetchRelated(detail.bvid)
                    player { copy(relatedVideos = related, relatedLoading = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Related videos are optional.
                    player { copy(relatedLoading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                player { copy(loading = false, error = e.uiMessage()) }
            }
        }
    }

    override fun selectPart(index: Int) {
        // The cinema error card requests the current part again.
        if (index == current.currentPartIndex) {
            if (current.error != null) return retryPlayback()
            if (!current.awaitingAccountPlay) return
        }
        pauseOnLoad = false
        loadPart(index, 0)
    }

    override fun retryPlayback() {
        if (!current.isOpen || visibility.background) return
        cancelUpNext()
        pauseOnLoad = false
        if (media?.retryFromCurrentPosition() == true) {
            player { copy(error = null) }
            return
        }
        val detail = current.detail
        if (detail == null) {
            openedCard?.let {
                openVideo(
                    it,
                    current.watchLaterQueueActive,
                    allowContinueQueue = true,
                    forceRefreshDetail = true,
                    startAudioOnly = current.audioOnlyMode,
                    awaitAccountPlay = current.awaitingAccountPlay,
                    link = openedLink,
                )
            }
            return
        }
        val part = detail.parts.getOrNull(current.currentPartIndex) ?: return
        loadStream(detail, part, current.selectedQn, switching = false,
            retryPositionMs = playbackPositionMs.value.takeIf { it > 0 })
    }

    private fun loadPart(index: Int, startMs: Long, explicitStartMs: Long? = null) {
        val detail = current.detail ?: return
        val part = detail.parts.getOrNull(index) ?: return
        dismissSeason()
        continuity.leavePart()
        heartbeat?.cancel()
        partAssets.resetPart()
        interactions.resetPart()
        stage.invalidateVideo()
        media?.stop()
        media?.setSpeed(current.playbackSpeed)
        media?.setPlayerVolume(current.playerVolume)
        visibility.reset()
        controls.resetPart()
        playback.reset()
        historyPositionMs = startMs
        player {
            copy(gestureSession = ++sessionCounter, currentPartIndex = index, streamInfo = null, error = null, danmakuList = emptyList(),
                awaitingAccountPlay = false, danmakuLoadFailed = false, danmakuFilteredEmpty = false, savedSubmission = null,
                playbackStats = PlaybackStats(), abLoopStartMs = null, abLoopEndMs = null,
                highEnergyCurve = emptyList(), danmakuSending = false, danmakuLoading = true,
                chapters = emptyList(), resumedFromMs = null, skippedIntroSec = null, positionMs = 0L, durationMs = 0L,
                sponsorSegmentActive = false, loading = true, subtitleText = "", videoshot = null, subtitleAvailable = false,
                subtitleCues = null, subtitleLoadFailed = false, noteSaveError = null)
        }
        partAssets.startMetadata(detail, part)
        loadStream(detail, part, current.selectedQn, switching = false, explicitStartMs = explicitStartMs)
        partAssets.startSupplementary(detail, part)
    }

    override fun selectQuality(qn: Int) = selectQuality(qn, null)

    private fun selectQuality(qn: Int, cached: PlayStreamInfo?) {
        val detail = current.detail ?: return notifyUser("请先加载视频详情")
        val part = current.currentPart ?: return notifyUser("请先重试加载分 P")
        if (current.awaitingAccountPlay) return player { copy(selectedQn = qn) }
        loadStream(detail, part, qn, switching = current.streamInfo != null, cached = cached)
    }

    private fun loadStream(
        detail: VideoDetail,
        part: VideoPart,
        qn: Int,
        switching: Boolean,
        cached: PlayStreamInfo? = null,
        retryPositionMs: Long? = null,
        explicitStartMs: Long? = null,
    ) {
        streamJob?.cancel()
        requestedQn = qn
        player { copy(loading = true, error = null) }
        streamJob = windowScope?.launch {
            try {
                val info = cached ?: api.fetchPlayUrl(detail.bvid, part.cid, qn, openedCard?.episodeId ?: 0)
                val maxPartMs = part.durationSec.takeIf { it > 0 }?.times(1_000L) ?: Long.MAX_VALUE
                val explicitClamped = explicitStartMs?.coerceIn(0L, maxPartMs)
                // ExoPlayer takes an initial seek position. Avoid playing the opening frames twice.
                val startMs = when {
                    switching -> playbackPositionMs.value
                    retryPositionMs != null -> retryPositionMs
                    explicitClamped != null -> explicitClamped
                    else -> continuity.startPosition(detail.bvid, part) {
                        val last = partAssets.awaitLastPlayTimeMs()
                        last?.takeIf { it > 0 } ?: historyPositionMs
                    }
                }
                val selected = media?.load(info, qn, startMs, switching,
                    preferHevc = settings.preferHevc, preferHiResAudio = settings.preferHiResAudio) ?: return@launch
                if (pauseOnLoad) {
                    media?.pause()
                    pauseOnLoad = false
                }
                player {
                    val base = copy(streamInfo = info, selectedQn = selected, loading = false, error = null)
                    if (qn > selected) {
                        base.withToast("所选画质不可用，已切至 ${base.qualityLabel()}")
                    } else if (explicitClamped != null) {
                        base.withToast("已切至 P${part.page} · ${formatNoteTimestamp(explicitClamped)}")
                    } else {
                        base
                    }
                }
                if (explicitClamped != null) {
                    media?.playback?.value?.let { playback.publish(it, force = true) }
                }
                if (!switching) {
                    continuity.loaded(
                        startMs,
                        isRetry = retryPositionMs != null || explicitClamped != null,
                        showStartBanner = explicitClamped == null,
                    )
                    startHeartbeat(detail.aid, part.cid)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("load stream", e)
                player {
                    if (switching) copy(loading = false).withToast("切换画质失败，保留 ${qualityLabel()} · ${e.uiMessage()}")
                    else copy(loading = false, error = e.uiMessage())
                }
            }
        }
    }

    private fun startHeartbeat(aid: Long, cid: Long) {
        heartbeat?.cancel()
        val owner = state.value.user?.mid ?: return
        heartbeat = windowScope?.launch {
            while (isActive) {
                delay(15_000)
                if (state.value.user?.mid != owner || current.accountMid != owner) return@launch
                if (current.isPlaying && !state.value.qrLogin.visible) {
                    try {
                        val card = openedCard
                        val follow = card?.pgcSeason?.follow
                        val seconds = playbackPositionMs.value / 1000
                        if (follow != null) api.reportEpisodeHeartbeat(aid, cid, seconds, card.episodeId, follow)
                        else api.reportHeartbeat(aid, cid, seconds)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Retry on the next tick without interrupting playback.
                    }
                }
            }
        }
    }

    private fun releaseSource(exitStage: Boolean = true) {
        heartbeat?.cancel()
        openedCard = null
        openedLink = null
        pauseOnLoad = false
        continuity.leavePart()
        if (exitStage) stage.exit()
        windowScope?.cancel()
        windowScope = null
        partAssets.resetVideo()
        interactions.resetVideo()
        visibility.reset()
        controls.resetPart()
        playback.reset()
        media?.release()
        media = null
    }

    fun windowDisposed() {
        windows.disposed()
        if (!windows.switching && !current.inMainWindow && !stage.active) resetPlayer()
    }

    private fun resetPlayer() {
        releaseSource()
        continuity.setSleepTimer(SleepTimerOption.OFF)
        player {
            PlayerUiState(playbackLoopMode = settings.playbackLoopMode, videoAspectMode = settings.videoAspectMode,
                toastSequence = toastSequence)
        }
    }

    override fun closePlayer() {
        if (!current.isOpen && windowScope == null) return
        resetPlayer()
        runCatching { windows.sync(current) }.onFailure { diagnostic("window close", it) }
    }

    override fun setPlaybackSpeed(speed: Float) = controls.setPlaybackSpeed(speed)
    override fun setTemporarySpeed(speed: Float?) = controls.setTemporarySpeed(speed)
    override fun restartFromBeginning() = continuity.restart()
    override fun cancelUpNext() = continuity.cancelUpNext()
    override fun playUpNextNow() = continuity.playUpNextNow()
    override fun toggleMute() = controls.toggleMute()
    override fun setPlayerVolume(level: Float, preview: Boolean) {
        if (!current.isOpen || !level.isFinite()) return
        val volume = level.coerceIn(0f, 1f)
        media?.setPlayerVolume(volume)
        if (!preview) player { copy(playerVolume = volume) }
    }
    override fun toggleMirror() = controls.toggleMirror()
    override fun setAbLoopPoint() = controls.setAbLoopPoint()
    override fun clearAbLoop() = controls.clearAbLoop()
    override fun togglePlayPause() {
        if (current.awaitingAccountPlay) {
            if (current.detail != null) loadPart(current.currentPartIndex, 0L)
            else if (current.error != null) retryPlayback()
            return
        }
        controls.togglePlayPause()
    }
    override fun jumpToTimestamp(positionMs: Long) = controls.jumpToTimestamp(positionMs)
    override fun jumpChapter(delta: Int) = controls.jumpChapter(delta)
    override fun seekTo(positionMs: Long) = controls.seekTo(positionMs)
    override fun seekRelative(deltaMs: Long) = controls.seekRelative(deltaMs)
    override fun skipSponsorSegment() = controls.skipSponsorSegment()
    override fun toggleTheaterDimming() = controls.toggleTheaterDimming()
    override fun toggleCompanion(tab: CompanionTab?) {
        if (current.activeCommentThread != null && (tab != CompanionTab.COMMENTS || current.companionOpen)) {
            interactions.closeCommentThread()
        }
        controls.toggleCompanion(tab)
        if (current.companionOpen && current.companionTab == CompanionTab.NOTES) {
            partAssets.requestSubtitleCues()
        }
    }

    override fun closeCompanion() {
        if (!current.companionOpen) return
        if (current.activeCommentThread != null) interactions.closeCommentThread()
        controls.closeCompanion()
    }

    override fun toggleAudioOnlyMode() = setAudioOnlyMode(!current.audioOnlyMode)

    override fun setAudioOnlyMode(enabled: Boolean) {
        if (!current.isOpen || current.audioOnlyMode == enabled) return
        if (enabled && stage.active) stage.exit()
        if (enabled && current.favoritePickerVisible) interactions.dismissFavoritePicker()
        player {
            copy(audioOnlyMode = enabled).withToast(if (enabled) "已开启躺平听播" else "已恢复视频画面")
        }
        if (enabled) partAssets.requestSubtitleCues()
    }

    private fun trackNotesJob(job: Job) {
        activeNotesJobs += job
        job.invokeOnCompletion {
            scope.launch { activeNotesJobs.remove(job) }
        }
    }

    private fun refreshNotesForVideo(bvid: String, parts: List<VideoPart> = emptyList()) {
        notesLoadJob?.cancel()
        val job = scope.launch {
            val notes = notesMutex.withLock {
                withContext(notesIoDispatcher) {
                    notesStore.ensureLoaded()
                    notesStore.notesFor(bvid, parts)
                }
            }
            if (current.detail?.bvid == bvid || (current.detail == null && openedCard?.bvid == bvid)) {
                player { copy(videoNotes = notes) }
            }
        }
        notesLoadJob = job
        trackNotesJob(job)
    }

    override fun jumpToNote(note: VideoNote) {
        val detail = current.detail ?: return jumpToTimestamp(note.positionMs)
        if (note.bvid.isNotBlank() && note.bvid != detail.bvid) return
        val currentPart = detail.parts.getOrNull(current.currentPartIndex)
        if (note.cid <= 0L || currentPart?.cid == note.cid) {
            return jumpToTimestamp(note.positionMs)
        }
        val targetIndex = detail.parts.indexOfFirst { it.cid == note.cid }
        if (targetIndex < 0) {
            return jumpToTimestamp(note.positionMs)
        }
        pauseOnLoad = false
        loadPart(targetIndex, 0L, explicitStartMs = note.positionMs)
    }

    override fun submitNote(submission: NoteSubmission) {
        if (current.detail?.bvid != submission.bvid || current.currentPart?.cid != submission.cid) return
        saveNote(submission.text, null, null, submission)
    }

    override fun captureSubtitleNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?) =
        saveNote(remark, positionMsOverride, subtitleOverride, null)

    private fun saveNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?, submission: NoteSubmission?) {
        val detail = current.detail ?: return notifyUser("请先加载视频详情")
        val part = current.currentPart ?: return notifyUser("请先加载分 P")
        val session = current.gestureSession
        val posMs = (positionMsOverride ?: playbackPositionMs.value).coerceAtLeast(0L)
        val excerpt = (subtitleOverride ?: timeline.cues.subtitleAt(posMs).ifBlank { current.subtitleText }).trim()
        val bvid = detail.bvid
        val cid = part.cid
        val title = detail.title
        val parts = detail.parts
        player { copy(noteSaveError = null) }
        val job = scope.launch {
            val result = notesMutex.withLock {
                withContext(notesIoDispatcher) {
                    notesStore.addWithResult(
                        bvid = bvid,
                        cid = cid,
                        videoTitle = title,
                        positionMs = posMs,
                        subtitleExcerpt = excerpt,
                        remark = remark,
                    )
                }
            }
            if (current.detail?.bvid != bvid) return@launch
            val added = result.note
            if (added == null) {
                val err = "笔记保存失败，请检查存储空间后重试"
                if (session == current.gestureSession) player { copy(noteSaveError = err).withToast(err) }
                return@launch
            }
            val refreshed = notesStore.notesFor(bvid, parts)
            val toast = if (result.evictedCount > 0) {
                "已记录笔记 ${formatNoteTimestamp(added.positionMs)}（已达 ${VIDEO_NOTES_LIMIT} 条上限，已淘汰最旧的 ${result.evictedCount} 条）"
            } else {
                "已记录笔记 ${formatNoteTimestamp(added.positionMs)}"
            }
            player {
                if (gestureSession != session) return@player copy(videoNotes = refreshed)
                copy(videoNotes = refreshed, notesSaved = notesSaved + 1, noteSaveError = null,
                    savedSubmission = submission ?: savedSubmission).withToast(toast)
            }
        }
        trackNotesJob(job)
    }

    override fun deleteVideoNote(noteId: String) {
        val bvid = current.detail?.bvid ?: openedCard?.bvid ?: ""
        val parts = current.detail?.parts.orEmpty()
        val job = scope.launch {
            val deleted = try {
                notesMutex.withLock { withContext(notesIoDispatcher) { notesStore.delete(noteId) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("delete note", e)
                false
            }
            if (current.detail?.bvid != bvid) return@launch
            if (!deleted) {
                player { withToast("删除笔记失败，请重试") }
                return@launch
            }
            val refreshed = notesStore.notesFor(bvid, parts)
            player {
                val updated = if (this.detail?.bvid == bvid || (this.detail == null && openedCard?.bvid == bvid)) {
                    copy(videoNotes = refreshed)
                } else {
                    this
                }
                updated.withToast("已删除笔记")
            }
        }
        trackNotesJob(job)
    }
    override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) =
        updateSettings { it.copy(danmakuSettings = transform(it.danmakuSettings)) }

    override fun sendDanmaku(message: String, mode: DanmakuMode, colorRgb: Int) =
        interactions.sendDanmaku(message, mode, colorRgb)
    override fun setCommentSortMode(mode: CommentSortMode) = interactions.setCommentSortMode(mode)
    override fun loadMoreComments() = interactions.loadMoreComments()
    override fun retryComments() = interactions.retryComments()
    override fun retryRelated() = interactions.retryRelated()
    override fun retryDanmaku() = partAssets.retryDanmaku()
    override fun requestSubtitleCues() = partAssets.requestSubtitleCues()
    override fun openCommentThread(comment: CommentItem) = interactions.openCommentThread(comment)
    override fun closeCommentThread() = interactions.closeCommentThread()
    override fun loadMoreCommentReplies() = interactions.loadMoreCommentReplies()
    override fun toggleCommentLike(rpid: Long) = interactions.toggleCommentLike(rpid)
    override fun postComment(message: String, rootRpid: Long?) = interactions.postComment(message, rootRpid)
    override fun retryRelation() = interactions.refreshRelation()
    override fun toggleLike() = interactions.toggleLike()
    override fun giveCoin() = interactions.giveCoin()
    override fun openFavoritePicker() = interactions.openFavoritePicker()
    override fun dismissFavoritePicker() = interactions.dismissFavoritePicker()
    override fun saveFavoriteSelection(selectedFolderIds: Set<Long>) =
        interactions.saveFavoriteSelection(selectedFolderIds)
    override fun toggleFavorite() = interactions.toggleFavorite()
    override fun toggleFollowUp() = interactions.toggleFollowUp()
    override fun tripleAction() = interactions.tripleAction()

    override fun addToWatchLater() = changeWatchLater(toggle = false)
    override fun toggleWatchLater() = changeWatchLater(toggle = true)

    private fun changeWatchLater(toggle: Boolean) {
        pager.libraryActions.addOrToggle(toggle)
        if (state.value.user == null && !state.value.qrLogin.visible) openQrLogin()
    }

    override fun toggleCardWatchLater(card: VideoCard) = pager.libraryActions.toggleCardWatchLater(card)
    override fun removeFromWatchLater(aid: Long, bvid: String) = pager.libraryActions.removeFromWatchLater(aid, bvid)
    override fun clearWatchLater() = pager.libraryActions.clearWatchLater()
    override fun clearWatchedFromWatchLater() = pager.libraryActions.clearWatchedFromWatchLater()
    override fun removeHistoryItem(aid: Long, bvid: String) = pager.libraryActions.removeHistoryItem(aid, bvid)

    // Compare inside the update: a new message can land between the timeout and this call.
    override fun dismissToast(sequence: Long?) = player {
        if (sequence == null || sequence == toastSequence) copy(toastMessage = null) else this
    }
    override fun dismissErrorBanner() = mutable.update { it.copy(errorBanner = null) }
}
