package dev.lethewind.bilispace.state

import android.content.Context
import dev.lethewind.bilispace.model.VideoNote
import dev.lethewind.bilispace.model.VideoPart
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

private const val NOTES_FILE_NAME = "video_notes.json"
internal const val VIDEO_NOTES_LIMIT = 500
private const val MAX_EXCERPT_CHARS = 320
private const val MAX_REMARK_CHARS = 240

internal data class NoteAddResult(
    val note: VideoNote?,
    val evictedCount: Int = 0,
)

/**
 * Local-only subtitle timeline notes persisted atomically as JSON in app filesDir.
 * Thread-safe across IO workers; stores strictly video metadata (bvid/cid/title), timestamp,
 * subtitle excerpt, and user remark. Never persists cookies, tokens, or account credentials.
 */
internal class VideoNotesStore(
    private val file: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    deferInitialRead: Boolean = false,
) {
    constructor(context: Context, deferInitialRead: Boolean = false) :
        this(File(context.filesDir, NOTES_FILE_NAME), deferInitialRead = deferInitialRead)

    private val ioLock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    var allNotes: List<VideoNote> = emptyList()
        private set

    init {
        if (!deferInitialRead) {
            ensureLoaded()
        }
    }

    fun ensureLoaded(): List<VideoNote> = synchronized(ioLock) {
        ensureLoadedLocked()
        allNotes
    }

    private fun ensureLoadedLocked() {
        if (!loaded) {
            allNotes = readFromDiskLocked()
            loaded = true
        }
    }

    fun notesFor(bvid: String, parts: List<VideoPart> = emptyList()): List<VideoNote> {
        val clean = bvid.trim()
        if (clean.isEmpty()) return emptyList()
        val matching = allNotes.filter { it.bvid == clean }
        return sortNotesForVideo(matching, parts)
    }

    fun add(
        bvid: String,
        cid: Long,
        videoTitle: String,
        positionMs: Long,
        subtitleExcerpt: String,
        remark: String = "",
    ): VideoNote? = addWithResult(bvid, cid, videoTitle, positionMs, subtitleExcerpt, remark).note

    fun addWithResult(
        bvid: String,
        cid: Long,
        videoTitle: String,
        positionMs: Long,
        subtitleExcerpt: String,
        remark: String = "",
    ): NoteAddResult = synchronized(ioLock) {
        val cleanBvid = bvid.trim()
        if (cleanBvid.isEmpty()) return@synchronized NoteAddResult(null, 0)
        ensureLoadedLocked()
        val note = VideoNote(
            id = idGenerator(),
            bvid = cleanBvid,
            cid = cid.coerceAtLeast(0L),
            videoTitle = videoTitle.trim().take(160),
            positionMs = positionMs.coerceAtLeast(0L),
            subtitleExcerpt = subtitleExcerpt.trim().replace("\r\n", " ").replace('\n', ' ').take(MAX_EXCERPT_CHARS),
            remark = remark.trim().replace("\r\n", " ").replace('\n', ' ').take(MAX_REMARK_CHARS),
            createdAtMs = nowMs().coerceAtLeast(0L),
        )
        val combined = (allNotes + note).sortedByDescending { it.createdAtMs }
        val evictedCount = (combined.size - VIDEO_NOTES_LIMIT).coerceAtLeast(0)
        val updated = combined.take(VIDEO_NOTES_LIMIT)
        if (!persistAtomicLocked(updated)) return@synchronized NoteAddResult(null, 0)
        NoteAddResult(note, evictedCount)
    }

    fun delete(noteId: String): Boolean = synchronized(ioLock) {
        ensureLoadedLocked()
        val updated = allNotes.filterNot { it.id == noteId }
        if (updated.size == allNotes.size) return@synchronized false
        persistAtomicLocked(updated)
    }

    fun clearForVideo(bvid: String): Boolean = synchronized(ioLock) {
        val clean = bvid.trim()
        if (clean.isEmpty()) return@synchronized false
        ensureLoadedLocked()
        val updated = allNotes.filterNot { it.bvid == clean }
        if (updated.size == allNotes.size) return@synchronized false
        persistAtomicLocked(updated)
    }

    private fun readFromDiskLocked(): List<VideoNote> {
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement<VideoNote>(element) }.getOrNull()
        }.normalized()
    }

    private fun List<VideoNote>.normalized(): List<VideoNote> = filter {
        it.id.isNotBlank() && it.bvid.isNotBlank() && it.cid >= 0L && it.positionMs >= 0L && it.createdAtMs >= 0L
    }.sortedByDescending { it.createdAtMs }.distinctBy { it.id }.take(VIDEO_NOTES_LIMIT)

    private fun persistAtomicLocked(updated: List<VideoNote>): Boolean {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) return false
        val tmp = File(parent ?: file.absoluteFile.parentFile, "${file.name}.tmp")
        val payload = json.encodeToString(updated)
        return runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            moveAtomically(tmp, file)
            allNotes = updated
            true
        }.onFailure {
            runCatching { tmp.delete() }
            diagnostic("video notes persist", it)
        }.getOrDefault(false)
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            try {
                Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (dst.exists()) dst.delete()
                check(src.renameTo(dst)) { "Failed to commit ${dst.name}" }
            }
        }
    }
}

private fun sortNotesForVideo(notes: List<VideoNote>, parts: List<VideoPart>): List<VideoNote> {
    if (parts.size <= 1) {
        return notes.sortedWith(compareBy<VideoNote> { it.positionMs }.thenBy { it.createdAtMs })
    }
    val partOrder = parts.withIndex().associate { (index, part) -> part.cid to index }
    return notes.sortedWith(
        compareBy<VideoNote> { partOrder[it.cid] ?: Int.MAX_VALUE }
            .thenBy { it.positionMs }
            .thenBy { it.createdAtMs },
    )
}

internal fun formatNotePartLabel(part: VideoPart): String {
    val cleanTitle = part.title.trim()
    return if (cleanTitle.isNotEmpty()) "P${part.page} $cleanTitle" else "P${part.page}"
}

/** Formats milliseconds into MM:SS or H:MM:SS for clean Markdown export. */
internal fun formatNoteTimestamp(positionMs: Long): String {
    val totalSec = (positionMs.coerceAtLeast(0L) / 1_000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/** Builds clean, portable Markdown for clipboard export with zero credentials or noise. */
internal fun exportVideoNotesMarkdown(
    videoTitle: String,
    bvid: String,
    notes: List<VideoNote>,
    parts: List<VideoPart> = emptyList(),
): String {
    val sorted = sortNotesForVideo(notes, parts)
    val partByCid = if (parts.size > 1) parts.associateBy { it.cid } else emptyMap()
    val title = videoTitle.trim().ifEmpty { bvid.trim().ifEmpty { "BiliSpace 视频笔记" } }
    val cleanBvid = bvid.trim()
    return buildString {
        append("# ").append(title).append('\n')
        if (cleanBvid.isNotEmpty()) {
            append('\n')
            append("- 视频：https://www.bilibili.com/video/").append(cleanBvid).append('\n')
        }
        append("- 笔记数：").append(sorted.size).append('\n')
        if (sorted.isEmpty()) {
            append('\n')
            append("_暂无时间轴笔记_")
            return@buildString
        }
        append('\n')
        sorted.forEachIndexed { index, note ->
            val ts = formatNoteTimestamp(note.positionMs)
            val part = partByCid[note.cid]
            val marker = if (part != null) "${formatNotePartLabel(part)} · $ts" else ts
            val excerpt = note.subtitleExcerpt.trim()
            val remark = note.remark.trim()
            val headline = when {
                excerpt.isNotEmpty() -> excerpt
                remark.isNotEmpty() -> remark
                else -> "时间点标记"
            }
            append("- **[").append(marker).append("]** ").append(headline)
            if (excerpt.isNotEmpty() && remark.isNotEmpty()) {
                append("\n  > ").append(remark)
            }
            if (index != sorted.lastIndex) append('\n')
        }
    }
}
