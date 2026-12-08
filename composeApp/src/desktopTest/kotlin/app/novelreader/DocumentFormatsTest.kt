package app.novelreader

import app.novelreader.core.document.DocumentParser
import app.novelreader.reader.ChapterLoader
import app.novelreader.reader.SearchEngine
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class DocumentFormatsTest {
    @Test fun markdownSectionsFeedTheExistingSearchAndReader() = runBlocking {
        val dir = Files.createTempDirectory("novelreader-md").toFile()
        try {
            val source = File(dir, "notes.md")
            source.writeText("# 首章\n\n- 開始\n\n## 手冊\n\n這是**關鍵詞**。\n\n```\nprint(42)\n```")
            val out = File(dir, "book/content.txt")
            val result = DocumentParser.markdown(source, out, null) {}
            assertEquals(listOf("首章", "手冊"), result.chapters.map { it.title })
            val hits = SearchEngine(ChapterLoader(out, result.chapters)).search("關鍵詞").toList()
            assertEquals(1, hits.single().chapterIndex)
            assertContains(File(out.parentFile, "markdown/1.html").readText(), "<strong>關鍵詞</strong>")
        } finally { dir.deleteRecursively() }
    }

    @Test fun chineseChmPagesWithoutDeclarations() {
        val html = "<html><title>這本書的內容與章節</title></html>"
        for (encoding in listOf("UTF-16LE", "UTF-16BE", "UTF-8", "Big5")) {
            val bytes = html.toByteArray(charset(encoding))
            assertEquals(html, app.novelreader.core.document.ChmText.decode(bytes, "Big5", "AUTO"))
        }
        val ambiguous = "<p>這本書</p>".toByteArray(charset("Big5"))
        assertEquals("<p>這本書</p>", app.novelreader.core.document.ChmText.decode(ambiguous, "GBK", "Big5"))
    }

    @Test fun chineseChmContentsImagesAndBodySearch() = runBlocking {
        for ((sample, word) in listOf("big5" to "電腦", "lzx-gbk" to "电脑")) {
            val dir = Files.createTempDirectory("novelreader-chm").toFile()
            try {
                val source = File(dir, "original.chm")
                javaClass.getResourceAsStream("/documents/$sample.chm")!!.use { source.writeBytes(it.readBytes()) }
                val out = File(dir, "content.txt")
                val result = DocumentParser.chm(source, out) {}
                assertEquals(2, result.chapters.size)
                val search = SearchEngine(ChapterLoader(out, result.chapters))
                assertTrue(search.search(word).toList().any { it.excerpt.contains(word) })
                assertFalse(out.readText().contains("只有腳本不能搜尋"))
                org.jchmlib.ChmFile(source.path).use { archive ->
                    assertNotNull(archive.resolveObject("/圖片.svg"))
                }
            } finally { dir.deleteRecursively() }
        }
    }
}
