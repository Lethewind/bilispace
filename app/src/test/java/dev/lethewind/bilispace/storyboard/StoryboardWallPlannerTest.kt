package dev.lethewind.bilispace.storyboard

import dev.lethewind.bilispace.model.VideoChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryboardWallPlannerTest {
    private val hour = 3_600_000L
    private val chapters = listOf(VideoChapter("开场", 0, 600), VideoChapter("测试", 600, 2000), VideoChapter("结尾", 2000, 3600))
    private val energy = List(64) { if (it == 20 || it == 50) 1f else 0.1f }

    private fun assertCovers(moments: List<StoryboardMoment>, duration: Long) {
        val times = moments.map { it.timeMs }
        assertEquals(times.sorted().distinct(), times)
        assertEquals(0L, times.first())
        assertTrue(times.all { it < duration })
        val widest = (times.drop(1) + duration).zip(times).maxOf { (end, start) -> end - start }
        assertTrue("Gap of $widest ms", widest <= duration / times.size * 2)
    }

    @Test fun longVideosGetTwentyFourToFortyFramesAroundChaptersAndPeaks() {
        for (duration in listOf(600_000L, 1_800_000L, hour, 4 * hour)) {
            val moments = StoryboardWallPlanner.plan(duration, chapters, energy, hasFrames = true)
            assertTrue("$duration → ${moments.size}", moments.size in 24..40)
            assertCovers(moments, duration)
        }
        val moments = StoryboardWallPlanner.plan(hour, chapters, energy, hasFrames = true)
        assertEquals(40, moments.size)
        assertEquals(listOf(0L, 600_000L, 2_000_000L),
            moments.filter { it.source == StoryboardSource.CHAPTER }.map { it.timeMs })
        assertEquals(listOf(hour * 20 / 64, hour * 50 / 64),
            moments.filter { it.source == StoryboardSource.HIGH_ENERGY }.map { it.timeMs })
        assertEquals("测试", moments.last { it.timeMs <= 700_000L }.chapterTitle)
    }

    @Test fun withoutThumbnailsTheWallIsSmaller() {
        val plain = StoryboardWallPlanner.plan(hour, chapters, emptyList(), hasFrames = false)
        assertTrue(plain.size in 12..24)
        assertCovers(plain, hour)
        assertTrue(plain.any { it.source == StoryboardSource.CHAPTER })
        val bare = StoryboardWallPlanner.plan(hour, emptyList(), emptyList(), hasFrames = false)
        assertTrue(bare.all { it.source == StoryboardSource.EVEN && it.chapterTitle.isEmpty() })
        assertCovers(bare, hour)
    }

    @Test fun edgesDoNotBreakThePlan() {
        assertTrue(StoryboardWallPlanner.plan(0, chapters, energy, true).isEmpty())
        assertTrue(StoryboardWallPlanner.plan(-1, chapters, energy, true).isEmpty())
        assertEquals(1, StoryboardWallPlanner.plan(500, chapters, energy, true).size)
        assertEquals(10, StoryboardWallPlanner.plan(20_000, emptyList(), emptyList(), true).size)
        val many = (0 until 200).map { VideoChapter("c$it", it * 18, (it + 1) * 18) }
        val crowded = StoryboardWallPlanner.plan(hour, many, energy, true)
        assertEquals(40, crowded.size)
        assertTrue("Chapters must span the video", crowded.last().timeMs > hour * 9 / 10)
        val outside = listOf(VideoChapter("早", -5, 0), VideoChapter("晚", 9_999, 10_000))
        assertCovers(StoryboardWallPlanner.plan(hour, outside, listOf(1f, 1f), true), hour)
    }

    @Test fun hitsLightTheCardThatCoversThemAndKeepTheSentenceStart() {
        val moments = listOf(0L, 100_000L, 200_000L).map { StoryboardMoment(it, StoryboardSource.EVEN) }
        val hits = listOf(
            SearchHit(130_000, "章节：价格", 10, fromChapter = true),
            SearchHit(150_000, "价格", 10),
            SearchHit(152_000, "价格", 10),
            SearchHit(180_000, "售价", 6),
        )
        val cards = StoryboardWallPlanner.cards(moments, hits)
        assertEquals(listOf(null, 150_000L, null), cards.map { it.hit?.timeMs })
        assertEquals(listOf(0L, 150_000L, 200_000L), cards.map { it.targetMs })
        assertEquals(2, cards[1].moreHits)
        val only = StoryboardWallPlanner.hitCards(moments, hits)
        assertEquals(listOf(130_000L, 150_000L, 180_000L), only.map { it.targetMs })
        assertTrue(StoryboardWallPlanner.cards(emptyList(), hits).isEmpty())
        assertTrue(StoryboardWallPlanner.hitCards(moments, emptyList()).isEmpty())
    }
}
