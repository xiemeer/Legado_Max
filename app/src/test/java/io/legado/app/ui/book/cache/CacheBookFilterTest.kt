package io.legado.app.ui.book.cache

import io.legado.app.constant.BookType
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [CacheBookFilter] 单元测试。
 *
 * 缓存导出界面恢复本地书分组后，最怕的是两个方向的回归：
 * 一是本地书仍然被过滤（用户看不到），二是本地书漏进其他分组
 * （「导出全部」会连带把本地书重新导出一遍）。这里把两种分组语义都钉死。
 */
class CacheBookFilterTest {

    /** 老式本地书：type=0，靠 origin 标记 */
    private fun local(name: String, originName: String = "$name.txt") = Book(
        name = name,
        type = 0,
        origin = BookType.localTag,
        originName = originName,
    )

    /** 新式本地书：靠 type 位标记 */
    private fun localByType(name: String) = Book(
        name = name,
        type = BookType.local,
        originName = "$name.txt",
    )

    private fun webDav(name: String) = Book(
        name = name,
        type = 0,
        origin = BookType.webDavTag + "https://dav.example.com/books/$name.txt",
        originName = "$name.txt",
    )

    private fun net(name: String) = Book(
        name = name,
        origin = "https://example.com/booksource",
    )

    private fun names(books: List<Book>) = books.map { it.name }

    // ---------- 本地分组：放行 ----------

    @Test
    fun `local group keeps local txt books`() {
        val books = listOf(local("甲"), local("乙"))
        assertEquals(listOf("甲", "乙"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)))
    }

    @Test
    fun `local group keeps local epub books`() {
        val books = listOf(local("漫画", "漫画.epub"))
        assertEquals(listOf("漫画"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)))
    }

    @Test
    fun `local group keeps webdav books because they count as local`() {
        val books = listOf(webDav("云端本地书"))
        assertEquals(
            listOf("云端本地书"),
            names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)),
        )
    }

    @Test
    fun `local ungrouped group keeps local books`() {
        val books = listOf(local("未分组"))
        assertEquals(
            listOf("未分组"),
            names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocalNone)),
        )
    }

    @Test
    fun `local group keeps network books too`() {
        val books = listOf(local("本地"), net("网络"))
        assertEquals(
            listOf("本地", "网络"),
            names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)),
        )
    }

    // ---------- 其他分组：过滤 ----------

    @Test
    fun `all group hides local books`() {
        val books = listOf(local("本地"), net("网络"))
        assertEquals(listOf("网络"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdAll)))
    }

    @Test
    fun `root group hides local books`() {
        val books = listOf(local("本地"), net("网络"))
        assertEquals(listOf("网络"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdRoot)))
    }

    @Test
    fun `user group hides local books`() {
        val books = listOf(local("本地"), net("网络"))
        assertEquals(listOf("网络"), names(CacheBookFilter.visibleBooks(books, 1L)))
    }

    @Test
    fun `all group hides webdav books too`() {
        val books = listOf(webDav("云端"), net("网络"))
        assertEquals(listOf("网络"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdAll)))
    }

    @Test
    fun `local group keeps books marked local by type`() {
        val books = listOf(localByType("类型标记本地书"))
        assertEquals(
            listOf("类型标记本地书"),
            names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)),
        )
    }

    @Test
    fun `all group hides books marked local by type`() {
        val books = listOf(localByType("类型标记本地书"), net("网络"))
        assertEquals(listOf("网络"), names(CacheBookFilter.visibleBooks(books, BookGroup.IdAll)))
    }

    // ---------- 边界 ----------

    @Test
    fun `mixed list keeps original order in local group`() {
        val books = listOf(net("网络一"), local("本地一"), net("网络二"), local("本地二"))
        assertEquals(
            listOf("网络一", "本地一", "网络二", "本地二"),
            names(CacheBookFilter.visibleBooks(books, BookGroup.IdLocal)),
        )
    }

    @Test
    fun `empty list stays empty`() {
        assertEquals(emptyList<String>(), names(CacheBookFilter.visibleBooks(emptyList(), BookGroup.IdLocal)))
        assertEquals(emptyList<String>(), names(CacheBookFilter.visibleBooks(emptyList(), BookGroup.IdAll)))
    }

    @Test
    fun `all local books in all group returns empty`() {
        val books = listOf(local("甲"), local("乙"))
        assertEquals(emptyList<String>(), names(CacheBookFilter.visibleBooks(books, BookGroup.IdAll)))
    }

    @Test
    fun `does not mutate source list`() {
        val books = mutableListOf(local("本地"), net("网络"))
        CacheBookFilter.visibleBooks(books, BookGroup.IdAll)
        assertEquals(listOf("本地", "网络"), names(books))
    }
}
