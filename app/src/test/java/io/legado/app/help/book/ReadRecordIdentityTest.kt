package io.legado.app.help.book

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧数据回填 bookUrl 的规则。
 *
 * 关键点：同名同作者有多本时挂到最近阅读的那本；匹配不到时用 legacy: 合成键，
 * 既保证主键唯一，也不丢历史时长。
 */
class ReadRecordIdentityTest {

    private fun book(
        url: String,
        name: String = "仙工开物",
        author: String = "某某",
        durChapterTime: Long = 0L,
    ) = Book(bookUrl = url, name = name, author = author, durChapterTime = durChapterTime)

    @Test
    fun `exact name and author wins`() {
        val books = listOf(
            book("https://a.com/1", author = "甲"),
            book("https://b.com/1", author = "乙"),
        )
        assertEquals("https://b.com/1", ReadRecordIdentity.resolveBookUrl("仙工开物", "乙", books))
    }

    @Test
    fun `newest read book wins among same identity`() {
        val books = listOf(
            book("https://a.com/1", durChapterTime = 100),
            book("https://b.com/1", durChapterTime = 300),
            book("https://c.com/1", durChapterTime = 200),
        )
        assertEquals("https://b.com/1", ReadRecordIdentity.resolveBookUrl("仙工开物", "某某", books))
    }

    @Test
    fun `same time falls back to larger bookUrl`() {
        val books = listOf(
            book("https://a.com/1", durChapterTime = 100),
            book("https://b.com/1", durChapterTime = 100),
        )
        assertEquals("https://b.com/1", ReadRecordIdentity.resolveBookUrl("仙工开物", "某某", books))
    }

    @Test
    fun `falls back to same name when author differs`() {
        val books = listOf(book("https://a.com/1", author = "另一位"))
        assertEquals("https://a.com/1", ReadRecordIdentity.resolveBookUrl("仙工开物", "某某", books))
    }

    @Test
    fun `legacy key when nothing matches`() {
        val books = listOf(book("https://a.com/1", name = "别的书"))
        assertEquals(
            ReadRecordIdentity.legacyKey("仙工开物", "某某"),
            ReadRecordIdentity.resolveBookUrl("仙工开物", "某某", books),
        )
    }

    @Test
    fun `legacy key keeps different authors apart`() {
        val books = emptyList<Book>()
        val a = ReadRecordIdentity.resolveBookUrl("仙工开物", "甲", books)
        val b = ReadRecordIdentity.resolveBookUrl("仙工开物", "乙", books)
        assertTrue(a != b)
    }

    @Test
    fun `legacy key with blank author is still unique per book`() {
        val books = emptyList<Book>()
        val a = ReadRecordIdentity.resolveBookUrl("书一", "", books)
        val b = ReadRecordIdentity.resolveBookUrl("书二", "", books)
        assertTrue(a != b)
    }

    @Test
    fun `legacy prefix is recognisable`() {
        assertTrue(ReadRecordIdentity.isLegacy(ReadRecordIdentity.legacyKey("书", "作者")))
        assertFalse(ReadRecordIdentity.isLegacy("https://a.com/1"))
    }

    @Test
    fun `local book can be resolved`() {
        val books = listOf(book("content://book.txt", author = ""))
        assertEquals("content://book.txt", ReadRecordIdentity.resolveBookUrl("仙工开物", "", books))
    }
}
