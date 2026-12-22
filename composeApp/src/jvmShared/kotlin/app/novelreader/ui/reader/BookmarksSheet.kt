package app.novelreader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.novelreader.core.model.Bookmark
import app.novelreader.generated.resources.Res
import app.novelreader.generated.resources.icon_add
import app.novelreader.generated.resources.icon_arrow_right
import app.novelreader.generated.resources.icon_delete
import org.jetbrains.compose.resources.vectorResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 同一章的書籤，依段落排序 */
internal data class BookmarkGroup(val chapterIndex: Int, val bookmarks: List<Bookmark>)

/** 依章節分組，章節與章內段落都由前往後排 */
internal fun groupBookmarksByChapter(bookmarks: List<Bookmark>): List<BookmarkGroup> =
    bookmarks
        .sortedWith(compareBy({ it.chapterIndex }, { it.paragraphIndex }, { it.createdAt }))
        .groupBy { it.chapterIndex }
        .map { (chapter, items) -> BookmarkGroup(chapter, items) }

/**
 * 第一次打開書籤時展開哪些章：目前所在的章；只有一章有書籤時就展開那一章。
 * 之後由使用者自己點章節標題收合或展開。
 */
internal fun defaultExpandedChapters(groups: List<BookmarkGroup>, currentChapterIndex: Int): Set<Int> =
    if (groups.size == 1) setOf(groups.single().chapterIndex) else setOf(currentChapterIndex)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksSheet(
    bookmarks: List<Bookmark>,
    chapterTitle: (Int) -> String,
    expandedChapters: Set<Int>?,
    onExpandedChaptersChange: (Set<Int>) -> Unit,
    deviceId: String,
    canAddCurrent: Boolean,
    onAddCurrent: (Bookmark) -> Unit,
    onDelete: (Bookmark) -> Unit,
    onJump: (chapterIndex: Int, paragraphIndex: Int) -> Unit,
    onDismiss: () -> Unit,
    currentChapterIndex: Int,
    currentParagraphIndex: Int,
    currentExcerpt: String,
) {
    val groups = groupBookmarksByChapter(bookmarks)
    // 收合狀態由閱讀畫面保存，關掉書籤再打開仍維持原樣
    val expanded = expandedChapters ?: defaultExpandedChapters(groups, currentChapterIndex)
    val allExpanded = groups.all { it.chapterIndex in expanded }
    val dateFormat = remember(Unit) { SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.heightIn(max = 480.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("書籤", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                if (groups.size > 1) {
                    TextButton(onClick = {
                        onExpandedChaptersChange(if (allExpanded) emptySet() else groups.map { it.chapterIndex }.toSet())
                    }) {
                        Text(if (allExpanded) "全部收合" else "全部展開")
                    }
                }
                TextButton(
                    enabled = canAddCurrent,
                    onClick = {
                        onAddCurrent(
                            Bookmark(
                                id = UUID.randomUUID().toString(),
                                fingerprint = "",
                                chapterIndex = currentChapterIndex,
                                paragraphIndex = currentParagraphIndex,
                                excerpt = currentExcerpt.take(60),
                                createdAt = System.currentTimeMillis(),
                                deviceId = deviceId,
                            )
                        )
                    },
                ) {
                    Icon(vectorResource(Res.drawable.icon_add), contentDescription = null, modifier = Modifier.height(18.dp))
                    Text("加入目前位置")
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))

            if (groups.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("尚無書籤", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn {
                    for (group in groups) {
                        val isExpanded = group.chapterIndex in expanded
                        item(key = "chapter-${group.chapterIndex}") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onExpandedChaptersChange(
                                            if (isExpanded) expanded - group.chapterIndex else expanded + group.chapterIndex
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    vectorResource(Res.drawable.icon_arrow_right),
                                    contentDescription = if (isExpanded) "收合" else "展開",
                                    modifier = Modifier.rotate(if (isExpanded) 90f else 0f),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    chapterTitle(group.chapterIndex),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (group.chapterIndex == currentChapterIndex) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${group.bookmarks.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider()
                        }
                        if (isExpanded) {
                            items(group.bookmarks, key = { it.id }) { bm ->
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 40.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        Modifier
                                            .weight(1f)
                                            .clickable { onJump(bm.chapterIndex, bm.paragraphIndex); onDismiss() }
                                            .padding(vertical = 8.dp),
                                    ) {
                                        Text(
                                            dateFormat.format(Date(bm.createdAt)),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(
                                            bm.excerpt,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2,
                                        )
                                    }
                                    IconButton(onClick = { onDelete(bm) }) {
                                        Icon(vectorResource(Res.drawable.icon_delete), contentDescription = "刪除書籤")
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
    }
}
