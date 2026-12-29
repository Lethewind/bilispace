package dev.lethewind.bilispace.cinema

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal data class TextureSize(val width: Int, val height: Int)

// Limit only the render target. The decoder and per-eye aspect use the original video size.
internal fun cinemaTextureSize(width: Int, height: Int, glLimit: Int = 4096): TextureSize {
    val w = width.takeIf { it > 0 } ?: 1920
    val h = height.takeIf { it > 0 } ?: 1080
    val limit = glLimit.takeIf { it >= 2 } ?: 4096
    val scale = minOf(1.0, minOf(limit, 4096).toDouble() / w, minOf(limit, 2048).toDouble() / h)
    fun even(value: Int) = ((value * scale).toInt() and -2).coerceAtLeast(2)
    return TextureSize(even(w), even(h))
}

/** Columns run left to right, with the top vertex first. The screen faces +Z. */
internal class CurvedScreenMesh(aspect: Float, scale: Float) {
    val positions = FloatArray((SEGMENTS + 1) * 2 * 3)
    val normals = FloatArray(positions.size)
    val uv = FloatArray((SEGMENTS + 1) * 2 * 2)
    val indices = IntArray(SEGMENTS * 6)
    val height: Float

    init {
        require(aspect.isFinite() && aspect > 0f)
        require(scale.isFinite() && scale > 0f)

        // Width is the chord. The cylinder axis passes through (0, 0, radius).
        val width = 4.6f * scale
        height = width / aspect
        val halfAngle = 14.0 * PI / 180.0
        val radius = width / (2 * sin(halfAngle))
        for (column in 0..SEGMENTS) {
            val u = column.toFloat() / SEGMENTS
            val angle = (2 * u - 1) * halfAngle
            val sinAngle = sin(angle)
            val cosAngle = cos(angle)
            val top = column * 2
            for (row in 0..1) {
                val vertex = top + row
                val offset = vertex * 3
                positions[offset] = (radius * sinAngle).toFloat()
                positions[offset + 1] = if (row == 0) height / 2 else -height / 2
                positions[offset + 2] = (radius * (1 - cosAngle)).toFloat()
                normals[offset] = -sinAngle.toFloat()
                normals[offset + 2] = cosAngle.toFloat()
                uv[vertex * 2] = u
                // The video material samples a bottom-origin Surface in each eye.
                uv[vertex * 2 + 1] = if (row == 0) 1f else 0f
            }

            if (column == SEGMENTS) break
            val index = column * 6
            indices[index] = top
            indices[index + 1] = top + 1
            indices[index + 2] = top + 2
            indices[index + 3] = top + 2
            indices[index + 4] = top + 1
            indices[index + 5] = top + 3
        }
    }

    private companion object {
        const val SEGMENTS = 64
    }
}
