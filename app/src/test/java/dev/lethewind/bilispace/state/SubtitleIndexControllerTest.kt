package dev.lethewind.bilispace.state

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SubtitleIndexControllerTest : PlaybackControllerFixture() {
    private val body = """{"body":[{"from":5,"to":7,"content":"价格"},{"from":9,"to":11,"content":"续航"}]}"""

    @Test fun cuesArePublishedWithTheSubtitles() {
        subtitleBody = body
        start()
        await { ui.subtitleCues != null }
        assertEquals(listOf(5_000L, 9_000L), ui.subtitleCues!!.map { it.fromMs })
        val cues = ui.subtitleCues
        decoder.sample(6_000)
        clock.idle()
        org.junit.Assert.assertSame("Playback ticks keep the same list", cues, ui.subtitleCues)
    }

    @Test fun searchingLoadsCuesWithoutTurningSubtitlesOn() {
        subtitleBody = body
        createController()
        controller.updateSettings { it.copy(subtitlesEnabled = false) }
        controller.openVideo(card)
        awaitStream()
        assertNull(ui.subtitleCues)
        assertEquals(0, subtitleRequests)
        controller.requestSubtitleCues()
        await { ui.subtitleCues != null }
        assertEquals(2, ui.subtitleCues!!.size)
        decoder.sample(6_000)
        clock.idle()
        assertEquals("", ui.subtitleText)
        controller.requestSubtitleCues()
        clock.idle()
        assertEquals(1, subtitleRequests)
    }

    @Test fun aVideoWithoutSubtitlesEndsUpEmptyAndAnotherPartStartsOver() {
        start()
        controller.requestSubtitleCues()
        await { ui.subtitleCues != null }
        assertEquals(emptyList<Any>(), ui.subtitleCues)
        org.junit.Assert.assertFalse(ui.subtitleLoadFailed)
        controller.selectPart(1)
        assertNull("The old list must not carry over", ui.subtitleCues)
        assertEquals(1, ui.currentPartIndex)
    }

    @Test fun subtitleDownloadFailureRemainsRetryableInsteadOfLockingAsEmpty() {
        subtitleBody = body
        subtitleHttpCode = 500
        createController()
        controller.updateSettings { it.copy(subtitlesEnabled = false) }
        controller.openVideo(card)
        awaitStream()

        // First request fails with HTTP 500 -> subtitleLoadFailed=true, subtitleCues stays null (not emptyList).
        controller.requestSubtitleCues()
        await { ui.subtitleLoadFailed }
        assertNull("Failed download must not lock subtitleCues to emptyList", ui.subtitleCues)
        assertEquals(1, subtitleRequests)

        // Network recovers -> retry succeeds and publishes cues.
        subtitleHttpCode = 200
        controller.requestSubtitleCues()
        await { ui.subtitleCues != null }
        org.junit.Assert.assertFalse(ui.subtitleLoadFailed)
        assertEquals(2, subtitleRequests)
        assertEquals(listOf(5_000L, 9_000L), ui.subtitleCues!!.map { it.fromMs })
    }
}
