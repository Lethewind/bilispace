package dev.lethewind.bilispace.cinema

import android.opengl.EGL14
import android.opengl.GLES20
import android.view.Surface
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.DisplayMode
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.state.diagnostic

private fun textureLimit(): Int {
    if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) return 4096
    val limit = IntArray(1)
    GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0)
    return limit[0]
}

// SDK resources normally die with their last binding. The scene, curve and texture
// slot each own their resource across component removal and close it explicitly.
internal fun <T : Resource> T.retainForCinema(): T {
    try {
        check(valid)
        toGlobal()
        return this
    } catch (e: Exception) {
        runCatching { if (valid) close() }.onFailure(e::addSuppressed)
        throw e
    }
}

/** acquireSurface returns a borrowed Surface. Keep the exact handle for any rollback. */
private class CinemaTexture(size: TextureSize) : AutoCloseable {
    val texture = SurfaceRenderTexture(size.width, size.height).retainForCinema()
    var surface: Surface? = null
        private set

    fun acquireSurface(): Surface = surface ?: checkNotNull(texture.acquireSurface()).also {
        diagnostic("cinema surface acquired surfaceValid=${it.isValid}")
        surface = it
    }

    override fun close() {
        surface = null // Borrowed from SurfaceRenderTexture.
        if (texture.valid) texture.close()
    }
}

/** The SDK calls nativeSetDisplayMode immediately, even on a component it failed to attach. */
internal inline fun <C : Any> installCinemaVideo(
    mounted: () -> Boolean,
    attach: () -> C,
    attached: () -> C?,
    setDisplayMode: (C) -> Unit,
) {
    check(mounted())
    val component = attach()
    check(mounted() && attached() === component)
    setDisplayMode(component)
}

// Each installation owns its material. Retire it while its texture is still live, so a
// detached component never receives a null texture or a subsequent generation's binding.
internal class CinemaCurve(
    private val screen: Entity,
    private val mesh: MeshResource,
    mode: Video3dMode,
    private val mounted: () -> Boolean,
    detachSurface: (Surface) -> Unit,
) : AutoCloseable {
    private var mode = mode
    private var material: VideoMaterial? = null
    private val textures = CinemaTextureSlot(
        textureLimit(), ::CinemaTexture, ::bind, ::unbind,
        detachSurface = { it.surface?.let(detachSurface) },
        valid = { it.texture.valid && it.surface?.isValid == true },
    )
    val ready get() = material?.valid == true && mesh.valid && textures.ready &&
        screen.valid && screen.components[VideoComponent::class.java] != null

    private fun bind(candidate: CinemaTexture) {
        check(material == null && mounted() && mesh.valid && candidate.texture.valid)
        val video = VideoMaterial(BlendingMode.OPAQUE, mode.dimension(), MaterialCullingMode.NONE)
            .retainForCinema()
        material = video
        video.bindSurfaceRenderTexture(candidate.texture)
        check(video.getBindSurfaceRenderTexture() === candidate.texture)
        install(video, mode)
    }

    // Changing the eye layout doesn't change the packed input or the decoder's Surface.
    fun setLayout(next: Video3dMode) {
        if (next == mode) return
        val video = checkNotNull(material)
        check(mounted() && video.valid)
        video.setDimensionMode(next.dimension())
        install(video, next)
        mode = next
    }

    private fun install(video: VideoMaterial, mode: Video3dMode) {
        val type = VideoComponent::class.java
        installCinemaVideo(
            mounted = mounted,
            attach = { VideoComponent(mesh, video).also { screen.components.set(it) } },
            // get() reads the Kotlin map. has() queries the native entity for built-in components.
            attached = { screen.components[type]?.takeIf { screen.components.has(type) } },
        ) { component ->
            component.setDisplayMode(if (mode == Video3dMode.MONO) DisplayMode.MONO else DisplayMode.STEREO)
        }
        diagnostic("cinema video component installed mode=$mode")
    }

    private fun unbind() {
        val video = material ?: return
        if (screen.valid) {
            val type = VideoComponent::class.java
            if (screen.components[type] != null || screen.components.has(type)) screen.components.remove(type)
            check(screen.components[type] == null && !screen.components.has(type))
        }
        if (video.valid) video.close()
        material = null
    }

    fun resize(width: Int, height: Int, attach: (Surface) -> Unit) {
        textures.update(width, height) { attach(it.acquireSurface()) }
    }

    override fun close() = textures.close()
}
