package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.state.diagnostic
import kotlin.math.abs

/** Owns one Stage texture. A replacement must reach both consumers before the old texture closes. */
internal class CinemaTextureSlot<T : AutoCloseable>(
    private val glLimit: Int,
    private val create: (TextureSize) -> T,
    private val bindMaterial: (T) -> Unit,
    private val unbindMaterial: () -> Unit,
) : AutoCloseable {
    private var current: T? = null
    private var size: TextureSize? = null
    private var closed = false
    private var materialBound = false

    private fun unbind() {
        if (!materialBound) return
        unbindMaterial()
        materialBound = false
    }

    fun update(width: Int, height: Int, attachSurface: (T) -> Unit) {
        if (closed) return
        // Only the initial allocation may use the fallback while video size is unknown.
        if (current != null && (width <= 0 || height <= 0)) return
        val target = cinemaTextureSize(width, height, glLimit)
        val previous = size
        if (previous != null &&
            abs(target.width - previous.width) * 100 <= previous.width * 15 &&
            abs(target.height - previous.height) * 100 <= previous.height * 15
        ) return

        val old = current
        val next = create(target)
        try {
            unbind()
            // A failed native bind can still leave the material partially attached.
            materialBound = true
            bindMaterial(next)
            attachSurface(next)
        } catch (e: Exception) {
            // VideoOutput restores the old player surface on failure. The scene will
            // tear down the old target through its normal failure path.
            runCatching { unbind() }.onFailure(e::addSuppressed)
            runCatching { next.close() }.onFailure(e::addSuppressed)
            throw e
        }
        current = next
        size = target
        runCatching { old?.close() }.onFailure { diagnostic("cinema texture release", it) }
    }

    override fun close() {
        if (closed) return
        closed = true
        val texture = current ?: return
        current = null
        try {
            unbind()
        } finally {
            // The Surface is borrowed from this texture. Never release it separately.
            texture.close()
        }
    }
}
