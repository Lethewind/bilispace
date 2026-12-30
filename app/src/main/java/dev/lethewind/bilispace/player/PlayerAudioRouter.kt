@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.exoplayer.ExoPlayer
import dev.lethewind.vibewindow.audio.PicoBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import java.util.function.BooleanSupplier

/** Route and wet are sampled per new decoder; [enabled] also reaches running ones. */
internal data class SpatialAudioSettings(
    val enabled: Boolean = false,
    val route: Int = PicoBridge.ROUTE_B,
    /** Zero on purpose: films carry their own room. The cinema environments only change the picture. */
    val wet: Float = 0f,
) {
    companion object {
        @Volatile var current = SpatialAudioSettings()
    }
}

internal fun interface HeadPoseSink {
    /** Head to auditorium, metres and xyzw. The receiver stamps the audio clock. */
    fun push(x: Float, y: Float, z: Float, qx: Float, qy: Float, qz: Float, qw: Float)

    /** Screen centre relative to the auditorium, and its width relative to the default. */
    fun screen(x: Float, y: Float, z: Float, widthScale: Float) = Unit
}

/** Decoder ownership is main-thread only. The processors receive everything through atomics. */
internal class PlayerAudioRouter(
    private val factory: (SpatialBinauralAudioProcessor) -> ExoPlayer,
    private val tablesReady: BooleanSupplier,
) : HeadPoseSink {
    private val processors = IdentityHashMap<ExoPlayer, SpatialBinauralAudioProcessor>()
    private var active: SpatialBinauralAudioProcessor? = null
    private val latest = ByteBuffer.allocateDirect(PicoBridge.POSE_BYTES).order(ByteOrder.nativeOrder())
        .apply { limit(0) }

    fun create(): ExoPlayer {
        val settings = SpatialAudioSettings.current
        val processor = SpatialBinauralAudioProcessor(
            settings.route, settings.wet, settings.enabled, true, tablesReady)
        try {
            val player = factory(processor)
            check(!processors.containsKey(player))
            processors[player] = processor
            return player
        } catch (failure: Throwable) {
            processor.close()
            throw failure
        }
    }

    @Synchronized
    fun activate(player: ExoPlayer) {
        val next = checkNotNull(processors[player])
        if (active === next) return
        active?.select(false)
        active = next
        if (latest.hasRemaining()) next.offerPose(latest)
        screen?.let { next.offerScreen(it[0], it[1]) }
        next.select(true)
    }

    @Synchronized
    override fun push(x: Float, y: Float, z: Float, qx: Float, qy: Float, qz: Float, qw: Float) {
        val target = active ?: return
        val norm = qx * qx + qy * qy + qz * qz + qw * qw
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !norm.isFinite() || norm <= 1e-12f) return
        val now = System.nanoTime()
        if (latest.hasRemaining() && now <= latest.getLong(0)) return
        latest.clear()
        latest.putLong(now).putFloat(x).putFloat(y).putFloat(z)
        latest.putFloat(qx).putFloat(qy).putFloat(qz).putFloat(qw).flip()
        target.offerPose(latest)
    }

    private var screen: FloatArray? = null

    @Synchronized
    override fun screen(x: Float, y: Float, z: Float, widthScale: Float) {
        if (!x.isFinite() || !z.isFinite() || !widthScale.isFinite()) return
        val next = floatArrayOf(kotlin.math.atan2(x, -z), widthScale.coerceIn(0.5f, 1.5f))
        if (screen?.contentEquals(next) == true) return
        screen = next
        active?.offerScreen(next[0], next[1])
    }

    fun path(player: ExoPlayer): AudioPath = processors[player]?.audioPath() ?: AudioPath.DRY

    /** Applies the persisted switch to decoders that already exist. */
    fun setEnabled(enabled: Boolean) {
        processors.values.forEach { it.setEnabled(enabled) }
    }

    fun release(player: ExoPlayer) {
        val processor = processors.remove(player) ?: return
        synchronized(this) {
            if (active === processor) {
                processor.select(false)
                active = null
            }
        }
        try {
            player.releaseSafely()
        } finally {
            processor.close()
        }
    }

    fun releaseAll() {
        // A suspended quality switch may outlive the window that owns it.
        processors.keys.toList().forEach(::release)
    }
}
