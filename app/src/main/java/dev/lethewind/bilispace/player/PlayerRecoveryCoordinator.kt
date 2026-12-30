@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.media.MediaParser
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import dev.lethewind.bilispace.api.VideoCodec
import dev.lethewind.bilispace.api.videoCodec

internal fun PlaybackException.isAudioFailure(): Boolean =
    androidx.media3.common.MimeTypes.isAudio((this as? ExoPlaybackException)?.rendererFormat?.sampleMimeType)

internal fun PlaybackException.isTransientCodecStateFailure(): Boolean {
    // Media3 1.5.1 reports unexpected IllegalStateException as FAILED_RUNTIME_CHECK.
    // The single-argument createForUnexpected and wrapped runtime errors use UNSPECIFIED.
    when (errorCode) {
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        PlaybackException.ERROR_CODE_UNSPECIFIED ->
            if ((this as? ExoPlaybackException)?.type != ExoPlaybackException.TYPE_UNEXPECTED) return false
        PlaybackException.ERROR_CODE_DECODING_FAILED -> if (isAudioFailure()) return false
        else -> return false
    }
    return generateSequence(cause) { it.cause }.any { failure ->
        failure is IllegalStateException && failure.stackTrace.any { frame ->
            when (frame.className) {
                "android.media.MediaCodec" -> frame.methodName == "flush" || frame.methodName == "native_flush"
                "androidx.media3.exoplayer.mediacodec.MediaCodecRenderer",
                "androidx.media3.exoplayer.video.MediaCodecVideoRenderer" ->
                    frame.methodName == "onPositionReset" || frame.methodName == "flushCodec"
                else -> false
            }
        }
    }
}

private fun PlaybackException.isVideoParserFailure(): Boolean {
    if ((this as? ExoPlaybackException)?.type == ExoPlaybackException.TYPE_RENDERER) return false
    if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
        errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
    ) return true
    // Both extractors can surface through Loader's generic IO error. A network failure alone
    // should still advance to the next CDN, without changing the parser.
    return generateSequence(cause) { it.cause }.any {
        it is IndexOutOfBoundsException || it is ParserException ||
            it is MediaParser.ParsingException || it is MediaParser.UnrecognizedInputFormatException
    }
}

internal fun PlaybackException.isVideoFormatFailure(): Boolean =
    when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> !isAudioFailure()
        else -> isVideoParserFailure()
    }

internal fun PlaybackException.httpStatusCode(): Int? =
    generateSequence<Throwable>(this) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
        ?.responseCode

internal fun PlaybackException.isExpiredOrForbiddenHttpError(): Boolean {
    val status = httpStatusCode()
    if (status == 403 || status == 410) return true
    return errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && status == null
}

/** Worth asking the same address again a little later. An unclassified IO error is not. */
internal fun PlaybackException.isTransientNetworkFailure(): Boolean {
    val status = httpStatusCode()
    if (status != null) return status in 500..599 || status == 408 || status == 429
    return errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
}

internal data class StreamRefreshRequest(
    val bvid: String,
    val cid: Long,
    val quality: Int,
    val preferHevc: Boolean,
    val preferHiResAudio: Boolean,
    val httpStatus: Int?,
)

internal sealed interface ErrorRecoveryAction {
    data object Ignore : ErrorRecoveryAction
    data object RebuildDecoder : ErrorRecoveryAction
    data class SwitchSource(val nextIndex: Int) : ErrorRecoveryAction
    data class RefreshExpiredStream(val request: StreamRefreshRequest, val attempt: Int) : ErrorRecoveryAction
    data object RestartRenderers : ErrorRecoveryAction
    data class RetryLater(val delayMs: Long, val attempt: Int) : ErrorRecoveryAction
    data class LowerQuality(val request: StreamRefreshRequest) : ErrorRecoveryAction
    data class Fail(val message: String) : ErrorRecoveryAction
}

internal sealed interface StallDecision {
    data object None : StallDecision
    data class SwitchSource(val nextIndex: Int, val attempt: Int, val codec: VideoCodec?) : StallDecision
    data class Reprepare(val attempt: Int, val codec: VideoCodec?) : StallDecision
    data class RestartRenderers(val attempt: Int, val codec: VideoCodec?) : StallDecision
    data class LowerQuality(val request: StreamRefreshRequest) : StallDecision
    data class ReportStallError(val message: String) : StallDecision
}

/** Spent budgets, plus [total], which only a new load or a manual retry resets. */
internal data class RecoveryCounts(
    val total: Int = 0,
    val networkRetries: Int = 0,
    val sourceSwitches: Int = 0,
    val urlRefreshes: Int = 0,
    val stalls: Int = 0,
    val lowBuffer: Int = 0,
    val qualityDrops: Int = 0,
    val decoderRebuilt: Boolean = false,
)

/**
 * Coordinates stream session generations, CDN/codec/audio fallback selection,
 * MediaCodec.flush rebuild budget, HTTP 403/410 stream refresh budgeting, and stall watchdog state.
 */
internal class PlayerRecoveryCoordinator(
    private val maxStallRecoveries: Int = DEFAULT_MAX_STALL_RECOVERIES,
    private val maxLowBufferRecoveries: Int = DEFAULT_MAX_LOW_BUFFER_RECOVERIES,
    private val maxUrlRefreshes: Int = DEFAULT_MAX_URL_REFRESHES,
    private val maxErrorSwitches: Int = DEFAULT_MAX_ERROR_SWITCHES,
    private val maxNetworkRetries: Int = DEFAULT_MAX_NETWORK_RETRIES,
    private val maxQualityDrops: Int = DEFAULT_MAX_QUALITY_DROPS,
) {
    var sources: List<PlaybackSource> = emptyList()
        private set
    var index: Int = 0
        private set
    var streamKey: StreamKey? = null
        private set
    var errorMessage: String? = null
        private set
    var stallErrorActive: Boolean = false
        private set

    private var requestMeta: StreamRefreshRequest? = null
    private var loadId: Long = 0L
    private var sourceId: Long = 0L
    private var stalledSince: Long? = null
    private var stallPosition: Long = 0L
    private var lowBufferStalledSince: Long? = null
    private var lowBufferPositionMs: Long = 0L
    private var lowBufferBufferedMs: Long = 0L
    private var lowBufferRecoveries: Int = 0
    private var trickleSince: Long? = null
    private var tricklePositionMs: Long = 0L
    private var trickleBufferedMs: Long = 0L
    private val parserFallbacks = StreamFallbacks()
    private var stablePlaybackSince: Long? = null
    private var stablePlaybackStartPosMs: Long = C.TIME_UNSET
    private var stablePlaybackLastPosMs: Long = C.TIME_UNSET
    private var stablePlaybackLastAdvanceAtMs: Long = C.TIME_UNSET
    private var awaitingFirstProgress: Boolean = false
    private var progressTargetMs: Long = 0L
    private var preSeekPositionMs: Long = C.TIME_UNSET
    private var recoveries: Int = 0
    private var decoderRebuilt: Boolean = false
    private var urlRefreshAttempts: Int = 0
    private var errorSwitches: Int = 0
    private var networkRetries: Int = 0
    private var qualityDrops: Int = 0
    private var total: Int = 0
    private var lowerQuality: Int? = null
    private var anchorMs: Long = 0L
    private var healthySince: Long? = null
    private var healthyStartMs: Long = 0L
    private var healthyLastMs: Long = 0L
    /** A URL refresh or a delayed retry owns the next prepare. */
    private var refreshInFlight: Boolean = false
    private var interacting: Boolean = false

    val currentSource: PlaybackSource?
        get() = sources.getOrNull(index)

    val aacIndex: Int
        get() = sources.indexOfFirst { it.fallbackAudio }

    val canRecover: Boolean
        get() = recoveries < maxStallRecoveries && !decoderRebuilt

    val currentLoadId: Long
        get() = loadId

    val currentSourceId: Long
        get() = sourceId

    val isRefreshInFlight: Boolean
        get() = refreshInFlight

    val counts: RecoveryCounts
        get() = RecoveryCounts(total, networkRetries, errorSwitches, urlRefreshAttempts, recoveries,
            lowBufferRecoveries, qualityDrops, decoderRebuilt)

    /** Remember where the viewer is while the decoder is known to be right. */
    fun notePosition(positionMs: Long, ready: Boolean) {
        if (ready && positionMs > 0L) anchorMs = positionMs
    }

    /** A failed or replaced source can report zero. A real seek to zero moves the anchor there as well. */
    fun resumePosition(liveMs: Long): Long = if (liveMs > 0L) liveMs else anchorMs

    fun beginLoad(switching: Boolean): Long {
        val id = ++loadId
        refreshInFlight = false
        if (!switching) {
            // Immediately invalidate stale error/ended callbacks from the previous video or part.
            sourceId++
            stalledSince = null
            lowBufferStalledSince = null
            trickleSince = null
            anchorMs = 0L
            resetStablePlaybackTracking()
        }
        return id
    }

    fun isLoadCurrent(id: Long): Boolean = loadId == id

    fun advanceSourceId(): Long {
        refreshInFlight = false
        return ++sourceId
    }

    fun isSourceCurrent(id: Long): Boolean = sourceId == id && sources.isNotEmpty()

    fun setPlaybackError(message: String?, stall: Boolean = false) {
        errorMessage = message
        stallErrorActive = stall
    }

    fun clearStallErrorIfProgressed(positionMs: Long) {
        if (stallErrorActive && positionMs > stallPosition) {
            setPlaybackError(null)
        }
    }

    fun clearStallErrorOnSeek() {
        if (stallErrorActive) setPlaybackError(null)
    }

    private fun resetStablePlaybackTracking() {
        stablePlaybackSince = null
        stablePlaybackStartPosMs = C.TIME_UNSET
        stablePlaybackLastPosMs = C.TIME_UNSET
        stablePlaybackLastAdvanceAtMs = C.TIME_UNSET
    }

    fun clearStallTimer() {
        healthySince = null
        stalledSince = null
        lowBufferStalledSince = null
        trickleSince = null
        resetStablePlaybackTracking()
    }

    fun setInteracting(pressed: Boolean) {
        interacting = pressed
        stalledSince = null
        lowBufferStalledSince = null
        trickleSince = null
        resetStablePlaybackTracking()
    }

    fun awaitFirstProgress(targetMs: Long, previousMs: Long = C.TIME_UNSET) {
        stalledSince = null
        lowBufferStalledSince = null
        trickleSince = null
        resetStablePlaybackTracking()
        healthySince = null
        progressTargetMs = targetMs
        anchorMs = targetMs.coerceAtLeast(0L)
        preSeekPositionMs = previousMs
        awaitingFirstProgress = true
    }

    fun onRenderedFirstFrame(nowMs: Long) {
        if (awaitingFirstProgress) {
            awaitingFirstProgress = false
            if (stalledSince != null) stalledSince = nowMs
        }
    }

    fun resetBudget() {
        recoveries = 0
        lowBufferRecoveries = 0
        resetStablePlaybackTracking()
        decoderRebuilt = false
        urlRefreshAttempts = 0
        errorSwitches = 0
        networkRetries = 0
        qualityDrops = 0
        total = 0
        refreshInFlight = false
    }

    fun commitPlan(
        plan: BuiltStreamPlan,
        requestMeta: StreamRefreshRequest?,
        resetBudget: Boolean,
        advanceSource: Boolean = false,
    ) {
        if (resetBudget) resetBudget() else refreshInFlight = false
        streamKey = plan.streamKey
        this.requestMeta = requestMeta
        lowerQuality = plan.lowerQuality
        sources = sourcesFor(plan)
        index = 0
        setPlaybackError(null)
        if (advanceSource) sourceId++
    }

    fun applyWarmSwitchFormatFallback(error: PlaybackException, avcFallbacks: AvcFallbacks) {
        if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED || !error.isVideoFormatFailure()) {
            return
        }
        val next = nextSource(error, avcFallbacks)
        if (next < sources.size) index = next
    }

    fun selectSource(nextIndex: Int) {
        index = nextIndex
    }

    fun onManualRetry(): Boolean {
        if (sources.isEmpty()) return false
        resetBudget()
        index = 0
        setPlaybackError(null)
        return true
    }

    fun markDecoderRebuilt() {
        decoderRebuilt = true
    }

    /** Walk the mirrors again, but never return to an audio track that AAC already replaced. */
    fun beginDelayedRetry() {
        refreshInFlight = false
        index = aacIndex.takeIf { it in 0..index } ?: 0
    }

    private fun takeLowerQuality(): StreamRefreshRequest? {
        val meta = requestMeta ?: return null
        val quality = lowerQuality ?: return null
        if (qualityDrops >= maxQualityDrops) return null
        qualityDrops++
        return meta.copy(quality = quality, httpStatus = null)
    }

    fun finishRefreshAttempt() {
        refreshInFlight = false
    }

    fun aacFallbackTarget(playbackState: Int): Int? {
        val target = aacIndex
        return target.takeIf { it >= 0 && index < it && playbackState == Player.STATE_READY }
    }

    // Never rotate back to the stalled codec via a later AAC pair.
    fun skipCodec(codec: VideoCodec, avcFallbacks: AvcFallbacks): Boolean {
        if (codec == VideoCodec.AVC) streamKey?.let(avcFallbacks::forget)
        val alternatives = sources.drop(index + 1).filter { it.videoTrack?.videoCodec != codec }
        if (alternatives.isEmpty()) return false
        sources = alternatives
        return true
    }

    fun sourcesFor(plan: BuiltStreamPlan): List<PlaybackSource> =
        if (plan.streamKey != null && plan.streamKey in parserFallbacks) {
            plan.sources.map(PlaybackSource::withFallbackParser)
        } else plan.sources

    // A warm candidate must be able to retry without replacing the currently playing plan.
    fun retryParser(
        candidates: List<PlaybackSource>, current: Int, key: StreamKey?, error: PlaybackException,
    ): List<PlaybackSource>? {
        val source = candidates[current]
        if (source.videoTrack?.videoCodec != VideoCodec.HEVC || !supportsPlatformVideoParser() ||
            !error.isVideoParserFailure()
        ) return null
        if (source.parserFallback) {
            key?.let(parserFallbacks::forget)
            return null
        }
        key?.let(parserFallbacks::remember)
        return candidates.map(PlaybackSource::withFallbackParser)
    }

    // Bypass mirrors of the same broken initialization segment, including later AAC pairs.
    // Keep ordinary CDN retries when no different codec or progressive source is available.
    fun nextSource(error: PlaybackException, avcFallbacks: AvcFallbacks): Int {
        if (sources.isEmpty() || index !in sources.indices) return sources.size
        if (index < aacIndex && error.isAudioFailure()) return aacIndex
        retryParser(sources, index, streamKey, error)?.let {
            sources = it
            return index
        }
        val codec = sources[index].videoTrack?.videoCodec
        if (codec != null && error.isVideoFormatFailure() && skipCodec(codec, avcFallbacks)) {
            if (sources.first().videoTrack?.videoCodec == VideoCodec.AVC) {
                streamKey?.let(avcFallbacks::remember)
            }
            return 0
        }
        return index + 1
    }

    fun decideErrorRecovery(
        error: PlaybackException,
        avcFallbacks: AvcFallbacks,
        hasRefresher: Boolean,
    ): ErrorRecoveryAction = chooseErrorRecovery(error, avcFallbacks, hasRefresher).also {
        if (it != ErrorRecoveryAction.Ignore && it !is ErrorRecoveryAction.Fail) total++
    }

    private fun chooseErrorRecovery(
        error: PlaybackException,
        avcFallbacks: AvcFallbacks,
        hasRefresher: Boolean,
    ): ErrorRecoveryAction {
        stalledSince = null
        lowBufferStalledSince = null
        if (sources.isEmpty() || index !in sources.indices) {
            return ErrorRecoveryAction.Fail("播放失败 (${error.errorCodeName})")
        }
        if (refreshInFlight) {
            return ErrorRecoveryAction.Ignore
        }
        if (canRecover && error.isTransientCodecStateFailure()) {
            return ErrorRecoveryAction.RebuildDecoder
        }
        if (errorSwitches < maxErrorSwitches) {
            val next = nextSource(error, avcFallbacks)
            if (next < sources.size) {
                errorSwitches++
                return ErrorRecoveryAction.SwitchSource(next)
            }
        }
        if (error.isExpiredOrForbiddenHttpError() && hasRefresher) {
            val meta = requestMeta
            if (meta != null && urlRefreshAttempts < maxUrlRefreshes) {
                urlRefreshAttempts++
                refreshInFlight = true
                return ErrorRecoveryAction.RefreshExpiredStream(
                    request = meta.copy(httpStatus = error.httpStatusCode()),
                    attempt = urlRefreshAttempts,
                )
            }
        }
        if (canRecover &&
            sources[index].urls.usePlatformVideoParser &&
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED &&
            !error.isAudioFailure()
        ) {
            return ErrorRecoveryAction.RestartRenderers
        }
        val transient = error.isTransientNetworkFailure()
        if (transient && networkRetries < maxNetworkRetries && errorSwitches < maxErrorSwitches) {
            val delayMs = NETWORK_RETRY_BASE_MS shl networkRetries
            networkRetries++
            refreshInFlight = true
            return ErrorRecoveryAction.RetryLater(delayMs, networkRetries)
        }
        // A container that neither parser can read is reported, not hidden behind a lower quality.
        val decoding = error.isVideoFormatFailure() && !error.isVideoParserFailure()
        if (transient || decoding || error.isExpiredOrForbiddenHttpError()) {
            takeLowerQuality()?.let { return ErrorRecoveryAction.LowerQuality(it) }
        }
        return ErrorRecoveryAction.Fail("播放失败 (${error.errorCodeName})")
    }

    fun evaluateStall(
        sample: Playback,
        player: Player,
        nowMs: Long,
        tick: Boolean,
        avcFallbacks: AvcFallbacks,
    ): StallDecision = chooseStallRecovery(sample, player, nowMs, tick, avcFallbacks).also {
        if (it != StallDecision.None && it !is StallDecision.ReportStallError) total++
    }

    private fun chooseStallRecovery(
        sample: Playback,
        player: Player,
        nowMs: Long,
        tick: Boolean,
        avcFallbacks: AvcFallbacks,
    ): StallDecision {
        if (sources.isEmpty() || index !in sources.indices || refreshInFlight) return StallDecision.None
        trackHealthyPlayback(sample, player, nowMs)
        trackStablePlaybackForLowBufferBudget(sample, player, nowMs)
        val highBufferStalled = isStalled(sample, player, nowMs)
        val lowBufferStalled = isLowBufferBufferingStalled(sample, player, nowMs)
        val trickling = isTrickling(sample, player, nowMs)
        if (!tick) return StallDecision.None
        if (highBufferStalled) {
            if (!canRecover) {
                setPlaybackError("播放卡住，请点击重试或切换清晰度", stall = true)
                return StallDecision.ReportStallError(errorMessage.orEmpty())
            }
            val codec = sources[index].videoTrack?.videoCodec
            val next = if (codec != null && skipCodec(codec, avcFallbacks)) 0 else index + 1
            val rebuild = next >= sources.size
            recoveries++
            return if (rebuild) {
                StallDecision.RestartRenderers(attempt = recoveries, codec = codec)
            } else {
                index = next
                StallDecision.SwitchSource(nextIndex = next, attempt = recoveries, codec = codec)
            }
        }
        if (lowBufferStalled) {
            lowBufferStalledSince = null
            trickleSince = null
            resetStablePlaybackTracking()
            if (lowBufferRecoveries >= maxLowBufferRecoveries) {
                takeLowerQuality()?.let { return StallDecision.LowerQuality(it) }
                stallPosition = sample.positionMs
                setPlaybackError("缓冲超时，请点击重试或切换清晰度", stall = true)
                return StallDecision.ReportStallError(errorMessage.orEmpty())
            }
            lowBufferRecoveries++
            val codec = sources[index].videoTrack?.videoCodec
            // Network low-buffer stalls only switch mirrors or re-prepare the current source;
            // never consume the decoder hard-rebuild budget (RestartRenderers / decoderRebuilt).
            return if (index + 1 < sources.size) {
                index++
                StallDecision.SwitchSource(nextIndex = index, attempt = lowBufferRecoveries, codec = codec)
            } else {
                StallDecision.Reprepare(attempt = lowBufferRecoveries, codec = codec)
            }
        }
        // A mirror that still delivers is only worth leaving while there is another one to try.
        if (trickling && lowBufferRecoveries < maxLowBufferRecoveries && index + 1 < sources.size) {
            trickleSince = null
            lowBufferStalledSince = null
            resetStablePlaybackTracking()
            lowBufferRecoveries++
            val codec = sources[index].videoTrack?.videoCodec
            index++
            return StallDecision.SwitchSource(nextIndex = index, attempt = lowBufferRecoveries, codec = codec)
        }
        return StallDecision.None
    }

    /**
     * Isolated failures hours apart must not add up to a fatal one. Demanding real progress in
     * between keeps a source that fails right after every retry inside its budget.
     */
    private fun trackHealthyPlayback(sample: Playback, player: Player, nowMs: Long) {
        val spent = errorSwitches + networkRetries + urlRefreshAttempts > 0
        if (!spent || interacting || sample.error != null ||
            player.playbackState != Player.STATE_READY || !player.playWhenReady
        ) {
            healthySince = null
            return
        }
        val since = healthySince
        if (since == null || sample.positionMs < healthyLastMs) {
            healthySince = nowMs
            healthyStartMs = sample.positionMs
        } else if (nowMs - since >= ERROR_BUDGET_RESET_MS &&
            sample.positionMs - healthyStartMs >= ERROR_BUDGET_RESET_PROGRESS_MS
        ) {
            errorSwitches = 0
            networkRetries = 0
            urlRefreshAttempts = 0
            healthySince = null
        }
        healthyLastMs = sample.positionMs
    }

    private fun trackStablePlaybackForLowBufferBudget(sample: Playback, player: Player, nowMs: Long) {
        if (lowBufferRecoveries == 0) {
            resetStablePlaybackTracking()
            return
        }
        val healthyPlaying = !interacting &&
            sample.error == null &&
            player.playbackState == Player.STATE_READY &&
            player.playWhenReady &&
            player.playerError == null &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (!healthyPlaying) {
            resetStablePlaybackTracking()
            return
        }
        val pos = sample.positionMs
        val since = stablePlaybackSince
        if (since == null) {
            stablePlaybackSince = nowMs
            stablePlaybackStartPosMs = pos
            stablePlaybackLastPosMs = pos
            stablePlaybackLastAdvanceAtMs = nowMs
            return
        }
        when {
            pos > stablePlaybackLastPosMs -> {
                stablePlaybackLastPosMs = pos
                stablePlaybackLastAdvanceAtMs = nowMs
            }
            pos < stablePlaybackLastPosMs -> {
                stablePlaybackSince = nowMs
                stablePlaybackStartPosMs = pos
                stablePlaybackLastPosMs = pos
                stablePlaybackLastAdvanceAtMs = nowMs
                return
            }
            nowMs - stablePlaybackLastAdvanceAtMs >= RUNNING_STALL_TIMEOUT_MS -> {
                stablePlaybackSince = nowMs
                stablePlaybackStartPosMs = pos
                stablePlaybackLastAdvanceAtMs = nowMs
                return
            }
        }
        if (nowMs - since >= LOW_BUFFER_BUDGET_RESET_PLAYBACK_MS && pos > stablePlaybackStartPosMs) {
            lowBufferRecoveries = 0
            resetStablePlaybackTracking()
        }
    }

    private fun isLowBufferBufferingStalled(sample: Playback, player: Player, nowMs: Long): Boolean {
        val state = player.playbackState
        if (interacting ||
            sample.bufferedMs - sample.positionMs >= MIN_STALL_BUFFER_AHEAD_MS ||
            sample.error != null ||
            state != Player.STATE_BUFFERING ||
            !player.playWhenReady ||
            player.playerError != null ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            lowBufferStalledSince = null
            return false
        }
        val since = lowBufferStalledSince
        if (since == null ||
            lowBufferPositionMs != sample.positionMs ||
            sample.bufferedMs > lowBufferBufferedMs
        ) {
            lowBufferStalledSince = nowMs
            lowBufferPositionMs = sample.positionMs
            lowBufferBufferedMs = sample.bufferedMs
            return false
        }
        if (sample.bufferedMs < lowBufferBufferedMs) {
            lowBufferBufferedMs = sample.bufferedMs
        }
        val timeoutMs = when {
            lowBufferRecoveries >= maxLowBufferRecoveries -> LOW_BUFFER_EXHAUSTED_TIMEOUT_MS
            lowBufferRecoveries == 0 -> if (awaitingFirstProgress) LOW_BUFFER_INITIAL_TIMEOUT_MS else LOW_BUFFER_STALL_TIMEOUT_MS
            else -> LOW_BUFFER_STALL_TIMEOUT_MS + lowBufferRecoveries * LOW_BUFFER_BACKOFF_STEP_MS
        }
        return nowMs - since >= timeoutMs
    }

    /**
     * A slow mirror restarts the low-buffer timer with every segment it delivers. Frozen playback that
     * buffers at less than half of real time for this long will not recover soon by itself.
     */
    private fun isTrickling(sample: Playback, player: Player, nowMs: Long): Boolean {
        if (interacting || sample.error != null || player.playbackState != Player.STATE_BUFFERING ||
            !player.playWhenReady || player.playerError != null ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            trickleSince = null
            return false
        }
        val since = trickleSince
        if (since == null || tricklePositionMs != sample.positionMs || sample.bufferedMs < trickleBufferedMs) {
            trickleSince = nowMs
            tricklePositionMs = sample.positionMs
            trickleBufferedMs = sample.bufferedMs
            return false
        }
        val elapsed = nowMs - since
        return elapsed >= TRICKLE_TIMEOUT_MS && (sample.bufferedMs - trickleBufferedMs) * 2 < elapsed
    }

    private fun isStalled(sample: Playback, player: Player, nowMs: Long): Boolean {
        // A backward seek can briefly report the old position above the target.
        if (awaitingFirstProgress && sample.positionMs != preSeekPositionMs) {
            preSeekPositionMs = C.TIME_UNSET
            if (sample.positionMs > progressTargetMs) awaitingFirstProgress = false
        }
        val state = player.playbackState
        if (interacting ||
            sample.bufferedMs - sample.positionMs < MIN_STALL_BUFFER_AHEAD_MS ||
            sample.error != null ||
            (state != Player.STATE_READY && state != Player.STATE_BUFFERING) ||
            !player.playWhenReady ||
            player.playerError != null ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            stalledSince = null
            return false
        }
        val since = stalledSince
        if (since == null || stallPosition != sample.positionMs) {
            stalledSince = nowMs
            stallPosition = sample.positionMs
            return false
        }
        val timeoutMs = when {
            awaitingFirstProgress -> INITIAL_PROGRESS_STALL_TIMEOUT_MS
            !canRecover -> EXHAUSTED_STALL_TIMEOUT_MS
            else -> RUNNING_STALL_TIMEOUT_MS
        }
        return nowMs - since >= timeoutMs
    }

    fun clear() {
        loadId++
        sourceId++
        sources = emptyList()
        index = 0
        streamKey = null
        requestMeta = null
        lowerQuality = null
        anchorMs = 0L
        stalledSince = null
        stallPosition = 0L
        lowBufferStalledSince = null
        trickleSince = null
        lowBufferPositionMs = 0L
        lowBufferBufferedMs = 0L
        awaitingFirstProgress = false
        progressTargetMs = 0L
        preSeekPositionMs = C.TIME_UNSET
        interacting = false
        setPlaybackError(null)
        resetBudget()
    }

    companion object {
        const val DEFAULT_MAX_STALL_RECOVERIES = 2
        const val DEFAULT_MAX_LOW_BUFFER_RECOVERIES = 2
        const val DEFAULT_MAX_URL_REFRESHES = 2
        const val DEFAULT_MAX_ERROR_SWITCHES = 24
        const val DEFAULT_MAX_NETWORK_RETRIES = 3
        const val DEFAULT_MAX_QUALITY_DROPS = 2
        /** Waits of 1, 2 and 4 seconds, after the loader's own retries. */
        internal const val NETWORK_RETRY_BASE_MS = 1_000L
        internal const val ERROR_BUDGET_RESET_MS = 60_000L
        internal const val ERROR_BUDGET_RESET_PROGRESS_MS = 30_000L
        private const val MIN_STALL_BUFFER_AHEAD_MS = 3_000L
        private const val RUNNING_STALL_TIMEOUT_MS = 4_500L
        private const val EXHAUSTED_STALL_TIMEOUT_MS = 6_000L
        private const val INITIAL_PROGRESS_STALL_TIMEOUT_MS = 7_000L
        internal const val TRICKLE_TIMEOUT_MS = 15_000L
        internal const val LOW_BUFFER_STALL_TIMEOUT_MS = 13_000L
        internal const val LOW_BUFFER_INITIAL_TIMEOUT_MS = 14_000L
        internal const val LOW_BUFFER_BACKOFF_STEP_MS = 5_000L
        internal const val LOW_BUFFER_EXHAUSTED_TIMEOUT_MS = 15_000L
        internal const val LOW_BUFFER_BUDGET_RESET_PLAYBACK_MS = 10_000L
    }
}
