package app.novelreader.platform

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

class AndroidPlatform(
    private val activity: ComponentActivity,
    private val launchOpenDocument: () -> Unit,
    /** 參數是選擇器一開始顯示的資料夾（只是建議，null 用系統預設） */
    private val launchOpenTree: (Uri?) -> Unit,
) : Platform {

    private var volumeKeyHandler: ((Boolean) -> Boolean)? = null

    override val isDesktop = false

    override fun indexPdf(file: File, content: File, progress: (Float) -> Unit) =
        indexAndroidPdf(file, content, progress)

    @androidx.compose.runtime.Composable
    override fun OriginalPage(directory: File, meta: app.novelreader.core.model.BookMeta, page: Int, navigate: (Int) -> Unit) {
        AndroidOriginalPage(directory, meta, page, navigate)
    }

    override val appDataDir: File get() = activity.filesDir

    override val tts: app.novelreader.tts.TtsEngine by lazy {
        app.novelreader.tts.AndroidTtsEngine(activity.applicationContext)
    }

    private var docDeferred: CompletableDeferred<Uri?>? = null
    private var treeDeferred: CompletableDeferred<Uri?>? = null

    fun onDocumentPicked(uri: Uri?) {
        docDeferred?.complete(uri)
    }

    fun onTreePicked(uri: Uri?) {
        treeDeferred?.complete(uri)
    }

    override suspend fun pickBookFile(): BookSource? {
        val deferred = CompletableDeferred<Uri?>()
        docDeferred = deferred
        withContext(Dispatchers.Main) { launchOpenDocument() }
        val uri = deferred.await() ?: return null
        try {
            activity.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        return SafBookSource(activity, uri)
    }

    private suspend fun pickTree(initial: Uri?, flags: Int): Uri? {
        val deferred = CompletableDeferred<Uri?>()
        treeDeferred = deferred
        withContext(Dispatchers.Main) { launchOpenTree(initial) }
        val uri = deferred.await() ?: return null
        try {
            activity.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: Exception) {
        }
        return uri
    }

    override suspend fun pickSyncFolder(): SyncFolder? =
        pickTree(null, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            ?.let { SafSyncFolder(activity, it) }

    override suspend fun pickScanFolder(): String? =
        pickTree(DOWNLOADER_NOVELS, Intent.FLAG_GRANT_READ_URI_PERMISSION)?.toString()

    override suspend fun pickBookFolder(): List<FolderBook>? {
        val tree = pickTree(null, Intent.FLAG_GRANT_READ_URI_PERMISSION) ?: return null
        return withContext(Dispatchers.IO) {
            readFolder(tree, recursive = false).map { FolderBook(it, null) }
        }
    }

    override fun listScanFolder(uriOrPath: String): List<BookSource>? = try {
        readFolder(Uri.parse(uriOrPath), recursive = true)
    } catch (_: Exception) {
        null
    }

    /**
     * 一個資料夾查一次（DocumentFile 每個檔案還要各查一次，截圖資料夾一堆 PNG 時很慢）。
     * 「.」開頭的略過：下載中的檔案在磁碟上叫 .pending-*，還沒寫完。
     */
    private fun readFolder(tree: Uri, recursive: Boolean): List<BookSource> {
        val books = mutableListOf<BookSource>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        fun walk(docId: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cursor = activity.contentResolver.query(children, columns, null, null, null)
                ?: throw java.io.IOException("無法讀取資料夾")
            cursor.use { c ->
                val idColumn = c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val nameColumn = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val typeColumn = c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val sizeColumn = c.getColumnIndex(Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    val id = c.getString(idColumn)
                    val name = c.getString(nameColumn) ?: continue
                    when {
                        name.startsWith(".") -> {}
                        c.getString(typeColumn) == Document.MIME_TYPE_DIR -> { if (recursive) walk(id) }
                        app.novelreader.core.model.BookFormat.fromName(name) != null ->
                            books += SafBookSource(activity, DocumentsContract.buildDocumentUriUsingTree(tree, id),
                                name, if (sizeColumn < 0 || c.isNull(sizeColumn)) 0L else c.getLong(sizeColumn))
                    }
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree))
        return books
    }

    override fun resolveSource(uriOrPath: String): BookSource? = try {
        val uri = Uri.parse(uriOrPath)
        SafBookSource(activity, uri).also { it.sizeBytes }
    } catch (_: Exception) {
        null
    }

    override fun resolveSyncFolder(uriOrPath: String): SyncFolder? = try {
        SafSyncFolder(activity, Uri.parse(uriOrPath)).also { it.list() }  // 驗證權限
    } catch (_: Exception) {
        null
    }

    override fun listFonts(): List<AppFont> = listOf(
        AppFont("sans", "系統黑體"),
        AppFont("serif", "系統明體（Serif）"),
        AppFont("mono", "等寬字體"),
    )

    override fun resolveFontFamily(id: String?): FontFamily? = when (id) {
        null, "sans" -> null // Compose 預設即系統字體
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> null
    }

    override fun keepScreenOn(on: Boolean) {
        activity.runOnUiThread {
            if (on) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun setVolumeKeyHandler(handler: ((Boolean) -> Boolean)?) {
        volumeKeyHandler = handler
    }

    fun handleVolumeKey(keyCode: Int, action: Int): Boolean {
        if (action != android.view.KeyEvent.ACTION_DOWN) return false
        return when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP -> volumeKeyHandler?.invoke(false) == true
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> volumeKeyHandler?.invoke(true) == true
            else -> false
        }
    }

    override fun decodeImage(bytes: ByteArray): ImageBitmap? = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** 萬用下載器存小說的地方（下載/萬用下載器/小說），選資料夾時先開在這裡 */
        val DOWNLOADER_NOVELS: Uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Download/萬用下載器/小說"
        )
    }
}

class SafBookSource(
    private val activity: ComponentActivity,
    private val uri: Uri,
    private val listedName: String? = null,
    private val listedSize: Long? = null,
    private val incomingMime: String? = null,
) : BookSource {

    override val displayName: String by lazy {
        listedName?.let { return@lazy it }
        val pathName = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        var name = pathName
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) name = cursor.getString(idx)?.takeIf { it.isNotBlank() } ?: pathName
        }
        if (app.novelreader.core.model.BookFormat.fromName(name) != null) return@lazy name
        if (pathName.endsWith(".chm", ignoreCase = true)) return@lazy pathName

        fun suffixFor(type: String?) = when (type?.substringBefore(';')?.lowercase()) {
            "application/pdf" -> "pdf"
            "application/epub+zip" -> "epub"
            "text/plain" -> "txt"
            "text/markdown", "text/x-markdown" -> "md"
            "application/vnd.ms-htmlhelp", "application/x-chm", "application/chm", "application/x-ms-chm" -> "chm"
            else -> null
        }
        val suffix = suffixFor(incomingMime) ?: suffixFor(activity.contentResolver.getType(uri))
            ?: "chm".takeIf { open().buffered().use { input -> "ITSF".all { input.read() == it.code } } }
        if (suffix != null) "${name.ifBlank { "文件" }}.$suffix" else name
    }

    override val sizeBytes: Long by lazy {
        listedSize?.let { return@lazy it }
        var size = 0L
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst()) size = cursor.getLong(idx)
        }
        size
    }

    override val uriOrPath: String get() = uri.toString()

    override fun open(): InputStream =
        activity.contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("無法開啟檔案（權限可能已失效）")
}

class SafSyncFolder(
    private val activity: ComponentActivity,
    private val treeUri: Uri,
) : SyncFolder {

    override val displayPath: String get() = treeUri.lastPathSegment ?: treeUri.toString()

    private fun dir(): DocumentFile? {
        val root = DocumentFile.fromTreeUri(activity, treeUri) ?: return null
        val existing = root.findFile("_novelreader")
        return when {
            existing != null && existing.isDirectory -> existing
            existing == null -> root.createDirectory("_novelreader")
            else -> null
        }
    }

    override fun list(): List<String> =
        dir()?.listFiles()?.filter { it.isFile }?.mapNotNull { it.name } ?: emptyList()

    override fun read(name: String): ByteArray? = try {
        dir()?.findFile(name)?.let { f ->
            activity.contentResolver.openInputStream(f.uri)?.use { it.readBytes() }
        }
    } catch (_: Exception) {
        null
    }

    override fun write(name: String, bytes: ByteArray): Boolean = try {
        val d = dir() ?: return false
        val file = d.findFile(name) ?: d.createFile("application/json", name) ?: return false
        activity.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(bytes) } != null
    } catch (_: Exception) {
        false
    }
}
