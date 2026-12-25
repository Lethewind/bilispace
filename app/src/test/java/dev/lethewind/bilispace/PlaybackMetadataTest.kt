package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackMetadataTest {
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject
    private val sheets = """{"image":["//i.hdslb.com/1.jpg","https://i.hdslb.com/2.jpg"],
        "img_x_len":2,"img_y_len":2,"img_x_size":480,"img_y_size":270,"index":[0,5,12,13,23,41]}"""

    @Test fun videoshotUsesRealTimestampsAndRowMajorOffsets() {
        val info = videoshot(obj(sheets))!!
        assertEquals("https://i.hdslb.com/1.jpg", info.imageUrls.first())
        assertEquals(VideoshotFrame(0, 0, 0, 480, 270), info.locateFrame(4999))
        assertEquals(VideoshotFrame(0, 480, 270, 480, 270), info.locateFrame(22999))
        assertEquals(VideoshotFrame(1, 0, 0, 480, 270), info.locateFrame(23000))
        assertEquals(VideoshotFrame(1, 480, 0, 480, 270), info.locateFrame(Long.MAX_VALUE))
    }

    @Test fun repeatedSecondsUseLastSlotIncludingZeroAndAcrossSheets() {
        val info = videoshot(obj(sheets.replace("0,5,12,13,23,41", "0,0,16,33,136,136")))!!
        assertEquals(listOf(0, 0, 16, 33, 136, 136), info.indexSec)
        assertEquals(VideoshotFrame(0, 480, 0, 480, 270), info.locateFrame(0))
        assertEquals(VideoshotFrame(0, 0, 270, 480, 270), info.locateFrame(16_000))
        assertEquals(VideoshotFrame(0, 480, 270, 480, 270), info.locateFrame(135_999))
        assertEquals(VideoshotFrame(1, 480, 0, 480, 270), info.locateFrame(136_000))
    }

    @Test fun missingOrEmptyIndexUsesDurationAndClampsAtEnd() {
        val empty = obj(sheets.replace("0,5,12,13,23,41", ""))
        val info = videoshot(empty)!!
        assertEquals(info, videoshot(JsonObject(empty - "index")))
        assertEquals(VideoshotFrame(0, 0, 0, 480, 270), info.locateFrame(0))
        val timed = info.copy(durationSec = 80)
        assertEquals(VideoshotFrame(1, 0, 0, 480, 270), timed.locateFrame(40_000))
        assertEquals(VideoshotFrame(1, 480, 270, 480, 270), timed.locateFrame(Long.MAX_VALUE))
    }

    @Test fun videoshotRejectsMalformedSheetsWithoutReindexing() {
        assertNull(videoshot(obj(sheets.replace("480", "0"))))
        assertNull(videoshot(obj(sheets.replace("12,13", "13,12"))))
        assertNull(videoshot(obj(sheets.replace("//i.hdslb.com/1.jpg", ""))))
        assertNull(videoshot(obj(sheets))!!.copy(imageUrls = listOf("x")).locateFrame(23000))
        assertNull(VideoshotInfo().locateFrame(0))
    }

    @Test fun prefersHumanChineseThenAiAndFiltersInvalidOrigins() {
        val tracks = subtitleTracks(obj("""{"subtitle":{"subtitles":[
            {"lan":"en","subtitle_url":"//i.hdslb.com/en"},
            {"lan":"ai-zh","subtitle_url":"//aisubtitle.hdslb.com/ai"},
            {"lan":"zh-CN","subtitle_url":"//i.hdslb.com/cc"},
            {"lan":"zh-CN","subtitle_url":"https://example.org/x"}]}}"""))
        assertEquals(listOf("/cc", "/ai", "/en"), tracks.map { it.encodedPath })
        assertTrue(tracks.all { it.isHttps })
    }

    @Test fun cuesSortAndLocateAtInclusiveStartExclusiveEnd() {
        val cues = subtitleCues("""{"body":[{"from":3,"to":"3.25","content":" 第二句 "},
            {"from":1.012,"to":2,"content":"第一句"},{"from":3,"to":3,"content":"零"},
            {"from":1,"to":5,"content":""},{"from":"NaN","to":4,"content":"异常"}]}""")
        assertEquals(2, cues.size)
        assertEquals("", cues.subtitleAt(1011))
        assertEquals("第一句", cues.subtitleAt(1012))
        assertEquals("", cues.subtitleAt(2000))
        assertEquals("第二句", cues.subtitleAt(3249))
        assertEquals("", cues.subtitleAt(3250))
        val timeline = PlaybackTimeline().apply { this.cues = cues }
        assertEquals("", timeline.text(1300, false))
        assertEquals("第一句", timeline.text(1300, true))
    }

    @Test fun sponsorsIgnoreWrongPartNonSkipAndBadRanges() {
        val segments = sponsorSegments("""[
            {"category":"sponsor","segment":[4.25,7.5],"cid":"123","actionType":"skip"},
            {"category":"intro","segment":[0,2]},
            {"category":"sponsor","segment":[0,1],"CID":456},
            {"category":"sponsor","segment":[2,3],"actionType":"mute"},
            {"category":"outro","segment":[7,8]},
            {"category":"sponsor","segment":[-1,2]},
            {"category":"sponsor","segment":[5,4]},
            {"category":"intro","segment":["NaN",5]}]""", 123)
        assertEquals(listOf(SponsorSegment(0, 2000, "intro"), SponsorSegment(4250, 7500)), segments)
    }

    @Test fun skipOnlyOnceUntilExitedAndNeverPastDuration() {
        val timeline = PlaybackTimeline().apply { segments = listOf(SponsorSegment(10, 100)) }
        assertNull(timeline.skip(9, 200, true))
        assertNull(timeline.skip(10, 90, true))
        assertNull(timeline.skip(10, 200, false))
        assertEquals(100L, timeline.skip(10, 200, true)?.toMs)
        assertNull(timeline.skip(11, 200, true))
        assertNull(timeline.skip(100, 200, true))
        assertEquals(100L, timeline.skip(99, 200, true)?.toMs)
    }

    class WritableStage {
        var value = 2
        fun setImmersionLevel(level: Int) { value = level }
    }

    @Test fun stageDimmingRestoresOriginalValueAndBoundsWrites() {
        val manager = WritableStage()
        val stage = StageDimming.connect(manager, 2, 7)!!
        assertTrue(stage.apply(9))
        assertEquals(7, manager.value)
        assertTrue(stage.restore())
        assertEquals(2, manager.value)
    }

    class DeniedStage {
        fun setCurrentImmersionLevel(level: Int) = level < 0
    }

    @Test fun missingReadOnlyAndRejectedManagersFallBack() {
        assertNull(StageDimming.connect(null, 0, 1))
        assertNull(StageDimming.connect(Any(), 0, 1))
        assertNull(StageDimming.connect(WritableStage(), 7, 7))
        assertFalse(StageDimming.connect(DeniedStage(), 0, 1)!!.apply(1))
    }
}
