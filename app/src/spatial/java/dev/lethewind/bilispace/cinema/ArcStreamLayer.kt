package dev.lethewind.bilispace.cinema

import android.graphics.Canvas
import android.view.Surface
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.DisplayMode
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A dynamic mesh textured by a transparent stream surface. Drawing into the surface reuses its
 * buffers, so no texture is ever allocated while playing. The entity has no collider.
 */
internal class ArcStreamLayer(
    auditorium: Entity,
    name: String,
    textureWidth: Int,
    textureHeight: Int,
    vertexCount: Int,
    indexCount: Int,
    fill: (vertices: ByteBuffer, indices: ByteBuffer) -> Boolean,
    mounted: () -> Boolean,
) : AutoCloseable {
    private val owned = CinemaLayer()
    val vertices: ByteBuffer =
        ArcDanmakuJni.allocateNativeByteBuffer(vertexCount * ArcDanmakuJni.VERTEX_STRIDE_BYTES)
    private val mesh: MeshResource
    private val surface: Surface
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
            val texture = SurfaceRenderTexture(textureWidth, textureHeight).retainForCinema().also(owned::own)
            surface = checkNotNull(texture.acquireSurface())
            draw { it.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR) }
            val material = VideoMaterial(
                BlendingMode.TRANSPARENT, VideoDimensionMode.MONO, MaterialCullingMode.NONE,
                Color4(1f, 1f, 1f, 1f),
            ).retainForCinema().also(owned::own)
            material.bindSurfaceRenderTexture(texture)
            material.setDepthWrite(false)
            entity = owned.child(auditorium, Entity())
            installCinemaVideo(
                mounted = mounted,
                attach = { VideoComponent(mesh, material).also { entity.components.set(it) } },
                attached = { entity.components[VideoComponent::class.java] },
            ) { it.setDisplayMode(DisplayMode.MONO) }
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
        mesh.updateRawMeshVertexBuffer(0, writer)
    }

    fun draw(content: (Canvas) -> Unit) {
        val canvas = surface.lockHardwareCanvas()
        try {
            content(canvas)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
    }

    // Entities go first, then the material, texture and mesh.
    override fun close() = owned.close()
}
