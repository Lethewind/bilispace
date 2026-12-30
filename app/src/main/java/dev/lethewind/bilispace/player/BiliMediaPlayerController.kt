@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.api.DashStreamSelector
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.model.VideoAspectMode
import dev.lethewind.bilispace.state.diagnostic
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.function.BooleanSupplier
import kotlin.math.abs

internal class QualitySwitchUnavailable : Exception()

/** Owned by one cinema window. All operations, including release, run on the main thread. */
class BiliMediaPlayerController internal constructor(
    cookies: BiliCookieStore,
    createPlayer: (SpatialBinauralAudioProcessor) -> ExoPlayer,
    private val allowWarmSwitch: Boolean,
    private val x86Emulator: Boolean,
    tablesReady: BooleanSupplier = BooleanSupplier { true },
    private val decoders: DecoderNames = DecoderNames(),
    private val onEnded: () -> Unit,
) {
    internal constructor(
        cookies: BiliCookieStore, createPlayer: () -> ExoPlayer, allowWarmSwitch: Boolean, onEnded: () -> Unit,
    ) : this(cookies, { createPlayer() }, allowWarmSwitch, isX86EmulatorHost, onEnded = onEnded)

    constructor(context: Context, cookies: BiliCookieStore, onEnded: () -> Unit) :
        this(context, cookies, DecoderNames(), onEnded)

    private constructor(context: Context, cookies: BiliCookieStore, decoders: DecoderNames, onEnded: () -> Unit) : this(
        cookies, playerFactory(context.applicationContext, decoders),
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true, isX86EmulatorHost,
        AcousticTables.prepare(context.applicationContext), decoders, onEnded,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sourceBuilder = StreamSourceBuilder(cookies)
    private val recovery = PlayerRecoveryCoordinator()
    private val statsCollector = PlaybackStatsCollector()
    private val mutablePlayback = MutableStateFlow(Playback())
    val playback = mutablePlayback.asStateFlow()
    internal var avcFallbacks = AvcFallbacks()
    internal var streamRefresher: (suspend (StreamRefreshRequest) -> PlayStreamInfo?)? = null
    /** The response behind the current sources. A lower quality comes from here without another request. */
    private var streamInfo: PlayStreamInfo? = null
    private var activeQuality = 0
    internal var danmakuMode = DanmakuRenderMode.WINDOW
        set(value) {
            if (field == value) return
            field = value
            logSnapshot("danmaku")
        }
    private var muted = false
    private var volumeLevel = 1f
    private val outputVolume get() = if (muted) 0f else volumeLevel
    private var released = false
    private val output = VideoOutput()
    private val mutableSize = MutableStateFlow(VideoSize.UNKNOWN)
    val videoSize = mutableSize.asStateFlow()
    private val audio = PlayerAudioRouter(createPlayer, tablesReady)
    internal val headPoseSink: HeadPoseSink get() = audio

    fun setSpatialAudio(enabled: Boolean) {
        SpatialAudioSettings.current = SpatialAudioSettings.current.copy(enabled = enabled)
        audio.setEnabled(enabled)
    }
    private var player = audio.create()
    private var activeListener: Player.Listener? = null
    private var refreshJob: Job? = null

    init {
        try {
            audio.activate(player)
            attachListener(player)
        } catch (e: RuntimeException) {
            audio.release(player)
            throw e
        }
        scope.launch {
            while (isActive) {
                publish(tick = true)
                delay(if (player.isPlaying) 60L else 250L)
            }
        }
    }

    // Only a known clear video can be sampled. Recheck the selected decoder format after
    // every source switch, even if the playback Surface itself has not changed.
    internal fun readableVideoSource(): Long {
        if (released || player.playbackState != Player.STATE_READY) return -1L
        val item = player.currentMediaItem?.localConfiguration ?: return -1L
        val format = player.videoFormat ?: return -1L
        if (item.drmConfiguration != null || format.drmInitData != null ||
            format.cryptoType != C.CRYPTO_TYPE_NONE
        ) return -1L
        return recovery.currentSourceId
    }

    internal fun setInteracting(pressed: Boolean) {
        if (!released) recovery.setInteracting(pressed)
    }

    private fun attachListener(target: ExoPlayer): Player.Listener {
        val bound = createListener(target)
        activeListener = bound
        target.addListener(bound)
        return bound
    }

    private fun detachListener(target: ExoPlayer) {
        activeListener?.let(target::removeListener)
        activeListener = null
    }

    private fun cancelRefreshJob() {
        refreshJob?.cancel()
        refreshJob = null
    }

    // Main.immediate would re-enter the ExoPlayer callback. Drop stale work after
    // a stop, a retry, a quality switch or a new part.
    private fun postForSource(action: (sourceId: Long) -> Unit) {
        val id = recovery.currentSourceId
        scope.launch(Dispatchers.Main) {
            if (!released && recovery.isSourceCurrent(id)) action(id)
        }
    }

    // Media3 can continue with video only when no audio renderer accepts the track.
    private fun checkAudioSelection() {
        val fallbackIndex = recovery.aacFallbackTarget(player.playbackState) ?: return
        if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) postForSource {
            if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) retryWith(fallbackIndex)
        }
    }

    internal fun diagnostics(): PlaybackDiagnostics? = if (released) null else statsCollector.diagnose(
        player, recovery.currentSource, activeQuality, decoders, audio.path(player), danmakuMode, recovery.counts)

    private fun logSnapshot(reason: String) {
        diagnostics()?.let { diagnostic("playback snapshot reason=$reason ${it.summary()}") }
    }

    private fun resumePosition() = recovery.resumePosition(player.currentPosition)

    private fun retryWith(next: Int) {
        recovery.selectSource(next)
        prepare(resumePosition(), player.playWhenReady)
    }

    private fun createListener(boundPlayer: ExoPlayer): Player.Listener = object : Player.Listener {
        private fun isActiveOwner() = !released && boundPlayer === player

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (isActiveOwner()) recovery.clearStallTimer()
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (isActiveOwner()) checkAudioSelection()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (isActiveOwner()) publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!isActiveOwner()) return
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) recovery.clearStallTimer()
            if (playbackState == Player.STATE_READY) checkAudioSelection()
            if (playbackState == Player.STATE_ENDED) postForSource {
                if (player.playbackState == Player.STATE_ENDED) onEnded()
            }
        }

        override fun onRenderedFirstFrame() {
            if (!isActiveOwner()) return
            diagnostic("first frame")
            recovery.onRenderedFirstFrame(SystemClock.elapsedRealtime())
            logSnapshot("first_frame")
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (!isActiveOwner()) return
            mutableSize.value = videoSize
            output.updateSize(videoSize)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isActiveOwner() || recovery.sources.isEmpty()) return
            diagnostic("playback errorCode=${error.errorCode}", error)
            recovery.clearStallTimer()
            val loadGen = recovery.currentLoadId
            postForSource { sourceGen -> handlePlayerError(error, sourceGen, loadGen) }
        }
    }

    private fun handlePlayerError(error: PlaybackException, sourceGen: Long, loadGen: Long) {
        when (val action = recovery.decideErrorRecovery(error, avcFallbacks, streamRefresher != null)) {
            ErrorRecoveryAction.Ignore -> Unit
            ErrorRecoveryAction.RebuildDecoder -> {
                diagnostic("codec flush retry")
                if (!rebuildDecoder(resumePosition(), player.playWhenReady)) {
                    recovery.setPlaybackError("播放失败 (${error.errorCodeName})")
                    publish()
                }
            }
            is ErrorRecoveryAction.SwitchSource -> {
                diagnostic("playback source switch")
                retryWith(action.nextIndex)
            }
            is ErrorRecoveryAction.RefreshExpiredStream -> {
                diagnostic("stream refresh")
                refreshExpiredStream(action.request, sourceGen, loadGen, error)
            }
            ErrorRecoveryAction.RestartRenderers -> {
                diagnostic("HEVC decoder retry")
                restartRenderers(resumePosition(), player.playWhenReady)
            }
            is ErrorRecoveryAction.RetryLater -> {
                diagnostic("playback network retry attempt=${action.attempt} delayMs=${action.delayMs}")
                retryLater(action.delayMs, sourceGen, loadGen)
            }
            is ErrorRecoveryAction.LowerQuality -> {
                if (!lowerQuality(action.request, player.playWhenReady)) {
                    recovery.setPlaybackError("播放失败 (${error.errorCodeName})")
                    publish()
                }
            }
            is ErrorRecoveryAction.Fail -> {
                diagnostic("playback failed")
                logSnapshot("failed")
                recovery.setPlaybackError(action.message)
                publish()
            }
        }
    }

    private fun retryLater(delayMs: Long, sourceGen: Long, loadGen: Long) {
        cancelRefreshJob()
        refreshJob = scope.launch {
            delay(delayMs)
            if (released || !recovery.isLoadCurrent(loadGen) || !recovery.isSourceCurrent(sourceGen)) return@launch
            refreshJob = null
            recovery.beginDelayedRetry()
            // Read both now: the viewer can pause or seek during the wait.
            prepare(resumePosition(), player.playWhenReady)
        }
        publish()
    }

    /** Rebuild from the response already at hand. The remaining budgets carry over, so this cannot loop. */
    private fun lowerQuality(request: StreamRefreshRequest, play: Boolean): Boolean {
        val info = streamInfo ?: return false
        val position = resumePosition()
        val plan = runCatching {
            sourceBuilder.buildPlan(
                info, request.quality, position, switching = true,
                request.preferHevc, request.preferHiResAudio, x86Emulator, avcFallbacks,
            )
        }.onFailure { diagnostic("lower quality build failed", it) }.getOrNull() ?: return false
        diagnostic("playback lower quality from=$activeQuality to=${plan.quality}")
        recovery.commitPlan(plan, request.copy(quality = plan.quality), resetBudget = false)
        activeQuality = plan.quality
        statsCollector.clear()
        prepare(position, play)
        return true
    }

    private fun refreshExpiredStream(
        request: StreamRefreshRequest, sourceGen: Long, loadGen: Long, fallbackError: PlaybackException,
    ) {
        val refresher = streamRefresher ?: run {
            failAfterRefresh(fallbackError)
            return
        }
        cancelRefreshJob()
        refreshJob = scope.launch {
            val refreshed = try {
                refresher(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("stream refresh failed", e)
                null
            }
            if (released || !recovery.isLoadCurrent(loadGen) || !recovery.isSourceCurrent(sourceGen)) return@launch
            val position = resumePosition()
            val plan = refreshed?.let { info ->
                runCatching {
                    sourceBuilder.buildPlan(
                        info, request.quality, position, switching = true,
                        request.preferHevc, request.preferHiResAudio, x86Emulator, avcFallbacks,
                    )
                }.onFailure { diagnostic("stream refresh build failed", it) }.getOrNull()
            }
            if (released || !recovery.isLoadCurrent(loadGen) || !recovery.isSourceCurrent(sourceGen)) return@launch
            if (plan == null) {
                failAfterRefresh(fallbackError)
                return@launch
            }
            val play = player.playWhenReady
            recovery.commitPlan(plan, request.copy(quality = plan.quality), resetBudget = false)
            streamInfo = refreshed
            activeQuality = plan.quality
            statsCollector.clear()
            refreshJob = null
            prepare(position, play)
        }
    }

    private fun failAfterRefresh(error: PlaybackException) {
        recovery.finishRefreshAttempt()
        recovery.setPlaybackError("播放失败 (${error.errorCodeName})")
        publish()
    }

    // Only recover on the main clock tick, never re-enter a Media3 event callback.
    private fun publish(tick: Boolean = false) {
        if (released) return
        recovery.clearStallErrorIfProgressed(player.currentPosition.coerceAtLeast(0L))
        // A failed player is always idle, so READY alone means the position can be trusted.
        recovery.notePosition(player.currentPosition, ready = player.playbackState == Player.STATE_READY)
        val collected = statsCollector.collect(player, recovery.currentSource, recovery.errorMessage)
        // The decoder is idle while a refresh or a delayed retry is pending; to the viewer it is loading.
        val sample = collected.copy(
            buffering = collected.buffering || recovery.isRefreshInFlight, activeQuality = activeQuality)
        when (val decision = recovery.evaluateStall(sample, player, SystemClock.elapsedRealtime(), tick, avcFallbacks)) {
            StallDecision.None -> mutablePlayback.value = sample
            is StallDecision.ReportStallError -> {
                diagnostic("playback stall exhausted")
                mutablePlayback.value = sample.copy(error = decision.message)
            }
            is StallDecision.SwitchSource -> {
                diagnostic("playback stall positionMs=${sample.positionMs} aheadMs=${sample.bufferedMs - sample.positionMs} " +
                    "codec=${decision.codec} attempt=${decision.attempt} rebuild=false")
                prepare(recovery.resumePosition(sample.positionMs), true)
            }
            is StallDecision.Reprepare -> {
                diagnostic("playback low-buffer stall positionMs=${sample.positionMs} aheadMs=${sample.bufferedMs - sample.positionMs} " +
                    "codec=${decision.codec} attempt=${decision.attempt} reprepare=true")
                prepare(recovery.resumePosition(sample.positionMs), true)
            }
            is StallDecision.RestartRenderers -> {
                diagnostic("playback stall positionMs=${sample.positionMs} aheadMs=${sample.bufferedMs - sample.positionMs} " +
                    "codec=${decision.codec} attempt=${decision.attempt} rebuild=true")
                restartRenderers(recovery.resumePosition(sample.positionMs), true)
            }
            is StallDecision.LowerQuality -> {
                if (!lowerQuality(decision.request, true)) {
                    recovery.setPlaybackError("缓冲超时，请点击重试或切换清晰度", stall = true)
                    mutablePlayback.value = sample.copy(error = recovery.errorMessage)
                }
            }
        }
    }

    private fun rebuildDecoder(position: Long, play: Boolean): Boolean {
        // One rebuild per load or manual retry, shared with stall and HEVC recovery.
        recovery.markDecoderRebuilt()
        val old = player
        try {
            val next = audio.create()
            try {
                detachListener(old)
                next.playbackParameters = old.playbackParameters
                if (outputVolume != 1f) next.volume = outputVolume
                old.clearVideoSurface()
                audio.activate(next)
                output.bind(next)
                attachListener(next)
                player = next
            } catch (e: RuntimeException) {
                audio.activate(old)
                output.forget(next)
                audio.release(next)
                attachListener(old)
                output.bind(old)
                throw e
            }
            audio.release(old)
            prepare(position, play)
            return true
        } catch (e: RuntimeException) {
            recovery.advanceSourceId() // Drop duplicate errors posted before a failed handoff.
            diagnostic("codec flush retry failed", e)
            return false
        }
    }

    private fun restartRenderers(position: Long, play: Boolean) {
        // stop releases the renderers before prepare, retaining surface, speed and volume.
        recovery.markDecoderRebuilt()
        player.stop()
        prepare(position, play)
    }

    suspend fun load(
        info: PlayStreamInfo, qn: Int, startMs: Long = 0L, switching: Boolean = false,
        preferHevc: Boolean = true, preferHiResAudio: Boolean = false,
    ): Int {
        cancelRefreshJob()
        val id = recovery.beginLoad(switching)
        ensureLoading(id)
        val plan = sourceBuilder.buildPlan(
            info, qn, startMs, switching, preferHevc, preferHiResAudio, x86Emulator, avcFallbacks,
        )
        diagnostic("DASH qn=${plan.quality} codecId=${plan.primaryVideo?.codecId ?: 0}")
        // Keep the old track audible while the replacement buffers. If the device cannot
        // allocate a second decoder, fall back to reusing the current one at the live position.
        var warmError: PlaybackException? = null
        val warmIndex = if (switching && allowWarmSwitch && supportsSecondDecoder(player.videoFormat?.sampleMimeType)) {
            prepareWarmSource(plan, id) { warmError = it }
        } else null
        ensureLoading(id)
        val refreshMeta = StreamRefreshRequest(info.bvid, info.cid, plan.quality, preferHevc, preferHiResAudio, null)
        recovery.commitPlan(plan, refreshMeta, resetBudget = true, advanceSource = warmIndex != null)
        streamInfo = info
        activeQuality = plan.quality
        statsCollector.clear()
        if (warmIndex == null) {
            // A second decoder may simply be busy. Only skip a track on a format failure.
            warmError?.let { recovery.applyWarmSwitchFormatFallback(it, avcFallbacks) }
            prepare(if (switching) resumePosition() else startMs, !switching || player.playWhenReady)
        } else {
            recovery.selectSource(warmIndex)
            checkAudioSelection()
            publish()
        }
        return plan.quality
    }

    private suspend fun ensureLoading(id: Long) {
        currentCoroutineContext().ensureActive()
        if (released || !recovery.isLoadCurrent(id)) throw CancellationException("Playback load expired")
    }

    /** Only commit a new plan after its decoder takes ownership. In particular, an
     * eight-second prepare timeout must not restart the working source on the slow CDN. */
    private suspend fun prepareWarmSource(
        plan: BuiltStreamPlan, id: Long, onColdFallback: (PlaybackException) -> Unit,
    ): Int? {
        val old = player
        var index = 0
        var candidates = recovery.sourcesFor(plan)
        while (true) {
            var failure: PlaybackException? = null
            var audioMissing = false
            val source = candidates[index]
            val start = SystemClock.elapsedRealtime()
            val swapped = warmSwitch(source.urls, id, onMissingAudio = { audioMissing = true }) { failure = it }
            ensureLoading(id)
            diagnostic("warmSwitch qn=${plan.quality} index=$index committed=$swapped " +
                "elapsedMs=${SystemClock.elapsedRealtime() - start} errorCode=${failure?.errorCode ?: 0}")
            if (swapped) return index
            // Single-decoder devices and an already failed source still need the cold path.
            if (old !== player || recovery.currentSource == null || !canPlay() ||
                failure?.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            ) {
                failure?.let(onColdFallback)
                return null
            }
            val alternate = failure?.let { recovery.retryParser(candidates, index, plan.streamKey, it) }
            if (alternate != null) {
                candidates = alternate
                continue
            }
            // After the same-URL parser retry, allow at most one other source.
            if (index != 0 || candidates.size == 1) break
            index = when {
                audioMissing || failure?.isAudioFailure() == true -> candidates.indexOfFirst { it.fallbackAudio }
                failure?.isVideoFormatFailure() == true -> candidates.indexOfFirst { it.videoTrack != source.videoTrack }
                else -> 1
            }
            if (index <= 0) break
        }
        diagnostic("warmSwitch retained previous source")
        throw QualitySwitchUnavailable()
    }

    private suspend fun awaitWarmReady(
        next: ExoPlayer, old: ExoPlayer, id: Long, timeoutMs: Long,
    ): Boolean = withTimeoutOrNull(timeoutMs) {
        while (player === old && next.playerError == null && next.playbackState == Player.STATE_BUFFERING) {
            delay(16)
            ensureLoading(id)
        }
        player === old && next.playerError == null && next.playbackState == Player.STATE_READY
    } ?: false

    private suspend fun warmSwitch(
        source: DashStreamSelector.Source, id: Long, onMissingAudio: () -> Unit, onError: (PlaybackException) -> Unit,
    ): Boolean {
        val next = try {
            audio.create()
        } catch (e: RuntimeException) {
            diagnostic("decoder unavailable", e)
            return false
        }
        val old = player
        var restorePlay: Boolean? = null
        try {
            val initialSpeed = old.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
            val ahead = if (old.isPlaying) (WARM_SWITCH_AHEAD_MS * initialSpeed).toLong() else 0L
            val durationCap = old.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = (old.currentPosition + ahead).coerceAtMost(durationCap)
            next.playbackParameters = old.playbackParameters
            next.setMediaSource(sourceBuilder.createMediaSource(source), target)
            next.prepare()
            val ready = awaitWarmReady(next, old, id, WARM_SWITCH_PREPARE_TIMEOUT_MS)
            ensureLoading(id)
            // A codec flush failure can replace and release old while next buffers.
            if (player !== old) return false
            next.playerError?.let { onError(it); return false }
            if (!ready) {
                diagnostic("warmSwitch not ready phase=prepare state=${next.playbackState}")
                return false
            }
            // Compute catchup wall-clock timeout from remaining media distance / speed so slow
            // playback speeds (e.g. 0.5x) do not time out prematurely before catching up.
            val catchupSpeed = old.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
            val remainingAheadMs = (target - old.currentPosition).coerceIn(0L, ahead + 500L)
            val expectedCatchupWallMs = (maxOf(ahead, remainingAheadMs) / catchupSpeed).toLong()
            val catchupTimeoutMs = (expectedCatchupWallMs + WARM_SWITCH_CATCHUP_MARGIN_MS)
                .coerceIn(WARM_SWITCH_MIN_CATCHUP_MS, WARM_SWITCH_MAX_CATCHUP_MS)
            withTimeoutOrNull(catchupTimeoutMs) {
                while (player === old &&
                    next.playerError == null &&
                    next.playbackState == Player.STATE_READY &&
                    old.isPlaying &&
                    old.currentPosition + 16 < target &&
                    target - old.currentPosition <= ahead + 500L
                ) {
                    delay(16)
                    ensureLoading(id)
                }
            }
            ensureLoading(id)
            if (player !== old) return false
            next.playerError?.let { onError(it); return false }
            if (next.playbackState != Player.STATE_READY) return false
            val livePosition = old.currentPosition
            val handoffTarget = if (abs(target - livePosition) > 40) {
                val seekStartMs = SystemClock.elapsedRealtime()
                next.seekTo(livePosition)
                val seekReady = awaitWarmReady(next, old, id, WARM_SWITCH_SEEK_READY_TIMEOUT_MS)
                ensureLoading(id)
                if (player !== old) return false
                next.playerError?.let { onError(it); return false }
                if (!seekReady) {
                    diagnostic("warmSwitch not ready phase=seek")
                    return false
                }

                val oldNow = old.currentPosition
                val nextNow = next.currentPosition
                val seekElapsedMs = (SystemClock.elapsedRealtime() - seekStartMs).coerceAtLeast(0L)
                val currentSpeed = old.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
                if (isAbnormalPositionJump(livePosition, oldNow, seekElapsedMs, old.isPlaying, currentSpeed)) {
                    return false
                }

                val driftMs = oldNow - nextNow
                if (abs(driftMs) > WARM_SWITCH_HANDOFF_DRIFT_TOLERANCE_MS) {
                    val calibrationLeadMs = if (old.isPlaying) {
                        (WARM_SWITCH_CALIBRATION_LEAD_MS * currentSpeed).toLong()
                            .coerceIn(0L, WARM_SWITCH_MAX_CALIBRATION_LEAD_MS)
                    } else 0L
                    val calibrationDurationCap = old.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    val calibrationTarget = (oldNow + calibrationLeadMs).coerceAtMost(calibrationDurationCap)
                    val calibrationStartMs = SystemClock.elapsedRealtime()
                    next.seekTo(calibrationTarget)
                    val calibratedReady = awaitWarmReady(next, old, id, WARM_SWITCH_SEEK_READY_TIMEOUT_MS)
                    ensureLoading(id)
                    if (player !== old) return false
                    next.playerError?.let { onError(it); return false }
                    if (!calibratedReady) {
                        diagnostic("warmSwitch not ready phase=calibration")
                        return false
                    }

                    val oldAfter = old.currentPosition
                    val nextAfter = next.currentPosition
                    val calibrationElapsedMs = (SystemClock.elapsedRealtime() - calibrationStartMs).coerceAtLeast(0L)
                    val afterSpeed = old.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
                    if (isAbnormalPositionJump(oldNow, oldAfter, calibrationElapsedMs, old.isPlaying, afterSpeed)) {
                        return false
                    }
                    val forwardToleranceMs = maxOf(WARM_SWITCH_HANDOFF_DRIFT_TOLERANCE_MS, calibrationLeadMs)
                    if (oldAfter - nextAfter > WARM_SWITCH_HANDOFF_DRIFT_TOLERANCE_MS ||
                        nextAfter - oldAfter > forwardToleranceMs
                    ) {
                        return false
                    }
                    nextAfter.coerceAtLeast(0L)
                } else {
                    nextNow.coerceAtLeast(0L)
                }
            } else target
            // Never swap surface or release old unless candidate is genuinely READY at handoff time.
            if (player !== old || next.playerError != null || next.playbackState != Player.STATE_READY) return false
            if (source.audio != null && !next.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
                diagnostic("warmSwitch not ready phase=audio")
                onMissingAudio()
                return false
            }
            val play = old.playWhenReady
            next.playbackParameters = old.playbackParameters
            // Commit ownership only after all fallible binding steps. On failure,
            // release next before rebinding the old TextureView or Stage surface.
            restorePlay = play
            detachListener(old)
            old.pause()
            old.clearVideoSurface()
            audio.activate(next)
            output.bind(next)
            // Read mute at handoff, since it can change while the new decoder buffers.
            if (outputVolume != 1f) next.volume = outputVolume
            next.playWhenReady = play
            val nextListener = attachListener(next)
            player = next
            recovery.awaitFirstProgress(handoffTarget)
            val nextSize = next.videoSize
            if (nextSize.width > 0 && nextSize.height > 0) {
                nextListener.onVideoSizeChanged(nextSize)
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            diagnostic("quality switch", e)
            return player === next
        } finally {
            if (player === next) {
                audio.release(old)
            } else {
                if (restorePlay != null && !released) audio.activate(old)
                output.forget(next)
                audio.release(next)
                if (restorePlay != null && !released) {
                    attachListener(old)
                    old.playWhenReady = restorePlay
                    output.bind(old)
                }
            }
        }
    }

    private fun prepare(position: Long, play: Boolean) {
        if (released) return
        val source = recovery.currentSource ?: return
        val target = position.coerceAtLeast(0L)
        cancelRefreshJob()
        recovery.awaitFirstProgress(target)
        recovery.advanceSourceId()
        output.beginSource(player)
        player.setMediaSource(sourceBuilder.createMediaSource(source.urls), target)
        player.playWhenReady = play
        player.prepare()
        publish()
    }

    fun stop() {
        if (released) return
        cancelRefreshJob()
        recovery.clear()
        streamInfo = null
        activeQuality = 0
        statsCollector.clear()
        player.stop()
        player.clearMediaItems()
        output.beginSource(player)
        publish()
    }

    // Lifecycle changes can precede the next playback snapshot, including during buffering.
    private fun canPlay() = !released && player.playbackState != Player.STATE_ENDED &&
        player.playbackState != Player.STATE_IDLE

    // A pending recovery starts playback by itself, so it has to obey pause and resume as well.
    private fun recovering() = !released && recovery.isRefreshInFlight

    fun isActivelyPlaying(): Boolean = (canPlay() || recovering()) && player.playWhenReady

    fun pause() {
        if (released) return
        recovery.clearStallTimer()
        if (isActivelyPlaying()) player.pause()
    }

    fun resume() {
        if (recovering()) {
            if (!player.playWhenReady) player.play()
            return
        }
        if (canPlay() && !player.playWhenReady && recovery.errorMessage == null && player.playerError == null) {
            player.play()
        }
    }

    fun retryFromCurrentPosition(): Boolean {
        if (released || !recovery.onManualRetry()) return false
        cancelRefreshJob()
        prepare(resumePosition(), true)
        return true
    }

    fun toggle() {
        if (released) return
        recovery.clearStallTimer()
        when {
            recovery.errorMessage != null -> retryFromCurrentPosition()
            player.playbackState == Player.STATE_ENDED -> {
                seekTo(0)
                player.play()
            }
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }

    fun setMuted(muted: Boolean) {
        if (released || this.muted == muted) return
        this.muted = muted
        player.volume = outputVolume
    }

    fun setPlayerVolume(level: Float) {
        if (released || !level.isFinite()) return
        val value = level.coerceIn(0f, 1f)
        if (value == volumeLevel) return
        volumeLevel = value
        player.volume = outputVolume
    }

    fun setSpeed(speed: Float) {
        if (!released) player.setPlaybackSpeed(speed)
    }

    fun setTemporarySpeed(speed: Float?, playbackSpeed: Float) {
        if (released) return
        if (speed == null) setSpeed(playbackSpeed)
        else if (speed.isFinite() && isActivelyPlaying()) setSpeed(speed.coerceIn(0.5f, 3f))
    }

    fun setAspectMode(mode: VideoAspectMode) {
        if (!released) output.setAspectMode(mode)
    }

    fun seekTo(positionMs: Long) {
        if (released) return
        recovery.clearStallErrorOnSeek()
        val target = positionMs.coerceIn(0L, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        recovery.awaitFirstProgress(target, player.currentPosition)
        player.seekTo(target)
        publish()
    }

    fun seekRelative(deltaMs: Long) {
        if (!released) seekTo(player.currentPosition + deltaMs)
    }

    fun rewind() = seekRelative(-10_000)
    fun forward() = seekRelative(10_000)

    internal fun attach(view: CinemaView) {
        if (!released) output.attach(player, view)
    }

    internal fun detach(view: CinemaView) {
        if (!released) output.detach(player, view)
    }

    fun attachSurface(surface: Surface) {
        check(!released)
        output.attachSurface(player, surface)
    }

    internal fun ownsSurface(surface: Surface) = !released && surface.isValid && output.owns(player, surface)

    internal fun cinemaVideo(surface: Surface, requirePanelFrame: Boolean = false) =
        output.sample(player, surface, requirePanelFrame)

    internal fun cinemaPanelUpdated(surface: Surface) {
        if (!released) output.panelUpdated(player, surface)
    }

    fun detachSurface(surface: Surface) {
        if (!released) output.detachSurface(player, surface)
    }

    fun release() {
        if (released) return
        muted = false
        released = true
        cancelRefreshJob()
        scope.cancel()
        recovery.clear()
        statsCollector.clear()
        try {
            output.clear(player)
            detachListener(player)
        } finally {
            audio.releaseAll()
        }
    }

    private fun isAbnormalPositionJump(
        beforeMs: Long,
        afterMs: Long,
        elapsedWallMs: Long,
        playing: Boolean,
        speed: Float,
    ): Boolean {
        if (afterMs < beforeMs - WARM_SWITCH_BACKWARD_SEEK_TOLERANCE_MS) return true
        val forwardDeltaMs = afterMs - beforeMs
        if (forwardDeltaMs <= WARM_SWITCH_LARGE_JUMP_THRESHOLD_MS) return false
        val maxNormalForwardMs = if (playing) {
            maxOf(
                WARM_SWITCH_LARGE_JUMP_THRESHOLD_MS,
                (elapsedWallMs * speed).toLong() + WARM_SWITCH_NORMAL_ADVANCE_SLACK_MS,
            )
        } else {
            WARM_SWITCH_LARGE_JUMP_THRESHOLD_MS
        }
        return forwardDeltaMs > maxNormalForwardMs
    }

    private companion object {
        const val WARM_SWITCH_AHEAD_MS = 1_500L
        const val WARM_SWITCH_PREPARE_TIMEOUT_MS = 8_000L
        const val WARM_SWITCH_MIN_CATCHUP_MS = 800L
        const val WARM_SWITCH_MAX_CATCHUP_MS = 4_000L
        const val WARM_SWITCH_CATCHUP_MARGIN_MS = 400L
        const val WARM_SWITCH_SEEK_READY_TIMEOUT_MS = 4_000L
        const val WARM_SWITCH_BACKWARD_SEEK_TOLERANCE_MS = 200L
        const val WARM_SWITCH_LARGE_JUMP_THRESHOLD_MS = 2_500L
        const val WARM_SWITCH_NORMAL_ADVANCE_SLACK_MS = 500L
        const val WARM_SWITCH_HANDOFF_DRIFT_TOLERANCE_MS = 400L
        const val WARM_SWITCH_CALIBRATION_LEAD_MS = 300L
        const val WARM_SWITCH_MAX_CALIBRATION_LEAD_MS = 600L
    }
}
