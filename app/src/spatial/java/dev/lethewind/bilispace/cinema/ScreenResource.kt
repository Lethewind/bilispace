package dev.lethewind.bilispace.cinema

import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Vector3
import dev.lethewind.bilispace.model.Video3dMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun Video3dMode.dimension() = when (this) {
    Video3dMode.MONO -> VideoDimensionMode.MONO
    Video3dMode.SIDE_BY_SIDE -> VideoDimensionMode.SIDE_BY_SIDE
    Video3dMode.TOP_AND_DOWN -> VideoDimensionMode.TOP_AND_DOWN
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
