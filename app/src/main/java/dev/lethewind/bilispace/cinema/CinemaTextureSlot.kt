package dev.lethewind.bilispace.cinema

import dev.lethewind.bilispace.state.diagnostic
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

/** Keep the previous allocation alive for rollback, with at most one pair of consumers attached. */
internal class CinemaTextureSlot<T : AutoCloseable>(
    glLimit: Int,
    private val create: (TextureSize) -> T,
    private val bindMaterial: (T) -> Unit,
    private val unbindMaterial: () -> Unit,
    private val detachSurface: (T) -> Unit,
    private val valid: (T) -> Boolean = { true },
) : AutoCloseable {
    private var current: T? = null
    private var size: TextureSize? = null
    private var closed = false
    private var materialBound = false
    private var surfaceBound = false
    private var renderLimit = glLimit

    val ready get() = !closed && size != null && materialBound && surfaceBound && current?.let(valid) == true

    private fun unbind() {
        if (surfaceBound) {
            detachSurface(checkNotNull(current))
            surfaceBound = false
        }
        if (!materialBound) return
        unbindMaterial()
        materialBound = false
    }

    fun update(width: Int, height: Int, attachSurface: (T) -> Unit) {
        if (closed) return
        // Only the initial allocation may use the fallback while video size is unknown.
        if (current != null && (width <= 0 || height <= 0)) return
        val target = cinemaTextureSize(width, height, renderLimit)
        try {
            replace(target, attachSurface)
        } catch (e: Exception) {
            if (e is CancellationException || maxOf(target.width, target.height) <= RETRY_LIMIT) throw e
            // B3110 can reject the large target during material installation, before a
            // decoder frame exists. Retry the same stereo layout once at a smaller size.
            val smaller = cinemaTextureSize(width, height, RETRY_LIMIT)
            diagnostic("cinema texture retry width=${smaller.width} height=${smaller.height}", e)
            replace(smaller, attachSurface)
            renderLimit = RETRY_LIMIT
        }
    }

    private fun rememberRetainedSize(target: TextureSize) {
        val retained = size ?: return
        if (maxOf(target.width, target.height) > RETRY_LIMIT && maxOf(retained.width, retained.height) <= RETRY_LIMIT) {
            renderLimit = RETRY_LIMIT
        }
    }

    private fun replace(target: TextureSize, attachSurface: (T) -> Unit) {
        val previous = size
        if (previous != null && ready &&
            abs(target.width - previous.width) * 100 <= previous.width * 15 &&
            abs(target.height - previous.height) * 100 <= previous.height * 15
        ) return

        val old = current
        val start = System.nanoTime()
        diagnostic("cinema texture create width=${target.width} height=${target.height}")
        val next = try {
            create(target)
        } catch (e: Exception) {
            if (e is CancellationException || old == null || !ready) throw e
            // Neither consumer has been touched. Confirm the old output before continuing.
            runCatching { attachSurface(old) }.onFailure {
                e.addSuppressed(it)
                throw e
            }
            rememberRetainedSize(target)
            diagnostic("cinema texture allocation retained", e)
            return
        }
        try {
            unbind()
        } catch (e: Exception) {
            // The old consumers still own their texture. Only the unused candidate is safe to close.
            runCatching { next.close() }.onFailure(e::addSuppressed)
            throw e
        }
        current = next
        try {
            // Either native operation can fail after taking a reference.
            materialBound = true
            bindMaterial(next)
            diagnostic("cinema material bound elapsedMs=${(System.nanoTime() - start) / 1_000_000}")
            surfaceBound = true
            attachSurface(next)
        } catch (e: Exception) {
            if (runCatching { unbind() }.onFailure(e::addSuppressed).isFailure) {
                // Keep the still-bound candidate for a later detach/close attempt.
                size = null
                runCatching { old?.close() }.onFailure(e::addSuppressed)
                throw e
            }
            current = old
            val usable = old != null && runCatching { valid(old) }.onFailure(e::addSuppressed).getOrDefault(false)
            val materialRestored = usable && runCatching {
                materialBound = true
                bindMaterial(checkNotNull(old))
            }.onFailure(e::addSuppressed).isSuccess
            val playerRestored = usable && runCatching {
                surfaceBound = true
                attachSurface(checkNotNull(old))
            }.onFailure(e::addSuppressed).isSuccess
            runCatching { next.close() }.onFailure(e::addSuppressed)
            diagnostic("cinema texture rollback material=$materialRestored player=$playerRestored")
            if (!materialRestored || !playerRestored) {
                size = null
                throw e
            }
            if (e is CancellationException) throw e
            rememberRetainedSize(target)
            diagnostic("cinema texture restored", e)
            return
        }
        size = target
        runCatching { old?.close() }.onFailure { diagnostic("cinema texture release", it) }
    }

    override fun close() {
        closed = true
        val texture = current ?: return
        // A failed detach must leave the allocation available for another close attempt.
        unbind()
        current = null
        texture.close()
    }

    private companion object {
        const val RETRY_LIMIT = 1920
    }
}
