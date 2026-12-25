package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.BiliApiParser
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.Playback
import dev.lethewind.bilispace.state.PlaybackContinuity
import dev.lethewind.bilispace.state.PlaybackResumeStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackContinuityTest {
    private val part = VideoPart(1, 1, "P1", 60)
    private val detail = BiliApiParser.detail(Json.parseToJsonElement(
        """{"bvid":"BV1","title":"title","cid":1,"duration":60}"""
    ).jsonObject)
    private val related = VideoCard("BV2", title = "next", coverUrl = "", authorName = "")
    private val initial = PlayerUiState(isOpen = true, detail = detail,
        streamInfo = PlayStreamInfo("BV1", 1, 80, emptyList(), emptyList(), emptyList()),
        relatedVideos = listOf(related, related.copy(bvid = "BV3")))
    private val state = MutableStateFlow(MainBrowseUiState(player = initial))
    private val store = PlaybackResumeStore({ null }, {})
    private val opened = mutableListOf<VideoCard>()
    private val seeks = mutableListOf<Long>()
    private var decoder = Playback(durationMs = 60_000)
    private var pauses = 0
    private var replays = 0
    private val checkpoints = mutableListOf<Pair<Long?, Boolean>>()
    private fun TestScope.session(onOutroReached: () -> Unit = {}) = PlaybackContinuity(this, state, store, { decoder },
        { seeks.add(it); decoder = decoder.copy(positionMs = it) }, { card, _ -> opened.add(card) },
        pause = { pauses++ }, replay = { replays++ }, nowMs = { testScheduler.currentTime },
        onProgress = { position, _, force -> checkpoints.add(position to force) },
        onOutroReached = onOutroReached)

    @Test fun localOverridesServerPerPartAndBoundsAreInclusive() = runTest {
        val session = session()
        for (ms in listOf(9_999L, 10_000L, 45_000L, 45_001L)) {
            val expected = if (ms in 10_000L..45_000L) ms else 0L
            assertEquals(expected, session.startPosition("BV1", part) { ms })
        }
        store.save("BV1", 1, 12_345, 60_000)
        assertEquals(12_345L, session.startPosition("BV1", part) { error("unnecessary lookup") })
        assertEquals(22_000L, session.startPosition("BV1", part.copy(cid = 2)) { 22_000 })
        state.value = state.value.copy(settings = AppSettings(resumePlaybackEnabled = false))
        assertEquals(0L, session.startPosition("BV1", part) { 22_000 })
        assertEquals(0L, session.startPosition("BV2", part) { 22_000 })
    }

    @Test fun missingDurationUsesDecoderOnceAndBannerExpiresAfterSixSeconds() = runTest {
        val session = session()
        decoder = Playback()
        val start = session.startPosition("BV1", part.copy(durationSec = 0)) { 20_500 }
        session.loaded(start)
        assertTrue(seeks.isEmpty())
        decoder = decoder.copy(durationMs = 60_000)
        repeat(2) { session.onPlayback(decoder) }
        assertEquals(listOf(20_500L), seeks)
        advanceTimeBy(5_999)
        assertEquals(20_500L, state.value.player.resumedFromMs)
        advanceTimeBy(1)
        runCurrent()
        assertNull(state.value.player.resumedFromMs)
    }

    @Test fun restartClearsLocalAndOldBannerTimerCannotHideTheNextBanner() = runTest {
        val session = session()
        store.save("BV1", 1, 25_000, 60_000)
        session.loaded(25_000)
        advanceTimeBy(3_000)
        session.restart()
        assertEquals(0L to true, checkpoints.last())
        assertNull(state.value.player.resumedFromMs)
        assertNull(store.get("BV1", 1))
        assertEquals(listOf(0L), seeks)
        session.loaded(30_000)
        advanceTimeBy(4_000)
        assertEquals(30_000L, state.value.player.resumedFromMs)
    }

    @Test fun zeroSamplesOnTickPauseAndLeaveDoNotReplaceProgressButRestartDoes() = runTest {
        val session = session()
        store.save("BV1", 1, 25_000, 60_000)
        decoder = Playback(playing = true)
        session.onPlayback(decoder)
        advanceTimeBy(5_001)
        decoder = Playback()
        session.onPlayback(decoder)
        session.leavePart()
        assertTrue(checkpoints.isEmpty())
        assertEquals(25_000L, store.get("BV1", 1)?.positionMs)
        session.restart()
        assertEquals(listOf(0L to true), checkpoints)
        assertNull(store.get("BV1", 1))
    }

    @Test fun periodicSavePauseAndDepartureUseLiveClockAndCancelTicker() = runTest {
        val session = session()
        fun position() = store.get("BV1", 1)?.positionMs
        decoder = decoder.copy(playing = true, positionMs = 12_000)
        session.loaded(0)
        advanceTimeBy(4_999)
        assertNull(position())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(12_000L, position())
        decoder = decoder.copy(positionMs = 17_000)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(17_000L, position())
        decoder = decoder.copy(playing = false, positionMs = 17_700)
        session.onPlayback(decoder)
        assertEquals(17_700L, position())
        decoder = decoder.copy(playing = true, positionMs = 30_010)
        session.onPlayback(decoder)
        session.leavePart()
        decoder = decoder.copy(positionMs = 33_000)
        advanceTimeBy(7_000)
        assertEquals(30_010L, position())
        assertEquals(listOf(null to true, 12_000L to false, 17_000L to false,
            17_700L to true, 30_010L to true), checkpoints)
    }

    @Test fun crossingEndMarginClearsImmediatelyEvenWhenPaused() = runTest {
        val session = session()
        store.save("BV1", 1, 25_000, 60_000)
        session.onPlayback(decoder.copy(positionMs = 45_000))
        assertNotNull(store.get("BV1", 1))
        session.onPlayback(decoder.copy(positionMs = 45_001))
        assertNull(store.get("BV1", 1))
    }

    @Test fun naturalEndCountsFiveSecondsAndOpensFirstRelatedOnce() = runTest {
        val session = session()
        store.save("BV1", 1, 25_000, 60_000)
        decoder = decoder.copy(positionMs = decoder.durationMs)
        session.onEnded { fail() }
        assertEquals(listOf(decoder.durationMs to true), checkpoints)
        assertNull(store.get("BV1", 1))
        for (second in 5 downTo 1) {
            runCurrent()
            assertEquals(second, state.value.player.upNextCountdownSec)
            assertEquals(related, state.value.player.upNextVideo)
            assertTrue(opened.isEmpty())
            advanceTimeBy(1_000)
        }
        runCurrent()
        assertNull(state.value.player.upNextCountdownSec)
        assertNull(state.value.player.upNextVideo)
        assertEquals(listOf(related), opened)
    }

    @Test fun watchLaterRemovalCancelsBetweenTicksAndBeforePlayNowEvenIfObserverHasNotRun() = runTest {
        val session = session()
        val current = related.copy(bvid = detail.bvid)
        for (playNow in listOf(false, true)) {
            session.leavePart()
            state.value = MainBrowseUiState(player = initial.copy(watchLaterQueueActive = true),
                watchLaterItems = listOf(current, related))
            session.onEnded { fail() }
            advanceTimeBy(1_250)
            assertEquals(4, state.value.player.upNextCountdownSec)
            assertTrue(state.value.player.upNextFromWatchLater)
            state.value = state.value.copy(watchLaterItems = listOf(current))
            if (playNow) session.playUpNextNow() else runCurrent()
            with(state.value.player) {
                assertNull(upNextVideo)
                assertNull(upNextCountdownSec)
                assertFalse(upNextFromWatchLater)
                assertEquals("下一条已移出稍后再看", toastMessage)
            }
            advanceTimeBy(5_000)
            assertTrue(opened.isEmpty())
        }
    }

    @Test fun cancelSeekAndPartSwitchStopTimerAndPlayNowIsIdempotent() = runTest {
        val session = session()
        for (action in listOf(session::cancelUpNext, session::onManualSeek, session::leavePart)) {
            session.leavePart()
            session.onEnded { fail() }
            advanceTimeBy(4_999)
            action()
            advanceTimeBy(2_000)
            assertTrue(opened.isEmpty())
            assertNull(state.value.player.upNextVideo)
            assertNull(state.value.player.upNextCountdownSec)
        }
        session.onEnded { fail() }
        advanceTimeBy(1_100)
        repeat(2) { session.playUpNextNow() }
        advanceTimeBy(5_000)
        assertEquals(listOf(related), opened)
    }

    @Test fun relatedOnlyOnFinalPartWhenEnabledAndAvailable() = runTest {
        val session = session()
        val multi = initial.copy(detail = detail.copy(parts = listOf(part, part.copy(cid = 2, page = 2))))
        state.value = MainBrowseUiState(player = multi)
        val selected = mutableListOf<Int>()
        session.onEnded { selected.add(it) }
        assertEquals(listOf(1), selected)
        session.leavePart()
        state.value = MainBrowseUiState(player = multi, settings = AppSettings(autoPlayNextPart = false))
        session.onEnded { fail() }
        advanceUntilIdle()
        assertTrue(opened.isEmpty())
        session.leavePart()
        state.value = MainBrowseUiState(player = initial, settings = AppSettings(autoPlayRelated = false))
        session.onEnded { fail() }
        advanceUntilIdle()
        assertTrue(opened.isEmpty())
        session.leavePart()
        state.value = MainBrowseUiState(player = initial.copy(relatedVideos = emptyList()))
        session.onEnded { fail() }
        advanceUntilIdle()
        assertTrue(opened.isEmpty())
        session.leavePart()
        state.value = MainBrowseUiState(player = multi.copy(currentPartIndex = 1))
        session.onEnded { fail() }
        advanceUntilIdle()
        assertEquals(listOf(related), opened)
    }

    @Test fun nextPartWinsThenSeasonCountsFiveSecondsBeforeRelated() = runTest {
        val session = session()
        val first = VideoSeasonEpisode("BV1", title = "one")
        val next = VideoSeasonEpisode("BV4", 4, 5, "two", "https://pic", 123)
        val season = VideoSeason(7, "season", listOf(first, next))
        val multi = detail.copy(season = season, parts = listOf(part, part.copy(cid = 2, page = 2)))
        state.value = state.value.copy(player = initial.copy(detail = multi))
        session.onEnded { assertEquals(1, it) }
        runCurrent()
        assertNull(state.value.player.upNextVideo)
        session.leavePart()
        state.value = state.value.copy(player = initial.copy(detail = multi, currentPartIndex = 1))
        session.onEnded { fail() }
        runCurrent()
        val expected = VideoCard("BV4", 4, 5, "two", "https://pic", "", durationSec = 123)
        assertEquals(expected, state.value.player.upNextVideo)
        assertEquals(5, state.value.player.upNextCountdownSec)
        advanceTimeBy(5_000)
        assertTrue(opened.isEmpty())
        runCurrent()
        assertEquals(listOf(expected), opened)

        for (episodes in listOf(listOf(next, first), listOf(next))) {
            session.leavePart()
            state.value = state.value.copy(player = initial.copy(detail = detail.copy(season = season.copy(episodes = episodes))))
            session.onEnded { fail() }
            runCurrent()
            assertEquals(related, state.value.player.upNextVideo)
            session.cancelUpNext()
        }
    }

    @Test fun sleepAtEndOverridesEveryModeAndNextPartOnlyOnce() = runTest {
        val session = session()
        for ((index, mode) in PlaybackLoopMode.entries.withIndex()) {
            session.leavePart()
            state.value = state.value.copy(player = initial.copy(playbackLoopMode = mode,
                detail = detail.copy(parts = listOf(part, part.copy(cid = 2)))))
            session.setSleepTimer(SleepTimerOption.MIN_15)
            session.setSleepTimer(SleepTimerOption.END_OF_VIDEO)
            assertNull(state.value.player.sleepTimerRemainingSec)
            assertEquals("将在本集播完后暂停", state.value.player.toastMessage)
            repeat(2) { session.onEnded { fail() } }
            advanceUntilIdle()
            assertEquals(index + 1, pauses)
            assertEquals(0, replays)
            assertEquals(SleepTimerOption.OFF, state.value.player.sleepTimerOption)
            assertEquals("本集已播完，定时暂停生效", state.value.player.toastMessage)
            assertNull(state.value.player.upNextVideo)
        }
        assertTrue(opened.isEmpty())
    }

    @Test fun loopAndPauseNeverSelectNextPartOrStartCountdown() = runTest {
        val session = session()
        state.value = state.value.copy(player = initial.copy(playbackLoopMode = PlaybackLoopMode.SINGLE_LOOP,
            detail = detail.copy(parts = listOf(part, part.copy(cid = 2)))))
        repeat(2) { session.onEnded { fail() } }
        assertEquals(1, replays)
        session.onPlayback(decoder.copy(playing = true))
        session.onEnded { fail() }
        assertEquals(2, replays)
        assertEquals(0, pauses)
        session.leavePart()
        state.value = state.value.copy(player = initial.copy(playbackLoopMode = PlaybackLoopMode.PAUSE_AFTER))
        session.onEnded { fail() }
        advanceUntilIdle()
        assertEquals(1, pauses)
        assertTrue(opened.isEmpty())
    }

    @Test fun minuteTimersTickAcrossPartsAndCancelPendingAutoplayAtDeadline() = runTest {
        val session = session()
        for ((index, option) in listOf(SleepTimerOption.MIN_15, SleepTimerOption.MIN_30, SleepTimerOption.MIN_60).withIndex()) {
            val seconds = listOf(900, 1800, 3600)[index]
            session.setSleepTimer(option)
            assertEquals(seconds, state.value.player.sleepTimerRemainingSec)
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(seconds - 1, state.value.player.sleepTimerRemainingSec)
            session.leavePart()
            advanceTimeBy((seconds - 3) * 1000L)
            session.onEnded { fail() }
            advanceTimeBy(1_999)
            assertEquals(1, state.value.player.sleepTimerRemainingSec)
            assertNotNull(state.value.player.upNextVideo)
            assertEquals(index, pauses)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(index + 1, pauses)
            assertEquals(SleepTimerOption.OFF, state.value.player.sleepTimerOption)
            assertNull(state.value.player.sleepTimerRemainingSec)
            assertNull(state.value.player.upNextVideo)
            assertEquals("定时时间已到，已暂停播放", state.value.player.toastMessage)
            advanceUntilIdle()
            assertTrue(opened.isEmpty())
        }
    }

    @Test fun replaceAndDisableTimersLeaveNoStalePause() = runTest {
        val session = session()
        session.setSleepTimer(SleepTimerOption.MIN_15)
        advanceTimeBy(5_500)
        session.setSleepTimer(SleepTimerOption.MIN_30)
        advanceTimeBy(900_000)
        runCurrent()
        assertEquals(900, state.value.player.sleepTimerRemainingSec)
        session.setSleepTimer(SleepTimerOption.OFF)
        advanceUntilIdle()
        assertEquals(0, pauses)
        assertNull(state.value.player.sleepTimerRemainingSec)
        assertEquals(SleepTimerOption.OFF, state.value.player.sleepTimerOption)
    }

    @Test fun validResumeWinsEvenInsideIntroAndInvalidResumeFallsBackToIntro() = runTest {
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 25))
        val session = session()
        session.loaded(session.startPosition("BV1", part) { 10_000 })
        assertEquals(10_000L, state.value.player.resumedFromMs)
        assertNull(state.value.player.skippedIntroSec)
        store.save("BV1", 1, 12_000, 60_000)
        session.loaded(session.startPosition("BV1", part) { error("local resume wins") })
        assertEquals(12_000L, state.value.player.resumedFromMs)
        assertNull(state.value.player.skippedIntroSec)
        for (invalid in listOf(9_999L, 45_001L)) {
            val start = session.startPosition("BV1", part.copy(cid = 2)) { invalid }
            assertEquals(25_000L, start)
            session.loaded(start)
            assertNull(state.value.player.resumedFromMs)
            assertEquals(25, state.value.player.skippedIntroSec)
        }
        assertTrue(seeks.isEmpty())
    }

    @Test fun introWorksWithoutResumeAtExactBodyLimitAndExpiresAfterSixSeconds() = runTest {
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 30, resumePlaybackEnabled = false))
        val session = session()
        val start = session.startPosition("BV1", part) { error("resume disabled") }
        assertEquals(30_000L, start)
        session.loaded(start)
        advanceTimeBy(5_999)
        assertEquals(30, state.value.player.skippedIntroSec)
        assertNull(state.value.player.resumedFromMs)
        advanceTimeBy(1)
        runCurrent()
        assertNull(state.value.player.skippedIntroSec)
        assertTrue(seeks.isEmpty())
    }

    @Test fun unknownDurationResolvesResumeBeforeIntroOnceAndOnlyOnce() = runTest {
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 20))
        for (position in listOf(0L, 10_000L, 45_001L)) {
            val session = session()
            decoder = Playback()
            val start = session.startPosition("BV1", part.copy(durationSec = 0)) { position }
            assertEquals(0L, start)
            session.loaded(start)
            assertTrue(seeks.isEmpty())
            decoder = decoder.copy(durationMs = 60_000)
            repeat(2) { session.onPlayback(decoder.copy(positionMs = 0)) }
            val resume = position == 10_000L
            assertEquals(listOf(if (resume) position else 20_000L), seeks)
            assertEquals(if (resume) position else null, state.value.player.resumedFromMs)
            assertEquals(if (resume) null else 20, state.value.player.skippedIntroSec)
            advanceTimeBy(6_000)
            runCurrent()
            assertNull(state.value.player.skippedIntroSec)
            assertNull(state.value.player.resumedFromMs)
            seeks.clear()
        }
    }

    @Test fun pendingIntroIsConsumedEvenWhenTooShortAlreadyPassedOrDisabled() = runTest {
        val session = session()
        for (sample in listOf(Playback(durationMs = 49_999), Playback(20_000, 50_000), Playback(durationMs = 50_000))) {
            state.value = state.value.copy(settings = AppSettings(skipIntroSec = 20))
            decoder = Playback()
            session.loaded(session.startPosition("BV1", part.copy(durationSec = 0)) { 0 })
            if (sample.durationMs == 50_000L && sample.positionMs == 0L) {
                state.value = state.value.copy(settings = AppSettings())
            }
            session.onPlayback(sample)
            state.value = state.value.copy(settings = AppSettings(skipIntroSec = 20))
            session.onPlayback(Playback(durationMs = 60_000))
            assertTrue(seeks.isEmpty())
            assertNull(state.value.player.skippedIntroSec)
        }
    }

    @Test fun restartClearsBannerAndPendingStartAndSuppressesIntroUntilDeparture() = runTest {
        val session = session()
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 15))
        session.loaded(session.startPosition("BV1", part) { 0 })
        assertEquals(15, state.value.player.skippedIntroSec)
        session.restart()
        assertNull(state.value.player.skippedIntroSec)
        assertNull(state.value.player.resumedFromMs)
        assertEquals(0L, session.startPosition("BV1", part) { 0 })
        session.leavePart()
        decoder = Playback()
        session.loaded(session.startPosition("BV1", part.copy(durationSec = 0)) { 20_000 })
        session.restart()
        session.onPlayback(Playback(durationMs = 60_000))
        assertEquals(listOf(0L, 0L), seeks)
        session.leavePart()
        assertEquals(15_000L, session.startPosition("BV1", part) { 0 })
    }

    @Test fun manualSeekCancelsPendingIntroOrHidesActiveIntroAndProtectsOutroUntilNextPart() = runTest {
        var ends = 0
        val session = session { ends++ }
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 15, skipOutroSec = 10))
        decoder = Playback()
        session.loaded(session.startPosition("BV1", part.copy(durationSec = 0)) { 0 })
        session.onManualSeek()
        session.onPlayback(Playback(durationMs = 60_000))
        assertTrue(seeks.isEmpty())
        session.leavePart()
        session.loaded(session.startPosition("BV1", part) { 0 })
        assertEquals(15, state.value.player.skippedIntroSec)
        session.onManualSeek()
        assertNull(state.value.player.skippedIntroSec)
        val tail = Playback(50_000, 60_000, playing = true)
        repeat(2) { session.onPlayback(tail) }
        assertEquals(0, ends)
        session.leavePart()
        session.onPlayback(tail)
        assertEquals(1, ends)
    }

    @Test fun combinedSkipsLeaveShortVideosIntact() = runTest {
        var ends = 0
        val session = session { ends++ }
        for ((duration, intro, outro) in listOf(Triple(60, 30, 30), Triple(200, 120, 90))) {
            state.value = state.value.copy(settings = AppSettings(skipIntroSec = intro, skipOutroSec = outro))
            assertEquals(0L, session.startPosition("BV1", part.copy(durationSec = duration)) { 0 })
            val tail = Playback((duration - outro) * 1_000L, duration * 1_000L, playing = true)
            assertFalse(session.onPlayback(tail))
            assertFalse(session.onPlayback(tail.copy(positionMs = tail.durationMs - 1)))
            assertEquals(0, ends)
            session.leavePart()
        }
        assertTrue(seeks.isEmpty())
    }

    @Test fun combinedSkipsAllowExactlyThirtySecondsOfBody() = runTest {
        var ends = 0
        val session = session { ends++ }
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 120, skipOutroSec = 90))
        assertEquals(120_000L, session.startPosition("BV1", part.copy(durationSec = 240)) { 0 })
        assertFalse(session.onPlayback(Playback(149_999, 240_000, playing = true)))
        assertEquals(0, ends)
        assertTrue(session.onPlayback(Playback(150_000, 240_000, playing = true)))
        assertEquals(1, ends)
        session.leavePart()
    }

    @Test fun unknownDurationChecksBothSkipsOnFirstDecoderSample() = runTest {
        var ends = 0
        val session = session { ends++ }
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 30, skipOutroSec = 30))
        val start = session.startPosition("BV1", part.copy(durationSec = 0)) { 0 }
        assertEquals(0L, start)
        session.loaded(start)
        assertTrue(seeks.isEmpty())
        assertNull(state.value.player.skippedIntroSec)
        assertFalse(session.onPlayback(decoder.copy(positionMs = 30_000, playing = true)))
        assertEquals(0, ends)
        session.leavePart()
    }

    @Test fun pendingIntroUsesTheSameSettingsForTargetAndBodyLimit() = runTest {
        val session = session()
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 30, skipOutroSec = 15))
        val start = session.startPosition("BV1", part.copy(durationSec = 0)) { 0 }
        state.value = state.value.copy(settings = state.value.settings.copy(skipIntroSec = 15))
        session.loaded(start)
        assertEquals(listOf(15_000L), seeks)
        assertEquals(15, state.value.player.skippedIntroSec)
    }

    @Test fun shortVideosNeverSkipAndOutroRequiresPlaybackAtInclusiveBoundaryWithoutFullAbLoop() = runTest {
        var ends = 0
        val session = session { ends++ }
        state.value = state.value.copy(settings = AppSettings(skipIntroSec = 30, skipOutroSec = 30))
        assertEquals(0L, session.startPosition("BV1", part.copy(durationSec = 89)) { 0 })
        val tail = Playback(60_000, 90_000, playing = true)
        session.onPlayback(tail.copy(durationMs = 89_999))
        session.onPlayback(tail.copy(positionMs = 59_999))
        session.onPlayback(tail.copy(playing = false))
        state.value = state.value.copy(player = initial.copy(abLoopStartMs = 2_000, abLoopEndMs = 38_000))
        session.onPlayback(tail)
        assertEquals(0, ends)
        state.value = state.value.copy(player = initial.copy(abLoopStartMs = 2_000))
        repeat(2) { session.onPlayback(tail) }
        assertEquals(1, ends)
        assertEquals("已跳过片尾", state.value.player.toastMessage)
        session.leavePart()
    }

    @Test fun cancellingNaturalCountdownProtectsTheRestOfThisPartEvenIfOutroIsEnabledLater() = runTest {
        var ends = 0
        val session = session { ends++ }
        session.onEnded { fail() }
        runCurrent()
        assertEquals(5, state.value.player.upNextCountdownSec)
        session.cancelUpNext()
        state.value = state.value.copy(settings = AppSettings(skipOutroSec = 10))
        session.onPlayback(Playback(20_000, 60_000, playing = true))
        session.onPlayback(Playback(55_000, 60_000, playing = true))
        advanceTimeBy(6_000)
        assertEquals(0, ends)
        assertTrue(opened.isEmpty())
        session.leavePart()
    }
}
