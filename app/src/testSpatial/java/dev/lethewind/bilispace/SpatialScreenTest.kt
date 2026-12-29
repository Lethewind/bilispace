package dev.lethewind.bilispace

import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import dev.lethewind.bilispace.cinema.*
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.player.HeadPoseSink
import org.junit.Assert.*
import org.junit.Test

class SpatialScreenTest {
    private val epsilon = 1e-5f

    @Test fun displayModeRequiresTheSameInstalledComponentOnAStillMountedScreen() {
        val candidate = Any()
        val calls = mutableListOf<String>()
        fun install(initiallyMounted: Boolean, stillMounted: Boolean, installed: Any?) {
            var mounted = initiallyMounted
            installCinemaVideo(
                mounted = { mounted },
                attach = {
                    calls += "attach"
                    mounted = stillMounted
                    candidate
                },
                attached = {
                    calls += "verify"
                    installed
                },
            ) {
                assertSame(candidate, it)
                calls += "display"
            }
        }
        assertThrows(IllegalStateException::class.java) { install(false, true, candidate) }
        assertTrue(calls.isEmpty())
        assertThrows(IllegalStateException::class.java) { install(true, false, candidate) }
        assertEquals(listOf("attach"), calls)
        for (missingOrStale in listOf(null, Any())) {
            calls.clear()
            assertThrows(IllegalStateException::class.java) { install(true, true, missingOrStale) }
            assertEquals(listOf("attach", "verify"), calls)
        }
        calls.clear()
        install(true, true, candidate)
        assertEquals(listOf("attach", "verify", "display"), calls)
    }

    @Test fun recenterProjectsScreenCenterOntoCurrentSightlineIncludingPitchAndYaw() {
        val axis = Vector3(0f, 0f, CINEMA_SCREEN_Z)
        for (q in listOf(Quat(), Quat(.2f, 0f, 0f, kotlin.math.sqrt(.96f)),
            Quat(-.2f, .4f, .3f, kotlin.math.sqrt(.71f)))) {
            val pose = cinemaAnchorPose(2f, 1.65f, -.3f, q.x, q.y, q.z, q.w)!!
            val expected = q.rotateVector(axis)
            val screen = pose.orientation().rotateVector(axis)
            assertEquals(expected.x, screen.x, epsilon)
            assertEquals(expected.y, screen.y, epsilon)
            assertEquals(expected.z, screen.z, epsilon)
        }
    }

    @Test fun cameraPoseKeepsRightHandedAxesAndHeadToWorldRotation() {
        val half = 0.70710677f
        val forward = Vector3(0f, 0f, -1f)
        val right = Vector3(1f, 0f, 0f)
        val up = Vector3(0f, 1f, 0f)
        fun verify(rotation: Quat, axis: Vector3, expected: Vector3) {
            var received = false
            val sink = HeadPoseSink { x, y, z, qx, qy, qz, qw ->
                assertArrayEquals(floatArrayOf(0.2f, 0.3f, -0.4f), floatArrayOf(x, y, z), epsilon)
                val direction = Quat(qx, qy, qz, qw).rotateVector(axis)
                assertEquals(expected.x, direction.x, epsilon)
                assertEquals(expected.y, direction.y, epsilon)
                assertEquals(expected.z, direction.z, epsilon)
                received = true
            }
            sink.pushCameraPose(Vector3(0.2f, 0.3f, -0.4f), rotation)
            assertTrue(received)
        }
        verify(Quat(), forward, forward)
        verify(Quat(0f, -half, 0f, half), forward, right)
        verify(Quat(0f, half, 0f, half), forward, Vector3(-1f, 0f, 0f))
        verify(Quat(half, 0f, 0f, half), forward, up)
        verify(Quat(0f, 0f, half, half), right, up)
    }

    @Test fun recenterRemovesRoomTranslationAndYawButKeepsHeadPitch() {
        val half = 0.70710677f
        val yaw = Quat(0f, half, 0f, half)
        val pitch = Quat(half, 0f, 0f, half)
        val origin = Vector3(2f, 1.5f, -4f)
        val poses = mutableListOf<FloatArray>()
        val sink = HeadPoseSink { x, y, z, qx, qy, qz, qw ->
            poses += floatArrayOf(x, y, z, qx, qy, qz, qw)
        }
        sink.pushCameraPose(origin, yaw, origin, yaw)
        sink.pushCameraPose(Vector3(1.5f, 1.7f, -4f), yaw * pitch, origin, yaw)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 1f), poses[0], epsilon)
        assertArrayEquals(floatArrayOf(0f, .2f, -.5f, half, 0f, 0f, half), poses[1], epsilon)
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

    @Test fun sdkDimensions() {
        assertEquals(VideoDimensionMode.MONO, Video3dMode.MONO.dimension())
        assertEquals(VideoDimensionMode.SIDE_BY_SIDE, Video3dMode.SIDE_BY_SIDE.dimension())
        assertEquals(VideoDimensionMode.TOP_AND_DOWN, Video3dMode.TOP_AND_DOWN.dimension())
    }
}
