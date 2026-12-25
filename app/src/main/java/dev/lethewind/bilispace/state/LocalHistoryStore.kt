package dev.lethewind.bilispace.state

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.model.VideoCard
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

private const val HISTORY_LIMIT = 100
private const val CHECKPOINT_INTERVAL_MS = 15_000L

/** Device-only history. All mutations run on Main, alongside PlaybackContinuity. */
internal class LocalHistoryStore(
    read: () -> String?,
    private val write: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context) : this(context.getSharedPreferences("bilispace", Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this(
        { prefs.getString("local_history", null) },
        { value -> prefs.edit { putString("local_history", value) } },
    )

    private val json = Json { ignoreUnknownKeys = true }
    var entries: List<LocalHistoryEntry> = load(read)
        private set

    private fun load(read: () -> String?): List<LocalHistoryEntry> {
        val array = runCatching { read()?.let { json.parseToJsonElement(it) as? JsonArray } }
            .getOrNull() ?: return emptyList()
        return array.mapNotNull {
            runCatching { json.decodeFromJsonElement<LocalHistoryEntry>(it) }.getOrNull()
        }.normalized()
    }

    private fun List<LocalHistoryEntry>.normalized() = filter {
        it.bvid.isNotBlank() && it.cid >= 0 && it.watchedAtMs >= 0 && it.durationSec >= 0 && it.positionMs >= 0
    }.sortedByDescending { it.watchedAtMs }.distinctBy { it.bvid }.take(HISTORY_LIMIT)

    private fun LocalHistoryEntry.sameMetadataAs(old: LocalHistoryEntry): Boolean {
        // A live duration can grow every tick. Persist its latest value with the next checkpoint.
        val knownDuration = old.durationSec > 0 && durationSec > 0
        return copy(positionMs = old.positionMs, watchedAtMs = old.watchedAtMs,
            durationSec = if (knownDuration) old.durationSec else durationSec) == old
    }

    /** Returns true only when the persisted list changed. A null position means an explicit open. */
    fun record(card: VideoCard, positionMs: Long? = null, force: Boolean = true): Boolean {
        if (card.bvid.isBlank()) return false
        val old = entries.firstOrNull { it.bvid == card.bvid }
        val samePart = old?.takeIf { card.cid == 0L || it.cid == card.cid }
        val entry = LocalHistoryEntry(
            bvid = card.bvid,
            title = card.title.takeUnless { it.isBlank() || it == card.bvid } ?: old?.title ?: card.bvid,
            coverUrl = card.coverUrl.ifBlank { old?.coverUrl.orEmpty() },
            authorName = card.authorName.ifBlank { old?.authorName.orEmpty() },
            durationSec = card.durationSec.takeIf { it > 0 } ?: samePart?.durationSec ?: 0,
            positionMs = (positionMs ?: samePart?.positionMs ?: card.progressSec * 1_000L).coerceAtLeast(0),
            watchedAtMs = nowMs(),
            cid = card.cid.takeIf { it > 0 } ?: samePart?.cid ?: 0,
        )
        // Compare against the last write, never a skipped sample. Resolve missing metadata first.
        if (old != null && entry.sameMetadataAs(old)) {
            val delta = abs(entry.positionMs - old.positionMs)
            if (positionMs != null && delta == 0L) return false
            val elapsed = entry.watchedAtMs - old.watchedAtMs
            if (!force && elapsed in 0 until CHECKPOINT_INTERVAL_MS && delta < CHECKPOINT_INTERVAL_MS) return false
        }
        val others = entries.filterNot { it.bvid == card.bvid }
        return persist((listOf(entry) + others).sortedByDescending { it.watchedAtMs }.take(HISTORY_LIMIT))
    }

    fun delete(bvid: String) = persist(entries.filterNot { it.bvid == bvid })
    fun restore(entry: LocalHistoryEntry) = persist((entries + entry).normalized())
    fun clear() = persist(emptyList())

    private fun persist(updated: List<LocalHistoryEntry>): Boolean {
        if (updated == entries) return false
        write(json.encodeToString(updated))
        entries = updated
        return true
    }
}
