package dev.lethewind.bilispace.state

import android.app.Application
import dev.lethewind.bilispace.model.PlaybackLoopMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalHistoryControllerTest : PlaybackControllerFixture() {
    private val history get() = controller.state.value.localHistory

    @Test fun anonymousCheckpointsSurviveRecreationAndClearingDoesNotEraseResume() {
        PlaybackResumeStore(context).save(card.bvid, 23, 13_579, 90_000)
        start()
        assertEquals(13_579L, history.single().positionMs)
        assertEquals(90, history.single().durationSec)
        val opened = history
        decoder.sample(24_680)
        clock.idleFor(Duration.ofSeconds(5))
        assertSame(opened, history)
        assertEquals(13_579L, LocalHistoryStore(context).entries.single().positionMs)
        assertEquals(24_680L, PlaybackResumeStore(context).get(card.bvid, 23)?.positionMs)
        // A fast mock can complete inline and replace this video's history with part 2.
        // Observe the part 1 checkpoint before allowing the next stream to load.
        val nextStream = CountDownLatch(1)
        reply = {
            if (it.url.pathSegments.last() == "playurl") nextStream.await(8, TimeUnit.SECONDS)
            null
        }
        try {
            controller.selectPart(1)
            val checkpoint = LocalHistoryStore(context).entries.single()
            assertEquals(23L, checkpoint.cid)
            assertEquals(24_680L, checkpoint.positionMs)
        } finally {
            nextStream.countDown()
        }
        awaitStream()
        assertEquals(24L, history.single().cid)
        decoder.sample(30_123)
        controller.closePlayer()
        createController()
        assertEquals(30_123L, history.single().positionMs)
        controller.openVideo(history.single().toVideoCard())
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertEquals(30_123L, decoder.position)
        controller.clearLocalHistory()
        controller.closePlayer()
        assertTrue(LocalHistoryStore(context).entries.isEmpty())
        assertEquals(30_123L, PlaybackResumeStore(context).get(card.bvid, 24)?.positionMs)
        assertEquals(24_680L, PlaybackResumeStore(context).get(card.bvid, 23)?.positionMs)
    }

    @Test fun pauseRestartEndAndClosePersistEvenWithinOneInterval() {
        start()
        controller.setPlaybackLoopMode(PlaybackLoopMode.PAUSE_AFTER)
        fun savedPosition() = LocalHistoryStore(context).entries.single().positionMs
        assertEquals(0L, savedPosition())
        decoder.sample(5_000)
        clock.idleFor(Duration.ofSeconds(5))
        assertEquals(0L, savedPosition())
        controller.togglePlayPause()
        decoder.sample(5_600)
        assertEquals(5_600L, savedPosition())
        controller.restartFromBeginning()
        assertEquals(0L, savedPosition())
        controller.togglePlayPause()
        decoder.duration = 12_000
        decoder.sample(12_000)
        decoder.end()
        assertEquals(12_000L, savedPosition())
        controller.restartFromBeginning()
        decoder.sample(1_000)
        controller.closePlayer()
        assertEquals(1_000L, savedPosition())
    }

    @Test fun stallRecoverySeekAndErrorCardRetryUpdateWindowWithoutRestartingPart() {
        start()
        decoder.bufferAhead = 5_000
        decoder.sample(24_680)
        clock.idleFor(Duration.ofSeconds(25))
        assertNotNull(ui.error)
        decoder.sample(24_681)
        assertNull(ui.error)
        clock.idleFor(Duration.ofSeconds(7))
        assertNotNull(ui.error)
        controller.seekTo(25_000)
        assertNull(ui.error)
        clock.idleFor(Duration.ofSeconds(8))
        assertNotNull(ui.error)
        val stream = ui.streamInfo
        val prepares = decoder.prepares
        val saved = history.single()
        assertTrue(saved.positionMs > 0)
        decoder.position = 25_123
        controller.selectPart(ui.currentPartIndex)
        assertNull(ui.error)
        assertSame(stream, ui.streamInfo)
        assertEquals(prepares + 1, decoder.prepares)
        assertEquals(25_123L, decoder.position)
        assertEquals(saved, LocalHistoryStore(context).entries.single())
    }

    @Test fun retryWithoutSourcesReloadsAtExactPositionEvenBelowResumeThreshold() {
        start()
        decoder.sample(3_456)
        controller.media!!.stop()
        val prepares = decoder.prepares
        controller.retryPlayback()
        awaitStream()
        assertEquals(prepares + 1, decoder.prepares)
        assertEquals(3_456L, decoder.position)
        assertEquals(3_456L, history.single().positionMs)
    }

    @Test fun reopeningWithoutResumeMetadataKeepsHistoryUntilExplicitRestart() {
        LocalHistoryStore(context).record(card.copy(cid = 23), 23_456)
        assertNull(PlaybackResumeStore(context).get(card.bvid, 23))
        start()
        assertEquals(0L, decoder.position)
        assertEquals(23_456L, history.single().positionMs)
        assertEquals(90, history.single().durationSec)
        controller.restartFromBeginning()
        assertEquals(0L, LocalHistoryStore(context).entries.single().positionMs)
    }

    @Test fun zeroPauseAndExitPreserveHistoryAndUndoRepublishesTheDeletedEntry() {
        PlaybackResumeStore(context).save(card.bvid, 23, 13_579, 90_000)
        start()
        val entry = history.single()
        assertEquals(13_579L, entry.positionMs)
        decoder.duration = 0
        decoder.play = false
        decoder.sample(0)
        controller.closePlayer()
        assertEquals(entry, LocalHistoryStore(context).entries.single())
        controller.deleteLocalHistory(entry.bvid)
        assertTrue(history.isEmpty())
        controller.restoreLocalHistory(entry)
        assertEquals(entry, history.single())
        assertEquals(history, LocalHistoryStore(context).entries)
    }

    @Test fun deletingActiveEntryIsLocalAndLaterSavesDoNotResurrectIt() {
        start()
        assertTrue(controller.state.value.historyItems.isEmpty())
        controller.deleteLocalHistory(card.bvid)
        decoder.sample(42_000)
        clock.idleFor(Duration.ofSeconds(6))
        controller.closePlayer()
        assertTrue(history.isEmpty())
        assertTrue(LocalHistoryStore(context).entries.isEmpty())
        assertEquals(42_000L, PlaybackResumeStore(context).get(card.bvid, 23)?.positionMs)
    }

    @Test fun signedInHistoryDoesNotLeakIntoAnonymousList() {
        createController(signedIn = true)
        await { controller.state.value.user != null }
        controller.openVideo(card)
        awaitStream()
        decoder.sample(30_000)
        controller.closePlayer()
        assertTrue(history.isEmpty())
    }
}
