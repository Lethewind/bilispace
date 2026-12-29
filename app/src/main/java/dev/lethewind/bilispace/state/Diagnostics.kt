package dev.lethewind.bilispace.state

import android.util.Log
import dev.lethewind.bilispace.model.MainBrowseUiState
import kotlinx.coroutines.flow.StateFlow

/** Implemented only in the debug source set. Nothing in release builds installs one. */
internal interface DiagnosticsSink {
    fun onEvent(event: String, error: Throwable?)
    fun onState(state: StateFlow<MainBrowseUiState>)
}

internal object DiagnosticsHook {
    @Volatile var sink: DiagnosticsSink? = null
}

// Only fixed events, enum names, numbers and exception types may reach the device log.
internal fun diagnostic(event: String, error: Throwable? = null) {
    val line = diagnosticLine(event, error)
    runCatching { Log.i("BiliSpace", line) }
    if (event.startsWith("acoustics ")) {
        runCatching { Log.i("PicoAcoustics", line) }
    }
    runCatching { DiagnosticsHook.sink?.onEvent(event, error) }
}

internal fun diagnosticLine(event: String, error: Throwable?) =
    if (error == null) event else "$event error=${error.javaClass.simpleName}"
