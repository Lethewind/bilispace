package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.*
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.tan
import org.junit.Assert.*
import org.junit.Test

class CurvedScreenMeshTest {
    private val mesh = CurvedScreenMesh(16f / 9f, 1f)
    private val segments = mesh.positions.size / 6 - 1
    private val epsilon = 1e-5f

    @Test fun renderTextureCapsBothAxesAndPreservesEvenPixels() {
        assertEquals(TextureSize(4096, 1152), cinemaTextureSize(7680, 2160))
        assertEquals(TextureSize(1820, 2048), cinemaTextureSize(3840, 4320))
        assertEquals(TextureSize(1918, 1078), cinemaTextureSize(1919, 1079))
        assertEquals(TextureSize(2048, 576), cinemaTextureSize(7680, 2160, 2048))
        assertEquals(TextureSize(1920, 1080), cinemaTextureSize(0, 0))
        assertEquals(TextureSize(2, 2), cinemaTextureSize(1, 1))
        assertEquals(TextureSize(2, 2048), cinemaTextureSize(1, Int.MAX_VALUE))
    }

    @Test fun sdkBoundingBoxTightlyContainsEveryVertex() {
        for (scale in listOf(0.75f, 1f, 1.45f)) {
            val screen = CurvedScreenMesh(DEFAULT_ASPECT, scale)
            val box = screen.bounds()
            assertEquals(-2.3f * scale, box.min.x, epsilon)
            assertEquals(-screen.height / 2, box.min.y, epsilon)
            assertEquals(0f, box.min.z, epsilon)
            assertEquals(2.3f * scale, box.max.x, epsilon)
            assertEquals(screen.height / 2, box.max.y, epsilon)
            assertEquals(screen.positions[2], box.max.z, epsilon)
            for (i in screen.positions.indices step 3) {
                assertTrue(screen.positions[i] in box.min.x..box.max.x)
                assertTrue(screen.positions[i + 1] in box.min.y..box.max.y)
                assertTrue(screen.positions[i + 2] in box.min.z..box.max.z)
            }
        }
    }

    @Test fun screenIsCenteredAndScalesWithVideoAspect() {
        assertTrue(segments >= 64)
        assertEquals(0, segments % 2)
        assertEquals((segments + 1) * 6, mesh.positions.size)
        for ((aspect, scale) in listOf(16f / 9f to 1f, 4f / 3f to 0.75f, 2.35f to 1.4f)) {
            val screen = CurvedScreenMesh(aspect, scale)
            val p = screen.positions
            val halfWidth = 2.3f * scale
            assertEquals(2 * halfWidth / aspect, screen.height, epsilon)
            assertEquals(-halfWidth, p[0], epsilon)
            assertEquals(halfWidth, p[segments * 6], epsilon)
            assertEquals(0f, p[segments / 2 * 6], epsilon)
            assertEquals(0f, p[segments / 2 * 6 + 2], epsilon)
            for (i in p.indices step 6) {
                assertEquals(p[i], p[i + 3], epsilon)
                assertEquals(screen.height / 2, p[i + 1], epsilon)
                assertEquals(-screen.height / 2, p[i + 4], epsilon)
                assertEquals(p[i + 2], p[i + 5], epsilon)
            }
        }
    }

    @Test fun columnsFormSymmetric28DegreeArcTowardPositiveZ() {
        val p = mesh.positions
        val edgeDepth = 2.3 * tan(Math.toRadians(7.0))
        assertEquals(edgeDepth.toFloat(), p[2], epsilon)
        assertEquals(p[2], p[segments * 6 + 2], epsilon)
        val radius = (2.3 * 2.3 + edgeDepth * edgeDepth) / (2 * edgeDepth)
        for (column in 0..segments) {
            val x = p[column * 6].toDouble()
            val z = p[column * 6 + 2].toDouble()
            assertEquals(radius, hypot(x, radius - z), 1e-5)
            val degrees = Math.toDegrees(atan2(x, radius - z))
            assertEquals(-14.0 + 28.0 * column / segments, degrees, 1e-5)
        }
    }

    @Test fun uvRunsFromTopLeftToBottomRightUniformlyAlongArc() {
        assertEquals((segments + 1) * 4, mesh.uv.size)
        for (column in 0..segments) {
            val u = column.toFloat() / segments
            val i = column * 4
            assertEquals(u, mesh.uv[i], epsilon)
            assertEquals(0f, mesh.uv[i + 1], epsilon)
            assertEquals(u, mesh.uv[i + 2], epsilon)
            assertEquals(1f, mesh.uv[i + 3], epsilon)
        }
    }

    @Test fun unitNormalsPointTowardCylinderAxis() {
        val p = mesh.positions
        val n = mesh.normals
        assertEquals(p.size, n.size)
        val radius = (p[0] * p[0] + p[2] * p[2]) / (2 * p[2])
        for (i in n.indices step 3) {
            assertEquals(0f, n[i + 1], epsilon)
            assertTrue(n[i + 2] > 0f)
            assertEquals(1f, hypot(n[i], n[i + 2]), epsilon)
            assertEquals(0f, p[i] + radius * n[i], epsilon)
            assertEquals(radius, p[i + 2] + radius * n[i + 2], epsilon)
        }
    }

    @Test fun eachStripHasTwoCounterclockwiseTrianglesViewedFromPositiveZ() {
        val p = mesh.positions
        assertEquals(segments * 6, mesh.indices.size)
        for (column in 0 until segments) {
            val first = column * 2
            val strip = mesh.indices.slice(column * 6 until column * 6 + 6)
            assertEquals((first..first + 3).toSet(), strip.toSet())
            val shared = strip.take(3).intersect(strip.takeLast(3).toSet())
            assertTrue(shared == setOf(first, first + 3) || shared == setOf(first + 1, first + 2))
            for ((a, b, c) in strip.chunked(3)) {
                val abX = p[b * 3] - p[a * 3]
                val abY = p[b * 3 + 1] - p[a * 3 + 1]
                val acX = p[c * 3] - p[a * 3]
                val acY = p[c * 3 + 1] - p[a * 3 + 1]
                assertTrue("Column $column", abX * acY - abY * acX > 0f)
            }
        }
    }
}
