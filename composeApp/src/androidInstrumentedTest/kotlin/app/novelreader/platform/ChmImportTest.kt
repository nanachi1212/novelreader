package app.novelreader.platform

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.novelreader.core.document.DocumentParser
import app.novelreader.reader.ChapterLoader
import app.novelreader.reader.SearchEngine
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.jchmlib.ChmFile
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ChmImportTest {
    @Test fun readsMixedChineseChaptersInIndexSearchAndWebView() = runBlocking {
        val device = InstrumentationRegistry.getInstrumentation()
        val dir = Files.createTempDirectory(device.targetContext.cacheDir.toPath(), "mixed-chm").toFile()
        try {
            val file = File(dir, "mixed.chm")
            device.context.assets.open("documents/mixed.chm").use { input -> file.outputStream().use(input::copyTo) }
            val out = File(dir, "content.txt")
            val result = DocumentParser.chm(file, out) {}
            assertEquals(listOf("第一章", "第二章", "第三章"), result.chapters.map { it.title })
            val search = SearchEngine(ChapterLoader(out, result.chapters))
            val topics = File(dir, "topics.txt").readLines()
            ChmFile(file.path).use { archive ->
                assertEquals("/目錄.hhc", archive.topicsFile)
                for ((index, expected) in listOf("歡迎光臨正文", "閱讀測試正文", "傳統中文正文").withIndex()) {
                    assertEquals(index, search.search(expected).toList().single().chapterIndex)
                    val body = ArrayBlockingQueue<String>(1)
                    val html = DocumentParser.chapterHtml(archive, topics[index])
                    lateinit var view: WebView
                    device.runOnMainSync {
                        view = WebView(device.targetContext)
                        view.settings.javaScriptEnabled = true
                        view.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(web: WebView, url: String) {
                                web.evaluateJavascript("document.characterSet + '|' + document.body.innerText") {
                                    body.offer(JSONTokener(it).nextValue().toString())
                                }
                            }
                        }
                        view.loadDataWithBaseURL("https://reader.invalid/", html, "text/html", "UTF-8", null)
                    }
                    try {
                        assertEquals("UTF-8|$expected", body.poll(20, TimeUnit.SECONDS)?.trim())
                    } finally { device.runOnMainSync { view.destroy() } }
                }
            }
        } finally { dir.deleteRecursively() }
    }
}
