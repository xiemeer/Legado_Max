package io.legado.app.help.book

import io.legado.app.data.entities.BookChapter
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 目录序号纯函数单测。
 *
 * 核心契约：卷不占号，其他所有章节（含番外篇、序章、后记）都占号；
 * 序号以全量目录的 index 为锚，搜索结果不重排；反转后重建映射即跟随新顺序。
 * 另外必须保证纯函数不返回带序号的标题给导出链路——这里只测 decorate 的
 * 返回值语义，实体 title 本身不被修改由 `decorateDoesNotMutateEntity` 覆盖。
 */
class ChapterIndexLabelTest {

    private fun chapter(index: Int, title: String, isVolume: Boolean = false) = BookChapter(
        index = index,
        title = title,
        isVolume = isVolume,
        url = "url-$index",
        bookUrl = "book",
    )

    private fun volume(index: Int, title: String) = chapter(index, title, isVolume = true)

    @Test
    fun `plain chapters numbered from one`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(chapter(0, "第一章"), chapter(1, "第二章"), chapter(2, "第三章")),
        )
        assertEquals(mapOf(0 to 1, 1 to 2, 2 to 3), map)
    }

    @Test
    fun `volume title does not consume a number`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(
                volume(0, "第一卷"),
                chapter(1, "第一章"),
                chapter(2, "第二章"),
                volume(3, "第二卷"),
                chapter(4, "第三章"),
            ),
        )
        assertEquals(mapOf(1 to 1, 2 to 2, 4 to 3), map)
    }

    @Test
    fun `side story consumes a number just like normal chapter`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(
                chapter(0, "第一章"),
                chapter(1, "番外篇：意外的相遇"),
                chapter(2, "第二章"),
            ),
        )
        assertEquals(2, map[1])
        assertEquals(3, map[2])
    }

    @Test
    fun `prologue and afterword consume numbers`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(chapter(0, "序章"), chapter(1, "第一章"), chapter(2, "后记")),
        )
        assertEquals(mapOf(0 to 1, 1 to 2, 2 to 3), map)
    }

    @Test
    fun `consecutive side stories do not collapse`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(
                chapter(0, "第一章"),
                chapter(1, "番外一"),
                chapter(2, "番外二"),
                chapter(3, "番外三"),
                chapter(4, "第二章"),
            ),
        )
        assertEquals(listOf(2, 3, 4, 5), listOf(map[1], map[2], map[3], map[4]))
    }

    @Test
    fun `volume surrounded by side stories still skipped`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(
                volume(0, "卷一"),
                chapter(1, "番外篇"),
                volume(2, "卷二"),
                chapter(3, "第一章"),
            ),
        )
        assertEquals(mapOf(1 to 1, 3 to 2), map)
    }

    @Test
    fun `search result keeps whole book number`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(chapter(0, "第一章"), chapter(1, "番外篇"), chapter(2, "第二章")),
        )
        val searchResult = listOf(chapter(1, "番外篇"))
        val order = searchResult.map { map[it.index] }
        assertEquals(listOf(2), order)
    }

    @Test
    fun `reversed toc rebuilds numbers in new order`() {
        val original = listOf(chapter(0, "第一章"), chapter(1, "番外篇"), chapter(2, "第二章"))
        val before = ChapterIndexLabel.buildOrderMap(original)
        val reversed = original.asReversed().mapIndexed { i, c -> c.copy(index = i) }
        val after = ChapterIndexLabel.buildOrderMap(reversed)
        assertEquals(2, before[1])
        assertEquals(2, after[1])
        assertEquals(1, after[0])
    }

    @Test
    fun `empty list gives empty map`() {
        assertEquals(emptyMap<Int, Int>(), ChapterIndexLabel.buildOrderMap(emptyList()))
    }

    @Test
    fun `only volumes gives empty map`() {
        val map = ChapterIndexLabel.buildOrderMap(listOf(volume(0, "卷一"), volume(1, "卷二")))
        assertEquals(emptyMap<Int, Int>(), map)
    }

    @Test
    fun `duplicate index keeps last seen number`() {
        val map = ChapterIndexLabel.buildOrderMap(
            listOf(chapter(0, "第一章"), chapter(0, "重复项")),
        )
        assertEquals(2, map[0])
    }

    @Test
    fun `prefix formats order with dot and space`() {
        assertEquals("1. ", ChapterIndexLabel.prefix(1))
        assertEquals("12. ", ChapterIndexLabel.prefix(12))
        assertEquals("", ChapterIndexLabel.prefix(null))
    }

    @Test
    fun `decorate prepends number to title`() {
        assertEquals("1. 第一章", ChapterIndexLabel.decorate("第一章", 1))
        assertEquals("2. 番外篇", ChapterIndexLabel.decorate("番外篇", 2))
    }

    @Test
    fun `decorate without order returns original title`() {
        assertEquals("第一卷", ChapterIndexLabel.decorate("第一卷", null))
    }

    @Test
    fun `decorate does not mutate entity title`() {
        val c = chapter(0, "第一章")
        val decorated = ChapterIndexLabel.decorate(c.title, ChapterIndexLabel.buildOrderMap(listOf(c))[c.index])
        assertEquals("1. 第一章", decorated)
        assertEquals("第一章", c.title)
    }
}
