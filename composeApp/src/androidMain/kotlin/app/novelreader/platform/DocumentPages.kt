package app.novelreader.platform

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.webkit.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import app.novelreader.core.document.DocumentParser
import app.novelreader.core.io.Transcoder
import app.novelreader.core.model.BookMeta
import app.novelreader.data.chmIndexDirectory
import app.novelreader.core.model.BookFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jchmlib.ChmFile
import java.io.File
import java.net.URI
import kotlin.math.sqrt

private inline fun <T> withPdf(file: File, work: (PdfRenderer) -> T): T =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use(work) }

internal fun indexAndroidPdf(file: File, content: File, progress: (Float) -> Unit): Transcoder.Result =
    withPdf(file) { renderer ->
        Transcoder.writeSections(renderer.pageCount, content, progress) { index ->
            renderer.openPage(index).use { page ->
                val lines = if (Build.VERSION.SDK_INT >= 35) page.textContents.flatMap { part ->
                    part.text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                } else emptyList()
                "第 ${index + 1} 頁" to lines.ifEmpty { listOf(if (Build.VERSION.SDK_INT >= 35)
                    "此頁沒有可擷取的文字。點畫面中央，再點「原頁」查看。"
                    else "點畫面中央，再點「原頁」查看。PDF 文字搜尋需要 Android 15 以上。") }
            }
        }
    }

@Composable
internal fun AndroidOriginalPage(directory: File, meta: BookMeta, page: Int, navigate: (Int) -> Unit) {
    if (meta.format == BookFormat.PDF) PdfPage(File(directory, "original.pdf"), page)
    else key(directory, meta.chmEncoding, page) { HtmlPage(directory, meta, page, navigate) }
}

@Composable
private fun PdfPage(file: File, page: Int) {
    var zoom by remember { mutableIntStateOf(1) }
    Column {
        Row {
            TextButton(onClick = { zoom-- }, enabled = zoom > 1) { Text("縮小") }
            TextButton(onClick = { zoom++ }, enabled = zoom < 4) { Text("放大") }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val desiredWidth = constraints.maxWidth.coerceAtLeast(1) * zoom
            var image by remember(file, page, desiredWidth) { mutableStateOf<Bitmap?>(null) }
            var error by remember(file, page, desiredWidth) { mutableStateOf("") }
            LaunchedEffect(file, page, desiredWidth) {
                try {
                    image = withContext(Dispatchers.IO) {
                        withPdf(file) { doc -> doc.openPage(page).use { p ->
                            val scale = minOf(desiredWidth.toDouble() / p.width,
                                sqrt(4_000_000.0 / (p.width.toDouble() * p.height)))
                            val bmp = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1),
                                (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(AndroidColor.WHITE)
                            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bmp
                        } }
                    }
                } catch (e: java.io.IOException) { error = e.localizedMessage ?: "無法顯示 PDF" }
            }
            val bmp = image
            if (bmp != null) {
                val width = maxWidth * zoom
                Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())) {
                    Image(bmp.asImageBitmap(), "第 ${page + 1} 頁", Modifier.size(width, width * bmp.height / bmp.width))
                }
            } else if (error.isNotBlank()) Text(error) else CircularProgressIndicator()
        }
    }
}

private const val BOOK_HOST = "reader.invalid"

/** WebView loads a chapter, styles and images on different worker threads. */
private class ChapterResources(private val archive: File, private val mode: String) : java.io.Closeable {
    private var book: ChmFile? = null
    private var closed = false
    @Synchronized fun read(path: String, html: Boolean): ByteArray? {
        if (closed) return null
        val source = book ?: ChmFile(archive.path).also { book = it }
        val entry = source.resolveObject(path) ?: return null
        return if (html) DocumentParser.chapterHtml(source, path, mode).toByteArray() else DocumentParser.bytes(source, entry)
    }
    @Synchronized override fun close() { closed = true; book?.close(); book = null }
}

@Composable
private fun HtmlPage(dir: File, meta: BookMeta, page: Int, navigate: (Int) -> Unit) {
    val format = meta.format
    val resources = remember(dir, meta.chmEncoding) { ChapterResources(File(dir, "original.chm"), meta.chmEncoding ?: "AUTO") }
    DisposableEffect(resources) { onDispose { resources.close() } }
    var address by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var paths by remember { mutableStateOf(emptyList<String>()) }
    val activeNavigate by rememberUpdatedState(navigate)
    LaunchedEffect(Unit) {
        try {
            if (format == BookFormat.CHM) {
                paths = withContext(Dispatchers.IO) { File(chmIndexDirectory(dir, meta.chmEncoding), "topics.txt").readLines() }
                address = URI("https", BOOK_HOST, paths[page], null).toASCIIString()
            } else address = "https://$BOOK_HOST/markdown"
        } catch (e: Exception) { error = e.localizedMessage ?: "無法讀取" }
    }
    val url = address
    if (url == null) { if (error.isEmpty()) CircularProgressIndicator() else Text(error); return }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme != "https" || request.url.host != BOOK_HOST) return true
                    val target = paths.indexOfFirst { it.equals(request.url.path, true) }
                    if (target >= 0 && target != page) { activeNavigate(target); return true }
                    return false
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    fun missing() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), null)
                    if (request.url.scheme != "https" || request.url.host != BOOK_HOST) return missing()
                    val path = request.url.path ?: return missing()
                    val ext = path.substringAfterLast('.').lowercase()
                    val html = path == "/markdown" || ext in setOf("htm", "html", "xhtml")
                    return try {
                        val data = if (format == BookFormat.MARKDOWN) {
                            if (path != "/markdown") return missing()
                            File(dir, "markdown/$page.html").readBytes()
                        } else resources.read(path, html) ?: return missing()
                        val content = if (html) {
                            val doc = org.jsoup.Jsoup.parse(String(data, Charsets.UTF_8))
                            doc.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
                            doc.head().appendElement("style").appendText("body{line-height:1.65;overflow-wrap:anywhere}img{max-width:100%;height:auto}pre{white-space:pre-wrap}table{border-collapse:collapse}td,th{padding:.25em;border:1px solid #aaa}")
                            doc.outerHtml().toByteArray()
                        } else data
                        val mime = if (html) "text/html" else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                        WebResourceResponse(mime, if (html) "utf-8" else null, 200, "OK",
                            mapOf("Content-Security-Policy" to "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self'; form-action 'none'; base-uri 'none'"),
                            content.inputStream())
                    } catch (_: Exception) { missing() }
                }
            }
            loadUrl(url)
        }
    }, onRelease = { it.stopLoading(); it.destroy() }, update = {})
}
