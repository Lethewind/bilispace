@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.state

import android.app.Application
import dev.lethewind.bilispace.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackNavigationTest : PlaybackControllerFixture() {
    private fun startWatchLater(): List<VideoCard> {
        createController(signedIn = true)
        await { controller.state.value.watchLaterItems.size == 4 }
        controller.selectLibrarySubTab(LibrarySubTab.WATCH_LATER)
        return controller.state.value.watchLaterItems
    }

    @Test fun watchLaterFollowsTheQueueAcrossTabsAndStopsOnUnlistedVideoOrClose() {
        val items = startWatchLater()
        controller.openVideo(items[1])
        assertTrue(ui.watchLaterQueueActive)
        controller.selectMainTab(MainNavTab.RECOMMEND)
        controller.openVideo(items[2])
        assertTrue(ui.watchLaterQueueActive)
        controller.openVideo(card.copy(bvid = "BVoutside"))
        assertFalse(ui.watchLaterQueueActive)
        controller.openVideo(items[1])
        assertFalse(ui.watchLaterQueueActive)
        controller.selectLibrarySubTab(LibrarySubTab.WATCH_LATER)
        controller.openWatchLaterVideo(items[1])
        assertTrue(ui.watchLaterQueueActive)
        controller.closePlayer()
        assertFalse(ui.watchLaterQueueActive)
    }

    @Test fun openingUnlistedRelatedWhileUnderlyingTabIsWatchLaterExitsQueue() {
        val items = startWatchLater()
        controller.openVideo(items[1])
        assertTrue(ui.watchLaterQueueActive)
        // Underlying tab stays on WATCH_LATER while player is open; clicking an unlisted related video must exit queue.
        controller.openVideo(card.copy(bvid = "BVoutside"))
        assertFalse(ui.watchLaterQueueActive)
    }

    @Test fun listedRecommendationCannotActivateQueueBehindOpenPlayerButExplicitEntryCan() {
        val items = startWatchLater()
        controller.openWatchLaterVideo(items.first())
        controller.openVideo(card.copy(bvid = "BVoutside"))
        assertTrue(ui.isOpen)
        assertFalse(ui.watchLaterQueueActive)
        assertEquals(LibrarySubTab.WATCH_LATER, controller.state.value.librarySubTab)
        controller.openVideo(items[1])
        assertFalse(ui.watchLaterQueueActive)
        controller.openWatchLaterVideo(items[2])
        assertTrue(ui.watchLaterQueueActive)
    }

    @Test fun settingsUploaderSpaceAndOtherLibrarySectionsDoNotStartAQueue() {
        val item = startWatchLater()[1]
        controller.openSettings()
        controller.openVideo(item)
        assertFalse(ui.watchLaterQueueActive)
        controller.closeSettings()
        controller.openUpSpace(42, "up")
        controller.openVideo(item)
        assertFalse(ui.watchLaterQueueActive)
        controller.selectLibrarySubTab(LibrarySubTab.HISTORY)
        controller.openVideo(item)
        assertFalse(ui.watchLaterQueueActive)
    }

    @Test fun nextPartThenSeasonWinOverWatchLaterAndRelated() {
        episodeBvid = "BVclip" // The next episode is also the queue successor.
        val items = startWatchLater()
        controller.openVideo(items.first())
        awaitStream()
        decoder.end()
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertTrue(ui.watchLaterQueueActive)
        assertNull(ui.upNextVideo)
        decoder.end()
        assertEquals(items[1].bvid, ui.upNextVideo?.bvid)
        assertFalse(ui.upNextFromWatchLater)
        assertEquals(5, ui.upNextCountdownSec)
        controller.playUpNextNow()
        awaitStream()
        assertEquals(items[1].bvid, ui.detail?.bvid)
        assertFalse(ui.watchLaterQueueActive)
    }

    @Test fun watchLaterAdvancesAfterFiveSecondsAndPlayNowContinuesWithoutRelatedAutoplay() {
        val items = startWatchLater()
        controller.openVideo(items[1].copy(cid = 24))
        awaitStream()
        await { ui.relatedVideos.isNotEmpty() }
        controller.selectMainTab(MainNavTab.RECOMMEND)
        decoder.end()
        for (second in 5 downTo 1) {
            assertEquals(second, ui.upNextCountdownSec)
            assertEquals(items[2], ui.upNextVideo)
            assertTrue(ui.upNextFromWatchLater)
            assertEquals("BVclip", ui.detail?.bvid)
            clock.idleFor(Duration.ofSeconds(1))
        }
        awaitStream()
        assertEquals("BVnext", ui.detail?.bvid)
        assertTrue(ui.watchLaterQueueActive)
        assertNull(ui.upNextVideo)
        assertFalse(ui.upNextFromWatchLater)
        controller.updateSettings { it.copy(autoPlayRelated = false) }
        decoder.end()
        assertEquals(items.last(), ui.upNextVideo)
        controller.playUpNextNow()
        awaitStream()
        assertEquals("BVlast", ui.detail?.bvid)
        assertTrue(ui.watchLaterQueueActive)
        await { ui.relatedVideos.isNotEmpty() }
        decoder.end()
        assertNull(ui.upNextVideo)
        assertNull(ui.upNextCountdownSec)
    }

    @Test fun removingCountdownTargetCancelsImmediatelyWithoutReplacingTheDecoder() {
        val items = startWatchLater()
        controller.openWatchLaterVideo(items[1].copy(cid = 24))
        awaitStream()
        val original = decoder
        original.end()
        clock.idleFor(Duration.ofMillis(1_250))
        assertEquals(4, ui.upNextCountdownSec)
        assertTrue(ui.upNextFromWatchLater)
        controller.removeFromWatchLater(items[2].aid, items[2].bvid)
        await { items[2] !in controller.state.value.watchLaterItems }
        assertNull(ui.upNextVideo)
        assertNull(ui.upNextCountdownSec)
        assertFalse(ui.upNextFromWatchLater)
        assertEquals("下一条已移出稍后再看", ui.toastMessage)
        controller.playUpNextNow()
        clock.idleFor(Duration.ofSeconds(6))
        assertSame(original, decoder)
        assertEquals(items[1].bvid, ui.detail?.bvid)
    }

    @Test fun queueUsesLiveListAndClosingCancelsPendingAutoplay() {
        val items = startWatchLater()
        controller.openVideo(items[1].copy(cid = 24))
        awaitStream()
        controller.removeFromWatchLater(items[2].aid, items[2].bvid)
        await { items[2] !in controller.state.value.watchLaterItems }
        decoder.end()
        assertEquals(items.last(), ui.upNextVideo)
        controller.closePlayer()
        clock.idleFor(Duration.ofSeconds(6))
        assertFalse(ui.isOpen)
        assertFalse(ui.upNextFromWatchLater)
        assertFalse(ui.watchLaterQueueActive)
        assertNull(ui.upNextVideo)
    }

    @Test fun lastItemFallsBackToRelatedWithoutRestartingTheQueueBehindThePlayer() {
        relatedBvid = "BVnext" // Related fallback also exists earlier in the queue.
        val items = startWatchLater()
        controller.openVideo(items.last())
        awaitStream()
        await { ui.relatedVideos.isNotEmpty() }
        decoder.end()
        assertEquals(items[2].bvid, ui.upNextVideo?.bvid)
        assertFalse(ui.upNextFromWatchLater)
        clock.idleFor(Duration.ofSeconds(5))
        awaitStream()
        assertEquals(items[2].bvid, ui.detail?.bvid)
        assertFalse(ui.watchLaterQueueActive)
    }

    @Test fun missingCurrentItemAndInactiveQueueNeverPickAWatchLaterSuccessor() {
        val items = startWatchLater()
        controller.openVideo(card.copy(bvid = "BVremoved", cid = 24))
        awaitStream()
        assertTrue(ui.watchLaterQueueActive)
        await { ui.relatedVideos.isNotEmpty() }
        decoder.end()
        assertEquals("BVrelated", ui.upNextVideo?.bvid)
        controller.closePlayer()
        controller.selectMainTab(MainNavTab.RECOMMEND)
        controller.openVideo(items[2])
        awaitStream()
        assertFalse(ui.watchLaterQueueActive)
        await { ui.relatedVideos.isNotEmpty() }
        decoder.end()
        assertEquals("BVrelated", ui.upNextVideo?.bvid)
    }

    @Test fun chapterBackUsesLiveMillisecondsAndStrictThreeSecondThreshold() {
        start()
        decoder.sample(23_000)
        decoder.sample(23_001)
        assertEquals(23_000L, ui.positionMs)
        controller.jumpChapter(-1)
        assertEquals("回到本章：正文", ui.toastMessage)
        decoder.sample(23_000)
        controller.jumpChapter(-2)
        assertEquals("上一章：开场", ui.toastMessage)
        decoder.sample(40_000)
        controller.jumpChapter(-1)
        assertEquals("上一章：正文", ui.toastMessage)
        assertEquals(listOf(20_000L, 5_000L, 20_000L), decoder.seeks)
    }

    @Test fun nextBeforeFirstChapterSeeksFirstThenSecond() {
        start()
        assertEquals(listOf(5, 20, 40), ui.chapters.map { it.fromSec }.sorted())
        decoder.sample(2_000)
        controller.jumpChapter(1)
        assertEquals(listOf(5_000L), decoder.seeks)
        assertEquals("下一章：开场", ui.toastMessage)
        controller.jumpChapter(1)
        assertEquals(listOf(5_000L, 20_000L), decoder.seeks)
        assertEquals("下一章：正文", ui.toastMessage)
    }

    @Test fun chapterJumpsRespectFirstAndLastBoundariesAndMoveOneAtATime() {
        start()
        decoder.sample(2_000)
        controller.jumpChapter(-1)
        assertEquals("已是第一章", ui.toastMessage)
        controller.jumpChapter(2)
        assertEquals("下一章：开场", ui.toastMessage)
        controller.jumpChapter(1)
        assertEquals("下一章：正文", ui.toastMessage)
        controller.jumpChapter(1)
        assertEquals("下一章：结尾", ui.toastMessage)
        controller.jumpChapter(1)
        assertEquals("已是最后一章", ui.toastMessage)
        assertEquals(listOf(0L, 5_000L, 20_000L, 40_000L), decoder.seeks)
    }

    @Test fun chapterJumpsIgnoreZeroUnseekableEmptyAndClosedPlayback() {
        start()
        assertTrue(ui.chapters.isNotEmpty())
        controller.dismissToast()
        controller.jumpChapter(0)
        decoder.seekable = false
        decoder.sample(10_000)
        controller.jumpChapter(1)
        assertNull(ui.toastMessage)
        decoder.seekable = true
        controller.selectPart(1)
        awaitStream()
        assertTrue(ui.chapters.isEmpty())
        controller.dismissToast()
        controller.jumpChapter(-1)
        assertNull(ui.toastMessage)
        controller.closePlayer()
        controller.jumpChapter(1)
        assertNull(ui.toastMessage)
        assertTrue(decoder.seeks.isEmpty())
    }

    @Test fun staleToastTimerCannotClearANewerMessage() {
        start()
        controller.toggleMirror()
        val first = ui.toastSequence
        controller.toggleMirror()
        assertEquals("已关闭画面镜像", ui.toastMessage)
        assertEquals(first + 1, ui.toastSequence)
        controller.dismissToast(first)
        assertEquals("已关闭画面镜像", ui.toastMessage)
        controller.dismissToast(first + 1)
        assertNull(ui.toastMessage)
        // The same words again are still a new message.
        controller.jumpChapter(-1)
        val boundary = ui.toastSequence
        controller.jumpChapter(-1)
        assertEquals("已是第一章", ui.toastMessage)
        controller.dismissToast(boundary)
        assertEquals("已是第一章", ui.toastMessage)
        // Without a sequence the caller means whatever is showing.
        controller.dismissToast()
        assertNull(ui.toastMessage)
        // A timer from the previous video cannot reach into the next one.
        controller.toggleMirror()
        val old = ui.toastSequence
        controller.closePlayer()
        controller.openVideo(card.copy(bvid = "BVnew"))
        controller.toggleMirror()
        assertTrue(ui.toastSequence > old)
        controller.dismissToast(old)
        assertEquals("已开启画面镜像", ui.toastMessage)
    }

    @Test fun mirrorPersistsForSameVideoAndPartsButResetsOnReplacementAndClose() {
        start()
        assertFalse(ui.isMirrored)
        controller.toggleMirror()
        assertTrue(ui.isMirrored)
        assertEquals("已开启画面镜像", ui.toastMessage)
        controller.selectPart(1)
        awaitStream()
        assertTrue(ui.isMirrored)
        controller.openVideo(card)
        assertTrue(ui.isMirrored)
        controller.openVideo(card)
        assertTrue(ui.isMirrored)
        controller.toggleMirror()
        assertFalse(ui.isMirrored)
        assertEquals("已关闭画面镜像", ui.toastMessage)
        controller.toggleMirror()
        controller.openVideo(card.copy(bvid = "BVnew"))
        assertFalse(ui.isMirrored)
        controller.toggleMirror()
        controller.closePlayer()
        assertFalse(ui.isMirrored)
        controller.toggleMirror()
        assertFalse(ui.isMirrored)
        assertNull(ui.toastMessage)
    }
}
