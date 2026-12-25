package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.DanmakuXmlParser
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

class DanmakuXmlParserTest {
    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <i>
            <chatserver>comment.bilibili.com</chatserver>
            <d p="2.005,1,25,16777215,1700000000,0,abc,9000000001,1">滚动</d>
            <d p="0.125,5,36,16711680,0,0,abc,22">顶部</d>
            <d p="0.125,4,18,255,0,0,abc,11">底部</d>
        </i>
    """.trimIndent().encodeToByteArray()

    private val expected = listOf(
        DanmakuItem(22L, 125L, DanmakuMode.TOP, 36, 0xff0000, "顶部"),
        DanmakuItem(11L, 125L, DanmakuMode.BOTTOM, 18, 0x0000ff, "底部"),
        DanmakuItem(9000000001L, 2005L, DanmakuMode.SCROLL, 25, 0xffffff, "滚动"),
    )

    @Test
    fun plainXmlMapsFieldsAndPreservesSourceOrderForTies() {
        assertEquals(expected, DanmakuXmlParser.parse(xml))
        assertEquals(expected, DanmakuXmlParser.parse("\uFEFF".encodeToByteArray() + xml))
    }

    @Test
    fun readsRawDeflateWithoutZlibHeader() {
        assertEquals(expected, DanmakuXmlParser.parse(rawDeflate(xml)))
    }

    @Test
    fun rawDeflateCanStartWithAnApparentXmlPrefix() {
        // Non-final stored block with ignored padding, LEN = 60 ('<') and NLEN = 0xffc3.
        val header = byteArrayOf(0x20, 0x3c, 0, 0xc3.toByte(), 0xff.toByte())
        val compressed = header + xml.copyOf(60) + rawDeflate(xml.copyOfRange(60, xml.size))
        assertEquals(expected, DanmakuXmlParser.parse(compressed))
    }

    @Test
    fun readsGzip() {
        assertEquals(expected, DanmakuXmlParser.parse(gzip(xml)))
    }

    @Test
    fun decodesNamedAndNumericEntitiesOnceAndPreservesCdata() {
        val input = """
            <i><d p='0,1,25,0'>A&amp;B&lt;&gt;&quot;&apos;&#20013;&#x1F600;&amp;lt;<![CDATA[<原文>]]></d></i>
        """.trimIndent()
        val item = DanmakuXmlParser.parse(input.encodeToByteArray()).single()
        assertEquals("A&B<>\"'中😀&lt;<原文>", item.text)
    }

    @Test
    fun skipsInvalidRowsAndAssignsDistinctIdsToShortRecords() {
        val input = """
            <i>
                <d p="1,1,25,0">前</d>
                <d>无参数</d>
                <d p="1,1">缺字段</d>
                <d p="NaN,1,25,0">时间无效</d>
                <d p="1e300,1,25,0">时间溢出</d>
                <d p="-1,1,25,0">负时间</d>
                <d p="1,x,25,0">模式无效</d>
                <d p="1,1,0,0">字号无效</d>
                <d p="1,1,25,16777216">颜色溢出</d>
                <d p="1,1,25,0">   </d>
                <d p="2,1,25,0">后</d>
            </i>
        """.trimIndent()
        val items = DanmakuXmlParser.parse(input.encodeToByteArray())
        assertEquals(listOf("前", "后"), items.map { it.text })
        assertEquals(2, items.map { it.id }.distinct().size)
    }

    @Test
    fun corruptResponsesReturnEmptyWithoutLeakingPartialRows() {
        val compressed = rawDeflate(xml)
        val badGzip = gzip(xml).also { it[it.lastIndex] = 1 }
        val inputs = listOf(
            byteArrayOf(),
            byteArrayOf(-1, -2, -3),
            compressed.copyOf(compressed.size / 2),
            badGzip,
            "<i><d p='1,1,25,0'>完整行</d><d>".encodeToByteArray(),
            "<i><d p='1,1,25,0'>&unknown;</d></i>".encodeToByteArray(),
        )
        inputs.forEachIndexed { index, bytes ->
            assertTrue("input $index", DanmakuXmlParser.parse(bytes).isEmpty())
        }
    }

    @Test
    fun rejectsCustomEntityDeclarations() {
        val input = """<!DOCTYPE i [<!ENTITY test "expanded">]><i><d p="1,1,25,0">&test;</d></i>"""
        assertTrue(DanmakuXmlParser.parse(input.encodeToByteArray()).isEmpty())
    }

    @Test fun rejectsDoctypeRegardlessOfCaseAndCompression() {
        for (name in listOf("DOCTYPE", "doctype", "DoCtYpE")) {
            val doc = "<!$name i><i><d p='1,1,25,0'>不可返回</d></i>".encodeToByteArray()
            for (bytes in listOf(doc, gzip(doc), rawDeflate(doc))) {
                assertTrue(DanmakuXmlParser.parse(bytes).isEmpty())
            }
        }
    }

    @Test fun boundsTextAcrossCallbacksAndRejectsExcessiveDepth() {
        val valid = "<d p='1,1,25,0'>正常</d>"
        val large = "<d p='1,1,25,0'>${"a".repeat(4096)}<![CDATA[b]]></d>"
        val items = DanmakuXmlParser.parse("<i>$large$valid</i>".encodeToByteArray())
        assertEquals("正常", items.single().text)
        val nested = "<i>".repeat(33) + valid + "</i>".repeat(33)
        assertTrue(DanmakuXmlParser.parse(nested.encodeToByteArray()).isEmpty())
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun rawDeflate(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            DeflaterOutputStream(output, deflater).use { it.write(bytes) }
        } finally {
            deflater.end()
        }
        return output.toByteArray()
    }
}
