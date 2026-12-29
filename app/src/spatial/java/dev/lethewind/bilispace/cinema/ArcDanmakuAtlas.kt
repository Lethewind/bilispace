package dev.lethewind.bilispace.cinema

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.util.LongSparseArray
import dev.lethewind.bilispace.ui.DanmakuEngine
import kotlin.math.ceil
import kotlin.math.min

/**
 * Packs one stroked line per flying danmaku into fixed rows of a single texture, drawn with the
 * platform's text stack so CJK and emoji are real glyphs. A line keeps its slot for as long as it
 * flies, so the texture only has to be redrawn when a new line appears.
 */
internal class ArcDanmakuAtlas(val width: Int = WIDTH, val height: Int = HEIGHT) {
    class Slot(
        val id: Long, val text: String, val textSizePx: Float, val alpha: Int,
        val fill: Int, val stroke: Int, val self: Boolean,
        val row: Int, val left: Int, val width: Int,
    ) {
        val top get() = row * ROW_HEIGHT
        var seen = 0L
    }

    private val slots = LongSparseArray<Slot>()
    private val rows = Array(height / ROW_HEIGHT) { ArrayList<Slot>() }
    private var frame = 0L

    /** Set when the texture no longer matches the slots. */
    var dirty = true
    val size get() = slots.size()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = EM
    }
    private val strokePaint = Paint(fillPaint).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = DanmakuEngine.danmakuStrokeWidthPx(EM)
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun beginFrame() {
        frame++
    }

    /** Returns null when the atlas is full; that line is not shown, like a full track. */
    fun slot(
        id: Long, text: String, textSizePx: Float, alpha: Int, fill: Int, stroke: Int, self: Boolean,
    ): Slot? {
        val old = slots.get(id)
        if (old != null) {
            if (old.text == text && old.textSizePx == textSizePx && old.alpha == alpha &&
                old.fill == fill && old.self == self
            ) return old.also { it.seen = frame }
            release(old)
        }
        val needed = min(width, ceil(fillPaint.measureText(text)).toInt() + 2 * PAD)
        for (row in rows.indices) {
            var left = 0
            var index = 0
            val line = rows[row]
            while (index < line.size && line[index].left - left < needed) {
                left = line[index].left + line[index].width
                index++
            }
            if (index == line.size && width - left < needed) continue
            val slot = Slot(id, text, textSizePx, alpha, fill, stroke, self, row, left, needed)
            slot.seen = frame
            line.add(index, slot)
            slots.put(id, slot)
            dirty = true
            return slot
        }
        return null
    }

    private fun release(slot: Slot) {
        rows[slot.row].remove(slot)
        slots.remove(slot.id)
    }

    /**
     * Free lines that left the screen. The delay keeps a slot's pixels alive until the mesh that
     * still samples them has been replaced.
     */
    fun sweep() {
        for (i in slots.size() - 1 downTo 0) {
            val slot = slots.valueAt(i)
            if (frame - slot.seen > RETIRE_FRAMES) release(slot)
        }
    }

    fun draw(canvas: Canvas) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        for (i in 0 until slots.size()) {
            val slot = slots.valueAt(i)
            val save = canvas.save()
            canvas.clipRect(slot.left, slot.top, slot.left + slot.width, slot.top + ROW_HEIGHT)
            val x = (slot.left + PAD).toFloat()
            val baseline = slot.top + BASELINE
            // Lines wider than the atlas are condensed rather than cut.
            val natural = fillPaint.apply { textScaleX = 1f }.measureText(slot.text)
            val squeeze = min(1f, (slot.width - 2 * PAD) / natural.coerceAtLeast(1f))
            fillPaint.textScaleX = squeeze
            strokePaint.textScaleX = squeeze
            if (slot.self) {
                boxPaint.style = Paint.Style.FILL
                boxPaint.color = 0xFF341328.toInt()
                boxPaint.alpha = (slot.alpha * .46f).toInt()
                val left = slot.left + 2f
                val right = slot.left + slot.width - 2f
                canvas.drawRoundRect(left, baseline - EM, right, baseline + EM * .24f, 12f, 12f, boxPaint)
                boxPaint.style = Paint.Style.STROKE
                boxPaint.strokeWidth = EM * .064f
                boxPaint.color = 0xFFFFD3E3.toInt()
                boxPaint.alpha = slot.alpha
                canvas.drawRoundRect(left, baseline - EM, right, baseline + EM * .24f, 12f, 12f, boxPaint)
            }
            strokePaint.color = slot.stroke
            strokePaint.alpha = slot.alpha * Color.alpha(slot.stroke) / 255
            canvas.drawText(slot.text, x, baseline, strokePaint)
            fillPaint.color = slot.fill
            fillPaint.alpha = slot.alpha
            canvas.drawText(slot.text, x, baseline, fillPaint)
            canvas.restoreToCount(save)
        }
        dirty = false
    }

    companion object {
        const val WIDTH = 2048
        const val HEIGHT = 1536
        const val ROW_HEIGHT = 64
        const val EM = 44f
        const val BASELINE = 48f
        const val PAD = 16
        private const val RETIRE_FRAMES = 12
    }
}
