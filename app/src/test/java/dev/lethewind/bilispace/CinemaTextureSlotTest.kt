package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.CinemaTextureSlot
import dev.lethewind.bilispace.cinema.TextureSize
import org.junit.Assert.*
import org.junit.Test

class CinemaTextureSlotTest {
    private val events = mutableListOf<String>()
    private val allocated = mutableListOf<TextureSize>()
    private var material: Texture? = null
    private var surface: Texture? = null

    private inner class Texture(val id: Int) : AutoCloseable {
        override fun close() {
            assertNotSame(this, surface)
            assertNotSame(this, material)
            events += "close $id"
        }
    }

    private val slot = CinemaTextureSlot(2048, { size ->
        allocated += size
        Texture(allocated.size)
    }, { next ->
        assertNull(material)
        material = next
        events += "material ${next.id}"
    }, {
        assertNotNull(material)
        material = null
        events += "unbind"
    })

    private fun resize(width: Int, height: Int) = slot.update(width, height) {
        assertSame(it, material)
        surface = it
        events += "surface ${it.id}"
    }

    private fun dispose() {
        surface = null
        slot.close()
        slot.close()
        resize(1280, 720)
    }

    @Test fun sameAspectSwitchRebindsBeforeReleaseAndComparesBoundedSizes() {
        resize(1280, 720)
        resize(3840, 2160)
        resize(7680, 4320)
        resize(0, 0)
        resize(640, 0)
        resize(0, 360)
        assertEquals(listOf(TextureSize(1280, 720), TextureSize(2048, 1152)), allocated)
        dispose()
        assertEquals(listOf("material 1", "surface 1", "unbind", "material 2", "surface 2",
            "close 1", "unbind", "close 2"), events)
    }

    @Test fun eitherAxisMustChangeByMoreThanFifteenPercentFromAllocatedSize() {
        resize(1000, 1000)
        resize(1150, 850)
        resize(850, 1150)
        resize(1152, 1000)
        resize(1152, 848)
        resize(1152, 848)
        assertEquals(listOf(TextureSize(1000, 1000), TextureSize(1152, 1000), TextureSize(1152, 848)), allocated)
        dispose()
    }

    @Test fun rejectedReplacementClosesCandidateAndLeavesOldSurfaceAliveUntilDisposal() {
        resize(0, 0)
        assertEquals(TextureSize(1920, 1080), allocated.single())
        assertThrows(IllegalStateException::class.java) {
            slot.update(640, 360) { error("surface rejected") }
        }
        assertEquals(1, surface?.id)
        assertNull(material)
        assertEquals("close 2", events.last())
        dispose()
        assertEquals(listOf("close 2", "close 1"), events.filter { it.startsWith("close") })
    }
}
