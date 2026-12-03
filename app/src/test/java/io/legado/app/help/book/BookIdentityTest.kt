package io.legado.app.help.book

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书籍身份与多来源共存规则。
 *
 * 核心约束：唯一索引是 (name, author, origin)，同名同作者但来源不同必须共存；
 * bookUrl 相同始终是同一条目。
 */
class BookIdentityTest {

    private fun book(
        url: String,
        name: String = "仙工开物",
        author: String = "某某",
        origin: String = "https://source.a.com",
        durChapterTime: Long = 0L,
    ) = Book(
        bookUrl = url,
        name = name,
        author = author,
        origin = origin,
        durChapterTime = durChapterTime,
    )

    private fun urls(books: List<Book>) = books.map { it.bookUrl }

    // ---------------- key ----------------

    @Test
    fun `key distinguishes origin`() {
        val web = BookIdentity.key(book("a"))
        val local = BookIdentity.key(book("a", origin = "loc_book"))
        assertTrue(web != local)
    }

    @Test
    fun `key distinguishes author and name`() {
        assertTrue(BookIdentity.key(book("a", author = "甲")) != BookIdentity.key(book("a", author = "乙")))
        assertTrue(BookIdentity.key(book("a", name = "书一")) != BookIdentity.key(book("a", name = "书二")))
    }

    @Test
    fun `key is stable for identical fields`() {
        assertEquals(BookIdentity.key(book("a")), BookIdentity.key(book("b")))
    }

    // ---------------- isSameEntry ----------------

    @Test
    fun `same bookUrl is same entry even with different origin`() {
        val a = book("a", origin = "https://s1.com")
        val b = book("a", origin = "https://s2.com")
        assertTrue(BookIdentity.isSameEntry(a, b))
    }

    @Test
    fun `same identity with different bookUrl is same entry`() {
        assertTrue(BookIdentity.isSameEntry(book("a"), book("b")))
    }

    @Test
    fun `same name and author in different origin are different entries`() {
        val web = book("https://s.com/1", origin = "https://s.com")
        val local = book("content://book.txt", origin = "loc_book")
        assertFalse(BookIdentity.isSameEntry(web, local))
    }

    @Test
    fun `same name with different author is different entry`() {
        assertFalse(BookIdentity.isSameEntry(book("a", author = "甲"), book("b", author = "乙")))
    }

    // ---------------- missing（缓存恢复） ----------------

    @Test
    fun `missing returns all when library empty`() {
        val cached = listOf(book("a"), book("b"))
        assertEquals(listOf("a", "b"), urls(BookIdentity.missing(cached, emptyList())))
    }

    @Test
    fun `missing returns empty when cache empty`() {
        assertTrue(BookIdentity.missing(emptyList(), listOf(book("a"))).isEmpty())
    }

    @Test
    fun `missing excludes by bookUrl`() {
        val cached = listOf(book("a"), book("b"))
        val existing = listOf(book("a", origin = "https://other.com"))
        assertEquals(listOf("b"), urls(BookIdentity.missing(cached, existing)))
    }

    @Test
    fun `missing excludes by name author origin`() {
        val cached = listOf(book("a", name = "书一"), book("b", name = "书二"))
        // 库里已存在同身份但 bookUrl 不同的行（例如导入时换了文件路径）
        val existing = listOf(book("x", name = "书一"))
        assertEquals(listOf("b"), urls(BookIdentity.missing(cached, existing)))
    }

    @Test
    fun `missing keeps same name different author`() {
        val cached = listOf(book("a", author = "甲"))
        val existing = listOf(book("b", author = "乙"))
        assertEquals(listOf("a"), urls(BookIdentity.missing(cached, existing)))
    }

    @Test
    fun `missing keeps same name and author from another origin`() {
        val cached = listOf(book("content://x.txt", origin = "loc_book"))
        val existing = listOf(book("https://s.com/1", origin = "https://s.com"))
        assertEquals(listOf("content://x.txt"), urls(BookIdentity.missing(cached, existing)))
    }

    @Test
    fun `missing keeps original order`() {
        val cached = listOf(book("c"), book("a"), book("b"))
        assertEquals(listOf("c", "a", "b"), urls(BookIdentity.missing(cached, emptyList())))
    }

    @Test
    fun `missing does not modify input lists`() {
        val cached = mutableListOf(book("a"), book("b"))
        val existing = mutableListOf(book("a"))
        BookIdentity.missing(cached, existing)
        assertEquals(2, cached.size)
        assertEquals(1, existing.size)
    }

    // ---------------- hasWebEntry（按书名作者添加时的去重） ----------------

    @Test
    fun `has web entry when same web book exists`() {
        assertTrue(BookIdentity.hasWebEntry(listOf(book("a")), "仙工开物", "某某"))
    }

    @Test
    fun `local book does not block adding web book`() {
        val local = listOf(book("content://x.txt", origin = "loc_book"))
        assertFalse(BookIdentity.hasWebEntry(local, "仙工开物", "某某"))
    }

    @Test
    fun `webdav book does not block adding web book`() {
        val dav = listOf(book("https://dav.com/books/x.txt", origin = "webDavhttps://dav.com"))
        assertFalse(BookIdentity.hasWebEntry(dav, "仙工开物", "某某"))
    }

    @Test
    fun `different author is not an existing web entry`() {
        assertFalse(BookIdentity.hasWebEntry(listOf(book("a", author = "乙")), "仙工开物", "某某"))
    }

    @Test
    fun `empty library has no web entry`() {
        assertFalse(BookIdentity.hasWebEntry(emptyList(), "仙工开物", "某某"))
    }

    // ---------------- duplicatesToDrop（迁移防御） ----------------

    @Test
    fun `no duplicates means nothing to drop`() {
        val rows = listOf(book("a"), book("b", origin = "loc_book"))
        assertTrue(BookIdentity.duplicatesToDrop(rows).isEmpty())
    }

    @Test
    fun `same identity keeps newest read`() {
        val rows = listOf(book("old", durChapterTime = 100), book("new", durChapterTime = 200))
        assertEquals(listOf("old"), urls(BookIdentity.duplicatesToDrop(rows)))
    }

    @Test
    fun `same identity with same time drops smaller bookUrl`() {
        val rows = listOf(book("a"), book("b"))
        assertEquals(listOf("a"), urls(BookIdentity.duplicatesToDrop(rows)))
    }

    @Test
    fun `same name and author in different origin is not duplicate`() {
        val rows = listOf(book("a"), book("b", origin = "loc_book"))
        assertTrue(BookIdentity.duplicatesToDrop(rows).isEmpty())
    }

    @Test
    fun `three duplicates keep only one`() {
        val rows = listOf(
            book("a", durChapterTime = 1),
            book("b", durChapterTime = 3),
            book("c", durChapterTime = 2),
        )
        assertEquals(listOf("a", "c"), urls(BookIdentity.duplicatesToDrop(rows)))
    }

    @Test
    fun `multiple duplicate groups are handled independently`() {
        val rows = listOf(
            book("a1", name = "书一"),
            book("a2", name = "书一", durChapterTime = 9),
            book("b1", name = "书二"),
            book("b2", name = "书二", durChapterTime = 8),
        )
        assertEquals(listOf("a1", "b1"), urls(BookIdentity.duplicatesToDrop(rows)))
    }

    // ---------------- 迁移 SQL ----------------

    @Test
    fun `create index sql uses all three columns and is unique`() {
        val sql = BookIdentity.createUniqueIndexSql()
        assertTrue(sql.contains("UNIQUE INDEX"))
        assertTrue(sql.contains("`name`"))
        assertTrue(sql.contains("`author`"))
        assertTrue(sql.contains("`origin`"))
        assertTrue(sql.contains(BookIdentity.INDEX_NAME))
    }

    @Test
    fun `drop legacy index sql targets old index`() {
        val sql = BookIdentity.dropLegacyIndexSql()
        assertTrue(sql.contains(BookIdentity.LEGACY_INDEX_NAME))
        assertTrue(sql.contains("DROP INDEX"))
    }

    @Test
    fun `drop duplicates sql matches all three columns and prefers newer read`() {
        val sql = BookIdentity.dropDuplicatesSql()
        assertTrue(sql.contains("k.`name` = `books`.`name`"))
        assertTrue(sql.contains("k.`author` = `books`.`author`"))
        assertTrue(sql.contains("k.`origin` = `books`.`origin`"))
        assertTrue(sql.contains("`durChapterTime`"))
    }

    @Test
    fun `count duplicates sql groups by all three columns`() {
        val sql = BookIdentity.countDuplicatesSql()
        assertTrue(sql.contains("GROUP BY"))
        assertTrue(sql.contains("`name`"))
        assertTrue(sql.contains("`author`"))
        assertTrue(sql.contains("`origin`"))
    }
}
