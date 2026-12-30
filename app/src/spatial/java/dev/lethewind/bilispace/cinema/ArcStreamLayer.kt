package dev.lethewind.bilispace.cinema

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.DisplayMode
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One fixed-topology mesh. Normally backed by a reusable stream surface. */
internal class ArcStreamLayer(
    auditorium: Entity,
    name: String,
    textureWidth: Int,
    textureHeight: Int,
    vertexCount: Int,
    indexCount: Int,
    fill: (vertices: ByteBuffer, indices: ByteBuffer) -> Boolean,
    mounted: () -> Boolean,
    unlit: Boolean = false,
    probeAlpha: Boolean = false,
) : AutoCloseable {
    private val owned = CinemaLayer()
    val vertices: ByteBuffer =
        ArcDanmakuJni.allocateNativeByteBuffer(vertexCount * ArcDanmakuJni.VERTEX_STRIDE_BYTES)
    private val mesh: MeshResource
    private val surface: Surface?
    private val bitmap = if (unlit) Bitmap.createBitmap(textureWidth, textureHeight, Bitmap.Config.ARGB_8888) else null
    private val bitmapCanvas = bitmap?.let { Canvas(it) }
    private var unlitMaterial: UnlitMaterial? = null
    private var bitmapTexture: TextureResource? = null
    @Volatile private var opaque = false
    private val entity: Entity
    private val writer = RawMeshBufferWriter { target ->
        vertices.rewind()
        target.order(ByteOrder.nativeOrder()).put(vertices)
        true
    }

    init {
        try {
            val indices = ArcDanmakuJni.allocateNativeByteBuffer(indexCount * 4)
            check(fill(vertices, indices))
            mesh = RawMeshDescriptorBuilder().use { builder ->
                builder.streamLayout(RawMeshStreamLayout(0, 0, ArcDanmakuJni.VERTEX_STRIDE_BYTES))
                    .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, 0, 0))
                    .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, 12, 0))
                    .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, 24, 0))
                    .vertexCount(vertexCount)
                    .indexCount(indexCount)
                    .indexType(MeshIndexSizeType.UNSIGNED_INT)
                    .isDynamic(true)
                    // Centre and half extent; covers every screen size and foreground push.
                    .boundingBox(BoundingBox(Vector3(0f, 0f, -3f), Vector3(4.2f, 2.8f, 3.8f)))
                    .addSubMesh(0, indexCount, 0, name, PrimitiveType.TRIANGLES)
                    .build().use { description ->
                        RawMesh.create(description).use { raw ->
                            check(raw.populateVertexBuffer(0, writer))
                            check(raw.populateIndicesBuffer(RawMeshBufferWriter { target ->
                                indices.rewind()
                                target.order(ByteOrder.nativeOrder()).put(indices)
                                true
                            }))
                            MeshResource.createWithRawMesh(raw, name).retainForCinema()
                        }
                    }
            }.also(owned::own)
            entity = owned.child(auditorium, Entity())
            if (unlit) {
                surface = null
                val material = UnlitMaterial.create(BlendingMode.TRANSPARENT).retainForCinema().also(owned::own)
                material.setCullingMode(MaterialCullingMode.NONE)
                material.setDepthWrite(false)
                material.setApplyToneMapping(false)
                unlitMaterial = material
                entity.components.set(ModelComponent(mesh, material))
            } else {
                val texture = SurfaceRenderTexture(textureWidth, textureHeight).retainForCinema().also(owned::own)
                surface = checkNotNull(texture.acquireSurface())
                draw { it.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR) }
                if (probeAlpha) probeClearMargin(surface)
                val material = VideoMaterial(
                    BlendingMode.TRANSPARENT, VideoDimensionMode.MONO, MaterialCullingMode.NONE,
                    Color4(1f, 1f, 1f, 1f),
                ).retainForCinema().also(owned::own)
                material.bindSurfaceRenderTexture(texture)
                check(material.getBindSurfaceRenderTexture() === texture)
                material.setDepthWrite(false)
                installCinemaVideo(
                    mounted = mounted,
                    attach = { VideoComponent(mesh, material).also { entity.components.set(it) } },
                    attached = { entity.components[VideoComponent::class.java] },
                ) { it.setDisplayMode(DisplayMode.MONO) }
            }
        } catch (e: Throwable) {
            owned.close()
            throw e
        }
    }

    var visible: Boolean
        get() = entity.valid && entity.selfEnabled
        set(value) {
            if (entity.valid && entity.selfEnabled != value) entity.enabled = value
        }

    fun uploadVertices() {
        check(mesh.updateRawMeshVertexBuffer(0, writer))
    }

    // This corner is inside the clear 3% margin of our own overlay, even after the first draw.
    private fun probeClearMargin(target: Surface) {
        val sample = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        PixelCopy.request(target, Rect(0, 0, 8, 8), sample, { result ->
            try {
                opaque = result != PixelCopy.SUCCESS || (0 until 64).any {
                    suspectAlpha(sample.getPixel(it % 8, it / 8))
                }
            } finally {
                sample.recycle()
            }
        }, Handler(Looper.getMainLooper()))
    }

    fun draw(content: (Canvas) -> Unit) {
        check(!opaque) { "opaque danmaku surface" }
        val stream = surface
        if (stream != null) {
            val canvas = stream.lockHardwareCanvas()
            try {
                content(canvas)
            } finally {
                stream.unlockCanvasAndPost(canvas)
            }
            return
        }
        val canvas = checkNotNull(bitmapCanvas)
        val save = canvas.save()
        try {
            content(canvas)
        } finally {
            canvas.restoreToCount(save)
        }
        // The SDK's Bitmap TextureResource is immutable. Only the last-resort
        // Unlit path replaces this binding. Retire it after its successor binds.
        val next = TextureResource.create(checkNotNull(bitmap)).retainForCinema()
        try {
            checkNotNull(unlitMaterial).setBaseColorTexture(next)
        } catch (e: Throwable) {
            next.close()
            throw e
        }
        val old = bitmapTexture
        bitmapTexture = next
        old?.close()
    }

    override fun close() {
        owned.close()
        bitmapTexture?.close()
        bitmapTexture = null
        bitmap?.recycle()
    }
}

internal fun suspectAlpha(argb: Int): Boolean {
    val alpha = argb ushr 24
    val peak = maxOf(argb shr 16 and 255, argb shr 8 and 255, argb and 255)
    return alpha > 16 || peak > alpha + 8
}
