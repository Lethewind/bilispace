package dev.lethewind.bilispace.state

import android.app.Application
import dev.lethewind.bilispace.model.*
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibraryPlaybackTest : PlaybackControllerFixture() {
    private val browse get() = controller.state.value
    private val season = FollowedSeason(9, "山海", "", 4)
    private val episodeList = """{"code":0,"result":{"season_id":9,"episodes":[
        {"id":81,"aid":101,"cid":41,"bvid":"BVone","duration":90000,"title":"第一集"},
        {"id":82,"aid":102,"cid":42,"bvid":"BVtwo","duration":90000,"title":"第二集"}
    ],"user_status":{"progress":{"last_ep_id":81,"last_time":22}}}}"""

    private fun library(tab: LibrarySubTab) {
        createController(signedIn = true)
        await { browse.watchLaterItems.isNotEmpty() }
        controller.selectLibrarySubTab(tab)
        await { !browse.libraryLoading }
    }

    @Test fun delayedSeasonCannotReplaceSettingsOrAnotherVideo() {
        val entered = java.util.concurrent.atomic.AtomicInteger()
        val gate = java.util.concurrent.CountDownLatch(1)
        reply = { request ->
            if (request.url.encodedPath == "/pgc/view/web/season") {
                entered.incrementAndGet()
                gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                episodeList
            } else null
        }
        library(LibrarySubTab.BANGUMI)
        try {
            controller.openSeason(season, resume = true)
            await { entered.get() == 1 }
            controller.openSettings()
            assertNull(browse.loadingSeasonId)
            assertTrue(browse.settingsOpen)
            controller.closeSettings()
            controller.openSeason(season, resume = true)
            await { entered.get() == 2 }
            controller.openVideo(card)
            assertNull(browse.loadingSeasonId)
        } finally {
            gate.countDown()
        }
        awaitStream()
        clock.idleFor(Duration.ofSeconds(1))
        assertEquals(card.bvid, ui.detail?.bvid)
        assertNull(browse.selectedSeason)
    }

    @Test fun seasonPagesResumeAdvanceAndManualSelectionUseEpisodeStreams() {
        val calls = CopyOnWriteArrayList<String>()
        reply = { request ->
            val url = request.url
            when (url.encodedPath) {
                "/x/space/bangumi/follow/list" -> when (url.queryParameter("pn")) {
                    "1" -> """{"code":0,"data":{"list":[{"season_id":9,"title":"山海","season_type":4}]}}"""
                    else -> """{"code":0,"data":{"list":[{"season_id":9,"title":"重复"},{"season_id":10,"title":"星空"}]}}"""
                }
                "/pgc/view/web/season" -> episodeList
                "/pgc/player/web/playurl" -> {
                    calls.add(url.queryParameter("ep_id").orEmpty())
                    null
                }
                else -> null
            }
        }
        library(LibrarySubTab.BANGUMI)
        assertEquals(listOf(season), browse.followedSeasons)
        controller.loadMoreCurrentTab()
        await { browse.followedSeasons.size == 2 }
        assertEquals(listOf(9L, 10L), browse.followedSeasons.map { it.id })
        controller.openSeason(season, resume = true)
        awaitStream()
        assertEquals(22_000L, decoder.position)
        assertEquals(41L, ui.streamInfo?.cid)
        decoder.position = 90_000
        decoder.end()
        assertEquals(82L, ui.upNextVideo?.episodeId)
        controller.playUpNextNow()
        awaitStream()
        assertEquals(42L, ui.streamInfo?.cid)
        decoder.sample(36_000)
        controller.closePlayer()
        val local = browse.followedSeasons.first()
        assertEquals(82L, local.episodeId)
        assertEquals(36, local.positionSec)
        controller.refreshCurrentTab()
        await { !browse.libraryLoading }
        val refreshed = browse.followedSeasons.single()
        assertEquals(local, refreshed)
        val restored = LibraryStore(context).restore(MainBrowseUiState(user = browse.user))
        assertEquals(refreshed, restored.followedSeasons.single())
        controller.openSeason(refreshed, resume = true)
        awaitStream()
        assertEquals(42L, ui.streamInfo?.cid)
        assertEquals(36_000L, decoder.position)
        controller.closePlayer()
        controller.openSeason(local, resume = false)
        await { browse.selectedSeason != null }
        val selected = requireNotNull(browse.selectedSeason)
        controller.openVideo(selected.episodeCard(selected.episodes.first()))
        awaitStream()
        assertEquals("BVone", ui.detail?.bvid)
        assertEquals(listOf("81", "82", "82", "81"), calls.toList())
    }

    @Test fun olderLocalSeasonProgressOnlyFillsMissingServerProgress() {
        val previous = season.copy(episodeId = 81, positionSec = 31, checkpointMs = 1_000)
        assertFalse(previous.recentCheckpoint(999))
        assertTrue(previous.recentCheckpoint(121_000))
        assertFalse(previous.recentCheckpoint(121_001))
        assertEquals(previous, season.withLocalProgress(previous))
        val onAnotherDevice = season.copy(episodeId = 82)
        assertEquals(onAnotherDevice, onAnotherDevice.withLocalProgress(previous))
        assertEquals(season, season.withLocalProgress(previous.copy(id = 11)))
    }

    @Test fun seasonEmptyAndErrorCanRetryAndCompletedEpisodeOpensNext() {
        var response = """{"code":0,"result":{"episodes":[]}}"""
        reply = { if (it.url.encodedPath == "/pgc/view/web/season") response else null }
        library(LibrarySubTab.BANGUMI)
        assertTrue(browse.followedSeasons.isEmpty())
        controller.openSeason(season, resume = true)
        await { browse.errorBanner != null }
        assertNull(browse.loadingSeasonId)
        assertFalse(ui.isOpen)
        response = episodeList.replace("\"last_time\":22", "\"last_time\":-1")
        controller.openSeason(season, resume = true)
        awaitStream()
        assertEquals("BVtwo", ui.detail?.bvid)
        assertEquals(0L, decoder.position)
        assertNull(browse.errorBanner)
    }

    @Test fun cursorSearchDebouncePagingResumeAndDeleteAreIndependent() {
        val searches = CopyOnWriteArrayList<String>()
        val row = """{"history":{"oid":18,"bvid":"BVclip","cid":24,"business":"archive"},"title":"片段","progress":26}"""
        val other = """{"bvid":"BVdifferent","title":"其他"}"""
        reply = { request ->
            val url = request.url
            when (url.pathSegments.last()) {
                "cursor" -> if (url.queryParameter("max") == "0") {
                    """{"code":0,"data":{"cursor":{"max":45,"view_at":61},"list":[$row]}}"""
                } else if (url.queryParameter("max") == "45" && url.queryParameter("view_at") == "61") {
                    """{"code":0,"data":{"cursor":{},"list":[$row,$other]}}"""
                } else null
                "search" -> {
                    searches += url.queryParameter("keyword").orEmpty()
                    val result = if (url.queryParameter("pn") == "1") row else other
                    """{"code":0,"data":{"total":31,"list":[$result]}}"""
                }
                else -> null
            }
        }
        library(LibrarySubTab.HISTORY)
        assertEquals(1, browse.historyItems.size)
        controller.loadMoreCurrentTab()
        await { browse.historyItems.size == 2 }
        controller.searchHistory("旧")
        controller.searchHistory(" 片段 ")
        clock.idleFor(Duration.ofMillis(299))
        assertTrue(searches.isEmpty())
        clock.idleFor(Duration.ofMillis(1))
        await { browse.historyMatches.size == 1 }
        controller.loadMoreCurrentTab()
        await { browse.historyMatches.size == 2 }
        controller.loadMoreCurrentTab()
        assertFalse(browse.libraryLoading)
        assertEquals(listOf("片段", "片段"), searches.toList())
        controller.openVideo(browse.historyMatches.first())
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertEquals(26_000, decoder.position)
        decoder.sample(30_000)
        controller.closePlayer()
        assertEquals(30, browse.historyItems.first().progressSec)
        assertEquals(30, browse.historyMatches.first().progressSec)
        controller.removeHistoryItem(18, "BVclip")
        await { browse.historyMatches.size == 1 }
        assertEquals("BVdifferent", browse.historyItems.single().bvid)
        assertNull(PlaybackResumeStore(context).apply { selectAccount(7) }.get("BVclip", 24))
        controller.searchHistory("")
        assertTrue(browse.historyMatches.isEmpty())
        assertEquals(1, browse.historyItems.size)
    }

    @Test fun clearFailureKeepsQueueAndSuccessCancelsPendingAutoplay() {
        var reject = true
        reply = {
            if (reject && it.url.encodedPath == "/x/v2/history/toview/clear")
                """{"code":-400,"message":"清空失败"}""" else null
        }
        library(LibrarySubTab.WATCH_LATER)
        controller.openWatchLaterVideo(browse.watchLaterItems[2])
        awaitStream()
        decoder.end()
        assertEquals("BVlast", ui.upNextVideo?.bvid)
        controller.clearWatchLater()
        await { browse.errorBanner == "清空失败" }
        assertEquals(4, browse.watchLaterCount)
        assertTrue(ui.isInWatchLater)
        reject = false
        controller.clearWatchLater()
        await { browse.watchLaterCount == 0 && ui.upNextVideo == null }
        assertFalse(ui.isInWatchLater)
        clock.idleFor(Duration.ofSeconds(6))
        assertEquals("BVnext", ui.detail?.bvid)
    }

    @Test fun restoreDoesNotLeakListsOrBreakpointsToAnotherAccountAndLogoutClearsCache() {
        library(LibrarySubTab.WATCH_LATER)
        controller.toggleCardWatchLater(card.copy(bvid = "BVfresh"))
        await { browse.watchLaterCount == 5 }
        val store = LibraryStore(context)
        val clean = MainBrowseUiState(user = browse.user)
        assertEquals(LibrarySubTab.WATCH_LATER, store.restore(clean).librarySubTab)
        assertEquals(browse.watchLaterItems, store.restore(clean).watchLaterItems)
        assertTrue(store.restore(clean.copy(user = UserProfile(11, "别的帐号", ""))).watchLaterItems.isEmpty())
        controller.openVideo(card)
        awaitStream()
        decoder.sample(22_000)
        controller.closePlayer()
        val resume = PlaybackResumeStore(context)
        assertNull(resume.get(card.bvid, 23))
        resume.selectAccount(7)
        assertEquals(22_000L, resume.get(card.bvid, 23)?.positionMs)
        resume.selectAccount(11)
        assertNull(resume.get(card.bvid, 23))
        controller.logout()
        assertTrue(store.restore(clean).watchLaterItems.isEmpty())
    }

    @Test fun sameLinkRestartsEndedVideoAndDetachesThePreviousQueue() {
        library(LibrarySubTab.WATCH_LATER)
        val id = "BV1aB411C7xy"
        controller.openWatchLaterVideo(card.copy(bvid = id, cid = 24))
        awaitStream()
        assertTrue(ui.watchLaterQueueActive)
        decoder.sample(decoder.duration)
        decoder.end()
        controller.openVideoByBvid(id)
        assertFalse(ui.watchLaterQueueActive)
        assertNull(ui.upNextVideo)
        assertEquals(0L, decoder.position)
        assertTrue(decoder.play)
        decoder.sample(10_000)
        controller.openVideoByBvid(id)
        assertEquals(10_000L, decoder.position)
        assertTrue(decoder.play)
    }

    @Test fun externalVideoLeavesSettingsAndAudioOnlyAndStartsWithoutQueue() {
        start()
        controller.setAudioOnlyMode(true)
        controller.openSettings()
        controller.openVideoByBvid("bad")
        assertTrue(browse.settingsOpen)
        controller.openVideoByBvid("BV1aB411C7xy")
        awaitStream()
        assertFalse(browse.settingsOpen)
        assertFalse(ui.watchLaterQueueActive)
        assertFalse(ui.audioOnlyMode)
        assertEquals("BV1aB411C7xy", ui.detail?.bvid)
        assertTrue(decoder.play)
    }
}
