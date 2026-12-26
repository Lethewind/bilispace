package dev.lethewind.bilispace.state

import android.app.Application
import android.os.Looper
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.VideoNote
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AmbientAudioControllerTest : PlaybackControllerFixture() {
    @Before
    fun clearNotesFile() {
        File(context.filesDir, "video_notes.json").delete()
    }

    @Test
    fun audioOnlyToggleAndRestoreKeepPlaybackContinuousWithoutResettingDecoderOrProgress() {
        start()
        decoder.sample(42_500L)
        val preparesBefore = decoder.prepares
        val seeksBefore = decoder.seeks.size

        assertFalse(ui.audioOnlyMode)
        controller.toggleAudioOnlyMode()
        assertTrue(ui.audioOnlyMode)
        assertEquals("已开启躺平听播", ui.toastMessage)
        assertTrue("Audio playback must remain playing when entering audio-only mode", decoder.play)
        assertFalse("Decoder must never be released on audio-only toggle", decoder.released)
        assertEquals("Entering audio-only must not re-prepare decoder", preparesBefore, decoder.prepares)
        assertEquals("Entering audio-only must not seek or lose progress", seeksBefore, decoder.seeks.size)
        assertEquals(42_500L, decoder.position)

        // Advance playback while listening in audio-only mode.
        decoder.sample(57_800L)
        assertEquals(57_800L, controller.playbackPositionMs.value)

        // Restoring video view must be instantaneous with zero decoder reset or progress loss.
        controller.setAudioOnlyMode(false)
        assertFalse(ui.audioOnlyMode)
        assertEquals("已恢复视频画面", ui.toastMessage)
        assertTrue("Playback must remain active on video restore", decoder.play)
        assertFalse("Decoder must remain alive on video restore", decoder.released)
        assertEquals("Restoring video must not re-prepare decoder", preparesBefore, decoder.prepares)
        assertEquals(57_800L, decoder.position)
    }

    @Test
    fun openVideoAudioOnlyKeepsAmbientModeAcrossManualEpisodeAndRelatedSwitches() {
        createController()
        controller.openVideoAudioOnly(card)
        awaitStream()
        assertTrue(ui.isOpen)
        assertTrue(ui.audioOnlyMode)
        assertTrue(decoder.play)

        // Sleep timer remains active in audio-only mode.
        controller.setSleepTimer(SleepTimerOption.MIN_15)
        assertEquals(SleepTimerOption.MIN_15, ui.sleepTimerOption)
        assertEquals(15 * 60, ui.sleepTimerRemainingSec)

        // P2-2: manually switching to a season episode or related video while open in audio-only mode preserves audio-only.
        controller.openVideo(card.copy(bvid = episodeBvid))
        awaitStream()
        assertTrue("Manual episode switch in audio-only must preserve ambient audio mode", ui.audioOnlyMode)

        controller.openVideo(card.copy(bvid = relatedBvid))
        awaitStream()
        assertTrue("Manual related switch in audio-only must preserve ambient audio mode", ui.audioOnlyMode)

        // Closing resets audioOnlyMode; opening fresh via openVideo starts in standard video mode.
        controller.closePlayer()
        assertFalse(ui.audioOnlyMode)
        controller.openVideo(card.copy(bvid = "BVnext"))
        awaitStream()
        assertFalse(ui.audioOnlyMode)
    }

    @Test
    fun subtitleNotesPersistOffMainThreadAcrossReopenAndSupportMultiPartJumpAndDelete() {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "notes-io-test") }
        val ranOffMain = AtomicBoolean(false)
        try {
            start()
            controller.notesIoDispatcher = executor.asCoroutineDispatcher()
            val trackingFile = File(context.filesDir, "video_notes.json")
            controller.setNotesStoreForTest(
                VideoNotesStore(trackingFile, nowMs = {
                    if (Looper.myLooper() != Looper.getMainLooper()) ranOffMain.set(true)
                    System.currentTimeMillis()
                }),
            )

            decoder.sample(24_000L)
            controller.captureSubtitleNote(remark = "晚间听播重点", subtitleOverride = "这是当前时刻字幕")
            await { ui.videoNotes.size == 1 }
            assertTrue("Notes persistence must run off the main thread", ranOffMain.get())
            val noteP1 = ui.videoNotes.single()
            assertEquals("BVclip", noteP1.bvid)
            assertEquals(23L, noteP1.cid)
            assertEquals(24_000L, noteP1.positionMs)
            assertEquals("这是当前时刻字幕", noteP1.subtitleExcerpt)
            assertEquals("晚间听播重点", noteP1.remark)
            assertEquals(1, ui.notesSaved)

            // Same-part note jump seeks directly without changing part.
            decoder.sample(60_000L)
            controller.jumpToNote(noteP1)
            assertEquals(0, ui.currentPartIndex)
            assertEquals(24_000L, decoder.position)

            // P1-3: Capture a note on P2 (cid=24), return to P1, then jumpToNote(noteP2) switches to P2 and seeks to 35s.
            controller.selectPart(1)
            awaitStream()
            decoder.sample(35_000L)
            controller.captureSubtitleNote(remark = "第二P重点", subtitleOverride = "第二分P内容")
            await { ui.videoNotes.size == 2 }
            val noteP2 = ui.videoNotes.first { it.cid == 24L }

            controller.selectPart(0)
            awaitStream()
            assertEquals(0, ui.currentPartIndex)
            controller.jumpToNote(noteP2)
            await { ui.currentPartIndex == 1 && !ui.loading && ui.streamInfo != null }
            assertEquals(1, ui.currentPartIndex)
            assertEquals(35_000L, decoder.position)
            assertNull("Explicit note jump must not show resume banner", ui.resumedFromMs)
            assertTrue(ui.toastMessage.orEmpty().contains("P2"))

            // Close and reopen video: persisted JSON restores notes automatically on IO thread.
            controller.closePlayer()
            controller.openVideo(card)
            awaitStream()
            await { ui.videoNotes.size == 2 }
            assertEquals(2, ui.videoNotes.size)

            // Delete note and verify persistence.
            controller.deleteVideoNote(noteP1.id)
            await { ui.videoNotes.size == 1 }
            controller.deleteVideoNote(noteP2.id)
            await { ui.videoNotes.isEmpty() }
            controller.closePlayer()
            controller.openVideo(card)
            awaitStream()
            assertTrue(ui.videoNotes.isEmpty())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun noteSaveFailureReportsErrorWithoutClearingDraftAndLimitEvictionNotifiesUser() {
        start()
        // 1. Point store at a non-empty directory so atomic write fails deterministically.
        val blockerDir = File(context.filesDir, "notes_blocker_dir").apply {
            mkdirs()
            File(this, "keep").writeText("x")
        }
        try {
            controller.setNotesStoreForTest(VideoNotesStore(blockerDir))
            val savedBefore = ui.notesSaved
            controller.captureSubtitleNote(remark = "不能丢失的备注", positionMsOverride = 12_000L, subtitleOverride = "片段")
            await { ui.noteSaveError != null }
            assertEquals("Failed save must not increment notesSaved", savedBefore, ui.notesSaved)
            assertTrue(ui.noteSaveError.orEmpty().contains("保存失败"))
            assertTrue(ui.toastMessage.orEmpty().contains("保存失败"))
        } finally {
            blockerDir.deleteRecursively()
        }

        // 2. Seed 500 notes and add the 501st -> evicts oldest and notifies user in toast.
        val capFile = File(context.filesDir, "notes_cap_test.json").apply { delete() }
        try {
            var now = 1_000L
            var seq = 0
            val store = VideoNotesStore(capFile, nowMs = { ++now }, idGenerator = { "cap-${++seq}" })
            repeat(VIDEO_NOTES_LIMIT) { i ->
                assertNotNull(store.add("BVother", 1L, "Other", i * 1_000L, "sub $i", ""))
            }
            assertEquals(VIDEO_NOTES_LIMIT, store.allNotes.size)
            controller.setNotesStoreForTest(store)

            controller.captureSubtitleNote(remark = "第501条", positionMsOverride = 15_000L, subtitleOverride = "最新")
            await { ui.videoNotes.size == 1 }
            assertEquals(VIDEO_NOTES_LIMIT, store.allNotes.size)
            assertNull(ui.noteSaveError)
            assertTrue("Toast must warn about 500-note cap eviction: ${ui.toastMessage}",
                ui.toastMessage.orEmpty().contains("500") && ui.toastMessage.orEmpty().contains("淘汰"))
        } finally {
            capFile.delete()
        }
    }
}
