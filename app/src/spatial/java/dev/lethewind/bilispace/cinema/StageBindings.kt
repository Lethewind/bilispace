package dev.lethewind.bilispace.cinema

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import com.pico.spatial.ui.platform.containers.minimizeWindowContainer
import com.pico.spatial.ui.platform.containers.openStage
import com.pico.spatial.ui.platform.containers.restoreWindowContainer
import dev.lethewind.bilispace.state.PLAYER_WINDOW_ID
import dev.lethewind.bilispace.state.PLAYER_WINDOW_TAG
import kotlinx.coroutines.CoroutineScope

private const val MAIN_WINDOW_ID = "bilispace_main_window"

internal fun Context.setCinemaWindowVisible(window: CinemaWindow, visible: Boolean): Boolean {
    val id = if (window == CinemaWindow.Main) MAIN_WINDOW_ID else PLAYER_WINDOW_ID
    val tag = if (window == CinemaWindow.Player) PLAYER_WINDOW_TAG else null
    return if (visible) restoreWindowContainer(id, tag) else minimizeWindowContainer(id, tag)
}

internal fun createStageHost(context: Context, scope: CoroutineScope, finished: (Boolean) -> Unit) = CinemaStageHost(
    scope, finished,
    open = { session ->
        val source = session.launchContext.get()?.takeUnless {
            it is Activity && (it.isFinishing || it.isDestroyed)
        } ?: context
        val id = if (session.mixed) PASSTHROUGH_STAGE_ID else CINEMA_STAGE_ID
        val style = if (session.mixed) StageStyle.Mixed else StageStyle.Full
        val bundle = Bundle().apply { putString(CINEMA_REQUEST_ID, session.requestId) }
        val start = SystemClock.elapsedRealtime()
        session.log("openStage begin style=$style window=${source !== context}")
        val result = try {
            source.openStage(id, style, bundle = bundle)
        } catch (e: Exception) {
            session.log("openStage interrupted elapsedMs=${SystemClock.elapsedRealtime() - start}", e)
            throw e
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        when (result) {
            OpenStageResult.Allowed -> {
                session.log("openStage result=Allowed elapsedMs=$elapsed")
                CinemaOpenResult.Allowed
            }
            OpenStageResult.NotAllowed -> {
                session.log("openStage result=NotAllowed elapsedMs=$elapsed")
                CinemaOpenResult.NotAllowed
            }
            is OpenStageResult.Error -> {
                session.log("openStage result=Error code=${result.code} elapsedMs=$elapsed")
                CinemaOpenResult.Error(result.code, result.reason)
            }
        }
    },
    close = { closeStage() },
)
