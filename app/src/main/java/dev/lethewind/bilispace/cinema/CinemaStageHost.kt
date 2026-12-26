package dev.lethewind.bilispace.cinema

import android.content.Context
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import com.pico.spatial.ui.platform.containers.openStage
import dev.lethewind.bilispace.model.CinemaEnvironment
import dev.lethewind.bilispace.state.diagnostic
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select

internal const val CINEMA_STAGE_ID = "bilispace_cinema"
internal const val PASSTHROUGH_STAGE_ID = "bilispace_cinema_mixed"

internal val CinemaEnvironment.mixed get() = this == CinemaEnvironment.PASSTHROUGH_DIM

/** One set of acknowledgements per open. Late callbacks can only affect their own session. */
internal class StageSession(val mixed: Boolean) {
    val ready = CompletableDeferred<() -> Boolean>()
    val change = CompletableDeferred<Unit>()
    val panelsDetached = CompletableDeferred<Unit>()
    var systemBack = false
        private set
    val disposed = CompletableDeferred<Unit>()
    var failed = false
        private set
    var exitRequested = false
        private set
    private var panelsRetired = false
    private var sceneReleased = false

    val awaitingPanelDetach: Boolean
        get() = panelsRetired && !panelsDetached.isCompleted && !disposed.isCompleted

    var retirePanels: (() -> Unit)? = null
        set(value) {
            field = value
            if (value != null && exitRequested && !panelsRetired && !disposed.isCompleted) {
                panelsRetired = true
                runCatching(value).onFailure {
                    diagnostic("cinema retire panels", it)
                    panelsDetached.complete(Unit)
                }
            }
        }

    var releaseScene: (() -> Unit)? = null

    fun onReady(isLive: () -> Boolean = { true }) { ready.complete(isLive) }

    fun onFailed() {
        failed = true
        change.complete(Unit)
    }

    fun onPanelsDetached() {
        panelsDetached.complete(Unit)
    }

    fun detachPanelsNow() {
        exitRequested = true
        if (panelsRetired || disposed.isCompleted) return
        val action = retirePanels ?: return
        panelsRetired = true
        runCatching(action).onFailure {
            diagnostic("cinema retire panels", it)
            panelsDetached.complete(Unit)
        }
    }

    fun releaseSceneNow() {
        if (sceneReleased) return
        val action = releaseScene ?: return
        sceneReleased = true
        releaseScene = null
        runCatching(action).onFailure { diagnostic("cinema release scene", it) }
    }

    fun onDisposed() {
        if (disposed.isCompleted) return
        systemBack = !change.isCompleted
        retirePanels = null
        releaseScene = null
        panelsDetached.complete(Unit)
        disposed.complete(Unit)
        change.complete(Unit)
    }
}

/** Main-thread only. The SDK's closeStage and the two Stage composition entry points
 * share a single application stage. Capture its session once per composition. */
internal class CinemaStageHost(
    private val scope: CoroutineScope,
    private val finished: (failed: Boolean) -> Unit,
    private val open: suspend (Boolean) -> Boolean,
    private val close: suspend () -> Unit,
) {
    constructor(context: Context, scope: CoroutineScope, finished: (Boolean) -> Unit) : this(
        scope, finished,
        open = { mixed ->
            val result = if (mixed) context.openStage(PASSTHROUGH_STAGE_ID, StageStyle.Mixed)
                else context.openStage(CINEMA_STAGE_ID, StageStyle.Full)
            result == OpenStageResult.Allowed
        },
        close = { closeStage() },
    )

    companion object {
        private const val PANEL_DETACH_TIMEOUT_MS = 300L
        private var opening: StageSession? = null
        fun sceneSession(mixed: Boolean) =
            opening?.takeIf { it.mixed == mixed && !it.disposed.isCompleted }
    }

    enum class State { Idle, Opening, Open, Closing }
    var state = State.Idle
        private set
    val active get() = state != State.Idle
    val isExiting get() = active && requested == null
    private var requested: Boolean? = null
    private var current: StageSession? = null

    fun switchStyle(mixed: Boolean) {
        if (requested != null) show(mixed)
    }

    fun show(mixed: Boolean) {
        if (requested == mixed) return
        requested = mixed
        if (active) {
            current?.change?.complete(Unit)
            return
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failed = true
            try {
                while (true) {
                    val session = StageSession(requested ?: break)
                    current = session
                    runStage(session)
                    if (session.systemBack) break
                    yield() // let the SDK finish destroying the old composition
                }
                failed = false
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                diagnostic("cinema transition", e)
            } finally {
                if (opening === current) opening = null
                current = null
                requested = null
                state = State.Idle
                finished(failed)
            }
        }
    }

    private suspend fun runStage(session: StageSession) {
        state = State.Opening
        opening = session
        var denied = false
        try {
            val isLive = withTimeout(15_000) {
                denied = !open(session.mixed)
                check(!denied)
                select<(() -> Boolean)?> {
                    session.ready.onAwait { it }
                    session.change.onAwait { null }
                }
            }
            if (isLive != null && !session.change.isCompleted) {
                state = State.Open
                // Recheck a silent stage without imposing a maximum movie duration.
                while (withTimeoutOrNull(30_000) { session.change.await() } == null) {
                    check(isLive()) { "Stage lost its scene or player" }
                }
            }
        } finally {
            state = State.Closing
            session.change.complete(Unit) // a late initial callback must not borrow the Surface
            if (!denied && !session.disposed.isCompleted) {
                withContext(NonCancellable) { closeAndAwait(session) }
            }
            if (opening === session) opening = null
        }
        check(!session.failed)
    }

    private suspend fun closeAndAwait(session: StageSession) {
        // Detach SpatialView AttachmentPanels before destroying the ECS scene root and before
        // closeStage() destroys SpatialStubActivity to prevent Android WindowLeaked warnings.
        session.detachPanelsNow()
        if (session.awaitingPanelDetach) {
            withTimeoutOrNull(PANEL_DETACH_TIMEOUT_MS) { session.panelsDetached.await() }
            yield()
        }
        session.releaseSceneNow()
        repeat(2) {
            if (session.disposed.isCompleted) return
            try {
                withTimeout(5_000) {
                    close()
                    session.disposed.await()
                }
                return
            } catch (e: Exception) {
                diagnostic("cinema close", e)
            }
        }
        session.releaseSceneNow()
        error("Stage disposal not acknowledged")
    }

    fun exit() {
        requested = null
        current?.detachPanelsNow()
        current?.change?.complete(Unit)
    }

    fun onDisposed() { current?.onDisposed() }
}
