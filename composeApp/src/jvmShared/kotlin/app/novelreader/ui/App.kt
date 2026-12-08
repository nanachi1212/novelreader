package app.novelreader.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.novelreader.core.model.BookMeta
import app.novelreader.core.model.BookFormat
import app.novelreader.data.BookRepository.ImportState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.novelreader.ui.bookshelf.BookshelfScreen
import app.novelreader.ui.reader.ReaderScreen
import app.novelreader.ui.settings.AppSettingsScreen
import app.novelreader.ui.theme.NovelReaderTheme

@Composable
fun App(state: AppState) {
    LaunchedEffect(Unit) { state.init() }

    NovelReaderTheme(state.settings.theme) {
        Surface(Modifier.fillMaxSize()) {
            if (!state.initialized) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                when (val screen = state.screen) {
                    is Screen.Bookshelf -> BookshelfScreen(state)
                    is Screen.Reader -> key(screen.meta) { BookReader(state, screen.meta) }
                    is Screen.Settings -> AppSettingsScreen(state)
                }
            }
        }
    }
}

@Composable
private fun BookReader(state: AppState, meta: BookMeta) {
    var requested by remember { mutableStateOf(
        if (meta.format == BookFormat.CHM && meta.chmEncoding == null) "AUTO" else null
    ) }
    var error by remember { mutableStateOf<String?>(null) }
    val mode = requested
    if (mode == null) {
        ReaderScreen(state, meta) { requested = it }
    } else {
        var fraction by remember(mode) { mutableStateOf(0f) }
        LaunchedEffect(mode) {
            state.repository.reimportWithCharset(meta, mode).collect { result ->
                when (result) {
                    is ImportState.Progress -> fraction = result.fraction
                    is ImportState.Done -> {
                        state.refreshLibrary()
                        requested = null
                        state.openBook(result.meta)
                    }
                    is ImportState.Error -> {
                        requested = null
                        error = result.message
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("正在重新讀取章節… " + (fraction * 100).toInt() + "%")
        }
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text("無法更新編碼") },
            text = { Text(message) }, confirmButton = {
                TextButton(onClick = { error = null }) { Text("回到閱讀") }
            })
    }
}
