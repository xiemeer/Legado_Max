package io.legado.app.help.book

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书签归属规则：书签必须随身携带 bookUrl。
 *
 * 背景：书籍唯一索引放宽到 (name, author, origin) 后，同名同作者可能有两本书
 * （例如网络版与本地导入版）。书签若只记 (bookName, bookAuthor)，
 * 两本书的书签会混在同一个列表里，点击还会跳到错误的书。
 */
class BookmarkIdentityTest {

    private fun book(
        url: String,
        name: String = "仙工开物",
        author: String = "某某",
        origin: String = "https://source.a.com",
    ) = Book(
        bookUrl = url,
        name = name,
        author = author,
        origin = origin,
    )

    @Test
    fun `createBookMark carries bookUrl`() {
        val mark = book("https://source.a.com/book/1").createBookMark()

        assertEquals("https://source.a.com/book/1", mark.bookUrl)
        // 展示字段仍然保留，列表里还是要显示书名作者
        assertEquals("仙工开物", mark.bookName)
        assertEquals("某某", mark.bookAuthor)
    }

    @Test
    fun `same name books produce bookmarks with different bookUrl`() {
        val webMark = book("https://source.a.com/book/1").createBookMark()
        val localMark = book("file:///sdcard/novel/仙工开物.txt", origin = "loc_book").createBookMark()

        assertNotEquals(webMark.bookUrl, localMark.bookUrl)
        // 书名作者完全一致，只能靠 bookUrl 区分归属
        assertEquals(webMark.bookName, localMark.bookName)
        assertEquals(webMark.bookAuthor, localMark.bookAuthor)
    }

    @Test
    fun `blank bookUrl stays blank so restore can fall back by name`() {
        // 旧备份里的书签没有 bookUrl：恢复时保持空串，由恢复逻辑按书名补，
        // 不能在这里伪造一个值，否则会认错书
        val mark = book("").createBookMark()

        assertTrue(mark.bookUrl.isEmpty())
    }
}
