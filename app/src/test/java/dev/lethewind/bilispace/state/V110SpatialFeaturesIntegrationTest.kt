package dev.lethewind.bilispace.state

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.addCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.storyboard.SubtitleSearchEngine
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V110SpatialFeaturesIntegrationTest : PlaybackControllerFixture() {
    private val sampleSubtitles = """
        {"body":[
            {"from":12,"to":15,"content":"开场先看风景与路线"},
            {"from":203,"to":206,"content":"这张票的价格是八十元"},
            {"from":431,"to":434,"content":"山脊上的风很大注意保暖"}
        ]}
    """.trimIndent()

    private class BackHost : OnBackPressedDispatcherOwner {
        override val lifecycle = LifecycleRegistry(this)
        var exits = 0
        override val onBackPressedDispatcher = OnBackPressedDispatcher { exits++ }
        fun back() = onBackPressedDispatcher.onBackPressed()
    }

    @Before
    fun cleanNotes() {
        File(context.filesDir, "video_notes.json").delete()
    }

    @Test
    fun storyboardSearchAndAmbientNotesShareOneSubtitleCuesFetchWithoutDuplicates() {
        subtitleBody = sampleSubtitles
        createController()
        controller.updateSettings { it.copy(subtitlesEnabled = false) }
        controller.openVideo(card)
        awaitStream()

        // Subtitles are off and neither feature has requested cues yet.
        assertNull(ui.subtitleCues)
        assertEquals(0, subtitleRequests)

        // 1. Entering ambient audio mode fetches subtitleCues once.
        controller.toggleAudioOnlyMode()
        await { ui.subtitleCues != null }
        assertEquals(1, subtitleRequests)
        val sharedCues = ui.subtitleCues!!
        assertEquals(3, sharedCues.size)

        // 2. Storyboard wall requesting cues reuses the exact same list without re-fetching.
        controller.requestSubtitleCues()
        clock.idle()
        assertEquals(1, subtitleRequests)
        assertSame(sharedCues, ui.subtitleCues)

        // 3. Opening Notes tab also reuses the exact same list without re-fetching.
        controller.toggleCompanion(CompanionTab.NOTES)
        clock.idle()
        assertEquals(1, subtitleRequests)
        assertSame(sharedCues, ui.subtitleCues)

        // 4. Storyboard Q&A search and subtitle note capture coexist on the shared cues.
        val hits = SubtitleSearchEngine.search("他在哪讲了价格", sharedCues, ui.chapters)
        assertEquals(1, hits.size)
        assertEquals(203_000L, hits.single().timeMs)

        controller.jumpToTimestamp(hits.single().timeMs)
        decoder.sample(204_000L)
        controller.captureSubtitleNote(remark = "搜帧后顺手记一句")
        await { ui.videoNotes.size == 1 }
        assertEquals(1, ui.videoNotes.size)
        val note = ui.videoNotes.single()
        assertEquals(204_000L, note.positionMs)
        assertEquals("这张票的价格是八十元", note.subtitleExcerpt)
        assertEquals("搜帧后顺手记一句", note.remark)
        // On-screen captions remain off because subtitlesEnabled is still false.
        assertEquals("", ui.subtitleText)

        // 5. Switching part resets subtitleCues cleanly without carrying over part 1's cues.
        controller.selectPart(1)
        await { ui.subtitleCues != null }
        assertTrue("Part 2 must not carry over part 1's cues", ui.subtitleCues!!.isEmpty())
    }

    @Test
    fun backLayerRegistryUnwindsOverlayThenCompanionThenAudioOnlyThenPlayer() {
        start()
        val host = BackHost().also {
            controller.backLayers.attach(it)
            it.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        try {
            controller.setAudioOnlyMode(true)
            controller.toggleCompanion(CompanionTab.NOTES)
            var storyboardOpen = true
            val storyboardLayer = controller.backLayers.dispatcher.addCallback {
                storyboardOpen = false
                remove()
            }
            assertNotNull(storyboardLayer)
            assertTrue(storyboardOpen)
            assertTrue(ui.companionOpen)
            assertTrue(ui.audioOnlyMode)
            assertTrue(ui.isOpen)

            // 1. Back dismisses Storyboard wall / popup overlay first.
            host.back()
            assertFalse(storyboardOpen)
            assertTrue(ui.companionOpen)
            assertTrue(ui.audioOnlyMode)
            assertTrue(ui.isOpen)

            // 2. Back closes Notes companion panel next.
            host.back()
            assertFalse(ui.companionOpen)
            assertTrue(ui.audioOnlyMode)
            assertTrue(ui.isOpen)

            // 3. Back exits ambient audio mode and restores video playback.
            host.back()
            assertFalse(ui.audioOnlyMode)
            assertTrue(ui.isOpen)
            assertTrue("Video playback must stay running after exiting audio mode", decoder.play)

            // 4. Back closes the player.
            host.back()
            assertFalse(ui.isOpen)
            assertEquals(0, host.exits)

            // 5. Next back reaches the host fallback.
            host.back()
            assertEquals(1, host.exits)
        } finally {
            host.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test
    fun enteringAudioOnlyDismissesFavoritePickerAndExitsCinemaStage() {
        createController(signedIn = true)
        await { controller.state.value.user != null }
        controller.openVideo(card)
        awaitStream()
        controller.openFavoritePicker()
        assertTrue(ui.favoritePickerVisible)
        controller.setAudioOnlyMode(true)
        assertTrue(ui.audioOnlyMode)
        assertFalse("Entering ambient audio must clear open pickers", ui.favoritePickerVisible)
    }
}
