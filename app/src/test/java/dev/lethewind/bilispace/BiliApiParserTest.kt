package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BiliApiParserTest {
    private val parser = BiliApiParser
    private fun obj(json: String) = Json.parseToJsonElement(json).obj()

    @Test fun cardsFilterAdsAndCleanSearchResults() {
        val rows = Json.parseToJsonElement("""
            [null, {"title":"bad"}, {"goto":"ad","bvid":"ad","title":"ad"},
             {"goto":"live","bvid":"live","title":"live"},
             {"bvid":"spam","title":"ad","ad_info":{"id":8}},
             {"type":"video","bvid":"BV1","aid":"9999999999","pic":"//cover",
              "title":"<em class='keyword'>星空</em> &amp; MR","duration":"1:02:03",
              "play":"1234","author":"作者","video_review":40}]
        """)
        val card = parser.cards(rows).single()
        assertEquals("星空 & MR", card.title)
        assertEquals("https://cover", card.coverUrl)
        assertEquals(9999999999, card.aid)
        assertEquals(3723, card.durationSec)
        assertEquals(1234L, card.playCount)
        assertEquals(40L, card.danmakuCount)
    }

    @Test fun dynamicHistoryAndFavoriteShapes() {
        val dynamic = parser.card(obj("""{"type":"DYNAMIC_TYPE_AV","modules":{
            "module_author":{"mid":"4","name":"up","pub_ts":5},
            "module_dynamic":{"major":{"archive":{"bvid":"BV2","title":"动态","duration_text":"02:10",
            "stat":{"play":"1.5万","danmaku":"23"}}}}}}"""))!!
        assertEquals(15000L, dynamic.playCount)
        assertEquals(130, dynamic.durationSec)
        assertEquals("up", dynamic.authorName)
        val history = parser.card(obj("""{"history":{"bvid":"BV3","cid":9,"oid":8,"business":"archive"},
            "progress":70,"author_name":"作者","title":"历史"}"""))!!
        assertEquals(9L, history.cid)
        assertEquals(70, history.progressSec)
        val favorite = parser.card(obj("""{"bv_id":"BV4","type":2,"title":"收藏",
            "upper":{"name":"收藏作者"},"cnt_info":{"play":13,"danmaku":7}}"""))!!
        assertEquals("收藏作者", favorite.authorName)
        assertEquals(13L, favorite.playCount)
    }

    @Test fun detailSkipsBrokenPagesAndCanUseTopLevelCid() {
        val detail = parser.detail(obj("""{"bvid":"BV1","aid":1,"owner":{"mid":2,"name":"up"},
            "title":"标题","stat":{"like":5},"pages":[null,{"cid":"6","part":"P2","page":2}]}"""))
        assertEquals(6L, detail.parts.single().cid)
        assertEquals(5L, detail.likeCount)
        val single = parser.detail(obj("""{"bvid":"BV2","title":"标题","cid":7,"duration":45}"""))
        assertEquals(VideoPart(7, 1, "标题", 45), single.parts.single())
    }

    @Test fun streamsAcceptBothNamingStylesAndSkipMalformedTracks() {
        val info = parser.streams(obj("""{"quality":80,"accept_quality":[80,64],
            "accept_description":["高清","标清"],"support_formats":[{"quality":80,"need_login":true}],
            "dash":{"video":[null,{"id":80,"base_url":"//v","backup_url":["https://v2",null],
            "mime_type":"video/mp4","codecid":7}],"audio":[{"id":30280,"baseUrl":"https://a",
            "backupUrl":["https://a2"],"bandwidth":"192000"}]},"durl":[{"url":"http://mp4"}]}"""), "BV1", 12)
        assertEquals(listOf("https://v2"), info.videoStreams.single().backupUrls)
        assertEquals(192000L, info.audioStreams.single().bandwidth)
        assertEquals("https://mp4", info.fallbackMp4Url)
        assertTrue(info.availableQualities.first().needsLogin)
        assertEquals("标清", info.availableQualities.last().label)
    }

    @Test fun nestedDolbyAndFlacTracksUseBackupUrlsAndRespectExplicitCodecs() {
        val info = parser.streams(obj("""{"quality":125,"dash":{
            "video":[{"id":125,"baseUrl":"//hdr"}],
            "audio":[{"codecs":"mp4a.40.2","baseUrl":""}],
            "dolby":{"audio":[null,{"id":30250,"backup_url":["//dolby"],"bandwidth":640}]},
            "flac":{"audio":{"id":30251,"baseUrl":"//lossless","codecs":"fLaC","bandwidth":900}}
        }}"""), "BV1", 12)
        assertEquals(listOf("ec-3", "fLaC"), info.audioStreams.map { it.codecs })
        assertEquals("https://dolby", info.audioStreams.first().baseUrl)
        assertEquals(DashStreamSelector.Source("https://hdr", "https://lossless"),
            DashStreamSelector.select(info).sources.first())
    }

    @Test fun regularAacWinsOverNestedAudioWithAlternateContainerShapes() {
        val info = parser.streams(obj("""{"dash":{
            "audio":[{"base_url":"//aac","codecs":"mp4a.40.2","bandwidth":128}],
            "dolby":{"audio":{"baseUrl":"//dolby","bandwidth":640}},
            "flac":{"audio":[{"baseUrl":"//flac","bandwidth":900}]}
        }}"""), "BV1", 12)
        assertEquals(listOf("mp4a.40.2", "ec-3", "flac"), info.audioStreams.map { it.codecs })
        assertEquals("https://aac", DashStreamSelector.select(info).audio?.baseUrl)
    }

    @Test fun qualityLabelsStayAtOriginalIndicesAfterFilteringDeduplicationAndMerging() {
        val info = parser.streams(obj("""{"quality":32,
            "accept_quality":[null,0,"bad",125,125,"80",64,64],
            "accept_description":["空","无效","错误","HDR","重复","高清"," ","标清","多余"],
            "support_formats":[{"quality":80,"display_desc":"全高清","need_vip":1},{"quality":74}],
            "dash":{"video":[{"id":125,"base_url":"//hdr"},{"id":16,"base_url":"//low"}]}
        }"""), "BV1", 12)
        assertEquals(listOf(
            QualityOption(125, "HDR"), QualityOption(80, "全高清", needsVip = true),
            QualityOption(64, "标清"), QualityOption(74, "画质 74"),
            QualityOption(16, "画质 16"), QualityOption(32, "画质 32"),
        ), info.availableQualities)
    }

    @Test fun missingDescriptionsFallBackToFormatThenQualityNumber() {
        val info = parser.streams(obj("""{"accept_quality":[80,64,32],
            "accept_description":[null," "],"support_formats":[{"quality":80,"new_description":"高清"}]
        }"""), "BV1", 12)
        assertEquals(listOf("高清", "画质 64", "画质 32"), info.availableQualities.map { it.label })
    }

    @Test fun pinnedRepliesDeduplicateAndIncludeOnePreviewLevel() {
        val comments = parser.comments(obj("""{"top":{"upper":{"rpid":42,"member":{"uname":"up"},
            "content":{"message":"精选"},"replies":[{"rpid":7,"content":{"message":"回复"}}]}},
            "replies":[{"rpid":42},{"rpid":43,"up_action":{"like":true}},null]}"""))
        assertEquals(2, comments.size)
        assertTrue(comments.first().isPinned)
        assertEquals("回复", comments.first().topReplies.single().message)
        assertTrue(comments.last().isUpLiked)
    }

    @Test fun guestCodeAcceptedOnlyForNavAndUnknownCodeFailsClosed() {
        val guest = """{"code":-101,"data":{"isLogin":false}}"""
        assertNull(parser.user(parser.data(guest, allowGuest = true).obj()))
        assertEquals(-101, assertThrows(BiliApiException::class.java) { parser.data(guest) }.code)
        assertThrows(BiliApiException::class.java) { parser.data("""{"data":{}}""") }
        val profile = parser.user(obj("""{"mid":19,"isLogin":true,"uname":"测试","vipStatus":1,"money":2.5}"""))!!
        assertTrue(profile.isVip)
        assertEquals(2.5, profile.coins, 0.0)
    }
}
