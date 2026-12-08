package app.novelreader.data

import app.novelreader.core.detect.CharsetDetector
import app.novelreader.core.epub.EpubParser
import app.novelreader.core.io.Fingerprint
import app.novelreader.core.io.Transcoder
import app.novelreader.core.model.BookFormat
import app.novelreader.core.model.BookMeta
import app.novelreader.platform.BookSource
import app.novelreader.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** 匯入協調：指紋 → 去重 → 轉碼+索引 → 寫入書庫 */
class BookRepository(
    private val platform: Platform,
    private val stores: AppStores,
) {
    sealed class ImportState {
        data class Progress(val fraction: Float) : ImportState()
        data class Done(
            val meta: BookMeta,
            val alreadyExisted: Boolean,
            /** 書名跟現有書架上某本很像，但指紋不同（不同來源/編碼），讓 UI 詢問使用者怎麼處理 */
            val possibleDuplicateOf: BookMeta? = null,
        ) : ImportState()
        data class Error(val message: String) : ImportState()
    }

    private fun normalizeTitle(title: String): String =
        title.trim().lowercase().replace(Regex("""[\s　]+"""), "")

    /** [initialTags] 只在新書時套用（例如資料夾匯入時的子資料夾名）；重新匯入保留使用者原有標籤 */
    fun import(
        source: BookSource,
        forcedCharsetName: String? = null,
        initialTags: List<String> = emptyList(),
    ): Flow<ImportState> = channelFlow {
        var newFingerprint: String? = null
        try {
            send(ImportState.Progress(0f))
            val fingerprint = Fingerprint.compute(source)

            val library = stores.loadLibrary()
            val existing = library.books.find { it.fingerprint == fingerprint }
            if (existing == null) newFingerprint = fingerprint
            if (existing != null && forcedCharsetName == null) {
                send(ImportState.Done(existing, alreadyExisted = true))
                return@channelFlow
            }

            val format = BookFormat.fromName(source.displayName)
                ?: throw IllegalArgumentException("不支援的文件格式：${source.displayName}")

            val (result, coverSaved) = if (format == BookFormat.EPUB) {
                importEpub(source, fingerprint) { fraction -> trySend(ImportState.Progress(fraction)) }
            } else if (format != BookFormat.TXT) {
                val content = stores.contentFile(fingerprint)
                val temp = stores.newTempFile(".document")
                try {
                    source.open().use { input -> temp.outputStream().use(input::copyTo) }
                    val progress: (Float) -> Unit = { trySend(ImportState.Progress(it)) }
                    val result = when (format) {
                        BookFormat.PDF -> platform.indexPdf(temp, content, progress)
                        BookFormat.CHM -> stores.prepareChm(temp, fingerprint,
                            forcedCharsetName ?: "AUTO", stores.booksDir(fingerprint), progress)
                        BookFormat.MARKDOWN -> app.novelreader.core.document.DocumentParser.markdown(temp, content, forcedCharsetName, progress)
                        else -> error("不支援的格式")
                    }
                    if (format != BookFormat.MARKDOWN) java.nio.file.Files.move(temp.toPath(),
                        java.io.File(content.parentFile, "original.${format.name.lowercase()}").toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    result to false
                } finally { temp.delete() }
            } else {
                val forced = forcedCharsetName
                    ?.takeUnless { it == "AUTO" }
                    ?.let { CharsetDetector.safeCharset(it) }
                val r = Transcoder.transcodeAndIndex(
                    source = source,
                    outFile = stores.contentFile(fingerprint),
                    forcedCharset = forced,
                ) { fraction -> trySend(ImportState.Progress(fraction)) }
                r to false
            }
            if (format != BookFormat.CHM) stores.saveChapters(fingerprint, result.chapters)

            val meta = BookMeta(
                fingerprint = fingerprint,
                title = existing?.title ?: source.displayName.substringBeforeLast('.'),
                fileName = source.displayName,
                sourceUri = source.uriOrPath,
                format = format,
                charset = result.charsetName,
                chmEncoding = result.charsetName.takeIf { format == BookFormat.CHM },
                fileSize = source.sizeBytes,
                importedAt = existing?.importedAt ?: System.currentTimeMillis(),
                chapterCount = result.chapters.size,
                totalBytes = result.totalBytes,
                coverPath = if (coverSaved) "cover.jpg" else null,
                tags = existing?.tags ?: initialTags,
            )

            val updated = library.copy(
                books = library.books.filterNot { it.fingerprint == fingerprint } + meta
            )
            stores.saveLibrary(updated)

            val duplicate = library.books.find {
                it.fingerprint != fingerprint && normalizeTitle(it.title) == normalizeTitle(meta.title)
            }
            send(ImportState.Done(meta, alreadyExisted = false, possibleDuplicateOf = duplicate))
        } catch (e: Exception) {
            newFingerprint?.let { stores.deleteBook(it) }
            send(ImportState.Error(e.message ?: e.toString()))
        } finally {
            source.close()
        }
    }.flowOn(Dispatchers.IO)

    /** 換編碼重新匯入：進度與書籤都掛在指紋上，不受影響 */
    fun reimportWithCharset(meta: BookMeta, charsetName: String): Flow<ImportState> {
        if (meta.format == BookFormat.CHM) return channelFlow {
            try {
                send(ImportState.Progress(0f))
                val archive = java.io.File(stores.booksDir(meta.fingerprint), "original.chm")
                val result = stores.prepareChm(archive, meta.fingerprint, charsetName, stores.readingDir(meta)) {
                    trySend(ImportState.Progress(it))
                }
                send(ImportState.Done(stores.activateChm(meta.fingerprint, result), alreadyExisted = true))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                send(ImportState.Error(e.localizedMessage ?: "無法讀取 CHM"))
            }
        }.flowOn(Dispatchers.IO)
        val source = platform.resolveSource(meta.sourceUri)
            ?: return flow { emit(ImportState.Error("找不到原始檔案，請重新匯入")) }
        return import(source, forcedCharsetName = charsetName)
    }

    /** EPUB 用 ZipFile 隨機存取解析目錄，SAF/串流來源需先落地成暫存檔 */
    private fun importEpub(
        source: BookSource,
        fingerprint: String,
        onProgress: (Float) -> Unit,
    ): Pair<Transcoder.Result, Boolean> {
        val tmp = stores.newTempFile(".epub")
        try {
            source.open().use { ins -> tmp.outputStream().use { out -> ins.copyTo(out) } }
            onProgress(0.05f)
            val parsed = EpubParser.parse(tmp)
            val result = Transcoder.transcodeEpub(
                chapters = parsed.chapters.map { it.title to it.paragraphs },
                outFile = stores.contentFile(fingerprint),
            ) { fraction -> onProgress(0.05f + fraction * 0.95f) }
            val coverSaved = parsed.coverBytes?.let { stores.saveCover(fingerprint, it); true } ?: false
            return result to coverSaved
        } finally {
            tmp.delete()
        }
    }
}
