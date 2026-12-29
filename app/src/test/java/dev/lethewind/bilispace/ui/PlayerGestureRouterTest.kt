package dev.lethewind.bilispace.ui

import dev.lethewind.bilispace.model.VideoChapter
import org.junit.Assert.*
import org.junit.Test

class PlayerGestureRouterTest {
    private fun router(x: Float = 500f, time: Long = 50_000, duration: Long = 600_000, width: Int = 1000) =
        PlayerGestureRouter(x, width, 500, 24f, time, duration, .8f, .4f)

    @Test fun chapterPreviewUsesHalfOpenIntervalsAndLeavesGapsEmpty() {
        val chapters = listOf(VideoChapter("片头", 1, 3), VideoChapter("正文", 3, 5), VideoChapter("结尾", 8, 10))
        assertNull(chapters.chapterAt(999))
        assertEquals("片头", chapters.chapterAt(2_999)?.title)
        assertEquals("正文", chapters.chapterAt(3_000)?.title)
        assertNull(chapters.chapterAt(5_000))
        assertNull(chapters.chapterAt(10_000))
    }

    @Test fun deadZoneDiagonalAndAxisLock() {
        val gesture = router(100f)
        gesture.move(24f, -2f)
        assertEquals(DragAxis.PENDING, gesture.axis)
        gesture.move(30f, -29f)
        assertEquals(DragAxis.PENDING, gesture.axis)
        gesture.move(45f, -30f)
        assertEquals(DragAxis.SEEK, gesture.axis)
        gesture.move(100f, -230f)
        assertEquals(DragAxis.SEEK, gesture.axis)
        assertEquals(62_000L, gesture.targetMs)
        assertNull(gesture.level)
        val diagonal = router()
        diagonal.move(49f, 50f)
        diagonal.move(500f, 0f)
        assertEquals(DragAxis.REJECTED, diagonal.axis)
        assertNull(diagonal.finish(false))
    }

    @Test fun seekSpanClampAndSingleCommit() {
        val g = router()
        g.move(500f, 0f)
        assertEquals(110_000L, g.finish(false))
        assertNull(g.finish(false))
        val short = router(time = 15_000, duration = 30_000)
        short.move(-250f, 0f)
        assertEquals(7500L, short.targetMs)
        short.move(-700f, 0f)
        assertEquals(0L, short.targetMs)
        short.move(900f, 0f)
        assertEquals(30_000L, short.finish(false))
    }

    @Test fun seekCancelReturnAndMinimum() {
        val g = router()
        g.move(-100f, 0f)
        assertNull(g.finish(true))
        assertNull(g.targetMs)
        assertNull(g.finish(false))
        for (dx in listOf(0f, 7f, -8f)) {
            val back = router()
            back.move(250f, 0f)
            back.move(dx, 0f)
            assertNull(back.finish(false))
        }
        val exact = router(time = 1000)
        exact.move(-100f, 0f)
        assertEquals(0L, exact.finish(false))
    }

    @Test fun upwardReleaseCancelsSeekAndReturningToTrackRearmsIt() {
        val cancel = router()
        cancel.move(250f, 0f)
        cancel.move(250f, -100f)
        assertNull(cancel.finish(false))
        assertNull(cancel.targetMs)
        val resume = router()
        resume.move(250f, 0f)
        resume.move(250f, -100f)
        resume.move(250f, -10f)
        assertEquals(80_000L, resume.finish(false))
    }

    @Test fun unknownOrInvalidInputsNeverCommit() {
        for (g in listOf(router(duration = 0), router(width = 0))) {
            g.move(350f, 0f)
            assertNull(g.targetMs)
            assertNull(g.finish(false))
        }
        val invalid = router()
        invalid.move(40f, 0f)
        invalid.move(Float.NaN, 0f)
        assertNull(invalid.finish(false))
    }

    @Test fun brightnessStaysBoundToStartAndRollsBack() {
        val g = router(299f)
        g.move(0f, 175f)
        assertEquals(DragAxis.BRIGHTNESS, g.axis)
        assertEquals(.3f, g.level!!, .0001f)
        g.move(600f, -350f)
        assertEquals(1f, g.level)
        assertNull(g.finish(true))
        assertEquals(.8f, g.level)
        assertEquals(.45f, dimAlpha(-1f))
        assertEquals(0f, dimAlpha(1f))
        assertEquals(.225f, dimAlpha(.5f))
    }

    @Test fun volumeClampAndCancel() {
        val g = router(700f)
        g.move(0f, -175f)
        assertEquals(DragAxis.VOLUME, g.axis)
        assertEquals(.9f, g.level!!, .0001f)
        g.move(0f, 400f)
        assertEquals(0f, g.level)
        g.finish(true)
        assertEquals(.4f, g.level)
        assertEquals(2f, holdSpeed(2f, 12f, 400, 12f))
        assertEquals(2.25f, holdSpeed(2f, -50f, 400, 12f))
        assertEquals(3f, holdSpeed(2f, -500f, 400, 12f))
        assertEquals(.5f, holdSpeed(3f, 500f, 400, 12f))
        assertEquals(2f, holdSpeed(2f, Float.NaN, 400, 12f))
        assertEquals(2f, holdSpeed(2f, -500f, 0, 12f))
    }

    @Test fun centerDoesNotAcceptVerticalDrags() {
        for (x in listOf(300f, 500f, 699f)) {
            val g = router(x)
            g.move(0f, 125f)
            g.move(350f, 0f)
            assertEquals(DragAxis.REJECTED, g.axis)
            assertNull(g.level)
            assertNull(g.finish(false))
        }
    }

    @Test fun doubleTapThirdsAndBounds() {
        assertEquals(CanvasZone.BACK, doubleTapZone(.33f))
        assertEquals(CanvasZone.PLAY, doubleTapZone(1f / 3))
        assertEquals(CanvasZone.FORWARD, doubleTapZone(2f / 3))
        assertNull(CanvasZone.PLAY.seekTarget(10, 100))
        assertNull(CanvasZone.FORWARD.seekTarget(10, 0))
        assertEquals(0L, CanvasZone.BACK.seekTarget(3000, 20000))
        assertEquals(20000L, CanvasZone.FORWARD.seekTarget(15000, 20000))
        assertEquals(5000L, CanvasZone.BACK.seekTarget(15000, 20000))
    }

    @Test fun likeThresholdCancellationAndOneShot() {
        assertEquals(LikeAction.LIKE, LikeHold(100).advance(260, released = true))
        val system = LikeHold(downMs = 100, timeoutMs = 500)
        assertNull(system.advance(599))
        assertEquals(LikeAction.TRIPLE, system.advance(600))
        assertNull(system.advance(600, released = true))
        val hold = LikeHold(100)
        assertEquals(.5f, hold.progress(450))
        assertNull(hold.advance(799))
        assertEquals(LikeAction.TRIPLE, hold.advance(800))
        assertNull(hold.advance(820, released = true))
        assertEquals(LikeAction.TRIPLE, LikeHold(0).advance(700, released = true))
        val aborted = LikeHold(0)
        assertNull(aborted.advance(699, released = true))
        assertNull(aborted.advance(710))
        val cancelled = LikeHold(0)
        assertNull(cancelled.advance(100, cancelled = true))
        assertNull(cancelled.advance(900, released = true))
    }
}
