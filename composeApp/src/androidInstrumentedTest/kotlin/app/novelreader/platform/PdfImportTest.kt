package app.novelreader.platform

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.novelreader.reader.ChapterLoader
import app.novelreader.reader.SearchEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class PdfImportTest {
    @Test fun originalPagesAndFullBookSearch() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = Files.createTempDirectory(cache.toPath(), "pdf-import").toFile()
        try {
            val source = File(dir, "sample.pdf")
            val doc = PdfDocument()
            try {
                for (n in 1..2) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(320, 450, n).create())
                    if (n == 2) page.canvas.drawText("Find this chapter", 20f, 80f, Paint().apply { textSize = 24f })
                    doc.finishPage(page)
                }
                source.outputStream().use(doc::writeTo)
            } finally { doc.close() }
            val out = File(dir, "content.txt")
            val result = indexAndroidPdf(source, out) {}
            assertEquals(2, result.chapters.size)
            val reader = ChapterLoader(out, result.chapters)
            assertTrue(reader.load(0).paragraphs.first().contains("原頁"))
            val match = SearchEngine(reader).search("chapter").toList().single()
            assertEquals(1, match.chapterIndex)
            PdfRenderer(ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                renderer.openPage(1).use { page ->
                    val bitmap = android.graphics.Bitmap.createBitmap(320, 450, android.graphics.Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val pixels = IntArray(320 * 450)
                    bitmap.getPixels(pixels, 0, 320, 0, 0, 320, 450)
                    assertTrue(pixels.any { it != android.graphics.Color.WHITE })
                    bitmap.recycle()
                }
            }
        } finally { dir.deleteRecursively() }
    }
}
