package dev.lethewind.bilispace.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.max

/**
 * High-frame-rate pure Compose `Canvas` danmaku layer.
 *
 * - Scroll / top / bottom modes, track-based collision-free scheduling (scroll tracks also check catch-up).
 * - Position is interpolated at [playbackSpeed] from the last reported [positionMs] while [isPlaying],
 *   re-anchored on every update and hard-reset on seeks (> 1.2 s jump).
 * - Drawing happens in the draw phase only (frame tick state read inside `Canvas`), so playback never
 *   recomposes the tree; text is drawn with native `Paint` (soft dark stroke + fill) for crisp glyphs.
 */
@Composable
fun DanmakuOverlay(
    danmakuList: List<DanmakuItem>,
    positionMs: Long,
    isPlaying: Boolean,
    playbackSpeed: Float,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val engine = remember { DanmakuEngine() }
    val sorted = remember(danmakuList) { danmakuList.sortedBy { it.timeMs } }
    val latestSettings by rememberUpdatedState(settings)
    var frameTick by remember { mutableLongStateOf(0L) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(sorted) { engine.setSource(sorted) }
    val latestPlaying by rememberUpdatedState(isPlaying)
    val positionFlow = LocalPlaybackPositionMs.current
    // Update the engine directly so clock ticks only invalidate drawing.
    LaunchedEffect(positionFlow ?: positionMs) {
        (positionFlow ?: flowOf(positionMs)).collect { position ->
            engine.onPositionReported(position, System.nanoTime())
            if (!latestPlaying && latestSettings.enabled) {
                withFrameNanos { now -> engine.step(now, latestSettings, density.density, density.fontScale) }
                frameTick++
            }
        }
    }
    LaunchedEffect(viewportSize, settings, density) {
        if (!latestPlaying && latestSettings.enabled && viewportSize.width > 0 && viewportSize.height > 0) {
            withFrameNanos { now -> engine.step(now, latestSettings, density.density, density.fontScale) }
            frameTick++
        }
    }
    LaunchedEffect(settings.enabled) { if (!settings.enabled) engine.clearActive() }

    LaunchedEffect(isPlaying, playbackSpeed, settings.enabled, sorted) {
        engine.clock.setPlayback(isPlaying, playbackSpeed, System.nanoTime())
        if (!settings.enabled) return@LaunchedEffect
        if (!isPlaying) {
            // Single frame so a paused seek still renders the correct snapshot.
            withFrameNanos { now -> engine.step(now, latestSettings, density.density, density.fontScale) }
            frameTick++
            return@LaunchedEffect
        }
        val vsync = DanmakuVSyncClock.forDisplay(view.display)
        while (isActive) {
            withFrameNanos { now ->
                if (vsync.shouldRender(now)) {
                    engine.step(now, latestSettings, density.density, density.fontScale)
                    frameTick++
                }
            }
        }
    }

    Canvas(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged {
                engine.viewport = it
                viewportSize = it
            },
    ) {
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick // read → invalidate draw (not composition) every frame
        if (!latestSettings.enabled) return@Canvas
        drawIntoCanvas { canvas -> engine.draw(canvas.nativeCanvas, latestSettings) }
    }
}

internal class DanmakuClock {
    private var anchorPositionMs = 0L
    private var anchorNanos = 0L
    private var speed = 0f

    fun anchor(positionMs: Long, nowNanos: Long) {
        anchorPositionMs = positionMs
        anchorNanos = nowNanos
    }

    fun setPlayback(playing: Boolean, playbackSpeed: Float, nowNanos: Long) {
        // Finish the old interval at its original rate before applying the new rate.
        anchor(currentPosition(nowNanos), nowNanos)
        speed = if (playing) playbackSpeed else 0f
    }

    fun currentPosition(nowNanos: Long): Long {
        val elapsedMs = (nowNanos - anchorNanos).coerceAtLeast(0L) / 1_000_000.0
        return anchorPositionMs + (elapsedMs * speed).toLong()
    }
}

private class ActiveDanmaku(
    val item: DanmakuItem,
    val startMs: Long,
    val track: Int,
    val textWidth: Float,
    val textSizePx: Float,
    val durationMs: Long,
    val fillColor: Int,
    val strokeColor: Int,
) {
    /** Scroll speed in px per ms for given viewport width. */
    fun speed(viewWidth: Float): Float = (viewWidth + textWidth) / durationMs.toFloat()

    fun x(nowMs: Long, viewWidth: Float): Float = viewWidth - (nowMs - startMs) * speed(viewWidth)
}

/** All three modes share the same physical row numbers. Reserve 42–60% for the subject
 * and the bottom 22% for captions, including outlines and the sender's highlight. */
private class ProtectedTracks(
    val viewport: IntSize,
    text: Float,
    val settings: DanmakuSettings,
) {
    private val pitch = text * 1.5f * 1.55f + 2f
    private val height = viewport.height.toFloat()
    private val upper = ((minOf(settings.displayAreaFraction, .42f) * height - 8f) / pitch).toInt().coerceAtLeast(0)
    private val lower = (.18f * height / pitch).toInt().coerceAtLeast(0)
    private val top = if (upper > 1 && settings.showTop) max(1, upper / 3) else 0
    private val middle = upper - top
    val topRows = 0 until top
    val scrollRows = top until upper
    val bottomRows = upper until upper + lower

    fun rows(mode: DanmakuMode): IntRange = when (mode) {
        DanmakuMode.TOP -> topRows
        DanmakuMode.SCROLL -> scrollRows
        DanmakuMode.BOTTOM -> bottomRows
    }

    fun baseline(row: Int, size: Float): Float {
        val start = if (row < upper) 8f + row * pitch else height * .60f + (row - upper) * pitch
        return start + pitch * .5f + size * .35f
    }

    // Limit fixed captions independently so bursts never starve the moving channel.
    fun limit(mode: DanmakuMode): Int {
        val count = settings.screenLimit
        return when (mode) {
            DanmakuMode.TOP -> minOf(top, max(1, count / 4))
            DanmakuMode.BOTTOM -> minOf(lower, max(1, count / 6))
            DanmakuMode.SCROLL -> minOf(2 * middle, max(1, count * 7 / 12))
        }
    }

    fun alpha(row: Int) = when {
        row < top -> .90f
        row < upper -> .68f
        else -> .52f
    }
}

/** Non-snapshot scheduler state (mutated only on the frame callback / main thread). */
internal class DanmakuEngine {
    internal data class ActiveSnapshot(
        val item: DanmakuItem,
        val track: Int,
        val startMs: Long,
        val durationMs: Long,
        val textWidth: Float,
        val textSizePx: Float = 0f,
        val baselineY: Float = 0f,
        val alphaFactor: Float = 1f,
    ) {
        fun speed(viewWidth: Float): Float = (viewWidth + textWidth) / durationMs.toFloat()

        fun x(nowMs: Long, viewWidth: Float): Float = viewWidth - (nowMs - startMs) * speed(viewWidth)
    }

    var viewport: IntSize = IntSize.Zero

    private var source: List<DanmakuItem> = emptyList()
    private var cursor = 0
    private val active = ArrayList<ActiveDanmaku>(128)
    private val activeIds = HashSet<Long>(128)
    private var scrollTrackTail: Array<ActiveDanmaku?> = arrayOfNulls(INITIAL_TRACK_CAPACITY)
    private var topTrackOccupied: Array<ActiveDanmaku?> = arrayOfNulls(INITIAL_TRACK_CAPACITY)
    private var bottomTrackOccupied: Array<ActiveDanmaku?> = arrayOfNulls(INITIAL_TRACK_CAPACITY)
    private val pendingSelf = ArrayDeque<DanmakuItem>()
    private val emittedIds = LinkedHashMap<Long, Long>(256)
    private val emittedSelfIds = LinkedHashSet<Long>(16)

    internal val activeItems: List<DanmakuItem> get() = active.map { it.item }
    internal val emittedIdCount: Int get() = emittedIds.size
    internal val currentDisplayMs: Long get() = displayMs

    internal fun activeSnapshots(): List<ActiveSnapshot> = active.map {
        ActiveSnapshot(
            item = it.item,
            track = it.track,
            startMs = it.startMs,
            durationMs = it.durationMs,
            textWidth = it.textWidth,
            textSizePx = it.textSizePx,
            alphaFactor = protectedTracks?.alpha(it.track) ?: 1f,
            baselineY = baselineYFor(it.item.mode, it.track, it.textSizePx, viewport.height.toFloat()),
        )
    }

    internal fun occupiedScrollTrackCount(): Int = scrollTrackTail.count { it != null }
    internal fun occupiedTopTrackCount(): Int = topTrackOccupied.count { it != null }
    internal fun occupiedBottomTrackCount(): Int = bottomTrackOccupied.count { it != null }

    val clock = DanmakuClock()
    private var displayMs = 0L
    private var lastProcessedMs = Long.MIN_VALUE
    private var lastPruneMs = Long.MIN_VALUE

    // Cached layout metrics
    private var protectedTracks: ProtectedTracks? = null
    private var lineHeightPx = 0f
    private var unscaledTextPx = 0f
    private var baseTextPx = 0f
    private var currentDensity = 1f
    internal val horizontalGapPx: Float
        get() = scrollTrackGapPx(baseTextPx, currentDensity)

    private val selfPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private fun clearTrackOccupancy() {
        scrollTrackTail.fill(null)
        topTrackOccupied.fill(null)
        bottomTrackOccupied.fill(null)
    }

    private fun clearAllState() {
        active.clear()
        activeIds.clear()
        clearTrackOccupancy()
        pendingSelf.clear()
        emittedIds.clear()
        emittedSelfIds.clear()
        lastPruneMs = Long.MIN_VALUE
    }

    private fun ensureTrackCapacity(
        array: Array<ActiveDanmaku?>,
        required: Int,
    ): Array<ActiveDanmaku?> {
        if (required <= array.size) return array
        var newSize = array.size.coerceAtLeast(INITIAL_TRACK_CAPACITY)
        while (newSize < required) newSize = newSize shl 1
        return array.copyOf(newSize)
    }

    /**
     * When a forced self-post shares track 0 with an existing scroll item, keep whichever item
     * clears the right edge later (or exits later once both are fully inside) so subsequent items
     * never overlap an earlier longer/slower item.
     */
    private fun moreRestrictiveScrollTail(
        existing: ActiveDanmaku?,
        candidate: ActiveDanmaku,
        width: Float,
    ): ActiveDanmaku {
        if (existing == null) return candidate
        if (width <= 0f) return candidate
        val now = displayMs
        val existingSpeed = existing.speed(width)
        val candidateSpeed = candidate.speed(width)
        val existingTail = existing.x(now, width) + existing.textWidth
        val candidateTail = candidate.x(now, width) + candidate.textWidth
        val existingGap = scrollTrackGapPx(baseTextPx, currentDensity, existing.textSizePx, baseTextPx)
        val candidateGap = scrollTrackGapPx(baseTextPx, currentDensity, candidate.textSizePx, baseTextPx)
        val existingEnterRem = ((existingTail + existingGap - width) / existingSpeed).coerceAtLeast(0f)
        val candidateEnterRem = ((candidateTail + candidateGap - width) / candidateSpeed).coerceAtLeast(0f)
        if (existingEnterRem > candidateEnterRem) return existing
        if (candidateEnterRem > existingEnterRem) return candidate
        val existingExitRem = (existingTail / existingSpeed).coerceAtLeast(0f)
        val candidateExitRem = (candidateTail / candidateSpeed).coerceAtLeast(0f)
        return if (existingExitRem > candidateExitRem) existing else candidate
    }

    private fun recordTrackOccupancy(entry: ActiveDanmaku) {
        val track = entry.track
        if (track < 0) return
        when (entry.item.mode) {
            DanmakuMode.SCROLL -> {
                scrollTrackTail = ensureTrackCapacity(scrollTrackTail, track + 1)
                scrollTrackTail[track] = moreRestrictiveScrollTail(
                    scrollTrackTail[track],
                    entry,
                    viewport.width.toFloat(),
                )
            }
            DanmakuMode.TOP -> {
                topTrackOccupied = ensureTrackCapacity(topTrackOccupied, track + 1)
                topTrackOccupied[track] = entry
            }
            DanmakuMode.BOTTOM -> {
                bottomTrackOccupied = ensureTrackCapacity(bottomTrackOccupied, track + 1)
                bottomTrackOccupied[track] = entry
            }
        }
    }

    private fun releaseTrackOccupancy(entry: ActiveDanmaku): Boolean {
        val track = entry.track
        if (track < 0) return false
        return when (entry.item.mode) {
            DanmakuMode.SCROLL -> if (track < scrollTrackTail.size && scrollTrackTail[track] === entry) {
                scrollTrackTail[track] = null
                true
            } else false
            DanmakuMode.TOP -> if (track < topTrackOccupied.size && topTrackOccupied[track] === entry) {
                topTrackOccupied[track] = null
                true
            } else false
            DanmakuMode.BOTTOM -> if (track < bottomTrackOccupied.size && bottomTrackOccupied[track] === entry) {
                bottomTrackOccupied[track] = null
                true
            } else false
        }
    }

    /** Restores any released slot from all surviving active items sharing that mode and track. */
    private fun backfillReleasedTracks(width: Float) {
        val clearedScroll = BooleanArray(scrollTrackTail.size) { scrollTrackTail[it] == null }
        val clearedTop = BooleanArray(topTrackOccupied.size) { topTrackOccupied[it] == null }
        val clearedBottom = BooleanArray(bottomTrackOccupied.size) { bottomTrackOccupied[it] == null }
        for (i in 0 until active.size) {
            val survivor = active[i]
            val track = survivor.track
            if (track < 0) continue
            when (survivor.item.mode) {
                DanmakuMode.SCROLL -> if (track < clearedScroll.size && clearedScroll[track]) {
                    scrollTrackTail[track] = moreRestrictiveScrollTail(scrollTrackTail[track], survivor, width)
                }
                DanmakuMode.TOP -> if (track < clearedTop.size && clearedTop[track] && topTrackOccupied[track] == null) {
                    topTrackOccupied[track] = survivor
                }
                DanmakuMode.BOTTOM -> if (track < clearedBottom.size && clearedBottom[track] && bottomTrackOccupied[track] == null) {
                    bottomTrackOccupied[track] = survivor
                }
            }
        }
    }

    private fun rebuildTrackOccupancy() {
        clearTrackOccupancy()
        for (i in 0 until active.size) {
            recordTrackOccupancy(active[i])
        }
    }

    private fun isEmitted(item: DanmakuItem): Boolean =
        item.id in emittedIds || (item.isSelf && item.id in emittedSelfIds)

    private fun markEmitted(item: DanmakuItem, now: Long) {
        emittedIds[item.id] = maxOf(item.timeMs, now)
        if (item.isSelf) {
            emittedSelfIds.add(item.id)
            while (emittedSelfIds.size > MAX_EMITTED_SELF_IDS) {
                val iterator = emittedSelfIds.iterator()
                if (!iterator.hasNext()) break
                iterator.next()
                iterator.remove()
            }
        }
    }

    private fun isPendingSelf(id: Long): Boolean {
        for (i in 0 until pendingSelf.size) {
            if (pendingSelf[i].id == id) return true
        }
        return false
    }

    private fun pruneEmittedIds(now: Long) {
        if (emittedIds.isEmpty()) return
        val overCap = emittedIds.size > MAX_EMITTED_IDS
        if (!overCap && lastPruneMs != Long.MIN_VALUE && now - lastPruneMs < PRUNE_INTERVAL_MS) {
            return
        }
        lastPruneMs = now
        val cutoffMs = now - EMITTED_RETENTION_WINDOW_MS
        val iterator = emittedIds.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val expired = entry.value < cutoffMs
            val stillOverCap = emittedIds.size > MAX_EMITTED_IDS
            if (!expired && !stillOverCap) break
            val id = entry.key
            if (id in activeIds || isPendingSelf(id)) {
                continue
            }
            iterator.remove()
        }
    }

    fun setSource(list: List<DanmakuItem>) {
        val previous = source
        val previousIds = HashSet<Long>(previous.size * 2).apply { previous.forEach { add(it.id) } }
        source = list
        if (list.isEmpty()) {
            clearAllState()
            cursor = 0
            return
        }
        val newIds = HashSet<Long>(list.size * 2).apply { list.forEach { add(it.id) } }
        val sameSource = previous.isNotEmpty() && previous.any { it.id in newIds }
        if (sameSource) {
            // Preserve flying danmaku on incremental self-post or filter updates.
            var writeIndex = 0
            var removedAny = false
            for (i in 0 until active.size) {
                val entry = active[i]
                if (entry.item.id in newIds) {
                    if (writeIndex != i) active[writeIndex] = entry
                    writeIndex++
                } else {
                    activeIds.remove(entry.item.id)
                    removedAny = true
                }
            }
            while (active.size > writeIndex) {
                active.removeAt(active.size - 1)
            }
            if (removedAny) {
                rebuildTrackOccupancy()
            }
            if (pendingSelf.isNotEmpty()) {
                val kept = ArrayDeque<DanmakuItem>(pendingSelf.size)
                while (pendingSelf.isNotEmpty()) {
                    val item = pendingSelf.removeFirst()
                    if (item.id in newIds) kept.addLast(item)
                }
                while (kept.isNotEmpty()) pendingSelf.addLast(kept.removeFirst())
            }
            for (item in list) {
                if (item.isSelf && item.id !in previousIds && !isEmitted(item) &&
                    item.timeMs <= displayMs + 200L && displayMs - item.timeMs <= STALE_WINDOW_MS
                ) {
                    pendingSelf.addLast(item)
                }
            }
            val anchorMs = if (lastProcessedMs != Long.MIN_VALUE) minOf(displayMs, lastProcessedMs) else displayMs
            cursor = lowerBound(anchorMs - 200L)
        } else {
            clearAllState()
            for (item in list) {
                if (item.isSelf && item.timeMs <= displayMs + 200L && displayMs - item.timeMs <= STALE_WINDOW_MS) {
                    pendingSelf.addLast(item)
                }
            }
            cursor = lowerBound(displayMs - 200L)
        }
    }

    fun clearActive() {
        clearAllState()
    }

    fun onPositionReported(positionMs: Long, nowNanos: Long) {
        val predicted = clock.currentPosition(nowNanos)
        if (abs(predicted - positionMs) > SEEK_THRESHOLD_MS) {
            // Seek or first sync: hard reset the scene.
            clearAllState()
            displayMs = positionMs
            cursor = lowerBound(positionMs - 200L)
            lastProcessedMs = positionMs
        }
        clock.anchor(positionMs, nowNanos)
    }

    private fun lowerBound(timeMs: Long): Int {
        var lo = 0
        var hi = source.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (source[mid].timeMs < timeMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun retireFinished(now: Long, width: Float) {
        var writeIndex = 0
        var releasedAny = false
        val count = active.size
        for (i in 0 until count) {
            val entry = active[i]
            if (now - entry.startMs > entry.durationMs || now < entry.startMs - 50L) {
                activeIds.remove(entry.item.id)
                if (releaseTrackOccupancy(entry)) releasedAny = true
            } else {
                if (writeIndex != i) {
                    active[writeIndex] = entry
                }
                writeIndex++
            }
        }
        while (active.size > writeIndex) {
            active.removeAt(active.size - 1)
        }
        if (releasedAny && active.isNotEmpty()) {
            backfillReleasedTracks(width)
        }
    }

    /** A renderer can receive a style update between playback ticks, including during a pause. */
    internal fun ensureTextLayout(settings: DanmakuSettings) {
        val textPx = unscaledTextPx * settings.fontScale.coerceIn(0.5f, 2.0f)
        val tracks = protectedTracks
        if (textPx == baseTextPx && settings.protectPicture == (tracks != null) &&
            (tracks == null || tracks.viewport == viewport && tracks.settings == settings)
        ) return

        baseTextPx = textPx
        lineHeightPx = baseTextPx * 1.32f
        protectedTracks = if (settings.protectPicture) ProtectedTracks(viewport, baseTextPx, settings) else null
        if (active.isEmpty()) return
        // Rebuild occupancy from the new glyph widths without restarting or re-emitting any line.
        val survivors = active.toList()
        active.clear()
        activeIds.clear()
        clearTrackOccupancy()
        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        for (entry in survivors) {
            if (entry.item.mode == DanmakuMode.TOP && !settings.showTop ||
                entry.item.mode == DanmakuMode.BOTTOM && !settings.showBottom) continue
            schedule(entry.item, settings, width, height, entry.startMs, entry.durationMs)
        }
    }

    fun step(nowNanos: Long, settings: DanmakuSettings, density: Float, fontScale: Float) {
        // Monotonic display clock inside a small jitter window (avoids backwards twitch on re-anchor).
        val target = clock.currentPosition(nowNanos)
        displayMs = if (target < displayMs && displayMs - target < SEEK_THRESHOLD_MS) displayMs else target

        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        if (width <= 0f || height <= 0f || !settings.enabled) return

        currentDensity = density.coerceAtLeast(1f)
        unscaledTextPx = BASE_TEXT_SP * density * fontScale

        // 1) Retire finished items and release their track slots in O(active).
        val now = displayMs
        retireFinished(now, width)

        ensureTextLayout(settings)

        // 2) Emit newly posted self danmaku immediately, regardless of network round-trip drift.
        while (pendingSelf.isNotEmpty()) {
            val item = pendingSelf.removeFirst()
            if (isEmitted(item)) continue
            if (item.mode == DanmakuMode.TOP && !settings.showTop) continue
            if (item.mode == DanmakuMode.BOTTOM && !settings.showBottom) continue
            schedule(item, settings, width, height)
            markEmitted(item, now)
        }

        // 3) Emit due items.
        if (lastProcessedMs == Long.MIN_VALUE) lastProcessedMs = now
        val limit = settings.screenLimit
        while (cursor < source.size && source[cursor].timeMs <= now) {
            val item = source[cursor++]
            if (isEmitted(item)) continue
            if (now - item.timeMs > STALE_WINDOW_MS) continue
            if (active.size >= limit && !item.isSelf) continue
            if (item.mode == DanmakuMode.TOP && !settings.showTop) continue
            if (item.mode == DanmakuMode.BOTTOM && !settings.showBottom) continue
            schedule(item, settings, width, height)
            markEmitted(item, now)
            if (emittedIds.size > MAX_EMITTED_IDS * 2) {
                pruneEmittedIds(now)
            }
        }
        pruneEmittedIds(now)
        lastProcessedMs = now
    }

    private fun schedule(
        item: DanmakuItem, settings: DanmakuSettings, width: Float, height: Float, startMs: Long = displayMs,
        durationMs: Long? = null,
    ) {
        val sizeFactor = (item.fontSize.coerceIn(12, 64) / 25f).coerceIn(0.7f, 1.5f)
        val textPx = baseTextPx * sizeFactor
        fillPaint.textSize = textPx
        val textWidth = fillPaint.measureText(item.text)
        val area = (height * settings.displayAreaFraction.coerceIn(0.1f, 1f))
        val trackCount = max(1, (area / lineHeightPx).toInt())
        val rgb = item.colorRgb and 0xFFFFFF
        val fill = 0xFF000000.toInt() or rgb
        val stroke = if (luminance(rgb) < 0.22f) 0xCCFFFFFF.toInt() else 0x99000000.toInt()
        val scrolling = item.mode == DanmakuMode.SCROLL
        val duration = durationMs ?: if (scrolling) {
            (SCROLL_DURATION_MS / settings.speedMultiplier.coerceIn(.25f, 4f)).toLong().coerceAtLeast(1L)
        } else FIXED_DURATION_MS
        val tracks = protectedTracks
        if (tracks != null) {
            if (active.size >= settings.screenLimit || active.count { it.item.mode == item.mode } >= tracks.limit(item.mode)) return
            if (displayMs - startMs >= duration) return
            val speed = (width + textWidth) / duration.toFloat()
            for (track in tracks.rows(item.mode)) {
                val last = scrollTrackTail.getOrNull(track)
                if (hasTopOccupied(track) || bottomTrackOccupied.getOrNull(track) != null) continue
                if (last != null && (!scrolling || !scrollTrackFree(last, speed, textPx, width, startMs))) continue
                val entry = ActiveDanmaku(item, startMs, track, textWidth, textPx, duration, fill, stroke)
                active.add(entry)
                activeIds.add(item.id)
                recordTrackOccupancy(entry)
                return
            }
            return
        }
        when (item.mode) {
            DanmakuMode.SCROLL -> {
                val newSpeed = (width + textWidth) / duration.toFloat()
                scrollTrackTail = ensureTrackCapacity(scrollTrackTail, trackCount)
                // Pass 1: prefer tracks not currently occupied by TOP fixed danmaku so lines never overlap.
                for (track in 0 until trackCount) {
                    if (hasTopOccupied(track)) continue
                    val last = scrollTrackTail[track]
                    if (last == null || scrollTrackFree(last, newSpeed, textPx, width, startMs)) {
                        val entry = ActiveDanmaku(item, startMs, track, textWidth, textPx, duration, fill, stroke)
                        active.add(entry)
                        activeIds.add(item.id)
                        scrollTrackTail[track] = entry
                        return
                    }
                }
                // Pass 2: allow a TOP-occupied row only if that TOP item will expire before the new scroll reaches it.
                for (track in 0 until trackCount) {
                    val top = topTrackOccupied.getOrNull(track) ?: continue
                    val last = scrollTrackTail[track]
                    if (last != null && !scrollTrackFree(last, newSpeed, textPx, width, startMs)) continue
                    val topGap = scrollTrackGapPx(baseTextPx, currentDensity, top.textSizePx, textPx)
                    val topRight = (width + top.textWidth) / 2f + topGap
                    val topRemainingMs = (top.startMs + top.durationMs) - startMs
                    val scrollReachTopMs = ((width - topRight) / newSpeed).coerceAtLeast(0f)
                    if (scrollReachTopMs >= topRemainingMs) {
                        val entry = ActiveDanmaku(item, startMs, track, textWidth, textPx, duration, fill, stroke)
                        active.add(entry)
                        activeIds.add(item.id)
                        scrollTrackTail[track] = entry
                        return
                    }
                }
                if (item.isSelf) {
                    val selfTrack = (0 until trackCount).firstOrNull { !hasTopOccupied(it) } ?: 0
                    val entry = ActiveDanmaku(item, startMs, selfTrack, textWidth, textPx, duration, fill, stroke)
                    active.add(entry)
                    activeIds.add(item.id)
                    scrollTrackTail[selfTrack] = moreRestrictiveScrollTail(scrollTrackTail[selfTrack], entry, width)
                }
            }
            DanmakuMode.TOP, DanmakuMode.BOTTOM -> {
                val isTop = item.mode == DanmakuMode.TOP
                val fixedTracks = if (isTop) trackCount else max(1, (height * 0.5f / lineHeightPx).toInt())
                val slots = if (isTop) {
                    topTrackOccupied = ensureTrackCapacity(topTrackOccupied, fixedTracks)
                    topTrackOccupied
                } else {
                    bottomTrackOccupied = ensureTrackCapacity(bottomTrackOccupied, fixedTracks)
                    bottomTrackOccupied
                }
                if (isTop) {
                    val topLeft = (width - textWidth) / 2f
                    // Pass 1: avoid rows with active SCROLL items that have not yet cleared the centered TOP span.
                    for (track in 0 until fixedTracks) {
                        if (slots[track] == null && !hasScrollConflictForTop(track, topLeft, textPx, width)) {
                            val entry = ActiveDanmaku(item, startMs, track, textWidth, textPx, FIXED_DURATION_MS, fill, stroke)
                            active.add(entry)
                            activeIds.add(item.id)
                            slots[track] = entry
                            return
                        }
                    }
                }
                for (track in 0 until fixedTracks) {
                    if (slots[track] == null) {
                        val entry = ActiveDanmaku(item, startMs, track, textWidth, textPx, FIXED_DURATION_MS, fill, stroke)
                        active.add(entry)
                        activeIds.add(item.id)
                        slots[track] = entry
                        return
                    }
                }
                if (item.isSelf) {
                    val entry = ActiveDanmaku(item, startMs, 0, textWidth, textPx, FIXED_DURATION_MS, fill, stroke)
                    active.add(entry)
                    activeIds.add(item.id)
                    slots[0] = entry
                }
            }
        }
        // No free track → drop (same policy as the official client under heavy load).
    }

    private fun hasTopOccupied(track: Int): Boolean =
        track in topTrackOccupied.indices && topTrackOccupied[track] != null

    private fun hasScrollConflictForTop(track: Int, topLeft: Float, topTextSizePx: Float, width: Float): Boolean {
        val now = displayMs
        for (i in 0 until active.size) {
            val entry = active[i]
            if (entry.item.mode != DanmakuMode.SCROLL || entry.track != track) continue
            val gap = scrollTrackGapPx(baseTextPx, currentDensity, entry.textSizePx, topTextSizePx)
            val tail = entry.x(now, width) + entry.textWidth
            // If the scrolling item's tail has not passed left of the centered TOP text, it will cross or overlap it.
            if (tail + gap > topLeft) return true
        }
        return false
    }

    /** Track is free when the previous tail has entered with adaptive gap AND the new head cannot close within that gap before exit. */
    private fun scrollTrackFree(
        last: ActiveDanmaku, newSpeed: Float, newTextSizePx: Float, width: Float, startMs: Long,
    ): Boolean {
        val gap = scrollTrackGapPx(baseTextPx, currentDensity, last.textSizePx, newTextSizePx)
        val lastSpeed = last.speed(width)
        val lastX = width - (displayMs - last.startMs) * lastSpeed
        val tail = lastX + last.textWidth
        // On a paused resize the next line can already be halfway across the screen.
        val head = width - (displayMs - startMs) * newSpeed
        if (tail + gap > head) return false
        if (newSpeed <= lastSpeed) return true
        if (head <= gap) return false
        val lastExitMs = tail / lastSpeed
        val newReachGapMs = (head - gap) / newSpeed
        return newReachGapMs >= lastExitMs
    }

    private fun baselineYFor(mode: DanmakuMode, track: Int, textSizePx: Float, height: Float): Float =
        protectedTracks?.baseline(track, textSizePx) ?: when (mode) {
        DanmakuMode.SCROLL, DanmakuMode.TOP -> TOP_PADDING_PX + track * lineHeightPx + textSizePx
        DanmakuMode.BOTTOM -> height - BOTTOM_PADDING_PX - track * lineHeightPx - textSizePx * 0.25f
    }

    /** A flying item as [draw] would place it, for renderers that own their geometry. */
    internal fun interface ActiveVisitor {
        fun visit(
            item: DanmakuItem, textSizePx: Float, textWidth: Float, x: Float, baselineY: Float,
            track: Int, alpha: Int, fillColor: Int, strokeColor: Int,
        )
    }

    /** Allocation-free walk over the items currently inside the viewport. */
    internal fun forEachVisible(settings: DanmakuSettings, visitor: ActiveVisitor) {
        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        if (width <= 0f || height <= 0f || !settings.enabled) return
        if (settings.protectPicture && protectedTracks?.viewport != viewport) return
        val baseAlpha = (settings.opacity.coerceIn(0.1f, 1f) * 255).toInt()
        for (i in 0 until active.size) {
            val d = active[i]
            val x = if (d.item.mode == DanmakuMode.SCROLL) d.x(displayMs, width) else (width - d.textWidth) / 2f
            if (x > width || x + d.textWidth < 0f) continue
            visitor.visit(
                d.item, d.textSizePx, d.textWidth, x,
                baselineYFor(d.item.mode, d.track, d.textSizePx, height), d.track,
                (baseAlpha * (protectedTracks?.alpha(d.track) ?: 1f)).toInt(), d.fillColor, d.strokeColor,
            )
        }
    }

    fun draw(canvas: android.graphics.Canvas, settings: DanmakuSettings) {
        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        if (width <= 0f || height <= 0f || active.isEmpty()) return
        if (settings.protectPicture && protectedTracks?.viewport != viewport) return
        val baseAlpha = (settings.opacity.coerceIn(0.1f, 1f) * 255).toInt()
        val now = displayMs
        for (i in 0 until active.size) {
            val d = active[i]
            val alpha = (baseAlpha * (protectedTracks?.alpha(d.track) ?: 1f)).toInt()
            val x = when (d.item.mode) {
                DanmakuMode.SCROLL -> d.x(now, width)
                DanmakuMode.TOP, DanmakuMode.BOTTOM -> (width - d.textWidth) / 2f
            }
            val baselineY = baselineYFor(d.item.mode, d.track, d.textSizePx, height)
            if (x > width || x + d.textWidth < 0f) continue
            if (d.item.isSelf) {
                val em = d.textSizePx
                val left = x - em * .36f
                val right = x + d.textWidth + em * .36f
                val top = baselineY - em
                val bottom = baselineY + em * .24f
                val radius = em * .28f
                selfPaint.style = Paint.Style.FILL
                selfPaint.color = 0xFF341328.toInt()
                selfPaint.alpha = (alpha * .46f).toInt()
                canvas.drawRoundRect(left, top, right, bottom, radius, radius, selfPaint)
                selfPaint.style = Paint.Style.STROKE
                selfPaint.strokeWidth = em * .064f
                selfPaint.color = 0xFFFFD3E3.toInt()
                selfPaint.alpha = alpha
                canvas.drawRoundRect(left, top, right, bottom, radius, radius, selfPaint)
            }
            strokePaint.textSize = d.textSizePx
            strokePaint.strokeWidth = danmakuStrokeWidthPx(d.textSizePx)
            strokePaint.color = d.strokeColor
            strokePaint.alpha = (alpha * (android.graphics.Color.alpha(d.strokeColor) / 255f)).toInt()
            canvas.drawText(d.item.text, x, baselineY, strokePaint)
            fillPaint.textSize = d.textSizePx
            fillPaint.color = d.fillColor
            fillPaint.alpha = alpha
            canvas.drawText(d.item.text, x, baselineY, fillPaint)
        }
    }

    private fun luminance(rgb: Int): Float {
        val r = (rgb shr 16 and 0xFF) / 255f
        val g = (rgb shr 8 and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    companion object {
        const val BASE_TEXT_SP = 22f
        const val SCROLL_DURATION_MS = 8_000f
        const val FIXED_DURATION_MS = 4_000L
        const val SEEK_THRESHOLD_MS = 1_200L
        const val STALE_WINDOW_MS = 1_500L
        const val EMITTED_RETENTION_WINDOW_MS = STALE_WINDOW_MS + 1_500L
        const val MAX_EMITTED_IDS = 1_024
        private const val MAX_EMITTED_SELF_IDS = 256
        private const val PRUNE_INTERVAL_MS = 250L
        private const val INITIAL_TRACK_CAPACITY = 16
        const val TRACK_GAP_PX = 24f
        const val TRACK_GAP_MIN_DP = 24f
        const val TRACK_GAP_EM_FACTOR = 1.25f
        const val TOP_PADDING_PX = 8f
        const val BOTTOM_PADDING_PX = 12f

        internal fun danmakuStrokeWidthPx(textSizePx: Float): Float =
            (textSizePx * 0.12f).coerceIn(2f, 5f)

        internal fun scrollTrackGapPx(
            baseTextPx: Float,
            density: Float,
            prevTextSizePx: Float = baseTextPx,
            nextTextSizePx: Float = baseTextPx,
        ): Float {
            val safeDensity = density.coerceAtLeast(1f)
            val safeBase = baseTextPx.coerceAtLeast(BASE_TEXT_SP * safeDensity)
            val strokeAllowance = (danmakuStrokeWidthPx(prevTextSizePx) + danmakuStrokeWidthPx(nextTextSizePx)) * 0.5f
            val baseGap = max(safeBase * TRACK_GAP_EM_FACTOR, TRACK_GAP_MIN_DP * safeDensity)
            return baseGap + strokeAllowance
        }
    }
}
