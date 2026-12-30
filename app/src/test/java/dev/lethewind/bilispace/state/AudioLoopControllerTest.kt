@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.state

import android.app.Application
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlaybackException
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.SpatialAudioSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioLoopControllerTest : PlaybackControllerFixture() {
    private fun mark(ms: Long) {
        decoder.sample(ms)
        controller.setAbLoopPoint()
    }

    private fun assertLoop(a: Long? = null, b: Long? = null) {
        assertEquals(a, ui.abLoopStartMs)
        assertEquals(b, ui.abLoopEndMs)
    }

    @Test fun spatialSoundSwitchKeepsTheCurrentDecoderAndDanmakuMode() {
        val previous = SpatialAudioSettings.current
        try {
            // A new controller must honour a missing or disabled preference in the same process.
            SpatialAudioSettings.current = previous.copy(enabled = true)
            start()
            assertFalse(SpatialAudioSettings.current.enabled)
            val original = decoder
            val prepares = original.prepares
            controller.updateSettings {
                it.copy(danmakuSettings = it.danmakuSettings.withSpatialMode(SpatialDanmakuMode.CONCENTRIC))
            }
            for (enabled in listOf(true, false)) {
                controller.updateSettings { it.copy(spatialAudio = enabled) }
                clock.idle()
                val saved = BiliSettingsStore(context).load()
                assertEquals(enabled, saved.spatialAudio)
                assertEquals(enabled, SpatialAudioSettings.current.enabled)
                assertEquals(SpatialDanmakuMode.CONCENTRIC, saved.danmakuSettings.spatialMode)
                assertSame(original, decoder)
                assertEquals(prepares, original.prepares)
                assertFalse(original.released)
            }
        } finally {
            SpatialAudioSettings.current = previous
        }
    }

    @Test fun legacySettingsDefaultOffAndUpdatesAndResetReselectTheCurrentStream() {
        var saved = """{"preferHevc":false}"""
        fun store() = BiliSettingsStore({ saved }, { saved = it })
        assertFalse(store().load().preferHiResAudio)
        store().save(store().load().copy(preferHiResAudio = true))
        assertTrue(store().load().preferHiResAudio)
        assertFalse(store().load().preferHevc)

        start()
        assertEquals("AAC", ui.playbackStats.audioCodec)
        decoder.sample(1234)
        controller.updateSettings { it.copy(preferHiResAudio = true) }
        awaitStream()
        assertTrue(BiliSettingsStore(context).load().preferHiResAudio)
        assertEquals("Hi-Res FLAC", ui.playbackStats.audioCodec)
        controller.resetSettingsToDefault()
        awaitStream()
        assertFalse(controller.state.value.settings.preferHiResAudio)
        assertFalse(BiliSettingsStore(context).load().preferHiResAudio)
        assertEquals("AAC", ui.playbackStats.audioCodec)
        assertEquals(1234L, decoder.position)
    }

    @Test fun decoderErrorSkipsOtherFlacCdnsAndResumesAacAtSamePosition() {
        start()
        controller.updateSettings { it.copy(preferHiResAudio = true) }
        awaitStream()
        decoder.sample(3210)
        val before = decoder.prepares
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build()
        decoder.listener.onPlayerError(ExoPlaybackException.createForRenderer(
            IllegalStateException(), "Audio", 1, format, C.FORMAT_UNSUPPORTED_TYPE, false,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        clock.idle()
        assertEquals(before + 1, decoder.prepares)
        assertEquals("AAC", ui.playbackStats.audioCodec)
        assertEquals(3210L, decoder.position)
        assertTrue(decoder.play)
        assertNull(ui.error)
    }

    @Test fun selectedFlacStaysActiveAndStaleFallbackDoesNotAffectTheNextSource() {
        start()
        controller.updateSettings { it.copy(preferHiResAudio = true) }
        awaitStream()
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build()
        decoder.tracks = Tracks(listOf(Tracks.Group(TrackGroup(format), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        decoder.listener.onPlaybackStateChanged(Player.STATE_READY)
        clock.idle()
        assertEquals("Hi-Res FLAC", ui.playbackStats.audioCodec)
        decoder.tracks = Tracks.EMPTY
        decoder.listener.onTracksChanged(decoder.tracks)
        controller.resetSettingsToDefault()
        val resets = decoder.prepares
        clock.idle()
        assertEquals(resets, decoder.prepares)
        assertEquals("AAC", ui.playbackStats.audioCodec)
    }

    @Test fun readyWithoutSelectedAudioFallsBackOnceEvenWhenPausedAndMuted() {
        start()
        controller.toggleMute()
        controller.updateSettings { it.copy(preferHiResAudio = true) }
        awaitStream()
        decoder.play = false
        val before = decoder.prepares
        repeat(2) { decoder.listener.onPlaybackStateChanged(Player.STATE_READY) }
        clock.idle()
        assertEquals(before + 1, decoder.prepares)
        assertEquals("AAC", ui.playbackStats.audioCodec)
        assertFalse(decoder.play)
        assertEquals(0f, decoder.volume)
        assertNull(ui.error)
    }

    @Test fun volumePreviewRollbackMuteAndWarmHandoffAreLocalToThePlayer() {
        start(warm = true)
        controller.setPlayerVolume(.4f)
        controller.setPlayerVolume(.2f, preview = true)
        assertEquals(.2f, decoder.volume)
        assertEquals(.4f, ui.playerVolume)
        controller.setPlayerVolume(ui.playerVolume, preview = true)
        controller.setPlayerVolume(Float.NaN)
        assertEquals(.4f, decoder.volume)
        controller.toggleMute()
        decoder.play = false
        controller.selectQuality(80)
        awaitStream()
        assertEquals(0f, decoder.volume)
        controller.toggleMute()
        assertEquals(.4f, decoder.volume)
        controller.setPlayerVolume(.1f, preview = true)
        controller.selectPart(1)
        awaitStream()
        assertEquals("Changing parts cancels the unfinished gesture", .4f, decoder.volume)
        controller.setPlayerVolume(2f)
        assertEquals(1f, decoder.volume)
    }

    @Test fun mutedWarmHandoffKeepsLoopAndUnmuteRestoresVolume() {
        start(warm = true)
        controller.toggleMute()
        assertTrue(ui.isMuted)
        assertEquals("已静音", ui.toastMessage)
        assertEquals(0f, decoder.volume)
        mark(6000)
        mark(3000)
        val old = decoder
        old.play = false
        controller.selectQuality(80)
        awaitStream()
        assertTrue(old.released)
        assertNotSame(old, decoder)
        assertEquals(0f, decoder.volume)
        assertLoop(3000, 6000)
        controller.toggleMute()
        assertFalse(ui.isMuted)
        assertEquals("已取消静音", ui.toastMessage)
        assertEquals(1f, decoder.volume)
    }

    @Test fun partAndVideoChangesKeepMuteButClearLoopAndCloseResetsBoth() {
        start()
        controller.toggleMute()
        mark(5000)
        mark(2000)
        controller.selectPart(1)
        assertLoop()
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertTrue(ui.isMuted)
        assertEquals(0f, decoder.volume)
        mark(5000)
        mark(2000)
        controller.openVideo(card.copy(bvid = "BVnext"))
        assertLoop()
        awaitStream()
        assertTrue(ui.isMuted)
        assertEquals(0f, decoder.volume)
        mark(5000)
        mark(2000)
        controller.closePlayer()
        assertLoop()
        assertFalse(ui.isMuted)
        assertTrue(decoder.released)
        controller.toggleMute()
        controller.setAbLoopPoint()
        assertLoop()
        controller.openVideo(card)
        awaitStream()
        assertFalse(ui.isMuted)
        assertEquals(1f, decoder.volume)
    }

    @Test fun onlySeekableVideosLongerThanOneSecondAllowMarkingAndPositionIsClamped() {
        start()
        decoder.seekable = false
        mark(1200)
        assertLoop()
        decoder.seekable = true
        decoder.duration = 1000
        mark(500)
        assertLoop()
        decoder.duration = 1001
        mark(2000)
        assertLoop(1001)
        controller.clearAbLoop()
        assertLoop()
    }

    @Test fun liveClockMarksRejectShortIntervalsAndSeekImmediatelyAtExactlyOneSecond() {
        start()
        decoder.sample(62_000)
        mark(62_375)
        assertEquals("已设 A 点 01:02，再次点击设 B 点", ui.toastMessage)
        assertLoop(62_375)
        mark(63_374)
        assertLoop(62_375)
        assertEquals("A-B 区间需至少 1 秒", ui.toastMessage)
        mark(63_375)
        assertLoop(62_375, 63_375)
        assertEquals("已开启 A-B 复读", ui.toastMessage)
        assertEquals(listOf(62_375L), decoder.seeks)
        controller.setAbLoopPoint()
        assertLoop()
        assertEquals("已关闭 A-B 复读", ui.toastMessage)
    }

    @Test fun reversedMarksUseSixtyMsClockWithoutRecompositionAndDebounceForThreeHundredMs() {
        start()
        mark(4000)
        mark(2100)
        assertLoop(2100, 4000)
        assertTrue(decoder.seeks.isEmpty())
        val snapshot = ui
        decoder.sample(2120)
        assertSame(snapshot, ui)
        decoder.position = 2160
        clock.idleFor(Duration.ofMillis(60))
        assertEquals(2160L, controller.playbackPositionMs.value)
        assertEquals(snapshot.positionMs, ui.positionMs)
        decoder.play = false
        decoder.sample(4000)
        assertTrue(decoder.seeks.isEmpty())
        decoder.play = true
        clock.idleFor(Duration.ofMillis(60))
        assertEquals(listOf(2100L), decoder.seeks)
        clock.idleFor(Duration.ofMillis(299))
        decoder.sample(4010)
        assertEquals(1, decoder.seeks.size)
        clock.idleFor(Duration.ofMillis(1))
        decoder.sample(4020)
        assertEquals(listOf(2100L, 2100L), decoder.seeks)
        controller.clearAbLoop()
        clock.idleFor(Duration.ofMillis(300))
        decoder.sample(4500)
        assertEquals(2, decoder.seeks.size)
    }

    @Test fun endedReplaysFromAInsteadOfPausingOrAdvancingUntilCleared() {
        start()
        mark(90_000)
        mark(3000)
        controller.setPlaybackLoopMode(PlaybackLoopMode.PAUSE_AFTER)
        decoder.end()
        assertEquals(listOf(3000L), decoder.seeks)
        assertTrue(decoder.play)
        controller.setPlaybackLoopMode(PlaybackLoopMode.AUTO_NEXT)
        decoder.end()
        assertEquals(listOf(3000L, 3000L), decoder.seeks)
        assertTrue(decoder.play)
        assertEquals(0, ui.currentPartIndex)
        assertNull(ui.upNextVideo)
        controller.clearAbLoop()
        controller.toggleMute()
        decoder.end()
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertTrue(ui.isMuted)
        assertEquals(0f, decoder.volume)
    }
}
