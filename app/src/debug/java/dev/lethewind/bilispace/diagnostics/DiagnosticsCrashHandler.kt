package dev.lethewind.bilispace.diagnostics

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records the first uncaught crash once, then always hands over to the previous handler so the
 * system still shows and handles the crash as before.
 */
internal class DiagnosticsCrashHandler(
    private val recorder: DiagnosticsRecorder,
    private val next: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    private val recorded = AtomicBoolean(false)
    private val delegating = ThreadLocal<Boolean>()

    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            if (recorded.compareAndSet(false, true)) {
                recorder.recordCrash(thread, error)
            }
        } catch (_: Throwable) {
            // Out of memory or a full disk must not replace the original crash.
        } finally {
            if (delegating.get() != true) {
                delegating.set(true)
                try {
                    next?.uncaughtException(thread, error)
                } finally {
                    delegating.remove()
                }
            }
        }
    }

    companion object {
        fun install(recorder: DiagnosticsRecorder) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            val next = if (current is DiagnosticsCrashHandler) current.next else current
            Thread.setDefaultUncaughtExceptionHandler(DiagnosticsCrashHandler(recorder, next))
        }
    }
}
