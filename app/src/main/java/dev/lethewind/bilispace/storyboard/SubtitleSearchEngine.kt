package dev.lethewind.bilispace.storyboard

import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.VideoChapter
import java.text.Normalizer

/** One place in the video that answers a query. [timeMs] is the start of the subtitle sentence or chapter. */
data class SearchHit(
    val timeMs: Long,
    val excerpt: String,
    val score: Int,
    val fromChapter: Boolean = false,
)

/**
 * Small offline search over one video's subtitles and chapter titles. It is literal matching after the
 * spoken question around the keyword is removed, not semantic understanding.
 */
object SubtitleSearchEngine {
    private const val TERM_SCORE = 10
    private const val SYNONYM_SCORE = 6
    private const val PHRASE_BONUS = 5
    /** A sentence split over two cues still matches when the second follows this closely. */
    private const val JOIN_GAP_MS = 1_500L

    private const val ASKER = "(?:请问|帮我|帮忙|麻烦|我想知道|我想看|想看|找一下|搜一下|找找|搜搜)*"
    private const val SUBJECT = "(?:(?:他们|她们|他|她|它|up主|up|博主|主播|作者|这个视频|视频)(?:里面|里|中)?)?"
    private const val WHERE = "(?:哪一个地方|哪个地方|什么地方|什么时候|什么时间|哪一部分|哪部分|哪一段|哪段|哪里|哪儿|几分几秒|第几分钟|几分钟|哪(?=讲|说|提|聊|谈|介绍|演示|展示|有|是|$))"
    private const val VERB = "(?:提到|提及|提起|讲解|介绍|演示|展示|出现|讨论|讲|说|聊|谈)"
    private const val ASPECT = "(?:了一下|一下|到了|过了|了|到|过|起|的)*"

    // A verb is only part of the question when a question word, a subject or an aspect marker says so.
    // "说明书", "说唱" and "讲价" therefore stay whole.
    private val leading = listOf(
        Regex("^$ASKER$SUBJECT(?:是)?(?:在)?$WHERE(?:有|是|在)?(?:(?:开始)?$VERB$ASPECT)?"),
        Regex("^$ASKER$SUBJECT(?:有没有|有无|是否)(?:在)?(?:$VERB$ASPECT|关于)?"),
        Regex("^$ASKER$SUBJECT(?:说说|聊聊|讲讲|谈谈)(?:一下)?"),
        Regex("^$ASKER$SUBJECT(?:在)?(?:提到|提及|提起|(?:讲解|介绍|演示|展示|出现|讨论|讲|说|聊|谈)(?:了一下|一下|到|过|了))(?:了|过|的)*"),
        // "讲价格的那段": the ending already says this is a question.
        Regex("^$ASKER(?:讲(?!价(?![格钱])|座)|说(?![唱明服])|聊(?!天)|谈(?![判恋]))(?=.+(?:的地方|那段|部分|片段|的时候)$)"),
        Regex("^(?:请问|帮我|帮忙|麻烦|我想知道|我想看|想看|找一下|搜一下|找找|搜搜|关于)+"),
    )
    // Fallback when an out-of-vocabulary short subject (e.g. "老师", "教授", "雷军") precedes a question.
    private val unknownSubjectQuestion = Regex(
        "^$ASKER[^\\s,，、;；|]{1,6}?(?:(?:是)?(?:在)?$WHERE(?:有|是|在)?(?:(?:开始)?$VERB$ASPECT)?|" +
            "(?:有没有|有无|是否)(?:在)?(?:$VERB$ASPECT|关于)?|" +
            "(?:说说|聊聊|讲讲|谈谈)(?:一下)?|" +
            "(?:在)?(?:提到|提及|提起|(?:讲解|介绍|演示|展示|出现|讨论|讲|说|聊|谈)(?:了一下|一下|到|过|了))(?:了|过|的)*)(.+)$",
    )

    private val trailing = listOf(
        Regex("(?:是)?(?:在)?$WHERE(?:有)?(?:(?:开始)?$VERB$ASPECT)?(?:呢|啊|呀)?$") to "",
        Regex("(?:的)?(?:那一段|那段|这段|部分|片段|地方|时候|内容|相关内容)$") to "",
        Regex("(?:吗|呢|呀|啊|(?<![什怎这那多要])么)$") to "",
        Regex("(?:到底)?(?:是)?(?:怎么样|咋样|怎样|如何|怎么说|咋说)了?$") to "",
        Regex("(价格|售价|价钱|定价)(?:是)?多少钱?$") to "$1",
        // "耳机多少钱" asks about two things: the headphones and their price.
        Regex("(?<=\\S)(?:是)?(?:要)?多少钱$") to " 多少钱",
        Regex("(?<![演小传听据解学游])(?:有没有|有没)?(?:讲|说|提到|提及|提|聊|谈)(?:到|过|了)+(?:没有|没)?$") to "",
        Regex("(?:有没有|是否)(?:$VERB$ASPECT)?$") to "",
    )
    /** Only dropped from an ending that was already part of a question: "目的" and "不得了" are words. */
    private val tail = Regex("(?:(?<!目)的|(?<![得为不])了)$")
    private val separators = Regex("[\\s,，、;；|]+|以及|还有|(?<![a-z0-9+#])[+&/](?![a-z0-9+#])")
    // Words such as "柔和", "饱和度", "跟拍" and "参与" must not be cut in two.
    private val conjunction = Regex(
        "(?<=[^和跟与]{2})(?:(?<![柔温暖缓总饱中共调随祥平])和(?![平谐声服牛弦解尚睦气蔼])" +
            "|(?<![高紧])跟(?![拍踪焦随进着])|(?<![参给赋])与(?!其))(?=[^和跟与]{2})" +
            "|(?<=.{2})(?:还是|或者)(?=.{2})",
    )

    private val synonyms: Map<String, List<String>> = listOf(
        listOf("价格", "售价", "价钱", "定价", "多少钱"),
        listOf("续航", "电池"),
        listOf("优点", "好处", "优势"),
        listOf("缺点", "不足", "槽点", "劣势"),
        listOf("总结", "结论"),
    ).flatMap { group -> group.map { word -> word to group - word } }.toMap()

    /** Lower case, half width, without spaces or punctuation; "c++", "c#" and "a/b" keep their signs. */
    internal fun normalize(text: String): String {
        val wide = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        fun latin(i: Int) = wide.getOrNull(i)?.let { it in 'a'..'z' || it in '0'..'9' } == true
        return buildString {
            wide.forEachIndexed { i, c ->
                if (c.isLetterOrDigit() || c == '+' || c == '#' || c == '/' && latin(i - 1) && latin(i + 1)) append(c)
            }
        }
    }

    private fun clean(query: String) = Normalizer.normalize(query, Normalizer.Form.NFKC).trim().lowercase()
        .trimEnd { !it.isLetterOrDigit() && it != '+' && it != '#' }

    /**
     * The keyword part of a spoken question. When stripping would leave nothing ("地方", "内容") the
     * query is itself the keyword.
     */
    internal fun stripQuestion(query: String): String {
        val whole = clean(query)
        var text = whole
        for (pattern in leading) {
            val match = pattern.find(text) ?: continue
            if (match.value.isEmpty()) continue
            text = text.substring(match.range.last + 1).trim()
            break
        }
        var changed = true
        while (changed) {
            changed = false
            for ((pattern, replacement) in trailing) {
                val next = pattern.replace(text, replacement).trim()
                if (next == text) continue
                text = next
                changed = true
            }
        }
        if (text != whole) text = tail.replace(text, "")
        return text.ifBlank { whole }
    }

    fun terms(query: String): List<String> = stripQuestion(query)
        .split(separators)
        .flatMap { it.split(conjunction) }
        .map(::normalize)
        .filter { term -> term.any { it.isLetterOrDigit() } }
        .distinct()

    internal fun stripUnknownSubjectQuestion(query: String): String? {
        val whole = clean(query)
        val match = unknownSubjectQuestion.find(whole) ?: return null
        val remainder = match.groupValues.getOrNull(1)?.trim().orEmpty()
        if (remainder.isEmpty()) return null
        val stripped = stripQuestion(remainder).trim()
        return stripped.takeIf { it.isNotEmpty() && normalize(it) != normalize(whole) }
    }

    /** Searches for the keywords; if they find nothing, falls back to stripping an unknown short subject, then the query as typed. */
    fun search(query: String, cues: List<SubtitleCue>, chapters: List<VideoChapter> = emptyList()): List<SearchHit> {
        val terms = terms(query)
        if (terms.isEmpty()) return emptyList()
        val phrase = normalize(stripQuestion(query))
        val hits = match(terms, phrase, cues, chapters)
        if (hits.isNotEmpty()) return hits
        val subjectFallback = stripUnknownSubjectQuestion(query)
        if (subjectFallback != null) {
            val fallbackTerms = terms(subjectFallback)
            if (fallbackTerms.isNotEmpty()) {
                val fallbackPhrase = normalize(stripQuestion(subjectFallback))
                val fallbackHits = match(fallbackTerms, fallbackPhrase, cues, chapters)
                if (fallbackHits.isNotEmpty()) return fallbackHits
            }
        }
        val typed = normalize(clean(query))
        return if (typed == phrase) emptyList() else match(listOf(typed), typed, cues, chapters)
    }

    private fun match(
        terms: List<String>,
        phrase: String,
        cues: List<SubtitleCue>,
        chapters: List<VideoChapter>,
    ): List<SearchHit> {
        val texts = cues.map { normalize(it.content) }
        val hits = ArrayList<SearchHit>()
        for (i in cues.indices) {
            val next = if (i + 1 < cues.size && cues[i + 1].fromMs - cues[i].toMs <= JOIN_GAP_MS) texts[i + 1] else ""
            val joined = texts[i] + next
            // Only matches that begin in this cue belong to it.
            fun here(word: String): Boolean {
                val at = joined.indexOf(word)
                return at >= 0 && at < texts[i].length
            }
            var score = score(terms, ::here)
            if (score == 0) continue
            if (terms.size > 1 && here(phrase)) score += PHRASE_BONUS
            val spills = terms.any { here(it) && !texts[i].contains(it) }
            val excerpt = if (spills) cues[i].content + " " + cues[i + 1].content else cues[i].content
            hits += SearchHit(cues[i].fromMs, excerpt, score)
        }
        for (chapter in chapters) {
            val title = normalize(chapter.title)
            val score = score(terms) { title.contains(it) }
            if (score > 0) hits += SearchHit(chapter.fromSec * 1_000L, "章节：${chapter.title}", score, fromChapter = true)
        }
        return hits.sortedWith(compareBy<SearchHit> { it.timeMs }.thenBy { it.fromChapter })
    }

    private fun score(terms: List<String>, contains: (String) -> Boolean): Int = terms.sumOf { term ->
        when {
            contains(term) -> TERM_SCORE
            synonyms[term].orEmpty().any(contains) -> SYNONYM_SCORE
            else -> 0
        }
    }

    private val fillerChars = ("的了是这那个一不我你他她它们就也都在有和吗呢啊吧哦嗯么什怎很会要能可以让把被给到说看又还再" +
        "但因为所然后如果没好对上下大小多少点些样种来去过着得地里中时候觉知道现其实比较非常真挺太最更只才并或者与跟" +
        "从向往为于之此其各每两三几第次位出起做用想").toSet()
    private val fillerWords = setOf("大家", "今天", "视频", "东西", "问题", "感受", "the", "and", "you", "that", "this")
    /** What nearly every uploader says; a chip for it leads nowhere. */
    private val promotions = listOf("点赞", "投币", "三连", "关注", "分享", "大家", "收藏", "订阅", "充电",
        "弹幕", "评论区", "下期", "本期", "欢迎", "观看", "支持", "朋友", "兄弟")
    /** "[音乐]", "【掌声】", "(笑)" and the like are sound descriptions, not speech. */
    private val soundTag = Regex("\\[[^\\]]{0,12}]|【[^】]{0,12}】|\\([^)]{0,6}(?:音乐|掌声|笑声|笑)[^)]{0,6}\\)")
    private fun spoken(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().replace(soundTag, " ")
    /** Two pieces cut from one longer phrase that the speaker says as often as the weaker piece. */
    private fun sameLongerPhrase(a: String, b: String, count: Int, texts: List<String>): Boolean {
        fun said(first: String, second: String) = (1 until minOf(first.length, second.length)).any { shared ->
            first.takeLast(shared) == second.take(shared) && (first + second.drop(shared)).let { longer ->
                texts.count { longer in it } >= count
            }
        }
        return said(a, b) || said(b, a)
    }
    private val latinWord = Regex("[a-z][a-z0-9]{2,}")
    private val chapterNoise = Regex(
        "^(?:第[0-9一二三四五六七八九十]+(?:章|节|部分)[、.\\s:：-]*|[0-9一二三四五六七八九十]+[、.:：]\\s*|p[0-9]+[\\s.:：-]*)",
    )

    /**
     * Quick topic chips: chapter titles first, then words the subtitles keep repeating. There is no
     * segmenter, so candidates containing common function characters are dropped.
     */
    fun topics(cues: List<SubtitleCue>, chapters: List<VideoChapter>, limit: Int = 8): List<String> {
        val fromChapters = chapters.map { spoken(it.title).trim().replace(chapterNoise, "").trim() }
            .filter { title -> normalize(title).length in 2..10 && promotions.none { it in title } }
            .distinct()
            .take((limit + 1) / 2)
        // Cut the sign-off phrases out first, so no piece of "三连关注" is left over.
        val texts = cues.map { cue -> promotions.fold(spoken(cue.content)) { text, word -> text.replace(word, " ") } }
        val counts = HashMap<String, Int>()
        for (text in texts) {
            val seen = HashSet<String>()
            latinWord.findAll(text).forEach { seen += it.value }
            for (length in 2..4) for (start in 0..text.length - length) {
                val gram = text.substring(start, start + length)
                if (gram.all { it in '\u4e00'..'\u9fff' && it !in fillerChars }) seen += gram
            }
            for (word in seen) if (word !in fillerWords) counts.merge(word, 1, Int::plus)
        }
        val ranked = counts.entries.filter { it.value >= 3 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value * it.key.length }.thenBy { it.key })
        val chosen = fromChapters.toMutableList()
        for ((word, count) in ranked) {
            if (chosen.size >= limit) break
            val fragment = chosen.any { it in counts && sameLongerPhrase(it, word, count, texts) }
            if (!fragment && chosen.none { word in it || it in word }) chosen += word
        }
        return chosen.take(limit)
    }
}
