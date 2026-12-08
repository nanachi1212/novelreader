package app.novelreader.core.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor
import org.w3c.dom.Element as XmlElement
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * EPUB 解析：container.xml → OPF（manifest/spine）→ EPUB3 nav 或 EPUB2 NCX 目錄，
 * jsoup 抽正文（保留段落換行）。輸出結構跟既有 TXT 管線相容（章節標題 + 段落清單）。
 */
object EpubParser {

    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    private const val MAX_CHAPTERS = 20_000
    private const val MAX_TEXT_CHARS = 64L * 1024 * 1024

    /** 整次解析實際讀出的位元組數：spine 可重複引用同一檔案，宣告大小檢查擋不住 */
    private class ReadBudget(var remaining: Long = MAX_TOTAL_BYTES)

    data class ParsedChapter(val title: String, val paragraphs: List<String>)
    data class ParsedBook(val chapters: List<ParsedChapter>, val coverBytes: ByteArray?)

    private val blockTags = setOf(
        "p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "tr", "section", "article", "br",
    )

    fun parse(epubFile: File): ParsedBook {
        ZipFile(epubFile).use { zip ->
            val budget = ReadBudget()
            var declaredTotal = 0L
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val size = entries.nextElement().size
                if (size > MAX_ENTRY_BYTES) throw IllegalArgumentException("EPUB 內含超過 32 MB 的單一檔案")
                if (size > 0 && declaredTotal > MAX_TOTAL_BYTES - size) {
                    throw IllegalArgumentException("EPUB 解壓後內容超過 256 MB")
                }
                if (size > 0) declaredTotal += size
            }
            val containerXml = readEntry(zip, "META-INF/container.xml", budget)
                ?: throw IllegalArgumentException("不是有效的 EPUB 檔案（找不到 container.xml）")
            val opfPath = parseContainer(containerXml)
            val opfBytes = readEntry(zip, opfPath, budget)
                ?: throw IllegalArgumentException("EPUB 缺少 OPF 檔案：$opfPath")
            val opfDir = opfPath.substringBeforeLast('/', "")

            val opf = parseOpf(opfBytes)
            val navTitles = loadNavTitles(zip, opf, opfDir, budget)

            val coverBytes = opf.coverHref?.let { readEntry(zip, resolvePath(opfDir, it), budget) }

            val chapters = ArrayList<ParsedChapter>()
            var textChars = 0L
            for (idref in opf.spine) {
                val item = opf.manifest[idref] ?: continue
                if (!item.mediaType.contains("html") && !item.mediaType.contains("xml")) continue
                val fullPath = resolvePath(opfDir, item.href)
                val bytes = readEntry(zip, fullPath, budget) ?: continue
                val html = String(bytes, detectHtmlCharset(bytes))
                val doc = Jsoup.parse(html, fullPath)

                val paragraphs = extractParagraphs(doc.body())
                if (paragraphs.isEmpty()) continue
                textChars += paragraphs.sumOf { it.length.toLong() }
                if (textChars > MAX_TEXT_CHARS) throw IllegalArgumentException("EPUB 正文過長，無法匯入")
                if (chapters.size >= MAX_CHAPTERS) throw IllegalArgumentException("EPUB 章節數過多，無法匯入")

                val title = navTitles[normalizePath(fullPath)]
                    ?: doc.select("h1,h2,h3").firstOrNull()?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: doc.title().trim().takeIf { it.isNotBlank() }
                    ?: item.href.substringAfterLast('/').substringBeforeLast('.')

                chapters.add(ParsedChapter(title, paragraphs))
            }

            return ParsedBook(chapters, coverBytes)
        }
    }

    // ---- container.xml ----

    private fun parseContainer(bytes: ByteArray): String {
        val doc = newXmlDoc(bytes)
        val rootfiles = doc.getElementsByTagName("rootfile")
        for (i in 0 until rootfiles.length) {
            val el = rootfiles.item(i) as? XmlElement ?: continue
            val fullPath = el.getAttribute("full-path")
            if (fullPath.isNotBlank()) return fullPath
        }
        throw IllegalArgumentException("container.xml 缺少 rootfile")
    }

    // ---- OPF ----

    private data class ManifestItem(val href: String, val mediaType: String, val properties: String)
    private data class Opf(
        val manifest: Map<String, ManifestItem>,
        val spine: List<String>,
        val navHref: String?,      // EPUB3 nav 文件（manifest id 對應的 href，已解析為相對 opfDir 路徑）
        val ncxHref: String?,      // EPUB2 NCX 文件
        val coverHref: String?,
    )

    private fun parseOpf(bytes: ByteArray): Opf {
        val doc = newXmlDoc(bytes)

        val manifest = LinkedHashMap<String, ManifestItem>()
        val manifestNodes = doc.getElementsByTagName("item")
        for (i in 0 until manifestNodes.length) {
            val el = manifestNodes.item(i) as? XmlElement ?: continue
            val id = el.getAttribute("id")
            if (id.isBlank()) continue
            manifest[id] = ManifestItem(
                href = el.getAttribute("href"),
                mediaType = el.getAttribute("media-type") ?: "",
                properties = el.getAttribute("properties") ?: "",
            )
        }

        val spine = ArrayList<String>()
        var ncxId: String? = null
        val spineNodes = doc.getElementsByTagName("spine")
        if (spineNodes.length > 0) {
            val spineEl = spineNodes.item(0) as XmlElement
            ncxId = spineEl.getAttribute("toc").takeIf { it.isNotBlank() }
            val itemrefs = spineEl.getElementsByTagName("itemref")
            for (i in 0 until itemrefs.length) {
                val el = itemrefs.item(i) as? XmlElement ?: continue
                if (el.getAttribute("linear") == "no") continue
                val idref = el.getAttribute("idref")
                if (idref.isNotBlank()) spine.add(idref)
            }
        }

        val navHref = manifest.values.find { it.properties.contains("nav") }?.href
        val ncxHref = ncxId?.let { manifest[it]?.href }
            ?: manifest.values.find { it.mediaType.contains("ncx") }?.href

        var coverHref = manifest.values.find { it.properties.contains("cover-image") }?.href
        if (coverHref == null) {
            val metaNodes = doc.getElementsByTagName("meta")
            for (i in 0 until metaNodes.length) {
                val el = metaNodes.item(i) as? XmlElement ?: continue
                if (el.getAttribute("name") == "cover") {
                    val coverId = el.getAttribute("content")
                    coverHref = manifest[coverId]?.href
                    break
                }
            }
        }

        return Opf(manifest, spine, navHref, ncxHref, coverHref)
    }

    // ---- 目錄（EPUB3 nav 或 EPUB2 NCX），回傳「解析後路徑 → 標題」 ----

    private fun loadNavTitles(zip: ZipFile, opf: Opf, opfDir: String, budget: ReadBudget): Map<String, String> {
        opf.navHref?.let { navHref ->
            val fullPath = resolvePath(opfDir, navHref)
            val bytes = readEntry(zip, fullPath, budget)
            if (bytes != null) {
                val titles = parseNav3(bytes, fullPath)
                if (titles.isNotEmpty()) return titles
            }
        }
        opf.ncxHref?.let { ncxHref ->
            val fullPath = resolvePath(opfDir, ncxHref)
            val bytes = readEntry(zip, fullPath, budget)
            if (bytes != null) return parseNcx2(bytes, fullPath.substringBeforeLast('/', ""))
        }
        return emptyMap()
    }

    private fun parseNav3(bytes: ByteArray, navFullPath: String): Map<String, String> {
        val navDir = navFullPath.substringBeforeLast('/', "")
        val doc = Jsoup.parse(String(bytes, detectHtmlCharset(bytes)), navFullPath)
        val nav = doc.select("nav[epub|type=toc]").firstOrNull() ?: doc.select("nav").firstOrNull()
        ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (a in nav.select("a[href]")) {
            val href = a.attr("href").substringBefore('#')
            if (href.isBlank()) continue
            val title = a.text().trim()
            if (title.isEmpty()) continue
            val path = normalizePath(resolvePath(navDir, href))
            result.putIfAbsent(path, title)
        }
        return result
    }

    private fun parseNcx2(bytes: ByteArray, ncxDir: String): Map<String, String> {
        val doc = newXmlDoc(bytes)
        val result = LinkedHashMap<String, String>()
        val navPoints = doc.getElementsByTagName("navPoint")
        for (i in 0 until navPoints.length) {
            val el = navPoints.item(i) as? XmlElement ?: continue
            val textNodes = el.getElementsByTagName("text")
            val title = if (textNodes.length > 0) textNodes.item(0).textContent?.trim().orEmpty() else ""
            val contentNodes = el.getElementsByTagName("content")
            val src = if (contentNodes.length > 0) (contentNodes.item(0) as XmlElement).getAttribute("src") else ""
            val href = src.substringBefore('#')
            if (title.isEmpty() || href.isBlank()) continue
            val path = normalizePath(resolvePath(ncxDir, href))
            result.putIfAbsent(path, title)
        }
        return result
    }

    // ---- 正文抽取：保留段落換行，去除標籤 ----

    internal fun extractParagraphs(body: Element): List<String> {
        val sb = StringBuilder()
        body.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> sb.append(node.text())
                    is Element -> if (node.tagName().equals("br", ignoreCase = true)) sb.append('\n')
                    else -> {}
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.tagName().lowercase() in blockTags) sb.append('\n')
            }
        })
        return sb.toString().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    // ---- helpers ----

    private fun newXmlDoc(bytes: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            // EPUB 來自不受信任的檔案。禁止 DOCTYPE 與外部實體，避免 XXE
            // 讀取本機檔案或對內網發出請求。
            val hardened = runCatching {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }.isSuccess
            // Android 的 parser 不支援上面這些 Xerces feature（setFeature 直接丟例外，所有 EPUB 都匯入失敗），
            // 它本身不讀外部實體；改成拒絕任何宣告實體的檔案，擋掉 XXE 與實體膨脹。
            if (!hardened && String(bytes.filter { it != 0.toByte() }.toByteArray(), Charsets.ISO_8859_1)
                    .contains("<!ENTITY", ignoreCase = true)
            ) {
                throw IllegalArgumentException("EPUB 含有不安全的 XML 實體宣告，已拒絕匯入")
            }
            // Android 的 parser 不一定實作 JAXP 1.5 屬性；DOCTYPE/實體 features
            // 是主要防線，支援時再加上這兩層限制。
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
            // 預設就是 false；Android 的實作連設 false 都丟 UnsupportedOperationException
            runCatching { isXIncludeAware = false }
            setExpandEntityReferences(false)
        }
        return factory.newDocumentBuilder().parse(bytes.inputStream())
    }

    private fun readEntry(zip: ZipFile, path: String, budget: ReadBudget): ByteArray? {
        val entry = zip.getEntry(path) ?: zip.getEntry(path.removePrefix("/")) ?: return null
        return zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_ENTRY_BYTES) throw IllegalArgumentException("EPUB 內含超過 32 MB 的單一檔案")
                budget.remaining -= read
                if (budget.remaining < 0) throw IllegalArgumentException("EPUB 解壓後內容超過 256 MB")
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
    }

    /** 解析 baseDir 下的相對路徑（處理 ../），回傳 zip 內的完整路徑 */
    private fun resolvePath(baseDir: String, href: String): String {
        if (href.startsWith("/")) return href.removePrefix("/")
        val combined = if (baseDir.isBlank()) href else "$baseDir/$href"
        val parts = ArrayList<String>()
        for (seg in combined.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun normalizePath(path: String): String = path.substringBefore('#')

    private fun detectHtmlCharset(bytes: ByteArray): Charset {
        val prologue = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        val match = Regex("""encoding\s*=\s*["']([\w-]+)["']""", RegexOption.IGNORE_CASE).find(prologue)
            ?: Regex("""charset\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE).find(prologue)
        val name = match?.groupValues?.get(1)
        return name?.let {
            try {
                Charset.forName(it)
            } catch (_: Exception) {
                Charsets.UTF_8
            }
        } ?: Charsets.UTF_8
    }
}
