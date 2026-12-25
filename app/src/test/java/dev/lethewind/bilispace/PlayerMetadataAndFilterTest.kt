package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.BiliApiParser
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSettingsStore
import dev.lethewind.bilispace.state.filterDanmaku
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class PlayerMetadataAndFilterTest {
    @Test fun validPointsFromAnyTypeAreSortedDeduplicatedAndScopedToThePart() {
        val data = BiliApiParser.data("""{"code":0,"data":{
            "last_play_cid":13,"last_play_time":"30245","view_points":[
                {"type":2,"from":30,"to":50,"content":" 第二节 ","img_url":"//img.com/2"},
                {"from":"0","to":"30","content":"开场"},
                {"from":30,"to":45,"content":"重复"},
                {"type":1,"from":50,"to":60,"content":"结束"},
                {"type":2,"from":-1,"to":1,"content":"越界"},
                {"from":20,"to":20,"content":"空"},
                {"from":21,"to":22,"content":" "},
                {"to":42,"content":"缺失"},
                {"from":"bad","to":10,"content":"非法"},null
            ]}}""").jsonObject
        val metadata = BiliApiParser.playerMetadata(data, 13)
        assertEquals(listOf(VideoChapter("开场", 0, 30), VideoChapter("第二节", 30, 50, "https://img.com/2"),
            VideoChapter("结束", 50, 60)), metadata.chapters)
        assertEquals(30_245L, metadata.lastPlayTimeMs)
        assertEquals(0L, BiliApiParser.playerMetadata(data, 12).lastPlayTimeMs)
        val empty = BiliApiParser.playerMetadata(Json.parseToJsonElement("""{"last_play_time":-1}""").jsonObject, 5)
        assertEquals(0L, empty.lastPlayTimeMs)
        assertTrue(empty.chapters.isEmpty())
    }

    @Test fun keywordsAreCaseInsensitiveAndEachTypeCanBeHiddenIndependently() {
        fun item(id: Long, mode: DanmakuMode, text: String, color: Int = 0xffffff) =
            DanmakuItem(id, 10, mode, 25, color, text)
        val items = listOf(item(1, DanmakuMode.TOP, "上"), item(2, DanmakuMode.BOTTOM, "下"),
            item(3, DanmakuMode.SCROLL, "蓝", 0xff), item(4, DanmakuMode.SCROLL, "这条有广告"),
            item(5, DanmakuMode.SCROLL, "a SpOiLeR!"), item(6, DanmakuMode.SCROLL, "白"))
        fun ids(settings: DanmakuSettings) = filterDanmaku(items, settings).map { it.id }
        val defaults = DanmakuSettings()
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), ids(defaults.copy(showTop = false)))
        assertEquals(listOf(1L, 3L, 4L, 5L, 6L), ids(defaults.copy(showBottom = false)))
        assertEquals(listOf(1L, 2L, 4L, 5L, 6L), ids(defaults.copy(showColor = false)))
        val blocked = defaults.copy(blockKeywords = listOf("", "   ", "广告", "spoiler"))
        assertEquals(listOf(1L, 2L, 3L, 6L), ids(blocked))
        assertEquals(listOf(6L), ids(blocked.copy(showColor = false, showBottom = false, showTop = false)))
        assertEquals(items, filterDanmaku(items, defaults))
    }

    @Test fun oldPreferencesKeepDefaultsAndAllNewSettingsRoundTrip() {
        var raw = """{"danmakuSettings":{"showBottom":false}}"""
        fun store() = BiliSettingsStore({ raw }, { raw = it })
        val old = store().load()
        assertTrue(old.autoPlayRelated && old.resumePlaybackEnabled)
        assertEquals(DanmakuSettings(showBottom = false), old.danmakuSettings)
        val changed = old.copy(autoPlayRelated = false, resumePlaybackEnabled = false,
            danmakuSettings = old.danmakuSettings.copy(showTop = false, showColor = false,
                blockKeywords = listOf("spoiler", "剧透")))
        store().save(changed)
        assertEquals(changed, store().load())
    }
}
