package app.novelreader

import app.novelreader.core.model.Bookmark
import app.novelreader.ui.reader.defaultExpandedChapters
import app.novelreader.ui.reader.groupBookmarksByChapter
import kotlin.test.Test
import kotlin.test.assertEquals

class BookmarkGroupingTest {

    private fun bookmark(id: String, chapter: Int, paragraph: Int, createdAt: Long = 0) =
        Bookmark(id = id, fingerprint = "book", chapterIndex = chapter, paragraphIndex = paragraph,
            excerpt = id, createdAt = createdAt)

    @Test
    fun `書籤依章節分組並依段落排序`() {
        val groups = groupBookmarksByChapter(listOf(
            bookmark("c5p9", 5, 9),
            bookmark("c2p3", 2, 3),
            bookmark("c5p1", 5, 1),
            bookmark("c2p0", 2, 0),
        ))
        assertEquals(listOf(2, 5), groups.map { it.chapterIndex })
        assertEquals(listOf("c2p0", "c2p3"), groups[0].bookmarks.map { it.id })
        assertEquals(listOf("c5p1", "c5p9"), groups[1].bookmarks.map { it.id })
    }

    @Test
    fun `同一段的書籤依建立時間排序`() {
        val groups = groupBookmarksByChapter(listOf(
            bookmark("later", 1, 4, createdAt = 20),
            bookmark("earlier", 1, 4, createdAt = 10),
        ))
        assertEquals(listOf("earlier", "later"), groups.single().bookmarks.map { it.id })
    }

    @Test
    fun `預設只展開目前所在章`() {
        val groups = groupBookmarksByChapter(listOf(bookmark("a", 1, 0), bookmark("b", 3, 0)))
        assertEquals(setOf(3), defaultExpandedChapters(groups, currentChapterIndex = 3))
        assertEquals(setOf(7), defaultExpandedChapters(groups, currentChapterIndex = 7))
    }

    @Test
    fun `只有一章有書籤時預設展開那一章`() {
        val groups = groupBookmarksByChapter(listOf(bookmark("a", 4, 0), bookmark("b", 4, 2)))
        assertEquals(setOf(4), defaultExpandedChapters(groups, currentChapterIndex = 0))
    }

    @Test
    fun `沒有書籤時沒有分組`() {
        assertEquals(emptyList(), groupBookmarksByChapter(emptyList()))
    }
}
