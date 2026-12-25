package dev.lethewind.bilispace

import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.Playback
import dev.lethewind.bilispace.state.PlaybackUpdates
import dev.lethewind.bilispace.state.PlaybackVisibility
import dev.lethewind.bilispace.state.trimImageCache
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class PlaybackUpdatesTest {
    private val state = MutableStateFlow(MainBrowseUiState())
    private val updates = PlaybackUpdates(state)
    private val playing = Playback(playing = true, durationMs = 60_000, canSeek = true,
        formatStats = PlaybackStats(streamType = "DASH", videoCodec = "AV1"))

    @Test fun samplesBothClocksOncePerSecondAndKeepsExactPosition() {
        updates.publish(playing)
        var changes = 0
        for (ms in 60L..6_000L step 60L) {
            val before = state.value
            updates.publish(playing.copy(positionMs = ms, bufferedMs = ms + 5000))
            assertEquals(ms, updates.positionMs.value)
            if (before !== state.value) changes++
        }
        assertEquals(6, changes)
        assertEquals(6000L, state.value.player.positionMs)
        assertEquals(11000L, state.value.player.bufferedMs)
        assertEquals(playing.formatStats.copy(bufferAheadSec = 5), state.value.player.playbackStats)
        updates.reset()
        assertEquals(0L, updates.positionMs.value)
    }

    @Test fun diagnosticsOnlyResampleAtSecondOrFormatChangesEvenWithSubtitleAndPauseUpdates() {
        updates.timeline.cues = listOf(SubtitleCue(100, 220, "字幕"))
        updates.publish(playing.copy(bufferedMs = 3950))
        val initial = state.value.player.playbackStats
        assertEquals(3, initial.bufferAheadSec)
        updates.publish(playing.copy(positionMs = 120, bufferedMs = 8000))
        updates.publish(playing.copy(positionMs = 240, bufferedMs = 9000, playing = false))
        assertSame(initial, state.value.player.playbackStats)
        val changed = playing.copy(positionMs = 240, bufferedMs = 9000, playing = false,
            formatStats = PlaybackStats(streamType = "MP4", videoCodec = "H.264"))
        updates.publish(changed)
        assertEquals(changed.formatStats.copy(bufferAheadSec = 8), state.value.player.playbackStats)
        val snapshot = state.value
        updates.publish(changed.copy(bufferedMs = 15000))
        assertSame(snapshot, state.value)
        updates.publish(changed.copy(positionMs = 1000, bufferedMs = 500))
        assertEquals(0, state.value.player.playbackStats.bufferAheadSec)
    }

    @Test fun seekPauseResumeSubtitleAndSegmentEdgesPublishWithinTheSameSecond() {
        updates.timeline.cues = listOf(SubtitleCue(400, 500, "字幕"))
        updates.timeline.segments = listOf(SponsorSegment(650, 750))
        updates.publish(playing)
        updates.publish(playing.copy(positionMs = 110), force = true)
        assertEquals(110L, state.value.player.positionMs)
        updates.publish(playing.copy(positionMs = 160, playing = false))
        assertFalse(state.value.player.isPlaying)
        assertEquals(160L, state.value.player.positionMs)
        updates.publish(playing.copy(positionMs = 200))
        assertTrue(state.value.player.isPlaying)
        assertEquals(200L, state.value.player.positionMs)
        updates.publish(playing.copy(positionMs = 400))
        assertEquals("字幕", state.value.player.subtitleText)
        updates.publish(playing.copy(positionMs = 500))
        assertEquals("", state.value.player.subtitleText)
        updates.publish(playing.copy(positionMs = 650))
        assertTrue(state.value.player.sponsorSegmentActive)
        updates.publish(playing.copy(positionMs = 750))
        assertFalse(state.value.player.sponsorSegmentActive)
    }

    @Test fun clearingMediaErrorWithinOneSecondPreservesAnIndependentLoadFailure() {
        updates.publish(playing.copy(error = "stalled"))
        updates.publish(playing.copy(positionMs = 1))
        assertNull(state.value.player.error)
        updates.publish(playing.copy(error = "stalled"))
        state.value = state.value.copy(player = state.value.player.copy(error = "load failed"))
        updates.publish(playing.copy(positionMs = 2_000))
        assertEquals("load failed", state.value.player.error)
    }

    @Test fun trimClearsAtRunningLowAndAboveIncludingUiHidden() {
        var clears = 0
        trimImageCache(5) { clears++ }
        assertEquals(0, clears)
        for (level in listOf(10, 15, 20, 40, 80)) trimImageCache(level) { clears++ }
        assertEquals(5, clears)
    }

    @Test fun resumesOnlyAutomaticPausesIncludingLateStarts() {
        val visibility = PlaybackVisibility()
        assertFalse(visibility.shouldPause(true))
        visibility.stop()
        assertFalse(visibility.shouldPause(false))
        assertFalse(visibility.start())
        visibility.stop()
        assertFalse(visibility.shouldPause(false))
        assertTrue(visibility.shouldPause(true))
        visibility.stop()
        assertFalse(visibility.shouldPause(true))
        assertTrue(visibility.start())
        assertFalse(visibility.start())
        visibility.stop()
        assertTrue(visibility.shouldPause(true))
        visibility.reset()
        assertFalse(visibility.start())
    }
}
