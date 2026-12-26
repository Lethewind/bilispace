package dev.lethewind.bilispace.model

/**
 * Shared domain models & UI state contracts between BiliSpace protocol/player layers and Spatial Compose UI.
 */

enum class Video3dMode(val label: String) { MONO("2D"), SIDE_BY_SIDE("左右 3D"), TOP_AND_DOWN("上下 3D") }
enum class CinemaEnvironment(val label: String) {
    THEATER("极夜影院"), STARFIELD("星河剧场"), PASSTHROUGH_DIM("现实调暗"),
}

enum class AppearanceMode(val label: String) { SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色") }
enum class LoginMethod(val label: String) { WEB_LOGIN("网页登录"), LAN_COMPANION("手机辅助"), HEADSET_QR("扫码登录") }
enum class SearchOrder(val label: String) { TOTALRANK("综合"), CLICK("最多播放"), PUBDATE("最新发布") }
enum class SearchDuration(val label: String, val apiValue: Int) {
    ALL("全部时长", 0),
    UNDER_10("10分以内", 1),
    FROM_10_TO_30("10-30分", 2),
    FROM_30_TO_60("30-60分", 3),
    OVER_60("60分以上", 4),
}
enum class UpSpaceOrder(val label: String, val apiValue: String) {
    PUBDATE("最新发布", "pubdate"),
    CLICK("最多播放", "click"),
    STOW("最多收藏", "stow"),
}
data class UpSpaceProfile(
    val mid: Long,
    val name: String = "",
    val faceUrl: String = "",
    val sign: String = "",
    val followerCount: Long = 0L,
    val archiveCount: Int = 0,
    val isFollowing: Boolean = false,
)
enum class CommentSortMode(val label: String, val apiMode: Int) { HOT("热门", 3), LATEST("最新", 2) }
enum class PlaybackLoopMode(val label: String) {
    AUTO_NEXT("顺序连播"), SINGLE_LOOP("单集循环"), PAUSE_AFTER("播完暂停"),
}
enum class SleepTimerOption(val label: String, val minutes: Int) {
    OFF("关闭", 0), END_OF_VIDEO("播完本集", -1), MIN_15("15 分钟", 15), MIN_30("30 分钟", 30), MIN_60("60 分钟", 60),
}
enum class VideoAspectMode(val label: String) {
    FIT("适应"), FILL("满屏"), RATIO_16_9("16:9"), RATIO_21_9("21:9"),
}
enum class VideoCategory(val label: String, val rid: Int) {
    ALL("全部", 0), TECH("科技", 188), KNOWLEDGE("知识", 36), GAME("游戏", 4),
    ANIME("动画", 1), MUSIC("音乐", 3), FILM("影视", 181), FOOD("美食", 211),
}

@kotlinx.serialization.Serializable
data class AppSettings(
    val appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    val gridColumns: Int = 4,
    val detachedPlayerWindow: Boolean = false,
    val defaultQualityQn: Int = 80,
    val preferHevc: Boolean = true,
    val autoPlayNextPart: Boolean = true,
    val defaultSpeed: Float = 1f,
    val danmakuSettings: DanmakuSettings = DanmakuSettings(),
    val subtitlesEnabled: Boolean = true,
    val sponsorBlockEnabled: Boolean = true,
    val alwaysShowPlayerControls: Boolean = false,
    val cinemaEnvironment: CinemaEnvironment = CinemaEnvironment.THEATER,
    val cinemaScreenScale: Float = 1.0f,
    val autoPlayRelated: Boolean = true,
    val resumePlaybackEnabled: Boolean = true,
    val highEnergyBarEnabled: Boolean = true,
    val playbackLoopMode: PlaybackLoopMode = PlaybackLoopMode.AUTO_NEXT,
    val videoAspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val preferHiResAudio: Boolean = false,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
)

data class SubtitleCue(val fromMs: Long = 0, val toMs: Long = 0, val content: String = "")
data class SponsorSegment(val fromMs: Long = 0, val toMs: Long = 0, val category: String = "sponsor")

enum class MainNavTab(val label: String) {
    RECOMMEND("推荐"),
    POPULAR("热门"),
    DYNAMIC("动态"),
    SEARCH("搜索"),
    LIBRARY("我的"),
}

enum class LibrarySubTab(val label: String) {
    HISTORY("历史记录"),
    WATCH_LATER("稍后再看"),
    FAVORITES("收藏夹"),
    FOLLOWINGS("关注 UP"),
}

enum class LibraryViewMode(val label: String) {
    GRID("网格"),
    VINYL("黑胶架"),
}

@kotlinx.serialization.Serializable
data class VideoNote(
    val id: String,
    val bvid: String,
    val cid: Long = 0L,
    val videoTitle: String = "",
    val positionMs: Long = 0L,
    val subtitleExcerpt: String = "",
    val remark: String = "",
    val createdAtMs: Long = 0L,
)

data class FollowedUploader(
    val mid: Long,
    val name: String,
    val faceUrl: String = "",
    val sign: String = "",
    val officialVerifyDesc: String = "",
)

data class VideoSeasonEpisode(
    val bvid: String,
    val aid: Long = 0L,
    val cid: Long = 0L,
    val title: String,
    val coverUrl: String = "",
    val durationSec: Int = 0,
)

data class VideoSeason(
    val id: Long,
    val title: String,
    val episodes: List<VideoSeasonEpisode> = emptyList(),
)

enum class CompanionTab(val label: String) {
    PARTS("选集"),
    DANMAKU("弹幕"),
    COMMENTS("评论"),
    RELATED("推荐"),
    NOTES("笔记"),
}

data class UserProfile(
    val mid: Long,
    val name: String,
    val faceUrl: String,
    val level: Int = 0,
    val vipLabel: String = "",
    val isVip: Boolean = false,
    val coins: Double = 0.0,
)

data class VideoCard(
    val bvid: String,
    val aid: Long = 0L,
    val cid: Long = 0L,
    val title: String,
    val coverUrl: String,
    val authorName: String,
    val authorFaceUrl: String = "",
    val authorMid: Long = 0L,
    val durationSec: Int = 0,
    val playCount: Long = 0L,
    val danmakuCount: Long = 0L,
    val pubDateSec: Long = 0L,
    val badgeText: String = "",
    val progressSec: Int = 0,
)

data class VideoChapter(
    val title: String = "",
    val fromSec: Int = 0,
    val toSec: Int = 0,
    val coverUrl: String = "",
)

data class DynamicUploaderChip(val mid: Long = 0L, val name: String = "", val faceUrl: String = "")

data class VideoPart(
    val cid: Long,
    val page: Int,
    val title: String,
    val durationSec: Int,
)

data class VideoDetail(
    val bvid: String,
    val aid: Long,
    val title: String,
    val description: String,
    val coverUrl: String,
    val authorName: String,
    val authorFaceUrl: String,
    val authorMid: Long,
    val pubDateSec: Long,
    val viewCount: Long,
    val danmakuCount: Long,
    val likeCount: Long,
    val coinCount: Long,
    val favoriteCount: Long,
    val shareCount: Long,
    val parts: List<VideoPart>,
    val isLiked: Boolean = false,
    val isCoined: Boolean = false,
    val isFavorited: Boolean = false,
    val isFollowing: Boolean = false,
    val season: VideoSeason? = null,
    val tags: List<String> = emptyList(),
)

data class PlaybackStats(
    val resolution: String = "",
    val fps: String = "",
    val videoCodec: String = "",
    val videoBitrateMbps: String = "",
    val audioCodec: String = "",
    val streamType: String = "",
    val bufferAheadSec: Int = 0,
)

data class QualityOption(
    val qn: Int,
    val label: String,
    val needsLogin: Boolean = false,
    val needsVip: Boolean = false,
)

data class DashStream(
    val id: Int,
    val baseUrl: String,
    val backupUrls: List<String> = emptyList(),
    val bandwidth: Long = 0L,
    val mimeType: String = "",
    val codecs: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: String = "",
    val codecId: Int = 0,
)

data class PlayStreamInfo(
    val bvid: String,
    val cid: Long,
    val currentQn: Int,
    val availableQualities: List<QualityOption>,
    val videoStreams: List<DashStream>,
    val audioStreams: List<DashStream>,
    val fallbackMp4Url: String? = null,
)

enum class DanmakuMode {
    SCROLL,
    BOTTOM,
    TOP,
}

data class DanmakuItem(
    val id: Long,
    val timeMs: Long,
    val mode: DanmakuMode,
    val fontSize: Int,
    val colorRgb: Int,
    val text: String,
    val isSelf: Boolean = false,
)

@kotlinx.serialization.Serializable
data class DanmakuSettings(
    val enabled: Boolean = true,
    val opacity: Float = 0.85f,
    val fontScale: Float = 1.0f,
    val displayAreaFraction: Float = 0.50f,
    val speedMultiplier: Float = 1.0f,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val maxOnScreen: Int = 48,
    val blockKeywords: List<String> = emptyList(),
    val showColor: Boolean = true,
)

data class CommentItem(
    val rpid: Long,
    val authorName: String,
    val authorFaceUrl: String,
    val authorLevel: Int,
    val message: String,
    val likeCount: Long,
    val ctimeSec: Long,
    val subReplyCount: Int = 0,
    val topReplies: List<CommentItem> = emptyList(),
    val isUpLiked: Boolean = false,
    val isPinned: Boolean = false,
    val isLiked: Boolean = false,
)

data class CommentThreadState(
    val root: CommentItem,
    val replies: List<CommentItem> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = false,
    val page: Int = 0,
)

data class FavoriteFolderOption(
    val id: Long,
    val title: String,
    val mediaCount: Int = 0,
    val containsVideo: Boolean = false,
)

data class FavoriteFolder(val id: Long = 0L, val title: String = "", val mediaCount: Int = 0)

typealias FavFolder = FavoriteFolder

enum class QrLoginStatus {
    IDLE,
    LOADING,
    WAITING_SCAN,
    SCANNED_CONFIRM,
    EXPIRED,
    SUCCESS,
    ERROR,
}

data class QrLoginState(
    val visible: Boolean = false,
    val status: QrLoginStatus = QrLoginStatus.IDLE,
    val qrUrl: String = "",
    val qrcodeKey: String = "",
    val message: String = "",
    val method: LoginMethod = LoginMethod.HEADSET_QR,
    val lanUrl: String = "",
)

data class PlayerUiState(
    val isOpen: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val detail: VideoDetail? = null,
    val currentPartIndex: Int = 0,
    val streamInfo: PlayStreamInfo? = null,
    val selectedQn: Int = 80,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val theaterDimming: Boolean = false,
    val companionOpen: Boolean = false,
    val companionTab: CompanionTab = CompanionTab.COMMENTS,
    val danmakuList: List<DanmakuItem> = emptyList(),
    val danmakuSettings: DanmakuSettings = DanmakuSettings(),
    val comments: List<CommentItem> = emptyList(),
    val commentsLoading: Boolean = false,
    val relatedVideos: List<VideoCard> = emptyList(),
    val toastMessage: String? = null,
    val inMainWindow: Boolean = true,
    val subtitlesEnabled: Boolean = true,
    val subtitleText: String = "",
    val subtitleAvailable: Boolean = false,
    val videoshot: VideoshotInfo? = null,
    val sponsorBlockEnabled: Boolean = true,
    val theaterStageActive: Boolean = false,
    val gestureSession: Long = 0L,
    val canSeek: Boolean = true,
    val video3dMode: Video3dMode = Video3dMode.MONO,
    val cinemaEnvironment: CinemaEnvironment = CinemaEnvironment.THEATER,
    val cinemaScreenScale: Float = 1.0f,
    val isInWatchLater: Boolean = false,
    val sponsorSegmentActive: Boolean = false,
    val chapters: List<VideoChapter> = emptyList(),
    val resumedFromMs: Long? = null,
    val skippedIntroSec: Int? = null,
    val upNextVideo: VideoCard? = null,
    val upNextCountdownSec: Int? = null,
    val upNextFromWatchLater: Boolean = false,
    val highEnergyCurve: List<Float> = emptyList(),
    val commentSortMode: CommentSortMode = CommentSortMode.HOT,
    val commentsHasMore: Boolean = false,
    val commentsLoadingMore: Boolean = false,
    val activeCommentThread: CommentThreadState? = null,
    val danmakuSending: Boolean = false,
    val commentSending: Boolean = false,
    val favoritePickerVisible: Boolean = false,
    val favoritePickerLoading: Boolean = false,
    val favoritePickerFolders: List<FavoriteFolderOption> = emptyList(),
    val playbackLoopMode: PlaybackLoopMode = PlaybackLoopMode.AUTO_NEXT,
    val sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF,
    val sleepTimerRemainingSec: Int? = null,
    val videoAspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val statsOverlayVisible: Boolean = false,
    val playbackStats: PlaybackStats = PlaybackStats(),
    val isMuted: Boolean = false,
    val abLoopStartMs: Long? = null,
    val abLoopEndMs: Long? = null,
    val isMirrored: Boolean = false,
    val watchLaterQueueActive: Boolean = false,
    val toastSequence: Long = 0L,
    /** The viewer wants playback, even while the decoder waits for data and [isPlaying] is briefly false. */
    val playWhenReady: Boolean = false,
    val relatedLoading: Boolean = false,
    val danmakuLoading: Boolean = false,
    /** Grow on every accepted send, so an input knows when its draft may go. */
    val commentsSent: Int = 0,
    val danmakuSent: Int = 0,
    val audioOnlyMode: Boolean = false,
    /** Every subtitle of the current part; null until loaded. */
    val subtitleCues: List<SubtitleCue>? = null,
    /** True when subtitle download failed so callers can offer retry instead of claiming no subtitles. */
    val subtitleLoadFailed: Boolean = false,
    val videoNotes: List<VideoNote> = emptyList(),
    /** Increments only when a note save succeeds, so SubtitleNotesPanel keeps the remark draft on failure. */
    val notesSaved: Int = 0,
    val noteSaveError: String? = null,
) {
    /** What the play button means. Rebuffering does not turn "pause" into "play". */
    val playbackActive: Boolean get() = isPlaying || isBuffering && playWhenReady

    // Equal text still represents a new event for StateFlow and the dismissal timer.
    fun withToast(message: String) = copy(toastMessage = message, toastSequence = toastSequence + 1)
}

data class MainBrowseUiState(
    val activeTab: MainNavTab = MainNavTab.RECOMMEND,
    val user: UserProfile? = null,
    val qrLogin: QrLoginState = QrLoginState(),
    val recommendItems: List<VideoCard> = emptyList(),
    val recommendLoading: Boolean = false,
    val popularItems: List<VideoCard> = emptyList(),
    val popularLoading: Boolean = false,
    val dynamicItems: List<VideoCard> = emptyList(),
    val dynamicLoading: Boolean = false,
    val searchQuery: String = "",
    val hotKeywords: List<String> = emptyList(),
    val searchResults: List<VideoCard> = emptyList(),
    val searchLoading: Boolean = false,
    val librarySubTab: LibrarySubTab = LibrarySubTab.HISTORY,
    val historyItems: List<VideoCard> = emptyList(),
    val watchLaterItems: List<VideoCard> = emptyList(),
    val favFolders: List<FavFolder> = emptyList(),
    val selectedFavFolderId: Long? = null,
    val favItems: List<VideoCard> = emptyList(),
    val libraryLoading: Boolean = false,
    val errorBanner: String? = null,
    val player: PlayerUiState = PlayerUiState(),
    val settings: AppSettings = AppSettings(),
    val settingsOpen: Boolean = false,
    val selectedCategory: VideoCategory = VideoCategory.ALL,
    val searchSuggestions: List<String> = emptyList(),
    val searchOrder: SearchOrder = SearchOrder.TOTALRANK,
    val searchSubmitted: Boolean = false,
    val upSpaceMid: Long? = null,
    val upSpaceName: String = "",
    val upSpaceItems: List<VideoCard> = emptyList(),
    val upSpaceLoading: Boolean = false,
    val upSpaceQuery: String = "",
    val watchLaterCount: Int = 0,
    val dynamicUploaders: List<DynamicUploaderChip> = emptyList(),
    val selectedDynamicUploaderMid: Long? = null,
    val searchHistory: List<String> = emptyList(),
    val followingUploaders: List<FollowedUploader> = emptyList(),
    val searchDuration: SearchDuration = SearchDuration.ALL,
    val upSpaceProfile: UpSpaceProfile? = null,
    val upSpaceOrder: UpSpaceOrder = UpSpaceOrder.PUBDATE,
    val localHistory: List<LocalHistoryEntry> = emptyList(),
    val imageCacheBytes: Long = -1L,
) {
    val favoriteFolders: List<FavoriteFolder> get() = favFolders
    val selectedFavoriteFolderId: Long? get() = selectedFavFolderId
}

/**
 * Callback interface invoked by UI screens; implemented by BiliSpaceController.
 */
interface BiliSpaceActions {
    fun toggleMirror() = Unit
    /** Fetch [PlayerUiState.subtitleCues] for searching, audio-only listening, or notes, even while subtitles are not shown. */
    fun requestSubtitleCues() = Unit
    fun openVideoAudioOnly(card: VideoCard) = openVideo(card)
    fun toggleAudioOnlyMode() = Unit
    fun setAudioOnlyMode(enabled: Boolean) = Unit
    fun captureSubtitleNote(remark: String = "", positionMsOverride: Long? = null, subtitleOverride: String? = null) = Unit
    fun deleteVideoNote(noteId: String) = Unit
    fun jumpToNote(note: VideoNote) = jumpToTimestamp(note.positionMs)
    fun jumpChapter(delta: Int) = Unit
    fun toggleMute() = Unit
    fun setAbLoopPoint() = Unit
    fun clearAbLoop() = Unit
    fun setTemporarySpeed(speed: Float?) = Unit
    fun selectSearchDuration(duration: SearchDuration) = Unit
    fun selectUpSpaceOrder(order: UpSpaceOrder) = Unit
    fun toggleFollowUpSpace() = Unit
    fun skipSponsorOrToggle() = toggleSponsorBlock()
    fun toggleCardWatchLater(card: VideoCard) = Unit
    fun resetSettingsToDefault() = Unit
    fun cycleVideoAspectMode() = Unit
    fun setVideoAspectMode(mode: VideoAspectMode) = Unit
    fun toggleStatsOverlay() = Unit
    fun jumpToTimestamp(positionMs: Long) = Unit
    fun openVideoByBvid(bvid: String) = Unit
    fun searchTag(tag: String) = Unit
    fun cyclePlaybackLoopMode() = Unit
    fun setPlaybackLoopMode(mode: PlaybackLoopMode) = Unit
    fun setSleepTimer(option: SleepTimerOption) = Unit
    fun removeFromWatchLater(aid: Long, bvid: String = "") = Unit
    fun clearWatchedFromWatchLater() = Unit
    fun deleteLocalHistory(bvid: String) = Unit
    fun restoreLocalHistory(entry: LocalHistoryEntry) = Unit
    fun clearLocalHistory() = Unit
    fun removeHistoryItem(aid: Long, bvid: String = "") = Unit
    fun toggleWatchLater() = Unit
    fun setCommentSortMode(mode: CommentSortMode) = Unit
    fun loadMoreComments() = Unit
    fun retryComments() = Unit
    fun retryRelated() = Unit
    fun retryDanmaku() = Unit
    fun openCommentThread(comment: CommentItem) = Unit
    fun closeCommentThread() = Unit
    fun loadMoreCommentReplies() = Unit
    fun toggleCommentLike(rpid: Long) = Unit
    fun postComment(message: String, rootRpid: Long? = null) = Unit
    fun sendDanmaku(message: String, mode: DanmakuMode = DanmakuMode.SCROLL, colorRgb: Int = 0xFFFFFF) = Unit
    fun openFavoritePicker() = Unit
    fun dismissFavoritePicker() = Unit
    fun saveFavoriteSelection(selectedFolderIds: Set<Long>) = Unit
    fun removeSearchHistory(keyword: String) = Unit
    fun clearSearchHistory() = Unit
    fun retryPlayback() = Unit
    fun restartFromBeginning() = Unit
    fun cancelUpNext() = Unit
    fun playUpNextNow() = Unit
    fun selectDynamicUploader(mid: Long?) = Unit
    fun selectFavoriteFolder(folderId: Long) = selectFavFolder(folderId)
    fun enterCinemaStage() = Unit
    fun exitCinemaStage() = Unit
    fun setVideo3dMode(mode: Video3dMode) = Unit
    fun setCinemaEnvironment(env: CinemaEnvironment) = Unit
    fun setCinemaScreenScale(scale: Float) = Unit
    fun openSettings() = Unit
    fun closeSettings() = Unit
    fun updateSettings(transform: (AppSettings) -> AppSettings) = Unit
    fun clearImageCache() = Unit
    fun selectCategory(category: VideoCategory) = Unit
    fun openUpSpace(mid: Long, name: String = "") = Unit
    fun closeUpSpace() = Unit
    fun searchUpSpace(query: String) = Unit
    fun selectSearchOrder(order: SearchOrder) = Unit
    fun selectLoginMethod(method: LoginMethod) = Unit
    fun completeWebLoginFromCookies(rawCookieHeader: String) = Unit
    fun toggleFavorite() = Unit
    fun toggleFollowUp() = Unit
    fun tripleAction() = Unit
    fun toggleSubtitles() = Unit
    fun toggleSponsorBlock() = Unit
    fun selectMainTab(tab: MainNavTab)
    fun refreshCurrentTab()
    fun loadMoreCurrentTab()
    fun updateSearchQuery(query: String)
    fun submitSearch(query: String)
    fun selectLibrarySubTab(tab: LibrarySubTab)
    fun selectFavFolder(folderId: Long)
    fun openQrLogin()
    fun dismissQrLogin()
    fun refreshQrCode()
    fun logout()
    fun openVideo(card: VideoCard)
    fun openWatchLaterVideo(card: VideoCard) = openVideo(card)
    fun closePlayer()
    fun selectPart(index: Int)
    fun selectQuality(qn: Int)
    fun setPlaybackSpeed(speed: Float)
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekRelative(deltaMs: Long)
    fun toggleTheaterDimming()
    fun toggleCompanion(tab: CompanionTab? = null)
    fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings)
    fun toggleLike()
    fun giveCoin()
    fun addToWatchLater()
    /** Pass the [PlayerUiState.toastSequence] a timer was started for, so it cannot clear a newer message. */
    fun dismissToast(sequence: Long? = null)
    fun dismissErrorBanner()
}

data class VideoshotFrame(
    val sheetIndex: Int = 0,
    val srcX: Int = 0,
    val srcY: Int = 0,
    val srcWidth: Int = 0,
    val srcHeight: Int = 0,
)

data class VideoshotInfo(
    val imageUrls: List<String> = emptyList(),
    val imgXLen: Int = 0,
    val imgYLen: Int = 0,
    val imgXSize: Int = 0,
    val imgYSize: Int = 0,
    val indexSec: List<Int> = emptyList(),
    val durationSec: Int = 0,
) {
    fun locateFrame(timeMs: Long): VideoshotFrame? {
        if (timeMs < 0 || imageUrls.isEmpty() || imgXLen <= 0 || imgYLen <= 0 ||
            imgXSize !in 1..Int.MAX_VALUE / imgXLen || imgYSize !in 1..Int.MAX_VALUE / imgYLen
        ) return null
        if (imgXLen > Int.MAX_VALUE / imgYLen / imageUrls.size) return null
        val index = if (indexSec.isEmpty()) {
            val count = imgXLen * imgYLen * imageUrls.size
            if (durationSec <= 0) 0 else
                (timeMs.toDouble() / (durationSec * 1000L) * count).toInt().coerceAtMost(count - 1)
        } else {
            // Upper bound preserves duplicate slots and chooses the last matching timestamp.
            val second = timeMs / 1000L
            var low = 0
            var high = indexSec.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (indexSec[mid] <= second) low = mid + 1 else high = mid
            }
            (low - 1).coerceAtLeast(0)
        }
        val row = index / imgXLen
        val sheet = row / imgYLen
        if (imageUrls.getOrNull(sheet).isNullOrBlank()) return null
        return VideoshotFrame(sheet, index % imgXLen * imgXSize, row % imgYLen * imgYSize, imgXSize, imgYSize)
    }
}
