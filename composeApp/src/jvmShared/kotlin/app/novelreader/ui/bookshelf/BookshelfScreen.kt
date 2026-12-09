package app.novelreader.ui.bookshelf

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.novelreader.generated.resources.Res
import app.novelreader.generated.resources.icon_add
import app.novelreader.generated.resources.icon_close
import app.novelreader.generated.resources.icon_delete
import app.novelreader.generated.resources.icon_list
import app.novelreader.generated.resources.icon_search
import app.novelreader.generated.resources.icon_settings
import org.jetbrains.compose.resources.vectorResource
import app.novelreader.core.model.BookMeta
import app.novelreader.core.model.ReadingProgress
import app.novelreader.data.BookRepository.ImportState
import app.novelreader.platform.ArchiveUri
import app.novelreader.platform.BookSource
import app.novelreader.ui.AppState
import app.novelreader.ui.Screen
import app.novelreader.ui.formatPercent
import app.novelreader.ui.formatRelativeTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val QUICK_TAGS = listOf("在看", "已看完", "想看")

private enum class SortMode(val label: String) {
    RECENT("最近閱讀"), TITLE("書名"), IMPORTED("新增時間"),
}

/** 批次匯入的一個項目；resolve 延後到真正匯入時才開檔（壓縮檔 entry 需解壓） */
private class BatchItem(
    val name: String,
    val subtitle: String?,
    val tags: List<String>,
    val resolve: () -> BookSource?,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BookshelfScreen(state: AppState) {
    val scope = rememberCoroutineScope()
    var importState by remember { mutableStateOf<ImportState?>(null) }
    var removeTarget by remember { mutableStateOf<BookMeta?>(null) }
    var optionsTarget by remember { mutableStateOf<BookMeta?>(null) }
    var tagEditTarget by remember { mutableStateOf<BookMeta?>(null) }
    var duplicatePrompt by remember { mutableStateOf<Pair<BookMeta, BookMeta>?>(null) }
    var archiveScanning by remember { mutableStateOf(false) }
    var batchPicker by remember { mutableStateOf<List<BatchItem>?>(null) }
    var removePicker by remember { mutableStateOf(false) }
    var batchProgress by remember { mutableStateOf<BatchProgress?>(null) }
    var batchSummary by remember { mutableStateOf<BatchSummary?>(null) }
    var progressMap by remember { mutableStateOf(emptyMap<String, ReadingProgress>()) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(SortMode.RECENT) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var activeTag by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.library) {
        val map = HashMap<String, ReadingProgress>()
        for (book in state.library.books) {
            state.stores.loadBookData(book.fingerprint)?.let { map[book.fingerprint] = it.progress }
        }
        progressMap = map
    }

    fun setTags(fingerprint: String, newTags: List<String>) {
        scope.launch {
            val updatedBooks = state.library.books.map {
                if (it.fingerprint == fingerprint) it.copy(tags = newTags) else it
            }
            state.stores.saveLibrary(state.library.copy(books = updatedBooks))
            state.refreshLibrary()
        }
    }

    fun toggleTag(fingerprint: String, tag: String) {
        val book = state.library.books.find { it.fingerprint == fingerprint } ?: return
        setTags(fingerprint, if (tag in book.tags) book.tags - tag else book.tags + tag)
    }

    /** 單本匯入（既有流程）：完成後直接開書、相似書名跳詢問 */
    suspend fun importSingle(source: BookSource) {
        state.repository.import(source).collect { st ->
            importState = st
            if (st is ImportState.Done) {
                state.refreshLibrary()
                importState = null
                if (st.possibleDuplicateOf != null) {
                    duplicatePrompt = st.meta to st.possibleDuplicateOf
                } else {
                    state.openBook(st.meta)
                }
            }
        }
    }

    // 別的 App 用「開啟／分享」傳進來的書，走同一個單本匯入流程
    // 匯入完才清掉：pendingImport 是這個 effect 的 key，提早改會把進行中的匯入取消
    LaunchedEffect(state.pendingImport) {
        val source = state.pendingImport ?: return@LaunchedEffect
        try {
            // 下載資料夾的自動匯入還在跑就先等它，同一本書不要兩邊同時寫
            snapshotFlow { batchProgress }.first { it == null }
            importSingle(source)
        } finally {
            if (state.pendingImport === source) state.pendingImport = null
        }
    }

    /** 批次匯入：逐本收 Flow、失敗續行、完成後留在書架顯示總結（[quiet]：沒有新書也沒有失敗就不顯示） */
    suspend fun importBatch(items: List<BatchItem>, quiet: Boolean = false) {
        var imported = 0
        var skipped = 0
        var similar = 0
        val failures = mutableListOf<Pair<String, String>>()
        items.forEachIndexed { i, item ->
            batchProgress = BatchProgress(i + 1, items.size, item.name, 0f)
            val src = item.resolve()
            if (src == null) {
                failures += item.name to "無法讀取檔案"
                return@forEachIndexed
            }
            state.repository.import(src, initialTags = item.tags).collect { st ->
                when (st) {
                    is ImportState.Progress ->
                        batchProgress = BatchProgress(i + 1, items.size, item.name, st.fraction)
                    is ImportState.Done -> {
                        if (st.alreadyExisted) skipped++ else {
                            imported++
                            if (st.possibleDuplicateOf != null) similar++
                        }
                    }
                    is ImportState.Error -> failures += item.name to st.message
                }
            }
        }
        batchProgress = null
        state.refreshLibrary()
        if (!quiet || imported > 0 || failures.isNotEmpty()) {
            batchSummary = BatchSummary(imported, skipped, similar, failures)
        }
    }

    // 自動匯入下載資料夾：回到書架或回到 App 時，把資料夾裡沒處理過的 txt/epub 加進書架。
    // 正在匯入時先跳過，下次回來再掃。整批做完才記進 scanSeen（只留資料夾裡還在的檔案，清單不會越積越長）；
    // 中途被打斷就下次重試，已匯入的會依指紋略過
    LaunchedEffect(state.scanTick, state.settings.scanFolderUri) {
        val folder = state.settings.scanFolderUri ?: return@LaunchedEffect
        val (books, items) = withContext(Dispatchers.IO) {
            val books = state.platform.listScanFolder(folder) ?: return@withContext null
            val seen = state.settings.scanSeen.toHashSet()
            books to books.filter { it.uriOrPath !in seen }.map { b -> BatchItem(b.displayName, null, emptyList()) { b } }
        } ?: return@LaunchedEffect
        if (items.isEmpty() || batchProgress != null || importState != null || state.pendingImport != null) return@LaunchedEffect
        // 先佔住 batchProgress：重掃會跳過、外部傳來的書會等這批做完；匯入放在畫面的 scope，重掃不會中斷它
        batchProgress = BatchProgress(1, items.size, items[0].name, 0f)
        scope.launch {
            importBatch(items, quiet = true)
            state.updateSettings {
                if (it.scanFolderUri == folder) it.copy(scanSeen = books.map { b -> b.uriOrPath }) else it
            }
        }
    }

    fun startImport() {
        scope.launch {
            val source = state.platform.pickBookFile() ?: return@launch
            val archive = state.platform.archive
            if (archive == null || !archive.isArchivePath(source.uriOrPath)) {
                importSingle(source)
                return@launch
            }
            // 壓縮檔：列出內含書檔
            archiveScanning = true
            val entries = try {
                withContext(Dispatchers.IO) { archive.listBookEntries(File(source.uriOrPath)) }
            } catch (e: Exception) {
                importState = ImportState.Error(e.message ?: "無法讀取壓縮檔")
                return@launch
            } finally {
                archiveScanning = false
            }
            when {
                entries.isEmpty() ->
                    importState = ImportState.Error("壓縮檔內找不到任何 txt 或 epub 檔案")
                entries.size == 1 -> {
                    // 只有一本 → 維持單本語意（直接開書、相似書名照舊詢問）
                    val src = state.platform.resolveSource(ArchiveUri.build(source.uriOrPath, entries[0].entryPath))
                    if (src == null) importState = ImportState.Error("無法讀取壓縮檔")
                    else importSingle(src)
                }
                else -> batchPicker = entries.map { e ->
                    BatchItem(e.displayName, formatSize(e.sizeBytes), emptyList()) {
                        state.platform.resolveSource(ArchiveUri.build(source.uriOrPath, e.entryPath))
                    }
                }
            }
        }
    }

    /** 資料夾匯入：遞迴掃 txt/epub，第一層子資料夾名自動變成標籤（書架可按標籤篩選） */
    fun startFolderImport() {
        scope.launch {
            val books = try {
                state.platform.pickBookFolder()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                importState = ImportState.Error(e.localizedMessage ?: "無法讀取資料夾")
                return@launch
            } ?: return@launch
            if (books.isEmpty()) {
                importState = ImportState.Error("資料夾內沒有支援的書籍格式")
                return@launch
            }
            batchPicker = books.map { b ->
                BatchItem(
                    name = b.source.displayName,
                    subtitle = listOfNotNull(b.folder, formatSize(b.source.sizeBytes)).joinToString(" · "),
                    tags = listOfNotNull(b.folder),
                ) { b.source }
            }
        }
    }

    val allTags = remember(state.library) {
        (QUICK_TAGS + state.library.books.flatMap { it.tags }).distinct()
    }

    val visibleBooks = remember(state.library, progressMap, searchQuery, sortMode, activeTag) {
        state.library.books
            .filter { activeTag == null || activeTag in it.tags }
            .filter { searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true) }
            .let { list ->
                when (sortMode) {
                    SortMode.RECENT -> list.sortedByDescending { b ->
                        progressMap[b.fingerprint]?.updatedAt?.takeIf { it > 0 } ?: b.importedAt
                    }
                    SortMode.TITLE -> list.sortedBy { it.title }
                    SortMode.IMPORTED -> list.sortedByDescending { it.importedAt }
                }
            }
    }
    // 第一本換人（例如剛匯入的新書）就捲回頂端；清單預設停在原本第一本的位置，新書會被擠到畫面外
    LaunchedEffect(visibleBooks.firstOrNull()?.fingerprint) { listState.scrollToItem(0) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("書架") },
                    actions = {
                        Box {
                            TextButton(onClick = { sortMenuOpen = true }) {
                                Text(sortMode.label)
                            }
                            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                for (mode in SortMode.entries) {
                                    DropdownMenuItem(
                                        text = { Text("依${mode.label}排序") },
                                        onClick = { sortMode = mode; sortMenuOpen = false },
                                    )
                                }
                            }
                        }
                        if (state.library.books.isNotEmpty()) {
                            IconButton(onClick = { removePicker = true }) {
                                Icon(vectorResource(Res.drawable.icon_delete), contentDescription = "批次移除")
                            }
                        }
                        IconButton(onClick = { state.screen = Screen.Settings }) {
                            Icon(vectorResource(Res.drawable.icon_settings), contentDescription = "設定")
                        }
                    },
                )
                if (state.library.books.isNotEmpty()) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        placeholder = { Text("搜尋書名…") },
                        leadingIcon = { Icon(vectorResource(Res.drawable.icon_search), contentDescription = null) },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            { IconButton(onClick = { searchQuery = "" }) { Icon(vectorResource(Res.drawable.icon_close), contentDescription = "清除") } }
                        } else null,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    if (allTags.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item {
                                FilterChip(
                                    selected = activeTag == null,
                                    onClick = { activeTag = null },
                                    label = { Text("全部") },
                                )
                            }
                            items(allTags) { tag ->
                                FilterChip(
                                    selected = activeTag == tag,
                                    onClick = { activeTag = if (activeTag == tag) null else tag },
                                    label = { Text(tag) },
                                )
                            }
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ExtendedFloatingActionButton(
                    onClick = { startFolderImport() },
                    icon = { Icon(vectorResource(Res.drawable.icon_list), contentDescription = null) },
                    text = { Text(if (state.platform.isDesktop) "匯入資料夾" else "從資料夾選書") },
                )
                ExtendedFloatingActionButton(
                    onClick = { startImport() },
                    icon = { Icon(vectorResource(Res.drawable.icon_add), contentDescription = null) },
                    text = { Text("匯入書籍") },
                )
            }
        },
    ) { padding ->
        if (state.library.books.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("書架是空的", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (state.platform.isDesktop)
                        "點右下角「匯入書籍」選擇 txt / epub / 壓縮檔，或「匯入資料夾」一次匯入整個資料夾"
                    else
                        "點「匯入書籍」開啟 TXT、EPUB、PDF、CHM 或 Markdown，若檔案反灰，點「從資料夾選書」，選取檔案所在資料夾後再選書。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (visibleBooks.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("沒有符合的書籍", style = MaterialTheme.typography.titleMedium)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp, end = 16.dp, top = 8.dp,
                    bottom = if (state.platform.isDesktop) 160.dp else 88.dp, // 桌面有兩顆 FAB
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visibleBooks, key = { it.fingerprint }) { book ->
                    val progress = progressMap[book.fingerprint]
                    BookCard(
                        state = state,
                        book = book,
                        progress = progress,
                        onClick = { state.openBook(book) },
                        onLongClick = { optionsTarget = book },
                    )
                }
            }
        }
    }

    // 匯入進度
    when (val st = importState) {
        is ImportState.Progress -> AlertDialog(
            onDismissRequest = {},
            title = { Text("匯入中…") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = { st.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("正在偵測編碼並建立章節目錄")
                }
            },
            confirmButton = {},
        )
        is ImportState.Error -> AlertDialog(
            onDismissRequest = { importState = null },
            title = { Text("匯入失敗") },
            text = { Text(st.message) },
            confirmButton = {
                TextButton(onClick = { importState = null }) { Text("確定") }
            },
        )
        else -> {}
    }

    // 壓縮檔匯入：掃描中 / 勾選 / 批次進度 / 總結
    if (archiveScanning) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("掃描壓縮檔…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
    batchPicker?.let { items ->
        BookPickerDialog(
            entries = items,
            title = "選擇要匯入的書籍（${items.size} 個檔案）",
            confirmLabel = { "匯入（$it 本）" },
            initiallyChecked = state.platform.isDesktop,
            label = { it.name },
            subtitle = { it.subtitle },
            onConfirm = { selected ->
                batchPicker = null
                scope.launch {
                    if (!state.platform.isDesktop && selected.size == 1) {
                        selected.single().resolve()?.let { importSingle(it) }
                    } else importBatch(selected)
                }
            },
            onDismiss = { batchPicker = null },
        )
    }
    batchProgress?.let { BatchImportProgressDialog(it) }
    batchSummary?.let { BatchImportSummaryDialog(it) { batchSummary = null } }

    // 批次移除（只移除書架紀錄，不刪原始檔）
    if (removePicker) {
        BookPickerDialog(
            entries = visibleBooks,
            title = "選擇要移除的書籍（不會刪除原始檔案）",
            confirmLabel = { "移除（$it 本）" },
            label = { it.title },
            subtitle = { "${it.chapterCount} 章 · ${formatRelativeTime(progressMap[it.fingerprint]?.updatedAt ?: 0)}" },
            initiallyChecked = false,
            onConfirm = { selected ->
                removePicker = false
                state.removeBooks(selected)
            },
            onDismiss = { removePicker = false },
        )
    }

    // 書籍選項（長按觸發）
    optionsTarget?.let { book ->
        AlertDialog(
            onDismissRequest = { optionsTarget = null },
            title = { Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    TextButton(
                        onClick = { tagEditTarget = book; optionsTarget = null },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("編輯標籤") }
                    TextButton(
                        onClick = { removeTarget = book; optionsTarget = null },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("移除書籍") }
                }
            },
            confirmButton = {
                TextButton(onClick = { optionsTarget = null }) { Text("取消") }
            },
        )
    }

    // 標籤編輯
    tagEditTarget?.let { target ->
        val live = state.library.books.find { it.fingerprint == target.fingerprint } ?: target
        var customTag by remember(live.fingerprint) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { tagEditTarget = null },
            title = { Text("編輯標籤：${live.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (tag in QUICK_TAGS) {
                            FilterChip(
                                selected = tag in live.tags,
                                onClick = { toggleTag(live.fingerprint, tag) },
                                label = { Text(tag) },
                            )
                        }
                    }
                    val customTags = live.tags.filterNot { it in QUICK_TAGS }
                    if (customTags.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (tag in customTags) {
                                FilterChip(
                                    selected = true,
                                    onClick = { toggleTag(live.fingerprint, tag) },
                                    label = { Text(tag) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = customTag,
                            onValueChange = { customTag = it },
                            singleLine = true,
                            placeholder = { Text("自訂標籤") },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            val t = customTag.trim()
                            if (t.isNotEmpty() && t !in live.tags) toggleTag(live.fingerprint, t)
                            customTag = ""
                        }) { Text("新增") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { tagEditTarget = null }) { Text("完成") }
            },
        )
    }

    // 移除確認
    removeTarget?.let { book ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("移除書籍") },
            text = { Text("確定要從書架移除《${book.title}》嗎？\n（不會刪除原始檔案）") },
            confirmButton = {
                TextButton(onClick = {
                    state.removeBook(book)
                    removeTarget = null
                }) { Text("移除") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("取消") }
            },
        )
    }

    // 匯入時發現書名相似的書
    duplicatePrompt?.let { (newMeta, oldMeta) ->
        AlertDialog(
            onDismissRequest = { duplicatePrompt = null; state.openBook(newMeta) },
            title = { Text("發現相似書名") },
            text = {
                Text(
                    "書架上已經有《${oldMeta.title}》，剛剛匯入的《${newMeta.title}》書名很像，" +
                        "但檔案不同（可能是不同編碼或來源），要怎麼處理？"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.removeBook(oldMeta)
                    duplicatePrompt = null
                    state.openBook(newMeta)
                }) { Text("刪除原本那本") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        state.removeBook(newMeta)
                        duplicatePrompt = null
                    }) { Text("刪除新匯入的") }
                    TextButton(onClick = {
                        duplicatePrompt = null
                        state.openBook(newMeta)
                    }) { Text("保留兩本") }
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(
    state: AppState,
    book: BookMeta,
    progress: ReadingProgress?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var cover by remember(book.fingerprint) {
        mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    }
    LaunchedEffect(book.fingerprint, book.coverPath) {
        if (book.coverPath == null) return@LaunchedEffect
        cover = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = state.stores.coverFile(book.fingerprint).takeIf { it.isFile }?.readBytes()
                bytes?.let { state.platform.decodeImage(it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(Modifier.padding(16.dp)) {
            cover?.let { bmp ->
                androidx.compose.foundation.Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier
                        .width(48.dp)
                        .height(64.dp)
                        .padding(end = 12.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    book.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${book.chapterCount} 章 · ${book.charset}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        formatRelativeTime(progress?.updatedAt ?: 0),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (book.tags.isNotEmpty()) {
                    Row(
                        Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (tag in book.tags) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { progress?.percent ?: 0f },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        formatPercent(progress?.percent ?: 0f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}
