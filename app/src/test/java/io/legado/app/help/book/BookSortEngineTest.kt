package io.legado.app.help.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 书架排序纯逻辑单测。
 *
 * 重点锁三件事：
 * 1. 新增的 6/7/8 三个逆序值与原有 0/1/2 正好相反；
 * 2. 0（阅读时间降序）保持与数据库 SQL 默认一致，未知值也回落到它；
 * 3. 同时间戳的书保持输入顺序（稳定排序），避免每次刷新列表抖动。
 */
class BookSortEngineTest {

    private data class Item(
        val name: String,
        val author: String,
        val order: Int,
        val dur: Long,
        val latest: Long,
    )

    private fun item(
        name: String,
        author: String = "作者",
        order: Int = 0,
        dur: Long = 0,
        latest: Long = 0,
    ) = Item(name, author, order, dur, latest)

    private fun keyOf(item: Item) = BookSortEngine.SortKey(
        name = item.name,
        author = item.author,
        order = item.order,
        durChapterTime = item.dur,
        latestChapterTime = item.latest,
    )

    private fun sort(list: List<Item>, bookSort: Int): List<Item> = BookSortEngine.sort(
        list = list,
        bookSort = bookSort,
        keyOf = ::keyOf,
        nameCompare = { a, b -> a.compareTo(b) },
        authorCompare = { a, b -> a.compareTo(b) },
    )

    private fun names(items: List<Item>) = items.map { it.name }

    // ---------- 原有排序保持不变 ----------

    @Test
    fun `read time descending is default`() {
        val list = listOf(item("A", dur = 1), item("B", dur = 3), item("C", dur = 2))
        assertEquals(listOf("B", "C", "A"), names(sort(list, BookSortEngine.READ_TIME_DESC)))
    }

    @Test
    fun `update time descending`() {
        val list = listOf(item("A", latest = 1), item("B", latest = 3), item("C", latest = 2))
        assertEquals(listOf("B", "C", "A"), names(sort(list, BookSortEngine.UPDATE_TIME_DESC)))
    }

    @Test
    fun `name ascending`() {
        val list = listOf(item("C"), item("A"), item("B"))
        assertEquals(listOf("A", "B", "C"), names(sort(list, BookSortEngine.NAME_ASC)))
    }

    @Test
    fun `manual order`() {
        val list = listOf(item("A", order = 3), item("B", order = 1), item("C", order = 2))
        assertEquals(listOf("B", "C", "A"), names(sort(list, BookSortEngine.MANUAL)))
    }

    @Test
    fun `comprehensive uses max of latest and dur`() {
        val list = listOf(
            item("A", dur = 5, latest = 1),
            item("B", dur = 1, latest = 3),
            item("C", dur = 2, latest = 2),
        )
        assertEquals(listOf("A", "B", "C"), names(sort(list, BookSortEngine.COMPREHENSIVE)))
    }

    @Test
    fun `author ascending`() {
        val list = listOf(
            item("X", author = "张三"),
            item("Y", author = "李四"),
        )
        val sorted = BookSortEngine.sort(
            list = list,
            bookSort = BookSortEngine.AUTHOR_ASC,
            keyOf = ::keyOf,
            nameCompare = { a, b -> a.compareTo(b) },
            authorCompare = { a, b -> a.compareTo(b) },
        )
        // 按 Unicode 码点，「张」在「李」之前，升序即 X(张三) 在前
        assertEquals(listOf("X", "Y"), names(sorted))
    }

    // ---------- 新增逆序 ----------

    @Test
    fun `read time ascending is reverse of descending`() {
        val list = listOf(item("A", dur = 1), item("B", dur = 3), item("C", dur = 2))
        assertEquals(listOf("A", "C", "B"), names(sort(list, BookSortEngine.READ_TIME_ASC)))
    }

    @Test
    fun `update time ascending is reverse of descending`() {
        val list = listOf(item("A", latest = 1), item("B", latest = 3), item("C", latest = 2))
        assertEquals(listOf("A", "C", "B"), names(sort(list, BookSortEngine.UPDATE_TIME_ASC)))
    }

    @Test
    fun `name descending is reverse of ascending`() {
        val list = listOf(item("C"), item("A"), item("B"))
        assertEquals(listOf("C", "B", "A"), names(sort(list, BookSortEngine.NAME_DESC)))
    }

    // ---------- 边界 ----------

    @Test
    fun `unknown value falls back to read time descending`() {
        val list = listOf(item("A", dur = 1), item("B", dur = 3))
        assertEquals(listOf("B", "A"), names(sort(list, 99)))
        assertEquals(listOf("B", "A"), names(sort(list, BookSortEngine.DEFAULT)))
    }

    @Test
    fun `stable sort keeps input order for equal keys`() {
        val list = listOf(
            item("A", dur = 5),
            item("B", dur = 5),
            item("C", dur = 5),
        )
        assertEquals(listOf("A", "B", "C"), names(sort(list, BookSortEngine.READ_TIME_DESC)))
        assertEquals(listOf("A", "B", "C"), names(sort(list, BookSortEngine.READ_TIME_ASC)))
    }

    @Test
    fun `empty list stays empty`() {
        assertEquals(emptyList<Item>(), sort(emptyList(), BookSortEngine.NAME_DESC))
    }

    @Test
    fun `single item stays same`() {
        val only = item("A")
        val sorted = sort(listOf(only), BookSortEngine.NAME_DESC)
        assertEquals(1, sorted.size)
        assertSame(only, sorted[0])
    }

    @Test
    fun `sort does not mutate source list`() {
        val list = listOf(item("B", dur = 2), item("A", dur = 1))
        sort(list, BookSortEngine.READ_TIME_DESC)
        assertEquals(listOf("B", "A"), names(list))
    }
}
