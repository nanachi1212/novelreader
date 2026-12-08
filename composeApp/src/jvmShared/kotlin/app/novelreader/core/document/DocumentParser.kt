package app.novelreader.core.document

import app.novelreader.core.detect.CharsetDetector
import app.novelreader.core.epub.EpubParser
import app.novelreader.core.io.Transcoder
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.Heading
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jchmlib.ChmFile
import org.jchmlib.ChmUnitInfo
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.net.URI
import java.nio.charset.Charset
import java.util.Locale

object DocumentParser {
    private const val MAX_PAGE = 32 * 1024 * 1024

    fun bytes(book: ChmFile, entry: ChmUnitInfo): ByteArray {
        require(entry.length in 0..MAX_PAGE.toLong()) { "CHM 項目過大：${entry.path}" }
        val buffer = book.retrieveObject(entry) ?: error("無法解壓縮：${entry.path}")
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun html(book: ChmFile, entry: ChmUnitInfo): Document {
        val data = bytes(book, entry)
        val header = String(data, 0, minOf(4096, data.size), Charsets.ISO_8859_1)
        val declared = Regex("""(?i)charset\s*=\s*['"]?([\w.-]+)""").find(header)?.groupValues?.get(1)
        val detected = CharsetDetector.detect(data)
        val charset = when {
            data.take(3) == listOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) -> Charsets.UTF_8
            declared != null -> runCatching { Charset.forName(if (declared.lowercase() in setOf("gb2312", "gbk")) "GB18030" else declared) }.getOrDefault(detected)
            detected == Charsets.UTF_8 -> detected
            else -> runCatching { Charset.forName(book.encoding) }.getOrDefault(detected)
        }
        return Jsoup.parse(String(data, charset).removePrefix("\uFEFF"))
    }

    fun localPath(base: String, ref: String): String? = runCatching {
        val clean = ref.substringBefore('#').replace('\\', '/').trim()
        val uri = URI(null, null, base, null).resolve(URI(clean.replace(" ", "%20"))).normalize()
        uri.path?.takeIf { uri.scheme == null && uri.authority == null && it.startsWith('/') }
    }.getOrNull()

    fun chm(file: File, out: File, progress: (Float) -> Unit): Transcoder.Result = ChmFile(file.path).use { book ->
        val pages = linkedMapOf<String, ChmUnitInfo>()
        var contents: ChmUnitInfo? = book.resolveObject(book.topicsFile)
        book.enumerate(ChmFile.CHM_ENUMERATE_NORMAL or ChmFile.CHM_ENUMERATE_FILES) { entry ->
            val id = entry.path.lowercase(Locale.ROOT)
            if (id.endsWith(".htm") || id.endsWith(".html") || id.endsWith(".xhtml")) pages[id] = entry
            if (contents == null && id.endsWith(".hhc")) contents = entry
        }
        val ordered = linkedMapOf<String, String>()
        contents?.let { toc ->
            for (obj in html(book, toc).select("object")) {
                val values = obj.select("param").associate { it.attr("name").lowercase(Locale.ROOT) to it.attr("value") }
                val path = localPath(toc.path, values["local"] ?: continue)?.lowercase(Locale.ROOT) ?: continue
                if (path in pages) ordered.putIfAbsent(path, values["name"].orEmpty())
            }
        }
        pages.keys.forEach { ordered.putIfAbsent(it, "") }
        val topics = ordered.toList()
        val dir = out.parentFile!!
        dir.mkdirs()
        File(dir, "topics.txt").bufferedWriter().use { writer -> topics.forEach { writer.appendLine(pages.getValue(it.first).path) } }
        Transcoder.writeSections(topics.size, out, progress) { i ->
            val (path, label) = topics[i]
            val doc = html(book, pages.getValue(path))
            val title = label.ifBlank { doc.title().ifBlank { doc.selectFirst("h1,h2")?.text().orEmpty().ifBlank { path.substringAfterLast('/') } } }
            title to paragraphs(doc)
        }
    }

    fun chapterHtml(book: ChmFile, path: String): String {
        val doc = html(book, requireNotNull(book.resolveObject(path)))
        doc.select("script,iframe,frame,object,embed,form,base,meta[http-equiv]").remove()
        return doc.outerHtml()
    }
    private fun paragraphs(doc: Document): List<String> {
        doc.select("script,style,object,iframe").remove()
        return EpubParser.extractParagraphs(doc.body()).ifEmpty { listOf("此章節含非文字內容，請點「原頁」查看。") }
    }
    fun markdown(file: File, out: File, forced: String?, progress: (Float) -> Unit): Transcoder.Result {
        require(file.length() <= MAX_PAGE) { "Markdown 超過 32 MiB，無法解析" }
        val data = file.readBytes()
        val charset = forced?.takeUnless { it == "AUTO" }?.let(CharsetDetector::safeCharset) ?: CharsetDetector.detect(data)
        val extensions = listOf(TablesExtension.create())
        val parser = Parser.builder().extensions(extensions).build()
        val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()
        val document = parser.parse(String(data, charset).removePrefix("\uFEFF"))
        val sections = mutableListOf<Pair<String, StringBuilder>>()
        var node = document.firstChild
        while (node != null) {
            val rendered = renderer.render(node)
            if (node is Heading || sections.isEmpty()) {
                sections.add((if (node is Heading) Jsoup.parse(rendered).text() else "開始") to StringBuilder())
            }
            sections.last().second.append(rendered)
            node = node.next
        }
        val folder = File(out.parentFile, "markdown").apply { mkdirs() }
        return Transcoder.writeSections(sections.size, out, progress) { i ->
            val (title, section) = sections[i]
            File(folder, "$i.html").writeText(section.toString())
            title to paragraphs(Jsoup.parseBodyFragment(section.toString()))
        }.copy(charsetName = charset.name())
    }
}
