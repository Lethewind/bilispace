package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.HighEnergyCurve
import dev.lethewind.bilispace.api.PlayerMetadata
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Coordinates per-part supplementary playback assets: player metadata (chapters/history/subtitles),
 * danmaku XML loading & filtering, high-energy curve, videoshot preview, and SponsorBlock segments.
 */
internal class PlayerPartAssetsCoordinator(
    private val api: BiliApiClient,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val windowScope: () -> CoroutineScope?,
    private val playback: PlaybackUpdates,
    private val playbackPositionMs: StateFlow<Long>,
) {
    private var metadata: Deferred<PlayerMetadata>? = null
    private var rawDanmaku = emptyList<DanmakuItem>()
    private var subtitleJob: Job? = null
    private var sponsorJob: Job? = null
    private var shotJob: Job? = null
    private var danmakuJob: Job? = null
    private var graphJob: Job? = null
    private var cuesRequested = false
    private var metadataFailed = false
    private var subtitleLoadFailed = false

    private val settings get() = state.value.settings
    private val current get() = state.value.player
    private val timeline get() = playback.timeline

    private fun player(change: PlayerUiState.() -> PlayerUiState) {
        state.update { it.copy(player = it.player.change()) }
    }

    fun resetPart() {
        metadata?.cancel()
        danmakuJob?.cancel()
        graphJob?.cancel()
        subtitleJob?.cancel()
        sponsorJob?.cancel()
        shotJob?.cancel()
        rawDanmaku = emptyList()
        cuesRequested = false
        metadataFailed = false
        subtitleLoadFailed = false
    }

    fun resetVideo() {
        rawDanmaku = emptyList()
        metadata = null
        subtitleJob = null
        sponsorJob = null
        shotJob = null
        danmakuJob = null
        graphJob = null
        cuesRequested = false
        metadataFailed = false
        subtitleLoadFailed = false
    }

    fun startMetadata(detail: VideoDetail, part: VideoPart) {
        metadataFailed = false
        // Fetch chapters and history even when subtitles are disabled.
        metadata = windowScope()?.async {
            try {
                val result = api.fetchPlayerMetadata(detail.bvid, part.cid)
                metadataFailed = false
                // Known tracks keep the subtitle switch usable even while subtitles are turned off.
                player { copy(chapters = result.chapters, subtitleAvailable = result.subtitleUrls.isNotEmpty()) }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                metadataFailed = true
                diagnostic("player metadata", e)
                PlayerMetadata()
            }
        }
    }

    suspend fun awaitLastPlayTimeMs(): Long? = withTimeoutOrNull(3_000) {
        metadata?.await()?.lastPlayTimeMs
    }

    fun startSupplementary(detail: VideoDetail, part: VideoPart) {
        loadExtras()
        val scope = windowScope() ?: return
        shotJob = scope.launch {
            val shots = api.fetchVideoshot(detail.bvid, part.cid)
            player { copy(videoshot = shots?.copy(durationSec = part.durationSec)) }
        }
        loadDanmaku(scope, part.cid)
        startHighEnergyGraph(scope, detail, part, danmakuJob)
    }

    private fun startHighEnergyGraph(scope: CoroutineScope, detail: VideoDetail, part: VideoPart, loadingDanmaku: Job?) {
        graphJob?.cancel()
        graphJob = scope.launch {
            val curve = api.fetchHighEnergyGraph(detail.bvid, part.cid).ifEmpty {
                loadingDanmaku?.join()
                if (rawDanmaku.isEmpty()) return@launch
                val duration = part.durationSec.takeIf { it > 0 }?.times(1000L)
                    ?: state.first { it.player.durationMs > 0 }.player.durationMs
                val items = rawDanmaku
                withContext(Dispatchers.Default) { HighEnergyCurve.fromDanmaku(items, duration) }
            }
            player { copy(highEnergyCurve = curve) }
        }
    }

    private fun loadDanmaku(scope: CoroutineScope, cid: Long) {
        danmakuJob = scope.launch {
            try {
                val items = api.fetchDanmaku(cid)
                diagnostic("danmaku count=${items.size}")
                // Local sends may finish before the initial XML response.
                val local = rawDanmaku.filter { it.isSelf }
                publishDanmaku(if (local.isEmpty()) items else (items + local).sortedBy { it.timeMs })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                player { withToast("弹幕加载失败") }
            } finally {
                if (isActive) player { copy(danmakuLoading = false) }
            }
        }
    }

    fun retryDanmaku() {
        val detail = current.detail ?: return
        val part = detail.parts.getOrNull(current.currentPartIndex) ?: return
        val scope = windowScope() ?: return
        if (danmakuJob?.isActive == true) return
        player { copy(danmakuLoading = true) }
        loadDanmaku(scope, part.cid)
        if (current.highEnergyCurve.isEmpty() && graphJob?.isActive != true) {
            startHighEnergyGraph(scope, detail, part, danmakuJob)
        }
    }

    fun requestSubtitleCues() {
        cuesRequested = true
        if (timeline.cues.isNotEmpty()) {
            subtitleLoadFailed = false
            player { copy(subtitleCues = timeline.cues, subtitleLoadFailed = false) }
        } else {
            loadExtras()
        }
    }

    fun loadExtras() {
        val video = current.detail ?: return
        val cid = video.parts.getOrNull(current.currentPartIndex)?.cid ?: return
        val scope = windowScope()
        val needSubtitles = settings.subtitlesEnabled || cuesRequested || current.audioOnlyMode ||
            (current.companionOpen && current.companionTab == CompanionTab.NOTES)
        if (!needSubtitles) subtitleJob?.cancel()
        else if ((current.subtitleCues == null || subtitleLoadFailed) && timeline.cues.isEmpty() && subtitleJob?.isActive != true) {
            subtitleLoadFailed = false
            player { copy(subtitleLoadFailed = false) }
            subtitleJob = scope?.launch {
                try {
                    val meta = if (metadataFailed || metadata == null) {
                        api.fetchPlayerMetadata(video.bvid, cid).also { result ->
                            metadataFailed = false
                            player {
                                copy(
                                    chapters = result.chapters,
                                    subtitleAvailable = result.subtitleUrls.isNotEmpty(),
                                )
                            }
                        }
                    } else {
                        metadata?.await() ?: PlayerMetadata()
                    }
                    val tracks = meta.subtitleUrls
                    val cues = api.fetchSubtitles(tracks)
                    timeline.cues = cues
                    subtitleLoadFailed = false
                    diagnostic("subtitles count=${cues.size}")
                    player {
                        copy(
                            subtitleText = timeline.text(playbackPositionMs.value, subtitlesEnabled),
                            subtitleAvailable = cues.isNotEmpty(),
                            subtitleCues = cues,
                            subtitleLoadFailed = false,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    diagnostic("subtitles", e)
                    subtitleLoadFailed = true
                    // Distinguish download failure from "genuinely no subtitles" so retry remains possible.
                    player { copy(subtitleCues = null, subtitleLoadFailed = true) }
                }
            }
        }
        if (!settings.sponsorBlockEnabled) sponsorJob?.cancel()
        else if (timeline.segments.isEmpty() && sponsorJob?.isActive != true) {
            sponsorJob = scope?.launch {
                timeline.segments = api.fetchSponsorSegments(video.bvid, cid)
                val segment = playback.segmentAt(playbackPositionMs.value, current.durationMs)
                player { copy(sponsorSegmentActive = segment != null) }
            }
        }
    }

    fun filterDanmakuIfNeeded(before: DanmakuSettings, after: DanmakuSettings): List<DanmakuItem> =
        if (before.showColor != after.showColor || before.showTop != after.showTop ||
            before.showBottom != after.showBottom || before.blockKeywords != after.blockKeywords
        ) filterDanmaku(rawDanmaku, after) else current.danmakuList

    fun appendSelfDanmaku(item: DanmakuItem) {
        val index = rawDanmaku.binarySearchBy(item.timeMs) { it.timeMs }
        publishDanmaku(rawDanmaku.toMutableList().apply { add(if (index < 0) index.inv() else index, item) })
    }

    private fun publishDanmaku(items: List<DanmakuItem>) {
        rawDanmaku = items
        player { copy(danmakuList = filterDanmaku(rawDanmaku, danmakuSettings)) }
    }
}
