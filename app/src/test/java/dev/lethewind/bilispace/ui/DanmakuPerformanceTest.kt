package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.ui.unit.IntSize
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DanmakuPerformanceTest {

    private fun newEngine(
        startMs: Long = 0L,
        viewport: IntSize = IntSize(1920, 1080),
        startNanos: Long = 1_000_000_000L,
    ): DanmakuEngine = DanmakuEngine().apply {
        this.viewport = viewport
        onPositionReported(startMs, startNanos)
        clock.setPlayback(playing = true, playbackSpeed = 1f, nowNanos = startNanos)
    }

    @Test fun liveAndPausedResizeRemeasuresActiveLinesWithoutRestartingOrStackingThem() {
        for (protect in listOf(false, true)) {
            val engine = newEngine()
            val settings = DanmakuSettings(protectPicture = protect, fontScale = .8f)
            val items = listOf(DanmakuMode.SCROLL, DanmakuMode.SCROLL, DanmakuMode.TOP, DanmakuMode.BOTTOM)
                .mapIndexed { i, mode -> DanmakuItem(i + 1L, 0, mode, 25, 0xffffff, "在屏弹幕$i") }
            engine.setSource(items)
            engine.step(1_000_000_000, settings, 2f, 1f)
            engine.step(4_000_000_000, settings.copy(fontScale = 1f), 2f, 1f)
            assertEquals(3_000L, engine.currentDisplayMs)
            assertTrue(engine.activeSnapshots().all { it.textSizePx == 44f })
            engine.clock.setPlayback(false, 1f, 4_000_000_000)
            for (scale in listOf(1.25f, .8f, 1f)) {
                engine.step(6_000_000_000, settings.copy(fontScale = scale), 2f, 1f)
                val rows = engine.activeSnapshots()
                assertEquals(items, engine.activeItems)
                assertEquals(3_000L, engine.currentDisplayMs)
                assertTrue(rows.all { it.startMs == 0L && it.textSizePx == 44f * scale })
                assertEquals(2, engine.occupiedScrollTrackCount())
                assertEquals(items.size, engine.emittedIdCount)
            }
            engine.clock.setPlayback(true, 1f, 6_000_000_000)
            engine.step(7_100_000_000, settings, 2f, 1f)
            assertEquals(items.take(2), engine.activeItems)
            engine.step(11_100_000_000, settings, 2f, 1f)
            assertTrue(engine.activeItems.isEmpty())
        }
    }

    @Test fun protectedRowsShareSpaceRespectBothSafeBandsAndReflowOnResize() {
        val engine = newEngine()
        val settings = DanmakuSettings(displayAreaFraction = 1f, protectPicture = true, maxOnScreen = 12)
        val items = List(300) { i ->
            DanmakuItem(i + 1L, 0, DanmakuMode.entries[i % 3], 64, 0xffffff, "弹幕$i", isSelf = i > 150)
        }
        engine.setSource(items)
        fun frame(w: Int, h: Int) {
            engine.viewport = IntSize(w, h)
            engine.step(1_000_000_000, settings, 1f, 1f)
            val rows = engine.activeSnapshots()
            assertTrue(rows.size <= 12)
            assertEquals(rows.size, rows.distinctBy { it.track }.size)
            for (row in rows) {
                val top = row.baselineY - 1.1f * row.textSizePx
                val bottom = row.baselineY + .4f * row.textSizePx
                assertTrue(top >= 0 && (bottom <= .42f * h || top >= .60f * h && bottom <= .78f * h))
            }
        }
        engine.step(1_000_000_000, settings.copy(protectPicture = false), 1f, 1f)
        frame(1920, 1080)
        val rows = engine.activeSnapshots()
        assertEquals(setOf(.9f, .68f, .52f), rows.map { it.alphaFactor }.toSet())
        assertTrue(rows.count { it.item.mode == DanmakuMode.BOTTOM } <= 2)
        assertTrue(rows.count { it.item.mode == DanmakuMode.TOP } <= 3)
        frame(960, 540)
        frame(100, 50)
        assertTrue(engine.activeItems.isEmpty())
    }

    @Test fun protectedScrollRejectsCatchUpAndReleasesLanesAfterSeek() {
        val engine = newEngine(viewport = IntSize(640, 200))
        val settings = DanmakuSettings(protectPicture = true, displayAreaFraction = 1f)
        val first = DanmakuItem(1, 0, DanmakuMode.SCROLL, 25, 0xffffff, "短")
        engine.setSource(listOf(first, first.copy(id = 2, timeMs = 800, text = "很长".repeat(200)),
            first.copy(id = 3, timeMs = 20_000)))
        engine.step(1_000_000_000, settings, 1f, 1f)
        engine.step(1_800_000_000, settings, 1f, 1f)
        assertEquals(listOf(1L), engine.activeItems.map { it.id })
        engine.onPositionReported(20_000, 2_000_000_000)
        engine.step(2_000_000_000, settings, 1f, 1f)
        assertEquals(listOf(3L), engine.activeItems.map { it.id })
    }

    @Test
    fun highDensityScrollTopBottomAvoidCollisionsAndExpandTrackArrays() {
        // Tall viewport + small fontScale forces trackCount > 16 to verify automatic track array expansion.
        val viewport = IntSize(1920, 2400)
        val settings = DanmakuSettings(
            enabled = true,
            fontScale = 0.7f,
            displayAreaFraction = 1f,
            maxOnScreen = 160,
            showTop = true,
            showBottom = true,
        )
        val engine = newEngine(startMs = 0L, viewport = viewport)
        val items = ArrayList<DanmakuItem>(600)
        var id = 1L
        for (wave in 0 until 20) {
            val baseMs = wave * 350L
            for (k in 0 until 20) {
                val text = when (k % 4) {
                    0 -> "短"
                    1 -> "中等长度弹幕内容测试"
                    2 -> "这是一条非常非常长的滚动弹幕用来验证追尾碰撞检测不会重叠"
                    else -> "2333333333"
                }
                items += DanmakuItem(
                    id = id++,
                    timeMs = baseMs + (k * 10L),
                    mode = DanmakuMode.SCROLL,
                    fontSize = if (k % 3 == 0) 32 else 25,
                    colorRgb = 0xFFFFFF,
                    text = text,
                )
            }
            for (k in 0 until 5) {
                items += DanmakuItem(
                    id = id++,
                    timeMs = baseMs + k * 20L,
                    mode = DanmakuMode.TOP,
                    fontSize = 25,
                    colorRgb = 0x00AEEC,
                    text = "顶部弹幕 $wave-$k",
                )
                items += DanmakuItem(
                    id = id++,
                    timeMs = baseMs + k * 20L,
                    mode = DanmakuMode.BOTTOM,
                    fontSize = 25,
                    colorRgb = 0xFB7299,
                    text = "底部弹幕 $wave-$k",
                )
            }
        }
        items.sortBy { it.timeMs }
        engine.setSource(items)

        var maxTrackSeen = -1
        var sawScroll = false
        var sawTop = false
        var sawBottom = false
        val width = viewport.width.toFloat()

        for (frame in 0..240) {
            val nowNanos = 1_000_000_000L + frame * 50_000_000L
            engine.step(nowNanos, settings, density = 1.5f, fontScale = 1f)
            val nowMs = engine.currentDisplayMs
            val snapshots = engine.activeSnapshots()

            // Verify TOP and BOTTOM never have two non-self entries on the same track.
            val topTracks = HashSet<Int>()
            val bottomTracks = HashSet<Int>()
            val scrollByTrack = HashMap<Int, MutableList<DanmakuEngine.ActiveSnapshot>>()

            for (snap in snapshots) {
                maxTrackSeen = maxOf(maxTrackSeen, snap.track)
                when (snap.item.mode) {
                    DanmakuMode.TOP -> {
                        sawTop = true
                        assertTrue("Duplicate TOP track ${snap.track} at ${nowMs}ms", topTracks.add(snap.track))
                    }
                    DanmakuMode.BOTTOM -> {
                        sawBottom = true
                        assertTrue("Duplicate BOTTOM track ${snap.track} at ${nowMs}ms", bottomTracks.add(snap.track))
                    }
                    DanmakuMode.SCROLL -> {
                        sawScroll = true
                        scrollByTrack.getOrPut(snap.track) { ArrayList() }.add(snap)
                    }
                }
            }

            // Verify SCROLL items on the same track never overlap horizontally.
            for ((track, entries) in scrollByTrack) {
                if (entries.size < 2) continue
                entries.sortBy { it.startMs }
                for (i in 0 until entries.lastIndex) {
                    val earlier = entries[i]
                    val later = entries[i + 1]
                    val earlierTail = earlier.x(nowMs, width) + earlier.textWidth
                    val laterHead = later.x(nowMs, width)
                    assertTrue(
                        "Scroll overlap on track $track at ${nowMs}ms: earlierTail=$earlierTail > laterHead=$laterHead",
                        earlierTail <= laterHead + 0.5f,
                    )
                }
            }
        }

        assertTrue("Expected SCROLL danmaku to emit", sawScroll)
        assertTrue("Expected TOP danmaku to emit", sawTop)
        assertTrue("Expected BOTTOM danmaku to emit", sawBottom)
        assertTrue("Expected track array expansion past 16 tracks (maxTrackSeen=$maxTrackSeen)", maxTrackSeen >= 16)
    }

    @Test
    fun retiredItemsReleaseTrackSlotsForImmediateReuse() {
        val viewport = IntSize(1920, 400)
        val settings = DanmakuSettings(
            enabled = true,
            displayAreaFraction = 0.5f,
            maxOnScreen = 64,
            showTop = true,
            showBottom = true,
        )
        val engine = newEngine(startMs = 0L, viewport = viewport)
        val firstWave = listOf(
            DanmakuItem(1L, 0L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "滚动首波"),
            DanmakuItem(2L, 0L, DanmakuMode.TOP, 25, 0xFFFFFF, "顶部首波"),
            DanmakuItem(3L, 0L, DanmakuMode.BOTTOM, 25, 0xFFFFFF, "底部首波"),
            // Second wave after FIXED_DURATION_MS (4s) and SCROLL_DURATION_MS (8s).
            DanmakuItem(4L, 4_200L, DanmakuMode.TOP, 25, 0xFFFFFF, "顶部复用"),
            DanmakuItem(5L, 4_200L, DanmakuMode.BOTTOM, 25, 0xFFFFFF, "底部复用"),
            DanmakuItem(6L, 8_200L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "滚动复用"),
        )
        engine.setSource(firstWave)

        // Emit first wave at t = 0ms.
        // SCROLL takes track 0; TOP avoids active SCROLL on track 0 so they never overlap on row 0.
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        val wave1 = engine.activeSnapshots().associateBy { it.item.id }
        assertEquals(0, wave1.getValue(1L).track)
        assertEquals(1, wave1.getValue(2L).track)
        assertEquals(0, wave1.getValue(3L).track)
        assertEquals(1, engine.occupiedScrollTrackCount())
        assertEquals(1, engine.occupiedTopTrackCount())
        assertEquals(1, engine.occupiedBottomTrackCount())

        // At t = 4,100ms, TOP and BOTTOM from wave 1 retire and release their tracks while SCROLL is still flying.
        engine.step(1_000_000_000L + 4_100_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(1, engine.occupiedScrollTrackCount())
        assertEquals(0, engine.occupiedTopTrackCount())
        assertEquals(0, engine.occupiedBottomTrackCount())

        // At t = 4,200ms, new TOP avoids still-crossing SCROLL on track 0 and reuses freed track 1; BOTTOM reuses track 0.
        engine.step(1_000_000_000L + 4_200_000_000L, settings, density = 2f, fontScale = 1f)
        val wave2Fixed = engine.activeSnapshots().associateBy { it.item.id }
        assertEquals(1, wave2Fixed.getValue(4L).track)
        assertEquals(0, wave2Fixed.getValue(5L).track)

        // At t = 8,100ms, SCROLL from wave 1 retires and releases track 0.
        engine.step(1_000_000_000L + 8_100_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(0, engine.occupiedScrollTrackCount())

        // At t = 8,200ms, new SCROLL immediately reuses track 0.
        engine.step(1_000_000_000L + 8_200_000_000L, settings, density = 2f, fontScale = 1f)
        val wave2Scroll = engine.activeSnapshots().associateBy { it.item.id }
        assertEquals(0, wave2Scroll.getValue(6L).track)
        assertEquals(1, engine.occupiedScrollTrackCount())
    }

    @Test
    fun longPlaybackOverTenThousandItemsKeepsEmittedIdsBoundedWithoutDuplicates() {
        val totalItems = 12_000
        val stepIntervalMs = 250L
        val spacingMs = 150L // 12,000 * 150ms = 1,800,000ms (30-minute video)
        val settings = DanmakuSettings(
            enabled = true,
            displayAreaFraction = 0.75f,
            maxOnScreen = 64,
            showTop = true,
            showBottom = true,
        )
        val source = List(totalItems) { index ->
            val mode = when (index % 10) {
                0 -> DanmakuMode.TOP
                1 -> DanmakuMode.BOTTOM
                else -> DanmakuMode.SCROLL
            }
            DanmakuItem(
                id = index.toLong() + 1L,
                timeMs = index * spacingMs,
                mode = mode,
                fontSize = 25,
                colorRgb = 0xFFFFFF,
                text = "弹幕 #$index",
            )
        }

        val engine = newEngine(startMs = 0L)
        engine.setSource(source)

        val seenOnScreen = HashSet<Long>(totalItems)
        var previousActiveIds = emptySet<Long>()
        var peakEmittedIds = 0
        var duplicateReappearances = 0

        val endTimeMs = (totalItems - 1) * spacingMs + 15_000L
        var videoMs = 0L
        while (videoMs <= endTimeMs) {
            val nowNanos = 1_000_000_000L + videoMs * 1_000_000L
            engine.step(nowNanos, settings, density = 2f, fontScale = 1f)
            peakEmittedIds = maxOf(peakEmittedIds, engine.emittedIdCount)

            val currentActiveIds = HashSet<Long>(engine.activeItems.size * 2)
            for (item in engine.activeItems) {
                currentActiveIds.add(item.id)
                if (item.id !in previousActiveIds) {
                    if (!seenOnScreen.add(item.id)) {
                        duplicateReappearances++
                    }
                }
            }
            previousActiveIds = currentActiveIds
            videoMs += stepIntervalMs
        }

        assertEquals("No danmaku may ever be emitted twice during sequential playback", 0, duplicateReappearances)
        assertTrue("Expected most danmaku to appear during 30-minute playback (${seenOnScreen.size})", seenOnScreen.size > 10_000)
        assertTrue(
            "emittedIds must stay bounded well below totalItems (peak=$peakEmittedIds, cap=${DanmakuEngine.MAX_EMITTED_IDS})",
            peakEmittedIds <= DanmakuEngine.MAX_EMITTED_IDS,
        )
        assertEquals("All active danmaku should have retired after end of video", 0, engine.activeItems.size)
        assertEquals("emittedIds should drain cleanly after retention window passes", 0, engine.emittedIdCount)
    }

    @Test
    fun extremeSingleTimestampBurstRespectsEmittedIdsCapacityCap() {
        val settings = DanmakuSettings(enabled = true, maxOnScreen = 48)
        val source = List(3_000) { i ->
            DanmakuItem(i.toLong() + 1L, 1_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "高能弹幕$i")
        }
        val engine = newEngine(startMs = 1_000L)
        engine.setSource(source)
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)

        assertTrue(
            "emittedIds must be capped even under a 3,000-item single-frame burst (actual=${engine.emittedIdCount})",
            engine.emittedIdCount <= DanmakuEngine.MAX_EMITTED_IDS + engine.activeItems.size,
        )
    }

    @Test
    fun seekResetsActiveTrackSlotsAndEmittedWindowCompletely() {
        val settings = DanmakuSettings(enabled = true, maxOnScreen = 48, showTop = true, showBottom = true)
        val source = listOf(
            DanmakuItem(1L, 5_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "5秒滚动"),
            DanmakuItem(2L, 5_000L, DanmakuMode.TOP, 25, 0xFFFFFF, "5秒顶部"),
            DanmakuItem(3L, 5_000L, DanmakuMode.BOTTOM, 25, 0xFFFFFF, "5秒底部"),
            DanmakuItem(4L, 60_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "60秒滚动"),
        )
        val engine = newEngine(startMs = 5_000L)
        engine.setSource(source)
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)

        assertEquals(setOf(1L, 2L, 3L), engine.activeItems.map { it.id }.toSet())
        assertTrue(engine.emittedIdCount >= 3)
        assertEquals(1, engine.occupiedScrollTrackCount())
        assertEquals(1, engine.occupiedTopTrackCount())
        assertEquals(1, engine.occupiedBottomTrackCount())

        // Forward seek > SEEK_THRESHOLD_MS (1.2s) triggers a hard reset.
        val seekForwardNanos = 1_100_000_000L
        engine.onPositionReported(60_000L, seekForwardNanos)
        assertTrue(engine.activeItems.isEmpty())
        assertEquals(0, engine.emittedIdCount)
        assertEquals(0, engine.occupiedScrollTrackCount())
        assertEquals(0, engine.occupiedTopTrackCount())
        assertEquals(0, engine.occupiedBottomTrackCount())

        engine.step(seekForwardNanos, settings, density = 2f, fontScale = 1f)
        assertEquals(listOf(4L), engine.activeItems.map { it.id })

        // Backward seek back to 5,000ms resets again and allows the 5s items to replay cleanly.
        val seekBackNanos = 1_500_000_000L
        engine.onPositionReported(5_000L, seekBackNanos)
        assertTrue(engine.activeItems.isEmpty())
        assertEquals(0, engine.emittedIdCount)

        engine.step(seekBackNanos, settings, density = 2f, fontScale = 1f)
        assertEquals(setOf(1L, 2L, 3L), engine.activeItems.map { it.id }.toSet())
    }

    @Test
    fun selfPostDisplaysEvenWhenAllTracksAndMaxOnScreenAreFullAndNeverReEchoesAfterPrune() {
        // Height=260, area=0.5, density=2 -> lineHeight=58.08 -> exactly 2 SCROLL, 2 TOP, 2 BOTTOM tracks.
        val viewport = IntSize(1280, 260)
        val settings = DanmakuSettings(
            enabled = true,
            displayAreaFraction = 0.5f,
            maxOnScreen = 6,
            showTop = true,
            showBottom = true,
        )
        val engine = newEngine(startMs = 2_000L, viewport = viewport)
        val crowd = listOf(
            DanmakuItem(1L, 2_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "占满滚动轨道一二三四五六"),
            DanmakuItem(2L, 2_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "占满滚动轨道七八九十十一"),
            DanmakuItem(3L, 2_000L, DanmakuMode.TOP, 25, 0xFFFFFF, "占满顶部轨道一"),
            DanmakuItem(4L, 2_000L, DanmakuMode.TOP, 25, 0xFFFFFF, "占满顶部轨道二"),
            DanmakuItem(5L, 2_000L, DanmakuMode.BOTTOM, 25, 0xFFFFFF, "占满底部轨道一"),
            DanmakuItem(6L, 2_000L, DanmakuMode.BOTTOM, 25, 0xFFFFFF, "占满底部轨道二"),
        )
        engine.setSource(crowd)
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(6, engine.activeItems.size)
        assertEquals(2, engine.occupiedScrollTrackCount())
        assertEquals(2, engine.occupiedTopTrackCount())
        assertEquals(2, engine.occupiedBottomTrackCount())

        // Incrementally append self posts for SCROLL, TOP, BOTTOM while all tracks & maxOnScreen are full.
        val selfScroll = DanmakuItem(-10L, 2_000L, DanmakuMode.SCROLL, 25, 0xFB7299, "我的滚动弹幕", isSelf = true)
        val selfTop = DanmakuItem(-11L, 2_000L, DanmakuMode.TOP, 25, 0xFB7299, "我的顶部弹幕", isSelf = true)
        val selfBottom = DanmakuItem(-12L, 2_000L, DanmakuMode.BOTTOM, 25, 0xFB7299, "我的底部弹幕", isSelf = true)
        val withSelf = crowd + listOf(selfScroll, selfTop, selfBottom)

        engine.step(1_400_000_000L, settings, density = 2f, fontScale = 1f)
        engine.setSource(withSelf)
        engine.step(1_450_000_000L, settings, density = 2f, fontScale = 1f)

        val snapshots = engine.activeSnapshots()
        val activeIds = snapshots.map { it.item.id }.toSet()
        assertTrue("Self SCROLL must display even when tracks & cap are full", -10L in activeIds)
        assertTrue("Self TOP must display even when tracks & cap are full", -11L in activeIds)
        assertTrue("Self BOTTOM must display even when tracks & cap are full", -12L in activeIds)
        assertTrue("Existing flying items must be preserved", 1L in activeIds)
        assertTrue("Forced self posts must land on track 0", snapshots.filter { it.item.isSelf }.all { it.track == 0 })

        // Advance well past retirement + retention window so emittedIds prunes old entries.
        val laterNanos = 1_000_000_000L + 15_000_000_000L
        engine.step(laterNanos, settings, density = 2f, fontScale = 1f)
        assertTrue(engine.activeItems.isEmpty())

        // Simulate toggling a filter off and back on: previously emitted self posts must NOT re-echo.
        engine.setSource(crowd)
        engine.step(laterNanos + 100_000_000L, settings, density = 2f, fontScale = 1f)
        engine.setSource(withSelf)
        engine.step(laterNanos + 200_000_000L, settings, density = 2f, fontScale = 1f)

        val postToggleIds = engine.activeItems.map { it.id }
        assertFalse("Previously emitted self SCROLL must not re-echo", -10L in postToggleIds)
        assertFalse("Previously emitted self TOP must not re-echo", -11L in postToggleIds)
        assertFalse("Previously emitted self BOTTOM must not re-echo", -12L in postToggleIds)
    }

    @Test
    fun forcedShortSelfPostDoesNotMaskLongTrackZeroDanmakuOrDropTailOnEarlyExit() {
        // Single scroll track so track 0 is immediately saturated.
        val viewport = IntSize(1280, 120)
        val slowSettings = DanmakuSettings(
            enabled = true,
            displayAreaFraction = 0.5f,
            maxOnScreen = 32,
            speedMultiplier = 0.75f,
        )
        val engine = newEngine(startMs = 0L, viewport = viewport)
        val longText = "这是一条非常长且入屏很慢的弹幕用来占满零号轨道入口区域一二三四五六七八九十"
        val longItem = DanmakuItem(1L, 0L, DanmakuMode.SCROLL, 25, 0xFFFFFF, longText)
        val shortSelf = DanmakuItem(-2L, 100L, DanmakuMode.SCROLL, 25, 0xFB7299, "短", isSelf = true)
        val follower = DanmakuItem(3L, 1_400L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "后续弹幕")
        val afterSelfRetire = DanmakuItem(4L, 4_800L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "强塞退场后")

        engine.setSource(listOf(longItem, follower, afterSelfRetire))
        engine.step(1_000_000_000L, slowSettings, density = 2f, fontScale = 1f)
        assertEquals(listOf(1L), engine.activeItems.map { it.id })

        // Speed up and incrementally post short self danmaku while track 0 is saturated by the slow long item.
        val fastSettings = slowSettings.copy(speedMultiplier = 1.75f)
        engine.setSource(listOf(longItem, shortSelf, follower, afterSelfRetire))
        engine.step(1_100_000_000L, fastSettings, density = 2f, fontScale = 1f)
        assertEquals(setOf(1L, -2L), engine.activeItems.map { it.id }.toSet())

        // At 1.4s the long item still blocks the right edge; follower must be dropped rather than overlapping it.
        engine.step(2_400_000_000L, fastSettings, density = 2f, fontScale = 1f)
        assertFalse("Follower must not overlap long item masked by forced short self-post", 3L in engine.activeItems.map { it.id })

        // At 4.8s the fast self-post has retired while the slow long item is still alive on track 0.
        engine.step(5_800_000_000L, fastSettings, density = 2f, fontScale = 1f)
        assertEquals(1, engine.occupiedScrollTrackCount())
        assertTrue("Long item must still be flying on track 0", 1L in engine.activeItems.map { it.id })
        assertFalse("Fast self-post must have retired", -2L in engine.activeItems.map { it.id })
    }

    @Test
    fun togglingFilterAfterSeekDoesNotReplayHistoricalSelfDanmakuAtNewTimestamp() {
        val engine = newEngine(startMs = 60_000L)
        val settings = DanmakuSettings(enabled = true, maxOnScreen = 32)
        val normalAt10Min = DanmakuItem(100L, 600_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "十分钟普通弹幕")
        val oldSelfAt1Min = DanmakuItem(-50L, 60_000L, DanmakuMode.SCROLL, 25, 0xFF00AA, "一分钟发过的彩色弹幕", isSelf = true)

        engine.setSource(listOf(oldSelfAt1Min, normalAt10Min))
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertTrue(-50L in engine.activeItems.map { it.id })

        // Seek forward to 10:00 (clears emittedIds).
        engine.onPositionReported(600_000L, 2_000_000_000L)
        engine.step(2_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertFalse(-50L in engine.activeItems.map { it.id })

        // Toggle color filter off (removes oldSelfAt1Min) then back on (re-adds it to same source).
        engine.setSource(listOf(normalAt10Min))
        engine.step(2_100_000_000L, settings, density = 2f, fontScale = 1f)
        engine.setSource(listOf(oldSelfAt1Min, normalAt10Min))
        engine.step(2_200_000_000L, settings, density = 2f, fontScale = 1f)

        assertFalse(
            "Historical self danmaku from 1:00 must not replay immediately at 10:00 after filter toggle",
            -50L in engine.activeItems.map { it.id },
        )
    }

    @Test
    fun topAndScrollDanmakuNeverOverlapBaselineYOnFirstRowInEitherOrder() {
        val viewport = IntSize(1920, 1080)
        val settings = DanmakuSettings(
            enabled = true,
            displayAreaFraction = 0.75f,
            maxOnScreen = 48,
            showTop = true,
            showBottom = false,
        )

        // Case 1: TOP arrives first on row 0, then SCROLL arrives -> SCROLL must skip row 0.
        val engineTopFirst = newEngine(startMs = 0L, viewport = viewport)
        engineTopFirst.setSource(
            listOf(
                DanmakuItem(1L, 0L, DanmakuMode.TOP, 25, 0xFFFFFF, "顶部固定弹幕"),
                DanmakuItem(2L, 100L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "第一条滚动弹幕"),
            ),
        )
        engineTopFirst.step(1_000_000_000L, settings, density = 3f, fontScale = 1f)
        engineTopFirst.step(1_100_000_000L, settings, density = 3f, fontScale = 1f)
        val topFirstSnaps = engineTopFirst.activeSnapshots().associateBy { it.item.id }
        assertEquals(0, topFirstSnaps.getValue(1L).track)
        assertEquals(1, topFirstSnaps.getValue(2L).track)
        assertTrue(
            "TOP and SCROLL baselines must be separated by at least one line height",
            kotlin.math.abs(topFirstSnaps.getValue(2L).baselineY - topFirstSnaps.getValue(1L).baselineY) >=
                topFirstSnaps.getValue(1L).textSizePx,
        )

        // Once TOP retires at 4.1s, a new SCROLL can reclaim row 0 without wasting top space.
        engineTopFirst.setSource(
            listOf(
                DanmakuItem(1L, 0L, DanmakuMode.TOP, 25, 0xFFFFFF, "顶部固定弹幕"),
                DanmakuItem(2L, 100L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "第一条滚动弹幕"),
                DanmakuItem(3L, 4_200L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "顶部消失后回到首行"),
            ),
        )
        engineTopFirst.step(1_000_000_000L + 4_200_000_000L, settings, density = 3f, fontScale = 1f)
        val afterTopRetired = engineTopFirst.activeSnapshots().associateBy { it.item.id }
        assertEquals(0, afterTopRetired.getValue(3L).track)

        // Case 2: SCROLL arrives first on row 0, then TOP arrives while SCROLL crosses screen -> TOP avoids row 0.
        val engineScrollFirst = newEngine(startMs = 0L, viewport = viewport)
        engineScrollFirst.setSource(
            listOf(
                DanmakuItem(10L, 0L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "首行滚动弹幕"),
                DanmakuItem(11L, 100L, DanmakuMode.TOP, 25, 0xFFFFFF, "随后出现的顶部弹幕"),
            ),
        )
        engineScrollFirst.step(1_000_000_000L, settings, density = 3f, fontScale = 1f)
        engineScrollFirst.step(1_100_000_000L, settings, density = 3f, fontScale = 1f)
        val scrollFirstSnaps = engineScrollFirst.activeSnapshots().associateBy { it.item.id }
        assertEquals(0, scrollFirstSnaps.getValue(10L).track)
        assertEquals(1, scrollFirstSnaps.getValue(11L).track)
        assertTrue(
            "SCROLL and TOP baselines must not overlap",
            kotlin.math.abs(scrollFirstSnaps.getValue(11L).baselineY - scrollFirstSnaps.getValue(10L).baselineY) >=
                scrollFirstSnaps.getValue(10L).textSizePx,
        )
    }

    @Test
    fun scrollHorizontalGapAdaptsToDensityFontSizeAndStrokeWidthOnHighDpiScreens() {
        val gap1x = DanmakuEngine.scrollTrackGapPx(baseTextPx = 22f, density = 1f)
        val gap2x = DanmakuEngine.scrollTrackGapPx(baseTextPx = 44f, density = 2f)
        val gap3x = DanmakuEngine.scrollTrackGapPx(baseTextPx = 66f, density = 3f)
        val gap3xLargeFont = DanmakuEngine.scrollTrackGapPx(baseTextPx = 99f, density = 3f)

        assertTrue("1x gap must exceed legacy 24px with stroke allowance ($gap1x)", gap1x > DanmakuEngine.TRACK_GAP_PX)
        assertTrue("2x gap must scale above 1x ($gap2x > $gap1x)", gap2x > gap1x * 1.8f)
        assertTrue("3x Pico high-DPI gap must scale above 2x ($gap3x > $gap2x)", gap3x > gap2x * 1.3f)
        assertTrue("Larger font size must widen gap ($gap3xLargeFont > $gap3x)", gap3xLargeFont > gap3x)

        // On a 3x high-DPI screen with 1 track, consecutive SCROLL items must keep >= gap3x spacing.
        val viewport = IntSize(1920, 120)
        val settings = DanmakuSettings(enabled = true, displayAreaFraction = 1f, maxOnScreen = 16)
        val engine = newEngine(startMs = 0L, viewport = viewport)
        val items = (0..12).map { idx ->
            DanmakuItem(idx + 1L, idx * 400L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "高分屏弹幕测试$idx")
        }
        engine.setSource(items)
        val width = viewport.width.toFloat()
        var verifiedPair = false
        for (frame in 0..120) {
            val nowNanos = 1_000_000_000L + frame * 100_000_000L
            engine.step(nowNanos, settings, density = 3f, fontScale = 1f)
            val nowMs = engine.currentDisplayMs
            val onTrack0 = engine.activeSnapshots().filter { it.track == 0 }.sortedBy { it.startMs }
            for (i in 0 until onTrack0.lastIndex) {
                val earlier = onTrack0[i]
                val later = onTrack0[i + 1]
                val spacing = later.x(nowMs, width) - (earlier.x(nowMs, width) + earlier.textWidth)
                assertTrue(
                    "Expected adaptive gap >= $gap3x on 3x screen, got $spacing",
                    spacing >= gap3x - 1f,
                )
                verifiedPair = true
            }
        }
        assertTrue("Expected at least two consecutive SCROLL danmaku on track 0", verifiedPair)
    }
}
