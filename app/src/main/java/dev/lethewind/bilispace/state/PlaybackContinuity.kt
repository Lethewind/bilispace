package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.Playback
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

private const val MIN_BODY_AFTER_SKIP_MS = 30_000L

private fun hasSufficientBody(durationMs: Long, settings: AppSettings): Boolean {
    val introMs = settings.skipIntroSec.coerceAtLeast(0) * 1_000L
    val outroMs = settings.skipOutroSec.coerceAtLeast(0) * 1_000L
    return durationMs >= introMs + outroMs + MIN_BODY_AFTER_SKIP_MS
}

private fun VideoDetail.nextEpisode(): VideoCard? {
    val episodes = season?.episodes ?: return null
    val index = episodes.indexOfFirst { it.bvid == bvid }
    if (index < 0) return null
    val next = episodes.getOrNull(index + 1) ?: return null
    if (next.episodeId > 0) return season.episodeCard(next)
    return VideoCard(next.bvid, next.aid, next.cid, next.title, next.coverUrl,
        authorName, authorFaceUrl, authorMid, durationSec = next.durationSec)
}

/** Part timers end on source changes. The sleep timer belongs to the open player. */
internal class PlaybackContinuity(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val store: PlaybackResumeStore,
    private val snapshot: () -> Playback?,
    private val seek: (Long) -> Unit,
    private val open: (VideoCard, continueWatchLater: Boolean) -> Unit,
    private val pause: () -> Unit,
    private val replay: () -> Unit,
    private val nowMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val onProgress: (positionMs: Long?, durationMs: Long, force: Boolean) -> Unit = { _, _, _ -> },
    private val onOutroReached: () -> Unit = {},
) {
    private val player get() = state.value.player
    private var ticker: Job? = null
    private var banner: Job? = null
    private var countdown: Job? = null
    private var sleepTimer: Job? = null
    private var pendingPosition: Long? = null
    private var startedWithIntroSkipSec: Int? = null
    private var pendingIntroSkip = false
    private var introSkipSuppressed = false
    private var outroSuppressedForPart = false
    private var ended = false
    private var inEndMargin = false

    private fun update(change: PlayerUiState.() -> PlayerUiState) {
        state.update { it.copy(player = it.player.change()) }
    }

    suspend fun startPosition(bvid: String, part: VideoPart, serverPosition: suspend () -> Long): Long {
        startedWithIntroSkipSec = null
        pendingPosition = null
        pendingIntroSkip = false
        val local = store.get(bvid, part.cid)
        val duration = (part.durationSec * 1_000L).takeIf { it > 0 } ?: local?.durationMs ?: 0L
        if (state.value.settings.resumePlaybackEnabled) {
            val position = local?.positionMs ?: serverPosition()
            if (state.value.settings.resumePlaybackEnabled && position >= 10_000L) {
                if (duration == 0L) pendingPosition = position
                else if (position <= duration - 15_000L) return position
            }
        }

        val settings = state.value.settings
        val target = settings.skipIntroSec * 1_000L
        if (introSkipSuppressed || target <= 0L) return 0L
        if (duration == 0L) pendingIntroSkip = true
        else if (hasSufficientBody(duration, settings)) {
            startedWithIntroSkipSec = settings.skipIntroSec
            return target
        }
        return 0L
    }

    fun loaded(startMs: Long, isRetry: Boolean = false, showStartBanner: Boolean = true) {
        // A retry at the current playhead bypasses startPosition and its intro reset.
        if (isRetry) startedWithIntroSkipSec = null
        // Opening a part may resolve metadata before playback starts. Only restart explicitly writes zero.
        onProgress(startMs.takeIf { it > 0 }, snapshot()?.durationMs ?: 0L, true)
        if (startMs > 0 && showStartBanner) showBanner(startMs, startedWithIntroSkipSec)
        snapshot()?.let(::onPlayback)
    }

    private fun clearBanner() {
        banner?.cancel()
        banner = null
        update { copy(resumedFromMs = null, skippedIntroSec = null) }
    }

    private fun showBanner(position: Long, introSec: Int? = null) {
        banner?.cancel()
        update { copy(resumedFromMs = position.takeIf { introSec == null }, skippedIntroSec = introSec) }
        banner = scope.launch {
            delay(6_000)
            update { copy(resumedFromMs = null, skippedIntroSec = null) }
        }
    }

    fun restart() {
        val stream = player.streamInfo ?: return
        clearBanner()
        pendingPosition = null
        pendingIntroSkip = false
        startedWithIntroSkipSec = null
        introSkipSuppressed = true
        ended = false
        cancelUpNext()
        store.remove(stream.bvid, stream.cid)
        onProgress(0L, snapshot()?.durationMs ?: 0L, true)
        seek(0L)
    }

    // Resolve both candidates before seeking, since the decoder may publish a sample inline.
    private fun applyPendingStart(p: Playback): Boolean {
        if (p.durationMs <= 0 || (pendingPosition == null && !pendingIntroSkip)) return false
        val position = pendingPosition
        val checkIntro = pendingIntroSkip
        pendingPosition = null
        pendingIntroSkip = false
        val settings = state.value.settings
        if (position != null && settings.resumePlaybackEnabled && position <= p.durationMs - 15_000L) {
            seek(position)
            showBanner(position)
            return true
        }
        if (!checkIntro || introSkipSuppressed) return false
        val target = settings.skipIntroSec * 1_000L
        if (target <= 0L || p.positionMs >= target || !hasSufficientBody(p.durationMs, settings)) return false
        seek(target)
        showBanner(target, settings.skipIntroSec)
        return true
    }

    /** A seek or end action consumes the sample. Do not publish it over the new playhead. */
    fun onPlayback(p: Playback): Boolean {
        val stream = player.streamInfo ?: return false
        val nearEnd = p.durationMs > 0 && p.positionMs > p.durationMs - 15_000L
        if (nearEnd && !inEndMargin) store.remove(stream.bvid, stream.cid)
        inEndMargin = nearEnd
        if (applyPendingStart(p)) return true

        val settings = state.value.settings
        val outroMs = settings.skipOutroSec * 1_000L
        val inOutro = outroMs > 0 && hasSufficientBody(p.durationMs, settings) &&
            p.positionMs >= p.durationMs - outroMs
        if (p.playing && inOutro && !ended && !outroSuppressedForPart &&
            (player.abLoopStartMs == null || player.abLoopEndMs == null)) {
            outroSuppressedForPart = true
            update { withToast("已跳过片尾") }
            onOutroReached()
            return true
        }
        if (p.playing && !inOutro) ended = false
        if (p.playing && ticker == null) {
            ticker = scope.launch {
                while (isActive) {
                    delay(5_000)
                    save(force = false)
                }
            }
        } else if (!p.playing && ticker != null) {
            ticker?.cancel()
            ticker = null
            save(force = true)
        }
        return false
    }

    private fun save(force: Boolean) {
        val stream = player.streamInfo ?: return
        val p = snapshot() ?: return
        if (ended || p.positionMs <= 0) return
        onProgress(p.positionMs, p.durationMs, force)
        val duration = p.durationMs.takeIf { it > 0 }
            ?: player.detail?.parts?.getOrNull(player.currentPartIndex)?.durationSec?.times(1000L)
            ?: return
        if (duration > 0) store.save(stream.bvid, stream.cid, p.positionMs, duration)
    }

    fun leavePart() {
        save(force = true)
        ticker?.cancel()
        ticker = null
        clearBanner()
        cancelUpNext()
        pendingPosition = null
        startedWithIntroSkipSec = null
        pendingIntroSkip = false
        introSkipSuppressed = false
        outroSuppressedForPart = false
        inEndMargin = false
        ended = false
    }

    fun setSleepTimer(option: SleepTimerOption) {
        if (!player.isOpen && option != SleepTimerOption.OFF) return
        sleepTimer?.cancel()
        sleepTimer = null
        val seconds = (option.minutes * 60).takeIf { it > 0 }
        if (option == SleepTimerOption.END_OF_VIDEO) cancelUpNext()
        update {
            val next = copy(sleepTimerOption = option, sleepTimerRemainingSec = seconds)
            when (option) {
                SleepTimerOption.END_OF_VIDEO -> next.withToast("将在本集播完后暂停")
                SleepTimerOption.OFF -> next
                else -> next.withToast("将在${option.label}后暂停")
            }
        }
        if (seconds == null) return
        // Use a deadline so a delayed main thread never extends the timer.
        val deadline = nowMs() + seconds * 1_000L
        sleepTimer = scope.launch {
            while (true) {
                val left = deadline - nowMs()
                if (left <= 0) break
                update { copy(sleepTimerRemainingSec = ((left + 999) / 1_000).toInt()) }
                delay((left - 1) % 1_000 + 1)
            }
            pauseForSleep("定时时间已到，已暂停播放")
        }
    }

    private fun pauseForSleep(message: String) {
        sleepTimer = null
        cancelUpNext()
        save(force = true)
        ticker?.cancel()
        ticker = null
        ended = true
        pause()
        update { copy(sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingSec = null,
            isPlaying = false, playWhenReady = false).withToast(message) }
    }

    private fun nextWatchLater(bvid: String): VideoCard? {
        if (!player.watchLaterQueueActive) return null
        val items = state.value.watchLaterItems
        val index = items.indexOfFirst { it.bvid == bvid }
        return if (index < 0) null else items.getOrNull(index + 1)
    }

    fun onEnded(selectPart: (Int) -> Unit) {
        if (ended) return
        ended = true
        ticker?.cancel()
        ticker = null
        player.streamInfo?.let {
            store.remove(it.bvid, it.cid)
            snapshot()?.let { p -> onProgress(p.positionMs, p.durationMs, true) }
        }
        cancelUpNext()
        if (player.sleepTimerOption == SleepTimerOption.END_OF_VIDEO) {
            return pauseForSleep("本集已播完，定时暂停生效")
        }
        when (player.playbackLoopMode) {
            PlaybackLoopMode.SINGLE_LOOP -> return replay()
            PlaybackLoopMode.PAUSE_AFTER -> return pause()
            PlaybackLoopMode.AUTO_NEXT -> Unit
        }
        val settings = state.value.settings
        player.nextPart(settings)?.let { return selectPart(it) }
        // Unlike a natural end, a skipped outro still has frames to play during the countdown.
        if (snapshot()?.playing == true) pause()
        val detail = player.detail ?: return
        if (player.currentPartIndex != detail.parts.lastIndex) return
        val (video, fromWatchLater) = detail.nextEpisode()?.let { it to false }
            ?: nextWatchLater(detail.bvid)?.let { it to true }
            ?: player.relatedVideos.firstOrNull()?.takeIf { settings.autoPlayRelated }?.let { it to false }
            ?: return
        countdown = scope.launch {
            // Observe only during this countdown. Cancelling the timer also stops the observer.
            if (fromWatchLater) launch {
                state.map { it.watchLaterItems }.distinctUntilChanged()
                    .first { items -> items.none { it.bvid == video.bvid } }
                cancelRemovedVideo()
            }
            for (seconds in 5 downTo 1) {
                update { copy(upNextVideo = video, upNextCountdownSec = seconds,
                    upNextFromWatchLater = fromWatchLater) }
                delay(1_000)
            }
            playUpNextNow()
        }
    }

    fun onManualSeek() {
        pendingPosition = null
        pendingIntroSkip = false
        if (player.skippedIntroSec != null) clearBanner()
        outroSuppressedForPart = true
        ended = false
        cancelUpNext()
    }

    fun cancelUpNext() {
        if (countdown != null) outroSuppressedForPart = true
        countdown?.cancel()
        countdown = null
        if (player.upNextVideo != null) update {
            copy(upNextVideo = null, upNextCountdownSec = null, upNextFromWatchLater = false)
        }
    }

    private fun cancelRemovedVideo() {
        cancelUpNext()
        update { withToast("下一条已移出稍后再看") }
    }

    fun playUpNextNow() {
        val current = state.value
        val video = current.player.upNextVideo ?: return
        val fromWatchLater = current.player.upNextFromWatchLater
        // A click or the timeout can run before the list observer resumes.
        if (fromWatchLater && current.watchLaterItems.none { it.bvid == video.bvid }) {
            return cancelRemovedVideo()
        }
        cancelUpNext()
        open(video, fromWatchLater)
    }
}
