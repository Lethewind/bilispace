package dev.lethewind.bilispace.cinema

import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Vector3
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.model.VideoAspectMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun Video3dMode.dimension() = when (this) {
    Video3dMode.MONO -> VideoDimensionMode.MONO
    Video3dMode.SIDE_BY_SIDE -> VideoDimensionMode.SIDE_BY_SIDE
    Video3dMode.TOP_AND_DOWN -> VideoDimensionMode.TOP_AND_DOWN
}

internal const val DEFAULT_ASPECT = 16f / 9f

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
    return when {
        mode == Video3dMode.SIDE_BY_SIDE && aspect >= 2.6f -> aspect / 2
        mode == Video3dMode.TOP_AND_DOWN && aspect <= 1.1f -> aspect * 2
        else -> aspect
    }
}

private const val STRIDE = 8 * Float.SIZE_BYTES

internal fun CurvedScreenMesh.writeVertices(buffer: ByteBuffer) {
    val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
    repeat(positions.size / 3) { i ->
        floats.put(positions, i * 3, 3)
        floats.put(normals, i * 3, 3)
        floats.put(uv, i * 2, 2)
    }
}

internal fun CurvedScreenMesh.bounds(): BoundingBox {
    val min = positions.copyOf(3)
    val max = positions.copyOf(3)
    for (i in positions.indices step 3) {
        for (axis in 0..2) {
            min[axis] = minOf(min[axis], positions[i + axis])
            max[axis] = maxOf(max[axis], positions[i + axis])
        }
    }
    // PICO takes center and half extent, including the offset along the curved Z axis.
    fun center(i: Int) = (min[i] + max[i]) / 2
    fun extent(i: Int) = (max[i] - min[i]) / 2
    return BoundingBox(Vector3(center(0), center(1), center(2)), Vector3(extent(0), extent(1), extent(2)))
}

internal fun CurvedScreenMesh.resource(): MeshResource = RawMeshDescriptorBuilder().use { builder ->
    val desc = builder.streamLayout(RawMeshStreamLayout(0, 0, STRIDE))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, 0, 0))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, 12, 0))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, 24, 0))
        .vertexCount(positions.size / 3)
        .indexCount(indices.size)
        .indexType(MeshIndexSizeType.UNSIGNED_INT)
        .boundingBox(bounds())
        .addSubMesh(0, indices.size, 0, "screen", PrimitiveType.TRIANGLES)
        .build()
    desc.use {
        RawMesh.create(it).use { raw ->
            check(raw.populateVertexBuffer(0, object : RawMeshBufferWriter {
                override fun write(buffer: ByteBuffer): Boolean {
                    writeVertices(buffer)
                    return true
                }
            }))
            check(raw.populateIndicesBuffer(object : RawMeshBufferWriter {
                override fun write(buffer: ByteBuffer): Boolean {
                    buffer.order(ByteOrder.nativeOrder()).asIntBuffer().put(indices)
                    return true
                }
            }))
            MeshResource.createWithRawMesh(raw, "cinema-screen")
        }
    }
}
