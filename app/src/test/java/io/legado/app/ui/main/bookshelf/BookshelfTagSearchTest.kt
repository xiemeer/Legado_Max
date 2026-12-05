package io.legado.app.ui.main.bookshelf

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书架搜索的关键词解析与匹配（testing.md §16）。
 *
 * 重点覆盖「按书源地址筛选」：批量改地址前要先筛出同一书源的书，
 * 而地址里带斜杠，既不能被当成分隔符拆碎，也要容忍用户多写或少写路径。
 */
class BookshelfTagSearchTest {

    private fun book(
        name: String = "修真聊天群",
        author: String = "圣骑士的传说",
        origin: String = "https://www.a.com",
        originName: String = "A站",
        bookUrl: String = "https://www.a.com/book/12",
        tocUrl: String = "https://www.a.com/book/12/list",
        customTag: String? = null,
        kind: String? = null,
        intro: String? = null,
    ) = Book(
        bookUrl = bookUrl,
        name = name,
        author = author,
        origin = origin,
        originName = originName,
        tocUrl = tocUrl,
        customTag = customTag,
        kind = kind,
        intro = intro,
    )

    // ---- parse ----

    @Test
    fun `斜杠仍可当标签分隔符`() {
        assertEquals(listOf("玄幻", "热血"), BookshelfTagSearch.parse("玄幻/热血"))
    }

    @Test
    fun `完整地址不被斜杠拆碎`() {
        assertEquals(
            listOf("https://www.a.com/book/12"),
            BookshelfTagSearch.parse("https://www.a.com/book/12"),
        )
    }

    @Test
    fun `无协议头的域名路径也不拆`() {
        assertEquals(
            listOf("www.a.com/book/12"),
            BookshelfTagSearch.parse("www.a.com/book/12"),
        )
    }

    @Test
    fun `地址与普通关键词混写`() {
        assertEquals(
            listOf("玄幻", "https://www.a.com/book"),
            BookshelfTagSearch.parse("玄幻 https://www.a.com/book"),
        )
    }

    @Test
    fun `空白输入不筛选`() {
        assertTrue(BookshelfTagSearch.parse("   ").isEmpty())
    }

    // ---- 地址匹配 ----

    @Test
    fun `按书源地址筛选同一书源的书`() {
        val keywords = BookshelfTagSearch.parse("https://www.a.com")
        assertTrue(BookshelfTagSearch.matches(book(), keywords))
    }

    @Test
    fun `省略协议头也能按书源地址筛选`() {
        val keywords = BookshelfTagSearch.parse("www.a.com")
        assertTrue(BookshelfTagSearch.matches(book(), keywords))
    }

    @Test
    fun `输入带路径的完整书籍地址能定位到该书`() {
        val keywords = BookshelfTagSearch.parse("https://www.a.com/book/12")
        assertTrue(BookshelfTagSearch.matches(book(), keywords))
    }

    @Test
    fun `地址大小写与尾斜杠不影响命中`() {
        val keywords = BookshelfTagSearch.parse("HTTPS://WWW.A.COM/")
        assertTrue(BookshelfTagSearch.matches(book(), keywords))
    }

    @Test
    fun `其它书源地址不命中`() {
        val keywords = BookshelfTagSearch.parse("https://www.b.com")
        assertFalse(BookshelfTagSearch.matches(book(), keywords))
    }

    @Test
    fun `本地书不会被地址关键词误命中`() {
        val keywords = BookshelfTagSearch.parse("https://www.a.com")
        val local = book(origin = "loc_book", originName = "", bookUrl = "", tocUrl = "")
        assertFalse(BookshelfTagSearch.matches(local, keywords))
    }

    @Test
    fun `地址与标签多关键词是且关系`() {
        val hit = book(customTag = "玄幻")
        val miss = book(customTag = "都市")
        val keywords = BookshelfTagSearch.parse("https://www.a.com 玄幻")
        assertTrue(BookshelfTagSearch.matches(hit, keywords))
        assertFalse(BookshelfTagSearch.matches(miss, keywords))
    }

    // ---- 回归：原有匹配口径不变 ----

    @Test
    fun `书名作者标签书源名仍可搜索`() {
        val item = book(customTag = "玄幻", kind = "热血", intro = "修仙群聊日常")
        assertTrue(BookshelfTagSearch.matches(item, BookshelfTagSearch.parse("修真")))
        assertTrue(BookshelfTagSearch.matches(item, BookshelfTagSearch.parse("圣骑士")))
        assertTrue(BookshelfTagSearch.matches(item, BookshelfTagSearch.parse("玄")))
        assertTrue(BookshelfTagSearch.matches(item, BookshelfTagSearch.parse("A站")))
        assertTrue(BookshelfTagSearch.matches(item, BookshelfTagSearch.parse("群聊")))
    }

    @Test
    fun `空关键词保留全部`() {
        assertTrue(BookshelfTagSearch.matches(book(), emptyList()))
    }
}
