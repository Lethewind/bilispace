package dev.lethewind.bilispace.state

import android.util.Log

// Only fixed events, enum names, numbers and exception types may reach the device log.
internal fun diagnostic(event: String, error: Throwable? = null) {
    runCatching { Log.i("BiliSpace", diagnosticLine(event, error)) }
}

internal fun diagnosticLine(event: String, error: Throwable?) =
    if (error == null) event else "$event error=${error.javaClass.simpleName}"
