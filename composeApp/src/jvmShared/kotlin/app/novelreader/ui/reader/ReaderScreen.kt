package app.novelreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.novelreader.generated.resources.Res
import app.novelreader.generated.resources.icon_arrow_back
import app.novelreader.generated.resources.icon_arrow_left
import app.novelreader.generated.resources.icon_arrow_right
import app.novelreader.generated.resources.icon_list
import app.novelreader.generated.resources.icon_more_vert
import app.novelreader.generated.resources.icon_search
import org.jetbrains.compose.resources.vectorResource
import androidx.compose.ui.unit.sp
import app.novelreader.core.convert.ChineseConvert
import app.novelreader.core.model.BookMeta
import app.novelreader.core.model.SyncRecord
import app.novelreader.core.model.ReadingDirection
import app.novelreader.core.model.ReadingMode
import app.novelreader.reader.ChapterLoader
import app.novelreader.tts.TtsCommand
import app.novelreader.ui.AppState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class ReadingPosition(val chapterIndex: Int, val paragraphIndex: Int) {
    val key: Long get() = (chapterIndex.toLong() shl 32) or paragraphIndex.toLong()

    companion object {
        fun fromKey(key: Any?): ReadingPosition? = (key as? Long)?.let {
            ReadingPosition((it shr 32).toInt(), it.toInt())
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
fun ReaderScreen(state: AppState, meta: BookMeta, changeEncoding: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val settings = state.settings
    val continuous = settings.readingMode == ReadingMode.CONTINUOUS &&
        settings.readingDirection == ReadingDirection.VERTICAL
    val keyboardStep = with(LocalDensity.current) { (settings.fontSizeSp * settings.lineHeightMult * 3).sp.toPx() }

    var loader by remember { mutableStateOf<ChapterLoader?>(null) }
    var record by remember { mutableStateOf<SyncRecord?>(null) }
    var chapter by remember { mutableStateOf<ChapterLoader.Chapter?>(null) }
    var chapterWindow by remember { mutableStateOf<List<ChapterLoader.Chapter>>(emptyList()) }
    var displayedConversion by remember { mutableStateOf(settings.s2tEnabled) }
    var pendingScrollTo by remember { mutableStateOf<Int?>(null) }
    var chapterLoadTick by remember { mutableStateOf(0) }
    var chromeVisible by remember { mutableStateOf(false) }
    var showOriginal by remember(meta.fingerprint) { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showEncodingDialog by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showSearchOverlay by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var highlightPosition by remember { mutableStateOf<ReadingPosition?>(null) }
    var chapterJumpText by remember(meta.fingerprint) { mutableStateOf("") }
    var chapterSliderValue by remember(meta.fingerprint) { mutableStateOf(0f) }
    var autoAdvanceArmed by remember { mutableStateOf(false) }

    // ---- 朗讀（TTS）----
    val ttsEngine = state.platform.tts
    val ttsController = remember(ttsEngine) { ttsEngine?.let { app.novelreader.tts.TtsController(it, scope) } }
    var ttsActive by remember { mutableStateOf(false) }
    var ttsPlaying by remember { mutableStateOf(false) }
    var ttsParagraph by remember { mutableStateOf(0) }
    /** 章節交界自動續唸旗標：openChapter 看到它就不停播 */
    var ttsResumeOnLoad by remember { mutableStateOf(false) }
    var ttsVoices by remember { mutableStateOf<List<app.novelreader.tts.TtsVoice>?>(null) }
    var showTtsVoiceMenu by remember { mutableStateOf(false) }
    var showTtsUnavailable by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val tocListState = rememberLazyListState()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val focusRequester = remember { FocusRequester() }

    val fontFamily = remember(settings.fontId, state) {
        state.platform.resolveFontFamily(settings.fontId)
    }

    fun chaptersInList(): List<ChapterLoader.Chapter> =
        if (continuous && chapterWindow.isNotEmpty()) chapterWindow else listOfNotNull(chapter)

    fun visiblePosition(): ReadingPosition? = ReadingPosition.fromKey(
        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }?.key,
    )

    fun listItemIndex(position: ReadingPosition): Int? {
        var offset = 0
        for (loaded in chaptersInList()) {
            val count = loaded.paragraphs.size.coerceAtLeast(1)
            if (loaded.index == position.chapterIndex) {
                val paragraph = if (continuous) position.paragraphIndex.coerceIn(0, count - 1)
                else position.paragraphIndex.coerceIn(0, count)
                return offset + paragraph
            }
            offset += count
        }
        return null
    }

    fun progressAt(chapterIndex: Int, paragraphIndex: Int): SyncRecord? {
        val ld = loader ?: return null
        val rec = record ?: return null
        val entry = ld.chapters.getOrNull(chapterIndex) ?: return null
        val paraCount = chaptersInList().firstOrNull { it.index == chapterIndex }?.paragraphs?.size ?: return null
        val paragraph = paragraphIndex.coerceIn(0, paraCount)
        if (rec.progress.chapterIndex == chapterIndex && rec.progress.paragraphIndex == paragraph) return rec
        val fraction = if (paraCount == 0) 0f else paragraph.toFloat() / paraCount
        val totalBytes = meta.totalBytes.coerceAtLeast(1)
        val percent =
            ((entry.byteStart + fraction * (entry.byteEnd - entry.byteStart)) / totalBytes)
                .toFloat().coerceIn(0f, 1f)
        return rec.copy(
            progress = rec.progress.copy(
                chapterIndex = chapterIndex,
                paragraphIndex = paragraph,
                percent = percent,
                updatedAt = System.currentTimeMillis(),
                deviceId = settings.deviceId,
            )
        )
    }

    fun updateProgress(chapterIndex: Int, paragraphIndex: Int) {
        val updated = progressAt(chapterIndex, paragraphIndex) ?: return
        if (updated === record) return
        record = updated
        state.scope.launch { state.stores.saveBookData(meta.fingerprint, updated) }
        state.syncManager.scheduleFlush(meta.fingerprint, updated, state.scope)
    }

    /** 書籤增刪：立即（不防抖）寫入本機並排入同步 */
    fun mutateBookmarks(transform: (List<app.novelreader.core.model.Bookmark>) -> List<app.novelreader.core.model.Bookmark>) {
        val rec = record ?: return
        val updated = rec.copy(bookmarks = transform(rec.bookmarks))
        record = updated
        state.scope.launch {
            state.stores.saveBookData(meta.fingerprint, updated)
            state.syncManager.scheduleFlush(meta.fingerprint, updated, state.scope, debounceMs = 0)
        }
    }

    fun openChapter(index: Int, paragraph: Int = 0, highlight: Boolean = false, toEnd: Boolean = false): Job? {
        val ld = loader ?: return null
        if (ld.chapters.isEmpty()) return null
        // 使用者主動跳章時停止朗讀；章節交界自動續唸（ttsResumeOnLoad）除外
        if (ttsActive && !ttsResumeOnLoad) {
            ttsController?.stop()
            ttsPlaying = false
            ttsActive = false
        }
        val target = index.coerceIn(0, ld.chapters.lastIndex)
        return scope.launch {
            val loaded = ld.load(target)
            if (!continuous || chapterWindow.none { it.index == target }) chapterWindow = listOf(loaded)
            chapter = loaded
            autoAdvanceArmed = false
            val scrollTarget = if (toEnd) loaded.paragraphs.size else paragraph
            pendingScrollTo = scrollTarget
            chapterLoadTick++
            updateProgress(target, scrollTarget)
            if (highlight) {
                val position = ReadingPosition(target, paragraph)
                highlightPosition = position
                scope.launch {
                    delay(1600)
                    if (highlightPosition == position) highlightPosition = null
                }
            }
            if (!continuous) {
                if (target < ld.chapters.lastIndex) scope.launch { ld.load(target + 1) }
                if (target > 0) scope.launch { ld.load(target - 1) }
            }
        }
    }

    /** 從 [index] 段開始朗讀（也用於暫停後繼續、跳段、改語速/語音後重唸） */
    fun startTtsAt(index: Int, readingChapter: ChapterLoader.Chapter? = chapter) {
        val ctrl = ttsController ?: return
        val current = readingChapter ?: return
        val paragraphs = current.paragraphs
        if (paragraphs.isEmpty()) return
        chapter = current
        ctrl.rate = state.settings.ttsRate
        ctrl.voiceId = state.settings.ttsVoiceId
        ttsActive = true
        ttsPlaying = true
        ctrl.start(
            paragraphs = paragraphs,
            startIndex = index,
            onParagraph = { i ->
                ttsParagraph = i
                val position = ReadingPosition(current.index, i)
                val layout = listState.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.key == position.key }
                val fullyVisible = item != null &&
                    item.offset >= layout.viewportStartOffset &&
                    item.offset + item.size <= layout.viewportEndOffset
                if (!fullyVisible) {
                    val target = listItemIndex(position)
                    if (target != null) scope.launch { listState.animateScrollToItem(target) }
                }
            },
            onChapterDone = {
                val ldNow = loader
                val chNow = chapter
                if (ldNow != null && chNow != null && chNow.index < ldNow.chapters.lastIndex) {
                    ttsResumeOnLoad = true
                    val loading = openChapter(chNow.index + 1)
                    // 關螢幕時 Compose 暫停重組，等 LaunchedEffect(chapterLoadTick) 會卡在章節交界：章節載好就直接續唸
                    scope.launch {
                        loading?.join()
                        if (ttsResumeOnLoad) {
                            ttsResumeOnLoad = false
                            startTtsAt(0)
                        }
                    }
                } else {
                    ttsPlaying = false
                }
            },
            onError = {
                ttsPlaying = false
                showTtsUnavailable = true
            },
        )
    }

    fun pauseTts() {
        ttsController?.stop()
        ttsPlaying = false
    }

    fun stopTts() {
        ttsController?.stop()
        ttsPlaying = false
        ttsActive = false
    }

    /** 朗讀入口：先確認有語音（順便暖機引擎程序），再從目前可見段落開始唸 */
    fun enterTts() {
        val engine = ttsEngine ?: return
        scope.launch {
            val voices = ttsVoices ?: engine.listVoices().also { ttsVoices = it }
            if (voices.isEmpty()) {
                showTtsUnavailable = true
            } else {
                chromeVisible = false
                val position = visiblePosition()
                val current = chaptersInList().firstOrNull { it.index == position?.chapterIndex }
                startTtsAt(position?.paragraphIndex ?: 0, current ?: chapter)
            }
        }
    }

    // 朗讀狀態同步到系統媒體控制（Android 前景服務、鎖定畫面、耳機按鍵）。
    // 用 snapshotFlow 而不是隨重組觸發：關螢幕時重組暫停，狀態仍要即時更新
    LaunchedEffect(ttsEngine) {
        val engine = ttsEngine ?: return@LaunchedEffect
        snapshotFlow { Triple(ttsActive, ttsPlaying, chapter?.title) }.collect { (active, playing, chapterTitle) ->
            engine.updateSession(active, playing, listOfNotNull(meta.title, chapterTitle).joinToString(" · ")) { command ->
                val paragraphs = chapter?.paragraphs.orEmpty()
                when (command) {
                    TtsCommand.PLAY -> startTtsAt(ttsParagraph)
                    TtsCommand.PAUSE -> pauseTts()
                    TtsCommand.NEXT -> if (ttsParagraph < paragraphs.lastIndex) startTtsAt(ttsParagraph + 1)
                    TtsCommand.PREVIOUS -> if (ttsParagraph > 0) startTtsAt(ttsParagraph - 1)
                    TtsCommand.STOP -> stopTts()
                }
            }
        }
    }

    fun isAtChapterTurnPoint(): Boolean {
        val info = listState.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return false
        val nextChapterItem = info.totalItemsCount - 1
        return info.totalItemsCount > 0 && lastVisible.index >= nextChapterItem
    }

    /** 翻到頁尾／頁首時自動接下一章／上一章（上一章從章末開始，銜接翻頁方向） */
    fun pageForward(viewport: Float) {
        if (continuous) {
            scope.launch { listState.animateScrollBy(viewport * 0.9f) }
            return
        }
        val ldNow = loader
        val chNow = chapter
        if (isAtChapterTurnPoint() && ldNow != null && chNow != null && chNow.index < ldNow.chapters.lastIndex) {
            openChapter(chNow.index + 1)
        } else {
            autoAdvanceArmed = true
            scope.launch { listState.animateScrollBy(viewport * 0.9f) }
        }
    }

    fun viewportLength(): Float = if (settings.readingDirection == ReadingDirection.HORIZONTAL) {
        listState.layoutInfo.viewportSize.width.toFloat()
    } else {
        listState.layoutInfo.viewportSize.height.toFloat()
    }

    fun pageBackward(viewport: Float) {
        if (continuous) {
            scope.launch { listState.animateScrollBy(-viewport * 0.9f) }
            return
        }
        val chNow = chapter
        val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        if (atTop && chNow != null && chNow.index > 0) {
            openChapter(chNow.index - 1, toEnd = true)
        } else {
            scope.launch { listState.animateScrollBy(-viewport * 0.9f) }
        }
    }

    fun handleTouchZone(x: Float, y: Float, width: Float, height: Float) {
        val col = (x / width * 3).toInt().coerceIn(0, 2)
        val row = (y / height * 3).toInt().coerceIn(0, 2)
        when (settings.touchPageZones[row * 3 + col]) {
            1 -> pageBackward(viewportLength())
            2 -> pageForward(viewportLength())
            else -> chromeVisible = !chromeVisible
        }
    }

    fun jumpToChapter(input: String) {
        val ldNow = loader ?: return
        val target = input.trim().toIntOrNull()?.minus(1) ?: return
        openChapter(target.coerceIn(0, ldNow.chapters.lastIndex))
        scope.launch { drawerState.close() }
    }

    // 開書：載章節索引 + 進度（先讀本機/同步合併），跳到上次位置
    LaunchedEffect(meta.fingerprint) {
        val chapters = state.stores.loadChapters(meta) ?: emptyList()
        val ld = ChapterLoader(java.io.File(state.stores.readingDir(meta), "content.txt"), chapters).apply {
            transform = if (settings.s2tEnabled) { s -> ChineseConvert.toTraditional(s) } else null
        }
        loader = ld
        val rec = state.syncManager.loadMerged(meta.fingerprint)
        record = rec
        if (chapters.isNotEmpty()) {
            val idx = rec.progress.chapterIndex.coerceIn(0, chapters.lastIndex)
            val loaded = ld.load(idx)
            chapter = loaded
            chapterWindow = listOf(loaded)
            pendingScrollTo = rec.progress.paragraphIndex
            chapterLoadTick++
        }
    }

    // 簡繁切換：以相同的段落 key 替換文字，保留捲動位置。
    LaunchedEffect(settings.s2tEnabled, loader, chapterLoadTick) {
        val ld = loader ?: return@LaunchedEffect
        if (displayedConversion == settings.s2tEnabled) return@LaunchedEffect
        ld.transform = if (settings.s2tEnabled) { s -> ChineseConvert.toTraditional(s) } else null
        ld.clearCache()
        val ch = chapter ?: return@LaunchedEffect
        chapterWindow = chapterWindow.map { ld.load(it.index) }
        chapter = chapterWindow.firstOrNull { it.index == ch.index } ?: ld.load(ch.index)
        displayedConversion = settings.s2tEnabled
    }

    // 章節載入後還原捲動位置；朗讀跨章時從第一段續唸
    LaunchedEffect(chapterLoadTick) {
        val target = pendingScrollTo ?: return@LaunchedEffect
        val ch = chapter ?: return@LaunchedEffect
        val index = listItemIndex(ReadingPosition(ch.index, target)) ?: return@LaunchedEffect
        listState.scrollToItem(index)
        if (continuous) {
            val ld = loader ?: return@LaunchedEffect
            // 章末後方內容還未載入時，LazyColumn 會把指定位置往前挪來填滿視窗。
            while (listState.firstVisibleItemIndex < index && chapterWindow.last().index < ld.chapters.lastIndex) {
                chapterWindow = chapterWindow + ld.load(chapterWindow.last().index + 1)
                val count = chapterWindow.sumOf { it.paragraphs.size.coerceAtLeast(1) }
                snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it >= count }
                listState.scrollToItem(index)
            }
        }
        pendingScrollTo = null
        focusRequester.requestFocus()
        if (ttsResumeOnLoad) {
            ttsResumeOnLoad = false
            startTtsAt(0)
        }
    }

    // 預載可見章節前後各一章，靠穩定段落 key 在加入或移除章節後維持視窗位置。
    LaunchedEffect(loader, continuous, ttsActive, displayedConversion, settings.s2tEnabled, chapterLoadTick) {
        val ld = loader ?: return@LaunchedEffect
        if (!continuous || ttsActive || displayedConversion != settings.s2tEnabled) return@LaunchedEffect
        snapshotFlow {
            if (pendingScrollTo != null) return@snapshotFlow null
            val first = visiblePosition()?.chapterIndex ?: return@snapshotFlow null
            val last = ReadingPosition.fromKey(listState.layoutInfo.visibleItemsInfo.lastOrNull()?.key)
                ?.chapterIndex ?: first
            first..last
        }.collectLatest { visible ->
            if (visible == null) return@collectLatest
            val loaded = chapterWindow.associateBy { it.index }
            chapter = loaded[visible.first] ?: return@collectLatest
            val wanted = (visible.first - 1).coerceAtLeast(0)..(visible.last + 1).coerceAtMost(ld.chapters.lastIndex)
            if (chapterWindow.firstOrNull()?.index != wanted.first ||
                chapterWindow.lastOrNull()?.index != wanted.last) {
                chapterWindow = wanted.map { loaded[it] ?: ld.load(it) }
            }
        }
    }

    // 分頁／橫向模式維持原本的章尾翻頁行為。
    LaunchedEffect(loader, chapter?.index, continuous) {
        if (continuous) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }
            .collect { if (it) autoAdvanceArmed = true }
    }

    LaunchedEffect(loader, chapter?.index, continuous) {
        if (continuous) return@LaunchedEffect
        snapshotFlow { !ttsActive && autoAdvanceArmed && isAtChapterTurnPoint() }
            .distinctUntilChanged()
            .debounce(200)
            .collect { shouldAdvance ->
                val ldNow = loader
                val chNow = chapter
                if (shouldAdvance && ldNow != null && chNow != null && chNow.index < ldNow.chapters.lastIndex) {
                    openChapter(chNow.index + 1)
                }
            }
    }

    // 捲動位置 → 進度（1 秒防抖）
    LaunchedEffect(loader, continuous) {
        snapshotFlow { if (pendingScrollTo == null) visiblePosition() else null }
            .debounce(1000)
            .collect { position ->
                if (position != null) updateProgress(position.chapterIndex, position.paragraphIndex)
            }
    }

    val latestProgress by rememberUpdatedState(newValue = {
        val position = if (pendingScrollTo == null) visiblePosition() else null
        position?.let { progressAt(it.chapterIndex, it.paragraphIndex) } ?: record
    })
    val turnByVolumeKey by rememberUpdatedState<(Boolean) -> Boolean>(newValue = { forward ->
        val viewport = viewportLength()
        if (viewport <= 0f) false else {
            if (forward) pageForward(viewport) else pageBackward(viewport)
            true
        }
    })

    // 進出畫面：保持螢幕常亮、註冊立即保存 hook（關窗/退出時同步 flush，不等 30 秒防抖）
    DisposableEffect(meta.fingerprint) {
        state.platform.keepScreenOn(true)
        state.platform.setVolumeKeyHandler { turnByVolumeKey(it) }
        state.readerFlush = {
            latestProgress()?.let {
                state.stores.saveBookData(meta.fingerprint, it)
                state.syncManager.scheduleFlush(meta.fingerprint, it, state.scope)
            }
            state.syncManager.flush(meta.fingerprint)
        }
        onDispose {
            state.platform.setVolumeKeyHandler(null)
            ttsController?.stop()
            ttsEngine?.updateSession(active = false, playing = false, title = "") {}
            state.platform.keepScreenOn(false)
            state.readerFlush = null
            val rec = latestProgress()
            if (rec != null) {
                state.scope.launch {
                    state.stores.saveBookData(meta.fingerprint, rec)
                    state.syncManager.scheduleFlush(meta.fingerprint, rec, state.scope)
                    state.syncManager.flush(meta.fingerprint)
                }
            }
        }
    }

    // TOC 打開時捲到當前章節
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            chapter?.let {
                chapterJumpText = "${it.index + 1}"
                chapterSliderValue = it.index.toFloat()
                tocListState.scrollToItem(it.index.coerceAtLeast(0))
            }
        }
    }

    val ld = loader
    val ch = chapter

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
                Text(
                    meta.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(16.dp),
                )
                HorizontalDivider()
                val chapterCount = ld?.chapters?.size ?: 0
                if (chapterCount > 0) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = chapterJumpText,
                                onValueChange = { chapterJumpText = it.filter(Char::isDigit).take(5) },
                                singleLine = true,
                                label = { Text("章節") },
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { jumpToChapter(chapterJumpText) }) {
                                Text("跳轉")
                            }
                        }
                        if (chapterCount > 1) {
                            Slider(
                                value = chapterSliderValue.coerceIn(0f, (chapterCount - 1).toFloat()),
                                onValueChange = {
                                    chapterSliderValue = it
                                    chapterJumpText = "${it.roundToInt() + 1}"
                                },
                                onValueChangeFinished = {
                                    openChapter(chapterSliderValue.roundToInt().coerceIn(0, chapterCount - 1))
                                },
                                valueRange = 0f..(chapterCount - 1).toFloat(),
                            )
                            Text(
                                "${chapterSliderValue.roundToInt() + 1} / $chapterCount",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    HorizontalDivider()
                }
                LazyColumn(state = tocListState, modifier = Modifier.fillMaxSize()) {
                    items(ld?.chapters?.size ?: 0) { i ->
                        val entry = ld!!.chapters[i]
                        NavigationDrawerItem(
                            label = {
                                Text(entry.title, maxLines = 1)
                            },
                            selected = i == (ch?.index ?: -1),
                            onClick = {
                                scope.launch { drawerState.close() }
                                openChapter(i)
                            },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val viewport = viewportLength()
                    when (event.key) {
                        Key.DirectionDown, Key.DirectionUp -> {
                            val forward = event.key == Key.DirectionDown
                            if (continuous) {
                                scope.launch { listState.scrollBy(if (forward) keyboardStep else -keyboardStep) }
                            } else if (forward) pageForward(viewport) else pageBackward(viewport)
                            true
                        }
                        Key.DirectionRight, Key.PageDown -> {
                            pageForward(viewport); true
                        }
                        Key.DirectionLeft, Key.PageUp -> {
                            pageBackward(viewport); true
                        }
                        Key.Spacebar -> {
                            if (event.isShiftPressed) pageBackward(viewport) else pageForward(viewport)
                            true
                        }
                        Key.Escape -> {
                            state.backToShelf(); true
                        }
                        Key.F -> {
                            if (event.isCtrlPressed) { showSearchOverlay = true; true } else false
                        }
                        else -> false
                    }
                }
                .focusTarget()
                .pointerInput(continuous, settings.readingDirection, settings.touchPageZones) {
                    detectTapGestures { offset ->
                        if (state.platform.isDesktop) chromeVisible = !chromeVisible
                        else handleTouchZone(offset.x, offset.y, size.width.toFloat(), size.height.toFloat())
                    }
                }
                .pointerInput(continuous, settings.readingDirection) {
                    var drag = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onHorizontalDrag = { _, amount -> drag += amount },
                        onDragEnd = {
                            val viewport = viewportLength()
                            if (kotlin.math.abs(drag) > 96f && viewport > 0f) {
                                if (drag < 0f) pageForward(viewport) else pageBackward(viewport)
                            }
                        },
                    )
                },
        ) {
            if (ld == null || ch == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                val paragraphStyle = TextStyle(
                    fontSize = settings.fontSizeSp.sp,
                    lineHeight = (settings.fontSizeSp * settings.lineHeightMult).sp,
                    fontFamily = fontFamily,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                // 正文欄寬上限約 52 字並置中，寬視窗時兩側留白
                val textMaxWidth = (settings.fontSizeSp * 52).dp
                val paragraphSpacing = (settings.fontSizeSp * 1.3f).dp

                val displayedChapters = chaptersInList()
                val lastDisplayed = displayedChapters.last()
                val itemsContent: LazyListScope.() -> Unit = {
                    for (section in displayedChapters) {
                        val count = section.paragraphs.size.coerceAtLeast(1)
                        items(count, key = { i -> ReadingPosition(section.index, i).key }) { i ->
                            val position = ReadingPosition(section.index, i)
                            val highlighted = highlightPosition == position ||
                                (ttsActive && ch.index == section.index && ttsParagraph == i)
                            Text(
                                text = section.paragraphs.getOrNull(i) ?: section.title,
                                style = paragraphStyle,
                                modifier = Modifier
                                    .widthIn(max = textMaxWidth)
                                    .fillMaxWidth()
                                    .then(state.platform.secondaryClickModifier("從這裡開始朗讀") {
                                        chromeVisible = false
                                        startTtsAt(i, section)
                                    })
                                    .let {
                                        if (highlighted) {
                                            it.background(MaterialTheme.colorScheme.primaryContainer)
                                        } else it
                                    },
                            )
                        }
                    }
                    if (!continuous || lastDisplayed.index == ld.chapters.lastIndex) {
                        val endPosition = ReadingPosition(lastDisplayed.index, lastDisplayed.paragraphs.size.coerceAtLeast(1))
                        item(key = endPosition.key) {
                            DisableSelection {
                                Column(
                                    Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (lastDisplayed.index < ld.chapters.lastIndex) {
                                        TextButton(onClick = { openChapter(lastDisplayed.index + 1) }) {
                                            Text("下一章：${ld.chapters[lastDisplayed.index + 1].title}", maxLines = 1)
                                        }
                                    } else {
                                        Text(
                                            "— 全書完 —",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                SelectionContainer {
                    if (settings.readingDirection == ReadingDirection.HORIZONTAL) {
                        LazyRow(
                            state = listState,
                            userScrollEnabled = settings.readingMode == ReadingMode.CONTINUOUS,
                            modifier = Modifier.fillMaxSize().padding(
                                horizontal = settings.marginHorizontalDp.dp,
                                vertical = settings.marginVerticalDp.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(paragraphSpacing),
                            content = itemsContent,
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            userScrollEnabled = settings.readingMode == ReadingMode.CONTINUOUS,
                            modifier = Modifier.fillMaxSize().padding(
                                horizontal = settings.marginHorizontalDp.dp,
                                vertical = settings.marginVerticalDp.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(paragraphSpacing),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            content = itemsContent,
                        )
                    }
                }
            }

            if (ch != null && (chromeVisible || ttsActive)) {
                val chromeLayout = if (state.platform.isDesktop) Modifier.fillMaxSize() else
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                Column(Modifier.align(Alignment.TopCenter).then(chromeLayout)) {
                    if (chromeVisible) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 3.dp,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { state.backToShelf() }) {
                                    Icon(vectorResource(Res.drawable.icon_arrow_back), contentDescription = "返回書架")
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        meta.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                    )
                                    Text(
                                        ch.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                if (!state.platform.isDesktop && meta.format in setOf(
                                    app.novelreader.core.model.BookFormat.TXT, app.novelreader.core.model.BookFormat.CHM, app.novelreader.core.model.BookFormat.MARKDOWN)) {
                                    TextButton(onClick = { showEncodingDialog = true }) { Text("編碼") }
                                }
                                if (!state.platform.isDesktop && meta.format in setOf(
                                    app.novelreader.core.model.BookFormat.PDF, app.novelreader.core.model.BookFormat.CHM,
                                    app.novelreader.core.model.BookFormat.MARKDOWN)) {
                                    TextButton(onClick = { showOriginal = true }) { Text("原頁") }
                                }
                                Text(
                                    "${ch.index + 1} / ${ld?.chapters?.size ?: 0}",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(end = 12.dp),
                                )
                            }
                        }
                    }

                    if (state.platform.isDesktop) Spacer(Modifier.weight(1f))
                    if (ttsActive) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 3.dp,
                        ) {
                            FlowRow(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = { stopTts() }) { Text("停止") }
                                IconButton(
                                    onClick = { startTtsAt(ttsParagraph - 1) },
                                    enabled = ttsParagraph > 0,
                                ) {
                                    Icon(vectorResource(Res.drawable.icon_arrow_left), contentDescription = "上一段")
                                }
                                TextButton(onClick = { if (ttsPlaying) pauseTts() else startTtsAt(ttsParagraph) }) {
                                    Text(if (ttsPlaying) "暫停" else "繼續")
                                }
                                IconButton(
                                    onClick = { startTtsAt(ttsParagraph + 1) },
                                    enabled = ttsParagraph < ch.paragraphs.lastIndex,
                                ) {
                                    Icon(vectorResource(Res.drawable.icon_arrow_right), contentDescription = "下一段")
                                }
                                fun adjustRate(delta: Float) {
                                    val next = ((state.settings.ttsRate + delta) * 10).roundToInt() / 10f
                                    val clamped = next.coerceIn(0.5f, 4f)
                                    state.updateSettings { it.copy(ttsRate = clamped) }
                                    ttsController?.rate = clamped
                                    if (ttsPlaying) startTtsAt(ttsParagraph)
                                }
                                TextButton(onClick = { adjustRate(-0.1f) }, enabled = state.settings.ttsRate > 0.5f) {
                                    Text("−")
                                }
                                Text(
                                    "%.1fx".format(state.settings.ttsRate),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                TextButton(onClick = { adjustRate(+0.1f) }, enabled = state.settings.ttsRate < 4f) {
                                    Text("＋")
                                }
                                if (state.platform.isDesktop) {
                                    Box {
                                        TextButton(onClick = { showTtsVoiceMenu = true }) { Text("語音") }
                                        DropdownMenu(
                                            expanded = showTtsVoiceMenu,
                                            onDismissRequest = { showTtsVoiceMenu = false },
                                        ) {
                                            (ttsVoices ?: emptyList()).forEach { v ->
                                                DropdownMenuItem(
                                                    text = {
                                                        val selected = v.id == state.settings.ttsVoiceId
                                                        Text(
                                                            (if (selected) "✓ " else "") + "${v.label}（${v.language}）",
                                                            maxLines = 1,
                                                        )
                                                    },
                                                    onClick = {
                                                        showTtsVoiceMenu = false
                                                        state.updateSettings { it.copy(ttsVoiceId = v.id) }
                                                        ttsController?.voiceId = v.id
                                                        if (ttsPlaying) startTtsAt(ttsParagraph)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (chromeVisible && !ttsActive && ld != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 3.dp,
                        ) {
                            FlowRow(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(vectorResource(Res.drawable.icon_list), contentDescription = "目錄")
                                }
                                IconButton(
                                    onClick = { openChapter(ch.index - 1) },
                                    enabled = ch.index > 0,
                                ) {
                                    Icon(vectorResource(Res.drawable.icon_arrow_left), contentDescription = "上一章")
                                }
                                IconButton(
                                    onClick = { openChapter(ch.index + 1) },
                                    enabled = ch.index < ld.chapters.lastIndex,
                                ) {
                                    Icon(vectorResource(Res.drawable.icon_arrow_right), contentDescription = "下一章")
                                }
                                TextButton(onClick = { showBookmarksSheet = true }) {
                                    Text("書籤")
                                }
                                if (ttsEngine != null) {
                                    TextButton(onClick = { enterTts() }) {
                                        Text("朗讀")
                                    }
                                }
                                IconButton(onClick = { showSearchOverlay = true }) {
                                    Icon(vectorResource(Res.drawable.icon_search), contentDescription = "搜尋")
                                }
                                TextButton(onClick = { showSettingsSheet = true }) {
                                    Text("Aa", style = MaterialTheme.typography.titleMedium)
                                }
                                if (state.platform.isDesktop) {
                                    Box {
                                        IconButton(onClick = { showMoreMenu = true }) {
                                            Icon(vectorResource(Res.drawable.icon_more_vert), contentDescription = "更多")
                                        }
                                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                            DropdownMenuItem(
                                                text = { Text(if (settings.s2tEnabled) "顯示原文（簡體）" else "轉換為繁體") },
                                                onClick = {
                                                    showMoreMenu = false
                                                    state.updateSettings { it.copy(s2tEnabled = !it.s2tEnabled) }
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("編碼設定") },
                                                onClick = {
                                                    showMoreMenu = false
                                                    showEncodingDialog = true
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showOriginal && ch != null) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showOriginal = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showOriginal = false }) { Text("回正文") }
                        TextButton(enabled = ch.index > 0, onClick = { openChapter(ch.index - 1) }) { Text("上一頁") }
                        Text("${ch.index + 1} / ${ld?.chapters?.size ?: 0}")
                        TextButton(enabled = ch.index + 1 < (ld?.chapters?.size ?: 0),
                            onClick = { openChapter(ch.index + 1) }) { Text("下一頁") }
                    }
                    state.platform.OriginalPage(state.stores.booksDir(meta.fingerprint), meta, ch.index) { openChapter(it) }
                }
            }
        }
    }

    if (showSettingsSheet) {
        ReaderSettingsSheet(state = state, onDismiss = { showSettingsSheet = false })
    }

    if (showTtsUnavailable) {
        AlertDialog(
            onDismissRequest = { showTtsUnavailable = false },
            confirmButton = {
                TextButton(onClick = { showTtsUnavailable = false }) { Text("知道了") }
            },
            title = { Text("無法朗讀") },
            text = {
                Text(
                    if (state.platform.isDesktop) {
                        "找不到可用的語音引擎。請確認 Windows 已安裝中文語音" +
                            "（設定 → 時間與語言 → 語音 → 新增語音）。"
                    } else {
                        "找不到可用的語音引擎。請確認裝置已安裝 TTS 語音服務" +
                            "（如 Google 語音服務）並支援中文。"
                    }
                )
            },
        )
    }

    if (showBookmarksSheet) {
        val rec = record
        val position = visiblePosition()
        val current = chaptersInList().firstOrNull { it.index == position?.chapterIndex } ?: ch
        val curChapter = current?.index ?: 0
        val curParagraph = (position?.paragraphIndex ?: 0).coerceAtMost(current?.paragraphs?.size ?: 0)
        val curExcerpt = current?.paragraphs?.getOrNull(curParagraph) ?: current?.title.orEmpty()
        BookmarksSheet(
            bookmarks = rec?.bookmarks?.filterNot { it.deleted } ?: emptyList(),
            deviceId = settings.deviceId,
            canAddCurrent = ch != null,
            currentChapterIndex = curChapter,
            currentParagraphIndex = curParagraph,
            currentExcerpt = curExcerpt,
            onAddCurrent = { bm ->
                mutateBookmarks { it + bm.copy(fingerprint = meta.fingerprint) }
            },
            onDelete = { bm ->
                mutateBookmarks { list ->
                    list.map {
                        if (it.id == bm.id) it.copy(deleted = true, createdAt = System.currentTimeMillis()) else it
                    }
                }
            },
            onJump = { chapterIndex, paragraphIndex -> openChapter(chapterIndex, paragraphIndex, highlight = true) },
            onDismiss = { showBookmarksSheet = false },
        )
    }

    if (showSearchOverlay && ld != null) {
        SearchOverlay(
            loader = ld,
            onJump = { chapterIndex, paragraphIndex -> openChapter(chapterIndex, paragraphIndex, highlight = true) },
            onDismiss = { showSearchOverlay = false },
        )
    }

    if (showEncodingDialog) {
        EncodingDialog(
            currentCharset = meta.chmEncoding ?: meta.charset,
            onDismiss = { showEncodingDialog = false },
            onReimport = { charset ->
                scope.launch {
                    state.flushNow()
                    showEncodingDialog = false
                    changeEncoding(charset)
                }
            },
        )
    }
}
