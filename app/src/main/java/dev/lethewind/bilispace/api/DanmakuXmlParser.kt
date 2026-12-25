package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.io.StringReader
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToLong

object DanmakuXmlParser {
    private const val MAX_XML_BYTES = 16 * 1024 * 1024

    private const val MAX_DEPTH = 32
    private const val MAX_TEXT = 4096

    // Android's SAX provider only implements a subset. Keep the preflight and resolver
    // independent of provider support, and attempt each feature separately.
    private fun SAXParserFactory.securityFeature(name: String, enabled: Boolean) {
        try {
            setFeature(name, enabled)
        } catch (_: SAXException) {
            // Unsupported feature.
        } catch (_: javax.xml.parsers.ParserConfigurationException) {
            // Unsupported configuration.
        }
    }

    fun parse(bytes: ByteArray): List<DanmakuItem> {
        if (bytes.isEmpty()) return emptyList()
        return try {
            val xml = decode(bytes).removePrefix("\uFEFF")
            // Reject DTDs before SAX sees them, including on Android parsers without DTD feature flags.
            if (xml.contains("<!DOCTYPE", ignoreCase = true)) return emptyList()
            val handler = DanmakuHandler()
            val parser = SAXParserFactory.newInstance().apply {
                securityFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                securityFeature("http://xml.org/sax/features/external-general-entities", false)
                securityFeature("http://xml.org/sax/features/external-parameter-entities", false)
                securityFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }.newSAXParser()
            parser.parse(InputSource(StringReader(xml)), handler)
            handler.items.sortBy { it.timeMs }
            handler.items
        } catch (_: Exception) {
            // A corrupt response must not interrupt video playback or expose a partial document.
            emptyList()
        }
    }

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            return GZIPInputStream(bytes.inputStream()).use { it.readXml() }
        }
        val first = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() }
        if (bytes.size <= MAX_XML_BYTES && (first == '<'.code.toByte() || first == 0xef.toByte())) {
            try {
                return bytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                // A raw DEFLATE block can also start with whitespace followed by '<'.
            }
        }
        val inflater = Inflater(true)
        try {
            return InflaterInputStream(bytes.inputStream(), inflater).use { it.readXml() }
        } finally {
            inflater.end()
        }
    }

    private fun InputStream.readXml(): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = read(buf)
            if (n <= 0) break
            total += n
            require(total <= MAX_XML_BYTES)
            out.write(buf, 0, n)
        }
        return out.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    private class DanmakuHandler : DefaultHandler() {
        val items = mutableListOf<DanmakuItem>()
        private var params: String? = null
        private val text = StringBuilder()

        private var depth = 0

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External entities disabled")

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            depth++
            require(depth <= MAX_DEPTH && qName.length <= 128)
            if (qName == "d") {
                params = attributes.getValue("p")?.takeIf { it.length <= 1024 }
                text.clear()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (params == null) return
            if (length > MAX_TEXT - text.length) params = null
            else text.append(ch, start, length)
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            depth -= 1
            if (qName != "d") return
            val fields = params?.split(',', limit = 9) ?: return
            params = null
            if (fields.size < 4 || text.isBlank()) return
            val millis = (fields[0].trim().toDoubleOrNull() ?: return) * 1000
            if (!millis.isFinite() || millis < 0 || millis >= Long.MAX_VALUE.toDouble()) return
            val mode = when (fields[1].trim().toIntOrNull() ?: return) {
                4 -> DanmakuMode.BOTTOM
                5 -> DanmakuMode.TOP
                else -> DanmakuMode.SCROLL
            }
            val size = fields[2].trim().toIntOrNull()?.takeIf { it > 0 } ?: return
            val color = fields[3].trim().toIntOrNull()?.takeIf { it in 0..0xffffff } ?: return
            // Short records lack a server row ID. Keep their IDs distinct from positive server IDs.
            val id = fields.getOrNull(7)?.trim()?.toLongOrNull() ?: -(items.size + 1L)
            items += DanmakuItem(id, millis.roundToLong(), mode, size, color, text.toString())
        }
    }
}
