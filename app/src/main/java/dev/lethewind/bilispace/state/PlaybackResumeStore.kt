package dev.lethewind.bilispace.state

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

private const val MAX_ENTRIES = 200
private const val END_MARGIN_MS = 15_000L

@Serializable
internal data class PlaybackResumeEntry(
    val bvid: String = "",
    val cid: Long = -1L,
    val positionMs: Long = -1L,
    val durationMs: Long = 0L,
    val updatedAtMs: Long = -1L,
    val account: Long = 0L,
)

internal class PlaybackResumeStore(
    read: () -> String?,
    private val write: (String) -> Unit,
    private val nowMs: () -> Long,
) {
    constructor(read: () -> String?, write: (String) -> Unit) : this(read, write, System::currentTimeMillis)
    constructor(context: Context) : this(context.getSharedPreferences("bilispace", Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this(
        { prefs.getString("playback_resume", null) },
        { value -> prefs.edit { putString("playback_resume", value) } },
    )

    private val json = Json { ignoreUnknownKeys = true }
    private var entries = load(read)
    private var account = 0L

    @Synchronized fun selectAccount(mid: Long?) {
        account = mid ?: 0L
    }

    @Synchronized fun get(bvid: String, cid: Long): PlaybackResumeEntry? =
        entries.firstOrNull { it.account == account && it.bvid == bvid && it.cid == cid }

    @Synchronized fun save(bvid: String, cid: Long, positionMs: Long, durationMs: Long) {
        if (bvid.isBlank() || cid < 0L || positionMs < 0L || durationMs < 0L) return
        if (positionMs > durationMs - END_MARGIN_MS) {
            remove(bvid, cid)
            return
        }
        val entry = PlaybackResumeEntry(bvid, cid, positionMs, durationMs, nowMs(), account)
        // Stable sorting keeps the latest save first even when timestamps tie.
        val others = entries.filterNot { it.account == account && it.bvid == bvid && it.cid == cid }
        persist((listOf(entry) + others).sortedByDescending { it.updatedAtMs }.take(MAX_ENTRIES))
    }

    @Synchronized fun forgetVideo(bvid: String) {
        val remaining = entries.filterNot { it.account == account && it.bvid == bvid }
        if (remaining.size != entries.size) persist(remaining)
    }

    @Synchronized fun remove(bvid: String, cid: Long) {
        val entry = get(bvid, cid) ?: return
        persist(entries - entry)
    }

    private fun persist(updated: List<PlaybackResumeEntry>) {
        write(json.encodeToString(updated))
        entries = updated
    }

    private fun load(read: () -> String?): List<PlaybackResumeEntry> {
        val array = runCatching { read()?.let { json.parseToJsonElement(it) as? JsonArray } }
            .getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement<PlaybackResumeEntry>(element) }.getOrNull()
        }.filter {
            it.bvid.isNotBlank() && it.cid >= 0L && it.updatedAtMs >= 0L && it.durationMs >= 0L &&
                it.positionMs in 0L..(it.durationMs - END_MARGIN_MS)
        }.sortedByDescending { it.updatedAtMs }
            .distinctBy { Triple(it.account, it.bvid, it.cid) }
            .take(MAX_ENTRIES)
    }
}
