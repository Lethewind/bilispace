package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.VideoNote
import dev.lethewind.bilispace.model.VideoPart
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoNotesStoreTest {
    private val tempDir: File = createTempDirectory("bilispace-notes-test").toFile()

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    @Test
    fun atomicJsonPersistenceRoundTripsAndLeavesNoTempFileOrSecrets() {
        val file = File(tempDir, "video_notes.json")
        var now = 1_000L
        var seq = 0
        fun openStore() = VideoNotesStore(file, nowMs = { now }, idGenerator = { "note-${++seq}" })

        val store = openStore()
        val late = store.add("BV1noteTest1", 23L, "空间音频演示", 95_400L, "这一段人声特别清晰", "重点回听")
        now += 500L
        val early = store.add("BV1noteTest1", 23L, "空间音频演示", 12_300L, "开场背景介绍\n第二行", "")
        now += 500L
        store.add("BV1otherVid2", 44L, "另一条视频", 5_000L, "其他视频字幕", "不混入")

        assertNotNull(late)
        assertNotNull(early)
        assertTrue("Target JSON file must exist", file.exists())
        assertFalse("Temp staging file must be cleaned up atomically", File(tempDir, "video_notes.json.tmp").exists())

        val rawJson = file.readText(Charsets.UTF_8)
        assertFalse("Store must never serialize cookies/credentials", rawJson.contains("SESSDATA", ignoreCase = true))
        assertFalse("Store must never serialize bili_jct", rawJson.contains("bili_jct", ignoreCase = true))

        // Reload from disk with a brand new store instance.
        val reloaded = openStore()
        val notes = reloaded.notesFor("BV1noteTest1")
        assertEquals(2, notes.size)
        // Notes for a video are sorted ascending by positionMs.
        assertEquals(12_300L, notes[0].positionMs)
        assertEquals("开场背景介绍 第二行", notes[0].subtitleExcerpt)
        assertEquals(95_400L, notes[1].positionMs)
        assertEquals("重点回听", notes[1].remark)

        assertTrue(reloaded.delete(early!!.id))
        assertFalse(reloaded.delete(early.id))
        assertEquals(1, openStore().notesFor("BV1noteTest1").size)
        assertTrue(reloaded.clearForVideo("BV1noteTest1"))
        assertTrue(openStore().notesFor("BV1noteTest1").isEmpty())
        assertEquals(1, openStore().notesFor("BV1otherVid2").size)
    }

    @Test
    fun malformedJsonAndBlankBvidAreHandledGracefully() {
        val file = File(tempDir, "video_notes.json")
        file.writeText("{corrupted-json")
        val recovered = VideoNotesStore(file)
        assertTrue(recovered.allNotes.isEmpty())
        assertNull(recovered.add("   ", 1L, "title", 1_000L, "sub", "note"))

        file.writeText(
            """[{"id":"ok1","bvid":"BV1valid0001","cid":1,"videoTitle":"T","positionMs":4000,"subtitleExcerpt":"hello","remark":"","createdAtMs":10},
               {"id":"","bvid":"BV1bad000001","positionMs":-5},
               {"not_a_note":true}]""",
        )
        val filtered = VideoNotesStore(file).notesFor("BV1valid0001")
        assertEquals(1, filtered.size)
        assertEquals("ok1", filtered.single().id)
    }

    @Test
    fun markdownExportFormatsCleanPortableMarkdownWithHoursAndRemarks() {
        val notes = listOf(
            VideoNote(
                id = "2",
                bvid = "BV1mdExport1",
                cid = 23L,
                videoTitle = "黑胶与空间音频",
                positionMs = 3_665_000L,
                subtitleExcerpt = "超过一小时的字幕摘录",
                remark = "可以整理到文档",
                createdAtMs = 200L,
            ),
            VideoNote(
                id = "1",
                bvid = "BV1mdExport1",
                cid = 23L,
                videoTitle = "黑胶与空间音频",
                positionMs = 83_000L,
                subtitleExcerpt = "第一段金句",
                remark = "",
                createdAtMs = 100L,
            ),
            VideoNote(
                id = "3",
                bvid = "BV1mdExport1",
                cid = 23L,
                videoTitle = "黑胶与空间音频",
                positionMs = 120_000L,
                subtitleExcerpt = "",
                remark = "纯时间戳备注",
                createdAtMs = 300L,
            ),
        )

        val md = exportVideoNotesMarkdown("黑胶与空间音频", "BV1mdExport1", notes)
        val expected = """
            # 黑胶与空间音频

            - 视频：https://www.bilibili.com/video/BV1mdExport1
            - 笔记数：3

            - **[01:23]** 第一段金句
            - **[02:00]** 纯时间戳备注
            - **[1:01:05]** 超过一小时的字幕摘录
              > 可以整理到文档
        """.trimIndent()
        assertEquals(expected, md)
    }

    @Test
    fun multiPartNotesSortByPartOrderAndExportPartLabelsInMarkdown() {
        val parts = listOf(
            VideoPart(cid = 101L, page = 1, title = "基础概念", durationSec = 300),
            VideoPart(cid = 202L, page = 2, title = "实战拆解", durationSec = 420),
        )
        val notes = listOf(
            VideoNote("n2", "BV1multi", cid = 202L, positionMs = 15_000L, subtitleExcerpt = "第二P重点", remark = "复盘", createdAtMs = 20L),
            VideoNote("n1", "BV1multi", cid = 101L, positionMs = 95_000L, subtitleExcerpt = "第一P总结", remark = "", createdAtMs = 10L),
        )
        val md = exportVideoNotesMarkdown("多P教程", "BV1multi", notes, parts)
        val expected = """
            # 多P教程

            - 视频：https://www.bilibili.com/video/BV1multi
            - 笔记数：2

            - **[P1 基础概念 · 01:35]** 第一P总结
            - **[P2 实战拆解 · 00:15]** 第二P重点
              > 复盘
        """.trimIndent()
        assertEquals(expected, md)
    }

    @Test
    fun concurrentWritesAreThreadSafeAndLimitEvictionReportsCount() {
        val file = File(tempDir, "concurrent_notes.json")
        val store = VideoNotesStore(file)
        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(24)
        try {
            repeat(24) { idx ->
                pool.execute {
                    try {
                        val res = store.addWithResult("BV1conc", 1L, "并发测试", idx * 1_000L, "字幕 $idx", "")
                        assertNotNull(res.note)
                        assertEquals(0, res.evictedCount)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(24, VideoNotesStore(file).notesFor("BV1conc").size)
        } finally {
            pool.shutdownNow()
        }

        // Verify 500-note limit eviction reporting.
        val capFile = File(tempDir, "cap_notes.json")
        var tick = 0L
        var seq = 0
        val capStore = VideoNotesStore(capFile, nowMs = { ++tick }, idGenerator = { "id-${++seq}" })
        repeat(VIDEO_NOTES_LIMIT) { i ->
            val r = capStore.addWithResult("BV1cap", 1L, "Cap", i * 1_000L, "s$i", "")
            assertNotNull(r.note)
            assertEquals(0, r.evictedCount)
        }
        val overflow = capStore.addWithResult("BV1cap", 1L, "Cap", 999_000L, "overflow", "")
        assertNotNull(overflow.note)
        assertEquals(1, overflow.evictedCount)
        assertEquals(VIDEO_NOTES_LIMIT, capStore.allNotes.size)
        assertFalse("Oldest note must be evicted", capStore.allNotes.any { it.id == "id-1" })
    }
}
