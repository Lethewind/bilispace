package dev.lethewind.bilispace.state

import android.app.Application
import dev.lethewind.bilispace.model.*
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
class IntroOutroControllerTest : PlaybackControllerFixture() {
    private fun startWithSkips(video: VideoCard = card, intro: Int = 0) {
        createController()
        controller.updateSettings { it.copy(skipIntroSec = intro, skipOutroSec = 15) }
        controller.openVideo(video)
        awaitStream()
    }

    @Test fun settingsClampOnReadAndWriteAndResetPersistsBothDefaults() {
        var saved = "{}"
        val store = BiliSettingsStore({ saved }, { saved = it })
        assertEquals(0, store.load().skipIntroSec)
        assertEquals(0, store.load().skipOutroSec)
        saved = """{"skipIntroSec":-1,"skipOutroSec":301}"""
        assertEquals(0, store.load().skipIntroSec)
        assertEquals(300, store.load().skipOutroSec)
        val clamped = store.save(AppSettings(skipIntroSec = Int.MAX_VALUE, skipOutroSec = -20))
        assertEquals(300, clamped.skipIntroSec)
        assertEquals(0, clamped.skipOutroSec)
        assertEquals(clamped, store.load())

        createController()
        controller.updateSettings { it.copy(skipIntroSec = 25, skipOutroSec = 300) }
        assertEquals(25, BiliSettingsStore(context).load().skipIntroSec)
        assertEquals(300, BiliSettingsStore(context).load().skipOutroSec)
        controller.resetSettingsToDefault()
        for (settings in listOf(controller.state.value.settings, BiliSettingsStore(context).load())) {
            assertEquals(0, settings.skipIntroSec)
            assertEquals(0, settings.skipOutroSec)
        }
    }

    @Test fun decoderKeepsEntirePartWhenCombinedSkipsLeaveTooLittleBody() {
        startWithSkips(intro = 60)
        assertEquals(90_000L, decoder.duration)
        assertEquals(0L, decoder.position)
        assertNull(ui.skippedIntroSec)
        decoder.sample(75_000)
        assertTrue(decoder.play)
        assertEquals(0, ui.currentPartIndex)
        assertNull(ui.upNextVideo)
    }

    @Test fun decoderIntroSeekDoesNotSuppressAutoNextAndPartAndVideoChangesClearBanner() {
        fun verifySourceHandoff(change: () -> Unit) {
            // Observe the new cinema gesture session before a fast fixture response publishes its own banner.
            val previousSession = ui.gestureSession
            val allowStream = CountDownLatch(1)
            reply = { request ->
                if (request.url.pathSegments.last() == "playurl") allowStream.await(5, TimeUnit.SECONDS)
                null
            }
            try {
                change()
                assertTrue(ui.gestureSession > previousSession)
                assertTrue(ui.loading)
                assertNull(ui.streamInfo)
                assertNull(ui.skippedIntroSec)
            } finally {
                allowStream.countDown()
            }
            awaitStream()
        }

        startWithSkips(intro = 12)
        assertEquals(12_000L, decoder.position)
        assertEquals(12, ui.skippedIntroSec)
        assertNull(ui.resumedFromMs)
        decoder.sample(74_999)
        assertEquals(0, ui.currentPartIndex)
        verifySourceHandoff {
            decoder.sample(75_000)
            assertEquals(1, ui.currentPartIndex)
        }
        assertEquals(12_000L, decoder.position)
        assertEquals(12, ui.skippedIntroSec)
        verifySourceHandoff { controller.openVideo(card.copy(bvid = "BVnext")) }
        assertEquals(12, ui.skippedIntroSec)
        controller.restartFromBeginning()
        assertEquals(0L, decoder.position)
        assertNull(ui.skippedIntroSec)
        decoder.sample(1_000)
        assertEquals(1_000L, decoder.position)
        controller.closePlayer()
        assertNull(ui.skippedIntroSec)
    }

    @Test fun retryWithoutSourcesResumesAtPlayheadWithoutRepeatingIntroBanner() {
        // Supply a known duration but stay below the resume threshold so startPosition skips the intro.
        PlaybackResumeStore(context).save(card.bvid, 23, 3_000, 90_000)
        startWithSkips(intro = 12)
        assertEquals(12_000L, decoder.position)
        assertEquals(12, ui.skippedIntroSec)
        assertNull(ui.resumedFromMs)

        decoder.sample(24_680)
        clock.idleFor(Duration.ofSeconds(6))
        assertNull(ui.skippedIntroSec)
        controller.media!!.stop()
        controller.retryPlayback()
        awaitStream()

        assertNull(ui.skippedIntroSec)
        assertEquals(24_680L, ui.resumedFromMs)
        assertEquals(24_680L, decoder.position)
        assertEquals(24_680L, controller.state.value.localHistory.single().positionMs)
        assertEquals(24_680L, PlaybackResumeStore(context).get(card.bvid, 23)?.positionMs)
    }

    @Test fun savedPositionTakesPrecedenceOverIntroAndShowsResumeBanner() {
        PlaybackResumeStore(context).save(card.bvid, 23, 24_680, 90_000)
        startWithSkips(intro = 12)
        assertEquals(24_680L, decoder.position)
        assertEquals(24_680L, ui.resumedFromMs)
        assertNull(ui.skippedIntroSec)
    }

    @Test fun skippedOutroPausesDuringFiveSecondCountdownThenOpensRecommendation() {
        startWithSkips(card.copy(cid = 24))
        await { ui.relatedVideos.isNotEmpty() }
        decoder.sample(75_000)
        assertEquals("已跳过片尾", ui.toastMessage)
        assertFalse(decoder.play)
        assertEquals(relatedBvid, ui.upNextVideo?.bvid)
        for (seconds in 5 downTo 1) {
            assertEquals(seconds, ui.upNextCountdownSec)
            clock.idleFor(Duration.ofSeconds(1))
        }
        awaitStream()
        assertEquals(relatedBvid, ui.detail?.bvid)
        assertNull(ui.upNextVideo)
    }

    @Test fun seasonAndWatchLaterRemainAheadOfRecommendationsAtSkippedOutro() {
        createController(signedIn = true)
        controller.updateSettings { it.copy(skipOutroSec = 15) }
        await { controller.state.value.watchLaterItems.size == 4 }
        val items = controller.state.value.watchLaterItems
        controller.openWatchLaterVideo(items.first().copy(cid = 24))
        awaitStream()
        decoder.sample(75_000)
        assertEquals(episodeBvid, ui.upNextVideo?.bvid)
        assertFalse(ui.upNextFromWatchLater)
        controller.openWatchLaterVideo(items[1].copy(cid = 24))
        awaitStream()
        decoder.sample(75_000)
        assertEquals(items[2], ui.upNextVideo)
        assertTrue(ui.upNextFromWatchLater)
        controller.playUpNextNow()
        awaitStream()
        assertEquals(items[2].bvid, ui.detail?.bvid)
        assertTrue(ui.watchLaterQueueActive)
    }

    @Test fun loopRewindsOnceAndSleepAtEndOverridesLoopOnNextPart() {
        startWithSkips()
        controller.setPlaybackLoopMode(PlaybackLoopMode.SINGLE_LOOP)
        decoder.sample(75_000)
        assertEquals(listOf(0L), decoder.seeks)
        assertEquals(0L, controller.playbackPositionMs.value)
        assertTrue(decoder.play)
        assertEquals(0, ui.currentPartIndex)
        controller.selectPart(1)
        awaitStream()
        controller.setSleepTimer(SleepTimerOption.END_OF_VIDEO)
        decoder.sample(75_000)
        assertFalse(decoder.play)
        assertEquals(SleepTimerOption.OFF, ui.sleepTimerOption)
        assertEquals("本集已播完，定时暂停生效", ui.toastMessage)
        assertNull(ui.upNextVideo)
    }

    @Test fun abLoopDefersOutroAndPauseAfterWinsOverNextPartWhenCleared() {
        startWithSkips()
        controller.setPlaybackLoopMode(PlaybackLoopMode.PAUSE_AFTER)
        decoder.sample(15_000)
        controller.setAbLoopPoint()
        decoder.sample(60_000)
        controller.setAbLoopPoint()
        clock.idleFor(Duration.ofMillis(300))
        decoder.sample(76_000)
        assertTrue(decoder.play)
        assertEquals(15_000L, decoder.position)
        controller.clearAbLoop()
        decoder.sample(76_000)
        assertFalse(decoder.play)
        assertEquals(0, ui.currentPartIndex)
        assertEquals("已跳过片尾", ui.toastMessage)
        assertNull(ui.upNextVideo)
    }

    @Test fun manualSeekAndCancelledCountdownAllowPlayingCreditsWithoutAnotherSkip() {
        startWithSkips(intro = 10)
        controller.seekTo(78_000)
        assertNull(ui.skippedIntroSec)
        decoder.sample(79_000)
        assertTrue(decoder.play)
        assertEquals(0, ui.currentPartIndex)
        controller.selectPart(1)
        awaitStream()
        await { ui.relatedVideos.isNotEmpty() }
        decoder.sample(75_000)
        assertNotNull(ui.upNextVideo)
        controller.cancelUpNext()
        controller.togglePlayPause()
        decoder.sample(80_000)
        clock.idleFor(Duration.ofSeconds(6))
        assertTrue(decoder.play)
        assertEquals(card.bvid, ui.detail?.bvid)
        assertNull(ui.upNextVideo)
    }
}
