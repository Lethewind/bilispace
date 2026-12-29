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
        assertNull(surface)
        assertNotNull(material)
        material = null
        events += "unbind"
    }, { old ->
        if (surface === old) {
            assertSame(material, old)
            surface = null
            events += "detach ${old.id}"
        }
    })

    private fun resize(width: Int, height: Int) = slot.update(width, height) {
        assertSame(it, material)
        surface = it
        events += "surface ${it.id}"
    }

    private fun dispose() {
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
        assertEquals(listOf("material 1", "surface 1", "detach 1", "unbind", "material 2", "surface 2",
            "close 1", "detach 2", "unbind", "close 2"), events)
    }

    @Test fun topAndDown4kTo1080ThenFlatDetachesEachDecoderAndComponentBeforeClosingOnce() {
        val stereo = CinemaTextureSlot(4096, { size ->
            allocated += size
            Texture(allocated.size)
        }, { next ->
            assertNull(surface)
            assertNull(material)
            material = next
            events += "install ${next.id}"
        }, {
            assertNull(surface)
            events += "remove ${checkNotNull(material).id}"
            material = null
        }, { old ->
            assertSame(surface, old)
            assertSame(material, old)
            surface = null
            events += "detach ${old.id}"
        })
        fun bind(width: Int, height: Int) = stereo.update(width, height) {
            assertSame(material, it)
            surface = it
            events += "attach ${it.id}"
        }
        bind(3840, 2160)
        bind(0, 0)
        bind(1920, 1080)
        bind(1920, 1080)
        assertTrue(stereo.ready)
        stereo.close()
        surface = Texture(3) // Flat panel now owns the player.
        stereo.close()
        bind(3840, 2160)
        assertEquals(3, surface?.id)
        assertFalse(stereo.ready)
        assertEquals(listOf(TextureSize(3640, 2048), TextureSize(1920, 1080)), allocated)
        assertEquals(listOf(
            "install 1", "attach 1", "detach 1", "remove 1",
            "install 2", "attach 2", "close 1", "detach 2", "remove 2", "close 2",
        ), events)
    }

    @Test fun failedPlayerOrComponentDetachRetainsTheTextureAndRetriesOnlyTheUnfinishedSteps() {
        var playerBusy = true
        var componentBusy = true
        val stereo = CinemaTextureSlot(4096, { Texture(1) }, { material = it }, {
            assertNull(surface)
            if (componentBusy) error("component still attached")
            material = null
            events += "remove"
        }, {
            assertSame(surface, it)
            if (playerBusy) error("player still attached")
            surface = null
            events += "detach"
        })
        stereo.update(3840, 2160) { surface = it }
        assertThrows(IllegalStateException::class.java) { stereo.close() }
        assertTrue(events.isEmpty())
        playerBusy = false
        assertThrows(IllegalStateException::class.java) { stereo.close() }
        assertEquals(listOf("detach"), events)
        componentBusy = false
        stereo.close()
        stereo.close()
        assertEquals(listOf("detach", "remove", "close 1"), events)
    }

    @Test fun rejected4kMaterialRetriesStereoBeforeAnyFrameOrPlayerHandoffAndRemembersLimit() {
        val stereo = CinemaTextureSlot(4096, { size ->
            allocated += size
            Texture(allocated.size)
        }, { candidate ->
            material = candidate
            if (candidate.id == 1) error("native material rejected")
        }, { material = null }, { surface = null })
        repeat(3) {
            stereo.update(3840, 2160) { candidate ->
                assertSame(material, candidate)
                surface = candidate
                events += "surface ${candidate.id}"
            }
            assertTrue(stereo.ready)
        }
        assertEquals(listOf(TextureSize(3640, 2048), TextureSize(1920, 1080)), allocated)
        assertEquals(listOf("close 1", "surface 2"), events)
        stereo.close()
        assertEquals("close 2", events.last())
    }

    @Test fun rejected4kResizeKeepsConfirmed1080SurfaceOrRetriesIfItCannotBeRestored() {
        for (canRestore in listOf(true, false)) {
            val sizes = mutableListOf<TextureSize>()
            val stereo = CinemaTextureSlot(4096, { size ->
                sizes += size
                Texture(sizes.size)
            }, { candidate ->
                material = candidate
                if (candidate.id == 2 || (!canRestore && sizes.size == 2)) error("bind failed")
            }, { material = null }, { surface = null })
            stereo.update(0, 0) { surface = it }
            repeat(3) { stereo.update(3840, 2160) { surface = it } }
            assertTrue(stereo.ready)
            assertSame(surface, material)
            assertEquals(if (canRestore) 2 else 3, sizes.size)
            assertEquals(if (canRestore) 1 else 3, surface?.id)
            assertEquals(TextureSize(1920, 1080), sizes[surface!!.id - 1])
            stereo.close()
        }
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

    @Test fun rejectedReplacementAndFailedReattachKeepOriginalAllocationUntilDisposal() {
        resize(0, 0)
        assertEquals(TextureSize(1920, 1080), allocated.single())
        assertThrows(IllegalStateException::class.java) {
            slot.update(640, 360) { error("surface rejected") }
        }
        assertNull(surface)
        assertEquals(1, material?.id)
        assertFalse(slot.ready)
        assertEquals("close 2", events.last())
        dispose()
        assertEquals(listOf("close 2", "close 1"), events.filter { it.startsWith("close") })
    }

    @Test fun rollbackRestoresBothConsumersAndReturnsBeforeCommittingClosedCandidate() {
        resize(1280, 720)
        val first = checkNotNull(surface)
        slot.update(1920, 1080) { texture ->
            surface = texture
            if (texture !== first) error("candidate rejected after attachment")
            events += "restored output"
        }
        assertTrue(slot.ready)
        assertSame(first, surface)
        assertSame(first, material)
        assertEquals(listOf("detach 2", "unbind", "material 1", "restored output", "close 2"), events.takeLast(5))
        resize(1280, 720)
        assertEquals(2, allocated.size)
        resize(1920, 1080)
        assertEquals(3, surface?.id)
        assertSame(material, surface)
        dispose()
        assertEquals(listOf("close 2", "close 1", "close 3"), events.filter { it.startsWith("close") })
    }

    @Test fun partiallyBoundMaterialIsRolledBackWithoutClosingTheRecoveredTexture() {
        val local = CinemaTextureSlot(2048, { size ->
            allocated += size
            Texture(allocated.size)
        }, { candidate ->
            material = candidate
            if (candidate.id == 2) error("material rejected")
        }, { material = null }, { surface = null })
        local.update(640, 360) { surface = it }
        val original = surface
        var confirmations = 0
        local.update(1280, 720) {
            assertSame(original, it)
            assertSame(original, material)
            surface = it
            confirmations++
        }
        assertEquals(1, confirmations)
        assertTrue(local.ready)
        assertEquals(listOf("close 2"), events)
        local.update(640, 360) { fail("Old size must remain committed") }
        local.close()
        assertEquals(listOf("close 2", "close 1"), events)
    }

    @Test fun failedOldOutputOrInvalidOldTextureRethrowsTheOriginalFailure() {
        for (valid in listOf(false, true)) {
            val closed = mutableListOf<Int>()
            class Target(val id: Int) : AutoCloseable {
                override fun close() { closed.add(id) }
            }
            var count = 0
            val local = CinemaTextureSlot(2048, { Target(++count) }, {}, {}, {}, { valid })
            local.update(1280, 720) {}
            val original = IllegalStateException("new surface")
            var restores = 0
            val failure = assertThrows(IllegalStateException::class.java) {
                local.update(640, 360) {
                    if (it.id == 2) throw original
                    restores++
                    error("old surface")
                }
            }
            assertSame(original, failure)
            assertFalse(local.ready)
            assertEquals(if (valid) 1 else 0, restores)
            assertEquals(listOf(2), closed)
            local.close()
            assertEquals(listOf(2, 1), closed)
        }
    }

    @Test fun rejectedOldMaterialStillAttemptsOutputRecoveryAndRethrowsOriginal() {
        val error = IllegalStateException("candidate refused")
        var attempts = 0
        var restored = false
        val local = CinemaTextureSlot(2048, { Texture(1) }, {
            when (++attempts) {
                2 -> throw error
                3 -> throw IllegalArgumentException("old material refused")
            }
        }, {}, {})
        local.update(1280, 720) {}
        assertSame(error, assertThrows(IllegalStateException::class.java) {
            local.update(640, 360) { restored = true }
        })
        assertTrue(restored)
        assertTrue(error.suppressed.single() is IllegalArgumentException)
        local.close()
    }
}
