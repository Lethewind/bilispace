package dev.lethewind.bilispace.diagnostics

import androidx.media3.common.PlaybackException
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.state.DiagnosticsSink
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class WindowSummary(val activity: String, val widthPx: Int, val heightPx: Int, val density: Float)

/** Bounded in-memory black box. Safe to call from any thread, including one that is crashing. */
internal class DiagnosticsRecorder(
    private val crashes: CrashStore,
    private val app: Map<String, String> = emptyMap(),
    private val window: () -> WindowSummary? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) : DiagnosticsSink {
    private val lock = Any()
    private val events = ArrayDeque<JsonObject>()
    private val errors = ArrayDeque<JsonObject>()
    private val counters = sortedMapOf<String, Long>()
    private val errorCodes = sortedMapOf<String, Long>()
    private var sequence = 0L
    private var lastStream: String? = null
    // The controller owns the state. Never keep a finished one alive.
    @Volatile private var state = WeakReference<StateFlow<MainBrowseUiState>>(null)

    override fun onState(state: StateFlow<MainBrowseUiState>) {
        this.state = WeakReference(state)
    }

    override fun onEvent(event: String, error: Throwable?) {
        val name = DiagnosticsSanitizer.clean(event, EVENT_CHARS)
        val code = (error as? PlaybackException)?.errorCodeName
        val failure = error?.let { summarize(it, code) }
        val thread = DiagnosticsSanitizer.clean(Thread.currentThread().name, NAME_CHARS)
        synchronized(lock) {
            val entry = buildJsonObject {
                put("seq", ++sequence)
                put("time_ms", now())
                put("thread", thread)
                put("event", name)
                if (failure != null) put("error", failure)
            }
            events.append(entry, MAX_EVENTS)
            if (failure != null) errors.append(entry, MAX_ERRORS)
            playerCounter(name)?.let { counters.merge(it, 1L, Long::plus) }
            if (code != null) errorCodes.merge(code, 1L, Long::plus)
            if (name.startsWith("DASH ")) lastStream = name
        }
    }

    fun recordCrash(thread: Thread, error: Throwable) {
        val summary = summarize(error, (error as? PlaybackException)?.errorCodeName)
        val threadName = DiagnosticsSanitizer.clean(thread.name, NAME_CHARS)
        val stack = DiagnosticsSanitizer.clean(error.stackTraceToString(), STACK_CHARS)
        val time = now()
        val recent = synchronized(lock) {
            events.takeLast(CRASH_EVENTS).also {
                val entry = buildJsonObject {
                    put("seq", ++sequence)
                    put("time_ms", time)
                    put("thread", threadName)
                    put("event", "uncaught")
                    put("error", summary)
                }
                events.append(entry, MAX_EVENTS)
                errors.append(entry, MAX_ERRORS)
            }
        }
        crashes.write(buildJsonObject {
            put("schema", SCHEMA)
            put("time_ms", time)
            put("app", appJson())
            put("thread", threadName)
            put("error", summary)
            put("stack", stack)
            put("page", runCatching { pageJson() }.getOrDefault(JsonNull))
            put("window", windowJson())
            put("recent_events", JsonArray(recent))
        })
    }

    fun summary(): JsonObject {
        val page = pageJson()
        val window = windowJson()
        val crash = crashes.read()
        return synchronized(lock) {
            buildJsonObject {
                put("schema", SCHEMA)
                put("time_ms", now())
                put("app", appJson())
                put("page", page)
                put("window", window)
                put("event_count", events.size)
                put("event_total", sequence)
                put("errors", JsonArray(errors.toList()))
                put("player_counters", counts(counters))
                put("player_error_codes", counts(errorCodes))
                put("last_stream", lastStream)
                put("last_crash_time_ms", crash?.get("time_ms") ?: JsonNull)
            }
        }
    }

    fun events(): List<JsonObject> = synchronized(lock) { events.toList() }

    fun lastCrash(): JsonObject? = crashes.read()

    fun reset() {
        synchronized(lock) {
            events.clear()
            errors.clear()
            counters.clear()
            errorCodes.clear()
            lastStream = null
            sequence = 0L
        }
        crashes.clear()
    }

    private fun summarize(error: Throwable, code: String?): JsonObject = buildJsonObject {
        put("type", error.javaClass.name)
        if (code != null) put("code", code)
        put("message", DiagnosticsSanitizer.clean(error.message))
        // take() also ends a cyclic cause chain.
        put("causes", JsonArray(generateSequence(error.cause) { it.cause }.take(MAX_CAUSES)
            .map { JsonPrimitive(it.javaClass.name) }.toList()))
        put("at", error.stackTrace.firstOrNull()?.toString())
    }

    private fun appJson() = JsonObject(app.mapValues { JsonPrimitive(it.value) })

    private fun windowJson() = runCatching { window() }.getOrNull()?.let {
        buildJsonObject {
            put("activity", it.activity)
            put("width_px", it.widthPx)
            put("height_px", it.heightPx)
            put("density", it.density)
            put("width_dp", (it.widthPx / it.density).toInt())
            put("height_dp", (it.heightPx / it.density).toInt())
        }
    } ?: JsonNull

    // Enums, flags and numbers only. Titles, searches, comments and the account never leave the state.
    private fun pageJson() = state.get()?.value?.let { ui ->
        buildJsonObject {
            put("route", ui.route())
            put("tab", ui.activeTab.name)
            put("logged_in", ui.user != null)
            put("error_banner", ui.errorBanner != null)
            val player = ui.player
            if (player.isOpen) put("player", buildJsonObject {
                put("embedded", player.inMainWindow)
                put("companion", if (player.companionOpen) player.companionTab.name else null)
                put("playing", player.isPlaying)
                put("loading", player.loading)
                put("buffering", player.isBuffering)
                put("error", player.error?.let(DiagnosticsSanitizer::clean))
                put("quality", player.selectedQn)
                put("video_codec", DiagnosticsSanitizer.clean(player.playbackStats.videoCodec, NAME_CHARS))
                put("audio_codec", DiagnosticsSanitizer.clean(player.playbackStats.audioCodec, NAME_CHARS))
                put("resolution", DiagnosticsSanitizer.clean(player.playbackStats.resolution, NAME_CHARS))
            })
        }
    } ?: JsonNull

    private fun counts(source: Map<String, Long>) = JsonObject(source.mapValues { JsonPrimitive(it.value) })

    private fun ArrayDeque<JsonObject>.append(entry: JsonObject, capacity: Int) {
        while (size >= capacity) removeFirst()
        addLast(entry)
    }

    companion object {
        const val MAX_EVENTS = 200
        const val MAX_ERRORS = 10
        private const val SCHEMA = 1
        private const val CRASH_EVENTS = 20
        private const val MAX_CAUSES = 5
        private const val EVENT_CHARS = 200
        private const val NAME_CHARS = 80
        private const val STACK_CHARS = 16_000
    }
}

/** Top layer first, in the order Back would close them. */
internal fun MainBrowseUiState.route(): String = when {
    qrLogin.visible -> "login"
    player.isOpen -> "player"
    settingsOpen -> "settings"
    upSpaceMid != null -> "uploader_space"
    else -> activeTab.name.lowercase()
}

/** Longer names come before their own prefixes. */
private val playerCounters = listOf(
    "first frame" to "first_frame",
    "playback source switch" to "source_switch",
    "playback stall exhausted" to "stall_exhausted",
    "playback stall" to "stall_recovery",
    "playback failed" to "playback_failed",
    "codec flush retry failed" to "decoder_rebuild_failed",
    "codec flush retry" to "decoder_rebuild",
    "HEVC decoder retry" to "renderer_restart",
    "stream refresh build failed" to "stream_refresh_failed",
    "stream refresh failed" to "stream_refresh_failed",
    "stream refresh" to "stream_refresh",
    "decoder unavailable" to "decoder_unavailable",
    "decoder release" to "decoder_release_failed",
    "quality switch" to "quality_switch_failed",
    "load stream" to "load_stream_failed",
    "DASH " to "stream_loaded",
)

private fun playerCounter(event: String): String? =
    if (event == "playback") "playback_error" else playerCounters.firstOrNull { event.startsWith(it.first) }?.second
