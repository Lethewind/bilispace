package dev.lethewind.bilispace.storyboard

import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.VideoChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSearchEngineTest {
    private fun cue(second: Int, text: String) = SubtitleCue(second * 1_000L, second * 1_000L + 2_000L, text)

    private val cues = listOf(
        cue(10, "大家好，今天聊聊这台耳机"),
        cue(65, "首先说一下它的价格，一千二百九十九"),
        cue(400, "续航大概三十个小时"),
        cue(900, "这个售价其实不算贵"),
        cue(1500, "说明书里写得很清楚"),
    )

    @Test fun spokenQuestionsKeepOnlyTheKeyword() {
        for ((question, keyword) in mapOf(
            "他在哪讲了价格" to "价格",
            "哪里提到价格？" to "价格",
            "什么地方说电池续航" to "电池续航",
            "价格在哪" to "价格",
            "价格在哪里说的" to "价格",
            "他提到价格了吗" to "价格",
            "有没有说过续航" to "续航",
            "帮我找一下讲价格的那段" to "价格",
            "UP主什么时候提到了售价呢" to "售价",
            "请问视频里哪里有介绍降噪" to "降噪",
            "价格" to "价格",
        )) assertEquals(question, keyword, SubtitleSearchEngine.stripQuestion(question))
    }

    @Test fun wordsThatLookLikeQuestionPartsStayWhole() {
        for (word in listOf("说明书", "讲价", "哪吒", "聊天记录", "为什么", "价格是什么")) {
            assertEquals(word, SubtitleSearchEngine.stripQuestion(word))
        }
        assertEquals(listOf("和平精英"), SubtitleSearchEngine.terms("和平精英"))
    }

    @Test fun severalWordsSplitAndAnyOfThemMatches() {
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("他有没有说过续航和价格"))
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航 价格"))
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航、价格"))
        val hits = SubtitleSearchEngine.search("续航 价格", cues)
        assertEquals(listOf(65_000L, 400_000L, 900_000L), hits.map { it.timeMs })
    }

    @Test fun hitsStartAtTheSentenceAndSynonymsRankLower() {
        val hits = SubtitleSearchEngine.search("他在哪讲了价格", cues)
        assertEquals(listOf(65_000L, 900_000L), hits.map { it.timeMs })
        assertTrue(hits[0].score > hits[1].score)
        assertEquals("首先说一下它的价格，一千二百九十九", hits[0].excerpt)
    }

    @Test fun punctuationCaseAndWidthDoNotMatter() {
        val english = listOf(cue(3, "这次用的是 Ｗｉ-Ｆｉ 7"))
        assertEquals(3_000L, SubtitleSearchEngine.search("WIFI", english).single().timeMs)
    }

    @Test fun aSentenceSplitOverTwoCuesBelongsToTheFirst() {
        val split = listOf(SubtitleCue(1_000, 2_000, "我们来看电池续"), SubtitleCue(2_100, 3_000, "航表现"))
        val hit = SubtitleSearchEngine.search("续航", split).single()
        assertEquals(1_000L, hit.timeMs)
        assertEquals("我们来看电池续 航表现", hit.excerpt)
        val apart = listOf(split[0], split[1].copy(fromMs = 60_000, toMs = 61_000))
        // Only the synonym in the first cue is left once the two are far apart.
        assertEquals("我们来看电池续", SubtitleSearchEngine.search("续航", apart).single().excerpt)
    }

    @Test fun chapterTitlesAreSearchedWithoutSubtitles() {
        val chapters = listOf(VideoChapter("开箱", 0, 100), VideoChapter("价格与购买建议", 700, 900))
        val hit = SubtitleSearchEngine.search("哪里讲价格", emptyList(), chapters).single()
        assertEquals(700_000L, hit.timeMs)
        assertTrue(hit.fromChapter)
    }

    @Test fun nothingToSearchGivesNoHits() {
        for (query in listOf("", "   ", "？！", "他在哪讲了")) {
            assertTrue(query, SubtitleSearchEngine.search(query, cues).isEmpty())
        }
        assertTrue(SubtitleSearchEngine.search("火箭", cues).isEmpty())
        assertTrue(SubtitleSearchEngine.search("价格", emptyList()).isEmpty())
    }

    @Test fun topicsComeFromChaptersAndRepeatedWords() {
        val talk = (1..4).map { cue(it * 10, "这个降噪模式我们的确喜欢") } + cue(90, "屏幕")
        val topics = SubtitleSearchEngine.topics(talk, listOf(VideoChapter("第一章：开箱体验", 0, 30), VideoChapter("降价信息", 30, 40)))
        assertEquals(listOf("开箱体验", "降价信息"), topics.take(2))
        assertTrue(topics.toString(), topics.any { "降噪" in it })
        assertTrue("A word said once is not a topic", "屏幕" !in topics)
        assertTrue(topics.size <= 8)
        assertTrue(SubtitleSearchEngine.topics(emptyList(), emptyList()).isEmpty())
        assertEquals(listOf("第一缕阳光"), SubtitleSearchEngine.topics(emptyList(), listOf(VideoChapter("第一缕阳光", 0, 9))))
    }

    private fun assertStrips(vararg cases: Pair<String, String>) {
        for ((question, keyword) in cases) assertEquals(question, keyword, SubtitleSearchEngine.stripQuestion(question))
    }

    @Test fun everydayQuestionsReachTheKeyword() {
        assertStrips(
            "价格多少钱" to "价格", "价格是多少" to "价格", "续航怎么样" to "续航", "续航咋样" to "续航",
            "续航怎么样了" to "续航", "价格讲了吗" to "价格", "价格提了没" to "价格", "价格说过没有" to "价格",
            "什么时候开始讲续航" to "续航", "续航什么时候开始讲的" to "续航", "帮忙找一下价格" to "价格",
            "说说价格" to "价格", "聊聊续航" to "续航", "他讲讲续航" to "续航",
        )
        assertEquals(listOf("耳机", "多少钱"), SubtitleSearchEngine.terms("耳机多少钱"))
        assertEquals(listOf(65_000L, 900_000L), SubtitleSearchEngine.search("价格多少钱", cues).map { it.timeMs })
    }

    @Test fun ordinaryWordsSurviveAndAnEmptyResultFallsBackToTheQuery() {
        for (word in listOf("地方", "内容", "时候", "部分", "目的", "不得了", "为了", "传说", "小说", "多少钱", "如何")) {
            assertEquals(word, SubtitleSearchEngine.stripQuestion(word))
        }
        assertStrips("说唱部分" to "说唱", "他在哪讲了目的" to "目的", "讲价的地方" to "讲价")
        val words = listOf(cue(1, "这个地方很美"), cue(20, "最后说一下内容"), cue(40, "我们的目的地"))
        assertEquals(1_000L, SubtitleSearchEngine.search("地方", words).single().timeMs)
        assertEquals(20_000L, SubtitleSearchEngine.search("内容", words).single().timeMs)
        // The keyword "舒服" is not there, so the query as typed gets a second chance.
        val typed = listOf(cue(5, "哪里舒服哪里待着"))
        assertEquals(5_000L, SubtitleSearchEngine.search("哪里舒服哪里", typed).single().timeMs)
    }

    @Test fun technicalSignsAreKept() {
        for (word in listOf("c++", "c#", "a/b", "c++教程")) {
            assertEquals(listOf(word), SubtitleSearchEngine.terms(word.uppercase()))
        }
        val code = listOf(cue(1, "先学 C 语言和 cable"), cue(10, "再学 C++ 模板"), cue(20, "然后是 C#"), cue(30, "做个 A/B 测试"))
        assertEquals(listOf(10_000L), SubtitleSearchEngine.search("他在哪讲了C++", code).map { it.timeMs })
        assertEquals(listOf(20_000L), SubtitleSearchEngine.search("C#", code).map { it.timeMs })
        assertEquals(listOf(30_000L), SubtitleSearchEngine.search("A/B", code).map { it.timeMs })
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航+价格"))
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航 / 价格"))
    }

    @Test fun conjunctionsSplitWithoutCuttingWords() {
        for (word in listOf("画面柔和自然", "声音温和耐听", "色彩饱和度高", "手持跟拍效果", "观众参与互动")) {
            assertEquals(listOf(word), SubtitleSearchEngine.terms(word))
        }
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航还是价格"))
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航或者价格"))
        assertEquals(listOf("续航", "价格"), SubtitleSearchEngine.terms("续航跟价格"))
    }

    @Test fun topicsSkipSoundTagsSignOffsAndFragments() {
        val talk = (1..5).map { cue(it * 10, "[音乐]【掌声】记得点赞投币三连关注分享给大家") } +
            (1..4).map { cue(100 + it * 10, "主动降噪模式（笑声）") }
        val topics = SubtitleSearchEngine.topics(talk, listOf(VideoChapter("一键三连", 0, 9), VideoChapter("[音乐]", 9, 20)))
        assertEquals(topics.toString(), listOf("主动降噪"), topics.filter { "降" in it || "噪" in it })
        for (noise in listOf("音乐", "掌声", "笑声", "点赞", "投币", "三连", "关注", "分享", "大家")) {
            assertTrue("$noise in $topics", topics.none { noise in it })
        }
    }

    @Test fun unknownShortSubjectFallsBackWhenDirectSearchHasNoHits() {
        // P2-7: Subjects outside the fixed SUBJECT list fall back by stripping the short subject before the question.
        assertEquals(listOf(65_000L, 900_000L), SubtitleSearchEngine.search("老师在哪讲了价格", cues).map { it.timeMs })
        assertEquals(listOf(65_000L, 900_000L), SubtitleSearchEngine.search("请问物理老师在哪讲了价格呢", cues).map { it.timeMs })
        assertEquals(listOf(400_000L), SubtitleSearchEngine.search("雷军什么时候提到了续航", cues).map { it.timeMs })
        assertEquals(listOf(65_000L, 900_000L), SubtitleSearchEngine.search("教授有没有讲过定价", cues).map { it.timeMs })
        assertEquals(listOf(65_000L, 900_000L), SubtitleSearchEngine.search("主持人在哪儿说售价", cues).map { it.timeMs })
        // Empty keyword after unknown subject + question still produces no hits.
        assertTrue(SubtitleSearchEngine.search("老师在哪讲了", cues).isEmpty())
    }
}
