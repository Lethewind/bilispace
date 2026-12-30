package dev.lethewind.bilispace.cinema

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal data class CinemaPose(
    val eyeX: Float = 0f,
    val eyeY: Float = 1.5f,
    val eyeZ: Float = 0f,
    val halfYaw: Float = 0f,
    val halfPitch: Float = 0f,
)

/** A tracking glitch can report a finite but absurd position. No viewer sits this far from the origin. */
private const val MAX_EYE_OFFSET_M = 100f
/** Within about 0.06 degrees of vertical the gaze has no usable heading, only sensor noise. */
private const val MIN_HEADING_LENGTH = 1e-3f

/** Align local -Z with the sampled gaze. Leave the horizon level even if the headset is tilted. */
internal fun cinemaAnchorPose(
    eyeX: Float, eyeY: Float, eyeZ: Float,
    x: Float, y: Float, z: Float, w: Float,
): CinemaPose? {
    if (!eyeX.isFinite() || !eyeY.isFinite() || !eyeZ.isFinite()) return null
    if (maxOf(abs(eyeX), abs(eyeY), abs(eyeZ)) > MAX_EYE_OFFSET_M) return null
    val norm = x * x + y * y + z * z + w * w
    if (!norm.isFinite() || norm < 1e-8f) return null
    val factor = 2f / norm
    val frontX = -factor * (x * z + w * y)
    val frontY = factor * (w * x - y * z)
    val frontZ = factor * (x * x + y * y) - 1f
    val horizontal = hypot(frontX, frontZ)
    if (!horizontal.isFinite() || !frontY.isFinite()) return null
    // A cold camera can report a perfect identity indefinitely. A deadline does not
    // turn that sample into a floor-level eye pose.
    if (eyeX == 0f && eyeY == 0f && eyeZ == 0f && x == 0f && y == 0f && z == 0f) return null
    val yaw = if (horizontal < MIN_HEADING_LENGTH) 0f else atan2(-frontX, -frontZ)
    return CinemaPose(eyeX, eyeY, eyeZ, yaw / 2f, atan2(frontY, horizontal) / 2f)
}

internal fun resolveCinemaPose(camera: CinemaPose?, elapsedNanos: Long): CinemaPose? =
    camera ?: if (elapsedNanos >= 1_000_000_000L) CinemaPose() else null

internal suspend fun awaitCinemaPose(
    frame: suspend () -> Long = { withFrameNanos { it } },
    center: (Long) -> Boolean,
): Boolean = withTimeoutOrNull(2_500L) {
    val start = frame()
    frame()
    var aligned = false
    while (!aligned) {
        val elapsed = frame() - start
        if (elapsed > 2_000_000_000L) break
        try {
            aligned = center(elapsed)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IllegalStateException) {
            // Anchor exists before its transform becomes readable.
        }
    }
    aligned
} ?: false
