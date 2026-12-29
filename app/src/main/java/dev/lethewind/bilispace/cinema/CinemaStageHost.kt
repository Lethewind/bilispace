package dev.lethewind.bilispace.cinema

import android.content.Context
import dev.lethewind.bilispace.model.CinemaEnvironment
import dev.lethewind.bilispace.state.diagnostic
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select

internal const val CINEMA_STAGE_ID = "bilispace_cinema"
internal const val PASSTHROUGH_STAGE_ID = "bilispace_cinema_mixed"
internal const val CINEMA_REQUEST_ID = "cinema_request_id"
internal val CinemaEnvironment.mixed get() = this == CinemaEnvironment.PASSTHROUGH_DIM

internal sealed interface CinemaOpenResult {
    data object Allowed : CinemaOpenResult
    data object NotAllowed : CinemaOpenResult
    data class Error(val code: Int, val reason: String) : CinemaOpenResult
}

internal enum class CinemaVideoStatus { Waiting, PlayingWithoutFrame, VideoReady, Detached, Background }
internal data class CinemaVideoSample(
    val status: CinemaVideoStatus,
    val generation: Long = 0,
    val playerState: Int = 0,
    val playing: Boolean = false,
)

/** Main-thread only. A committed composition owns the callbacks until disposal or a configuration change. */
internal class StageSession(val mixed: Boolean, val generation: Long, context: Context? = null) {
    val requestId: String = UUID.randomUUID().toString()
    val launchContext = WeakReference(context)
    val opened = CompletableDeferred<Unit>()
    val sceneReady = CompletableDeferred<Unit>()
    val change = CompletableDeferred<Unit>()
    val panelsDetached = CompletableDeferred<Unit>()
    val disposed = CompletableDeferred<Unit>()
    val phase = MutableStateFlow(CinemaStageHost.State.Opening)
    val retry = Channel<Unit>(Channel.CONFLATED)
    var systemBack = false
        private set
    var failed = false
        private set
    private var owner: Any? = null
    private var probe: (() -> CinemaVideoSample)? = null
    private var panelsRetired = false
    val claimed get() = owner != null
    val exitRequested get() = change.isCompleted
    val awaitingPanelDetach get() = panelsRetired && !panelsDetached.isCompleted && !disposed.isCompleted

    fun log(event: String, error: Throwable? = null) {
        diagnostic("cinema $event sessionGeneration=$generation mixed=$mixed", error)
    }

    fun claim(id: String?, style: Boolean, token: Any): Boolean {
        val rejection = when {
            id == null -> "missing"
            requestId != id || mixed != style -> "mismatch"
            exitRequested || disposed.isCompleted -> "late"
            claimed -> "duplicate"
            else -> null
        }
        if (rejection != null) {
            log("session $rejection")
            return false
        }
        owner = token
        log("session claimed")
        return true
    }

    fun owns(token: Any) = owner === token && !exitRequested && !disposed.isCompleted

    fun releaseOwner(token: Any, recreating: Boolean) {
        if (owner !== token) return
        owner = null
        retirePanels = null
        releaseSceneNow()
        probe = null
        if (recreating && !exitRequested) {
            log("host recreating")
        } else {
            onDisposed()
        }
    }

    var retirePanels: (() -> Unit)? = null
        set(value) {
            field = value
            if (exitRequested) detachPanelsNow()
        }
    var releaseScene: (() -> Unit)? = null
    var windows: CinemaWindows? = null

    fun onSceneReady(sample: () -> CinemaVideoSample) {
        if (exitRequested) return
        probe = sample
        log("scene ready")
        sceneReady.complete(Unit)
    }

    fun sample() = probe?.invoke() ?: CinemaVideoSample(CinemaVideoStatus.Detached)

    fun onFailed() {
        if (exitRequested) return
        failed = true
        change.complete(Unit)
    }

    fun onPanelsDetached() {
        if (panelsDetached.complete(Unit)) log("panels detached")
    }

    fun detachPanelsNow() {
        if (panelsRetired || disposed.isCompleted) return
        val action = retirePanels ?: return
        panelsRetired = true
        log("panel retire begin")
        runCatching(action).onFailure { log("retire panels", it) }
    }

    fun releaseSceneNow() {
        val action = releaseScene
        releaseScene = null
        if (action != null) {
            runCatching(action).onFailure { log("release scene", it) }
            log("scene released")
        }
        windows?.restore()
        windows = null
    }

    fun onDisposed() {
        if (disposed.isCompleted) return
        systemBack = !exitRequested
        log("host disposed")
        retirePanels = null
        releaseSceneNow()
        panelsDetached.complete(Unit)
        disposed.complete(Unit)
        change.complete(Unit)
    }
}

/** The controller owns this host. There is no process-global "latest" session for a late Stage to borrow. */
internal class CinemaStageHost(
    private val scope: CoroutineScope,
    private val finished: (failed: Boolean) -> Unit,
    private val open: suspend (StageSession) -> CinemaOpenResult,
    private val close: suspend () -> Unit,
) {
    enum class State { Idle, Opening, SceneReady, Presenting, Closing, Recovery }
    var state = State.Idle
        private set
    var onStateChanged: (State) -> Unit = {}
    val active get() = state != State.Idle
    val isExiting get() = active && requested == null
    private var requested: Boolean? = null
    private var generation = 0L
    var current: StageSession? = null
        private set

    fun claimSession(id: String?, mixed: Boolean, owner: Any): StageSession? {
        val session = current
        if (session == null) diagnostic("cinema session missing mixed=$mixed")
        return session?.takeIf { it.claim(id, mixed, owner) }
    }

    private fun transition(next: State) {
        if (next == state) return
        state = next
        current?.phase?.value = next
        current?.log("phase state=$next")
        onStateChanged(next)
    }

    fun invalidateVideo() {
        if (state == State.Presenting) transition(State.SceneReady)
    }

    fun switchStyle(mixed: Boolean) {
        if (requested != null) show(mixed)
    }

    fun show(mixed: Boolean, context: Context? = null) {
        if (requested == mixed || isExiting) return
        requested = mixed
        if (active) {
            current?.change?.complete(Unit)
            return
        }
        val source = WeakReference(context)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failed = true
            try {
                while (true) {
                    val session = StageSession(requested ?: break, ++generation, source.get())
                    current = session
                    runStage(session)
                    if (session.systemBack || requested == null) break
                    yield() // Allow the SDK to finish disposing the previous composition.
                }
                failed = false
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
            } finally {
                requested = null
                transition(State.Idle)
                current = null
                finished(failed)
            }
        }
    }

    private suspend fun awaitOpen(session: StageSession): CinemaOpenResult? = coroutineScope {
        val opening = async(start = CoroutineStart.UNDISPATCHED) { open(session) }
        try {
            select {
                session.change.onAwait { null }
                opening.onAwait { it }
            }
        } finally {
            opening.cancel()
        }
    }

    private suspend fun runStage(session: StageSession) {
        transition(State.Opening)
        try {
            withTimeout(15_000L) {
                when (val result = awaitOpen(session)) {
                    null -> return@withTimeout
                    CinemaOpenResult.Allowed -> session.opened.complete(Unit)
                    CinemaOpenResult.NotAllowed -> error("Stage denied")
                    is CinemaOpenResult.Error -> error("Stage error code=${result.code}")
                }
                select<Unit> {
                    session.change.onAwait {}
                    session.sceneReady.onAwait {}
                }
            }
            if (!session.exitRequested) {
                transition(State.SceneReady)
                monitorVideo(session)
            }
            check(!session.failed)
        } catch (e: Exception) {
            session.log("transition aborted phase=$state opened=${session.opened.isCompleted}", e)
            throw e
        } finally {
            transition(State.Closing)
            session.change.complete(Unit)
            // An unclaimed, cancelled open has no host to close. Its late Activity can only finish itself.
            if (session.claimed && !session.disposed.isCompleted) {
                closeAndAwait(session)
            }
        }
    }

    private suspend fun monitorVideo(session: StageSession) {
        var previous: CinemaVideoSample? = null
        var elapsed = 0L
        while (!session.exitRequested) {
            val sample = session.sample()
            if (session.claimed && sample.status != CinemaVideoStatus.Detached &&
                sample.status != CinemaVideoStatus.Background
            ) session.windows?.takeOver()
            if (sample != previous) {
                elapsed = 0
                previous = sample
                session.log("video status=${sample.status} outputGeneration=${sample.generation} " +
                    "playerState=${sample.playerState} playing=${sample.playing}")
            }
            when (sample.status) {
                CinemaVideoStatus.VideoReady -> transition(State.Presenting)
                CinemaVideoStatus.Background -> Unit
                CinemaVideoStatus.Waiting -> invalidateVideo()
                CinemaVideoStatus.PlayingWithoutFrame -> {
                    invalidateVideo()
                    if (elapsed >= 6_000L) {
                        session.log("first frame timeout outputGeneration=${sample.generation}")
                        session.onFailed()
                    }
                }
                CinemaVideoStatus.Detached -> {
                    invalidateVideo()
                    if (elapsed >= 3_000L) {
                        session.log("scene lost")
                        session.onFailed()
                    }
                }
            }
            // Count only consecutive foreground observations of the same output and playback state.
            if (withTimeoutOrNull(250L) { session.change.await() } == null) elapsed += 250L
        }
    }

    private suspend fun closeAndAwait(session: StageSession) {
        session.detachPanelsNow()
        try {
            if (session.awaitingPanelDetach) {
                if (withTimeoutOrNull(300L) { session.panelsDetached.await() } == null) {
                    session.log("panel dispose timeout")
                }
                yield()
            }
        } finally {
            session.releaseSceneNow()
        }
        var attempts = 0
        while (!session.disposed.isCompleted && session.claimed) {
            transition(State.Closing)
            try {
                session.log("closeStage begin attempt=${++attempts}")
                withTimeout(3_000L) {
                    close()
                    session.log("closeStage returned")
                    session.disposed.await()
                }
                return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                session.log("closeStage unconfirmed", e)
                if (attempts == 1 && e !is TimeoutCancellationException) continue
            }
            // The SDK's Unit return is not an acknowledgement. Keep the owner and its host UI alive.
            requested = null
            transition(State.Recovery)
            select<Unit> {
                session.disposed.onAwait {}
                session.retry.onReceive {}
            }
        }
    }

    fun exit() {
        requested = null
        val session = current ?: return
        session.log("exit requested phase=$state")
        if (state == State.Recovery) {
            session.retry.trySend(Unit)
        } else {
            session.change.complete(Unit)
            session.detachPanelsNow()
        }
    }
}
