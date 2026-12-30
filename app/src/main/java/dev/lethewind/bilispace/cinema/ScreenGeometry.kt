package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.model.VideoAspectMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val DEFAULT_ASPECT = 16f / 9f
internal val cinemaAspectRange = 0.4f..4f

/** Every placement goes through these two, so the picture, controls and danmaku agree on bad input. */
internal fun safeCinemaScale(scale: Float): Float =
    if (scale.isFinite() && scale > 0f) scale.coerceIn(cinemaScaleRange) else 1f

internal fun safeCinemaAspect(aspect: Float): Float =
    if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(cinemaAspectRange) else DEFAULT_ASPECT

/** Half SBS/OU retain the display aspect. Full-resolution pairs pack two full frames. */
internal fun screenAspect(
    width: Int,
    height: Int,
    pixelRatio: Float,
    mode: Video3dMode,
    aspectMode: VideoAspectMode = VideoAspectMode.FIT,
): Float {
    when (aspectMode) {
        VideoAspectMode.RATIO_16_9 -> return 16f / 9f
        VideoAspectMode.RATIO_21_9 -> return 21f / 9f
        else -> Unit
    }
    if (width <= 0 || height <= 0 || !pixelRatio.isFinite() || pixelRatio <= 0f) return DEFAULT_ASPECT
    val aspect = width * pixelRatio / height
    return safeCinemaAspect(when {
        mode == Video3dMode.SIDE_BY_SIDE && aspect >= 2.6f -> aspect / 2
        mode == Video3dMode.TOP_AND_DOWN && aspect <= 1.1f -> aspect * 2
        else -> aspect
    })
}

internal const val STRIDE = 8 * Float.SIZE_BYTES

internal fun CurvedScreenMesh.writeVertices(buffer: ByteBuffer) {
    val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
    repeat(positions.size / 3) { i ->
        floats.put(positions, i * 3, 3)
        floats.put(normals, i * 3, 3)
        floats.put(uv, i * 2, 2)
    }
}
