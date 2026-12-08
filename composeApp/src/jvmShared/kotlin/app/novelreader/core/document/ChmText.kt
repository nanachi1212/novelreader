package app.novelreader.core.document

import app.novelreader.core.detect.CharsetDetector
import java.nio.ByteBuffer
import java.nio.charset.Charset

internal object ChmText {
    private val declaration = Regex("""(?i)<meta\b[^>]*?\bcharset\s*=\s*['"\s]*([\w.-]+)""")
    val modes = CharsetDetector.manualOptions

    private fun charset(name: String?): Charset? = name?.let {
        val canonical = when (it.lowercase()) {
            "gb2312", "gbk", "cp936", "windows-936", "x-gbk", "gb18030" -> "GB18030"
            "cp950", "windows-950", "big-5", "big5", "x-big5" -> "Big5"
            else -> it
        }
        runCatching { Charset.forName(canonical) }.getOrNull()
    }

    private fun strict(data: ByteArray, cs: Charset): String? = try {
        cs.newDecoder().decode(ByteBuffer.wrap(data)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) { null }

    fun decode(data: ByteArray, hint: String?, mode: String): String {
        require(mode in modes) { "不支援的 CHM 編碼：$mode" }
        if (mode != "AUTO") return String(data, Charset.forName(mode)).removePrefix("\uFEFF")
        fun prefix(vararg bytes: Int) = data.size >= bytes.size && bytes.indices.all { (data[it].toInt() and 255) == bytes[it] }
        val unicode = when {
            prefix(0xff, 0xfe, 0, 0) -> charset("UTF-32LE")
            prefix(0, 0, 0xfe, 0xff) -> charset("UTF-32BE")
            prefix(0xff, 0xfe) -> Charsets.UTF_16LE
            prefix(0xfe, 0xff) -> Charsets.UTF_16BE
            prefix(0xef, 0xbb, 0xbf) -> Charsets.UTF_8
            else -> null
        }
        if (unicode != null) return String(data, unicode).removePrefix("\uFEFF")
        for (i in 0 until minOf(128, data.size - 3) step 2) {
            if (data[i] == 60.toByte() && data[i+1] == 0.toByte() && data[i+3] == 0.toByte()) return String(data, Charsets.UTF_16LE)
            if (data[i] == 0.toByte() && data[i+1] == 60.toByte() && data[i+2] == 0.toByte()) return String(data, Charsets.UTF_16BE)
        }
        val head = String(data, 0, minOf(8192, data.size), Charsets.ISO_8859_1)
        val declared = charset(declaration.find(head)?.groupValues?.get(1))
        strict(data, Charsets.UTF_8)?.let { return it }
        if (declared != null) strict(data, declared)?.let { return it }
        val detected = CharsetDetector.detect(data)
        val book = charset(hint)
        val chinese = detected.name().lowercase() in setOf("gb18030", "gbk", "big5", "big5-hkscs")
        val candidates = if (chinese) listOf(detected, book) else listOf(book, detected)
        for (cs in candidates.filterNotNull().distinct()) strict(data, cs)?.let { return it }
        return String(data, declared ?: book ?: detected)
    }
}
