package io.legado.app.help.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TxtSolidifyEngine] 单元测试。
 *
 * 固化净化会覆盖用户的原始 TXT，属于不可在应用内撤销的操作，所以这里把
 * 「写回格式 / 缩进剥离 / 标题预检 / 书签重定位 / 回滚判定」全部钉死：
 * 目录一旦写坏，用户整本书的章节都会错位，且书签会跟着错位。
 */
class TxtSolidifyEngineTest {

    private fun ch(
        title: String,
        text: String? = null,
        isVolume: Boolean = false,
        edited: Boolean = false,
    ) = TxtSolidifyEngine.Chapter(
        title = title,
        text = text,
        isVolume = isVolume,
        edited = edited,
    )

    // ---------- 章节内容生成 ----------

    @Test
    fun `build writes title then body then one blank line`() {
        val result = TxtSolidifyEngine.build(
            listOf(ch("第一章 开始", "正文一\n正文二")),
        )
        assertEquals("第一章 开始\n正文一\n正文二\n\n", result.text)
        assertEquals(1, result.chapterCount)
    }

    @Test
    fun `build preserves chapter order`() {
        val result = TxtSolidifyEngine.build(
            listOf(
                ch("第一章", "甲"),
                ch("第二章", "乙"),
                ch("第三章", "丙"),
            ),
        )
        assertEquals("第一章\n甲\n\n第二章\n乙\n\n第三章\n丙\n\n", result.text)
        assertEquals(3, result.chapterCount)
    }

    @Test
    fun `build strips paragraph indent from every line`() {
        val result = TxtSolidifyEngine.build(
            listOf(ch("第一章", "　　第一段\n　　第二段")),
        )
        assertEquals("第一章\n第一段\n第二段\n\n", result.text)
    }

    @Test
    fun `stripIndent removes repeated indent but not inner spaces`() {
        val out = TxtSolidifyEngine.stripIndent("　　　　甲　乙\n　丙", "　　")
        assertEquals("甲　乙\n丙", out)
    }

    @Test
    fun `stripIndent normalizes CRLF to LF`() {
        val out = TxtSolidifyEngine.stripIndent("　　甲\r\n　　乙", "　　")
        assertEquals("甲\n乙", out)
    }

    @Test
    fun `stripIndent is no-op when indent is empty`() {
        val out = TxtSolidifyEngine.stripIndent("　　甲", "")
        assertEquals("　　甲", out)
    }

    @Test
    fun `build writes volume title without a body line`() {
        val result = TxtSolidifyEngine.build(
            listOf(
                ch("第一卷 风云", isVolume = true),
                ch("第一章", "正文"),
            ),
        )
        assertEquals("第一卷 风云\n\n第一章\n正文\n\n", result.text)
    }

    @Test
    fun `build keeps text from edited chapter verbatim apart from indent`() {
        // 手工编辑过的章节缓存已是净化终态，绝不能在固化时二次应用规则
        val edited = "我佛心魔印·：渡己为佛"
        val result = TxtSolidifyEngine.build(
            listOf(ch("第一章", "　　$edited", edited = true)),
        )
        assertTrue(result.text.contains(edited))
        assertEquals("第一章\n$edited\n\n", result.text)
    }

    @Test
    fun `build counts edited chapters separately`() {
        val result = TxtSolidifyEngine.build(
            listOf(
                ch("第一章", "甲", edited = true),
                ch("第二章", "乙"),
                ch("第三章", "丙", edited = true),
            ),
        )
        assertEquals(2, result.editedCount)
    }

    @Test
    fun `build with empty body writes only title and blank line`() {
        val result = TxtSolidifyEngine.build(listOf(ch("第一章", "")))
        assertEquals("第一章\n\n", result.text)
    }

    @Test
    fun `build skips volume body even when text is present`() {
        val result = TxtSolidifyEngine.build(
            listOf(ch("第一卷", "不该被写入", isVolume = true)),
        )
        assertFalse(result.text.contains("不该被写入"))
    }

    // ---------- 标题预检 ----------

    @Test
    fun `checkTitles passes when every title exists in new content`() {
        val doc = "第一章\n甲\n\n第二章\n乙\n\n"
        val check = TxtSolidifyEngine.checkTitles(doc, listOf("第一章", "第二章"))
        assertTrue(check.ok)
        assertTrue(check.missing.isEmpty())
    }

    @Test
    fun `checkTitles reports missing titles`() {
        val check = TxtSolidifyEngine.checkTitles(
            "第一章\n甲\n\n",
            listOf("第一章", "第二章", "第三章"),
        )
        assertFalse(check.ok)
        assertEquals(listOf("第二章", "第三章"), check.missing)
    }

    @Test
    fun `checkTitles treats titles as plain text not regex`() {
        // 标题里带正则元字符是常态，不能拿 Pattern 去匹配，否则会误判或抛异常
        val title = "第[一]章 (修订版)"
        val check = TxtSolidifyEngine.checkTitles("$title\n正文\n", listOf(title))
        assertTrue(check.ok)
    }

    @Test
    fun `checkTitles ignores blank titles`() {
        val check = TxtSolidifyEngine.checkTitles("第一章\n", listOf("", "  ", "第一章"))
        assertTrue(check.ok)
    }

    // ---------- 书签按标题重定位 ----------

    @Test
    fun `relocateBookmarks moves index to new chapter with same name`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(
                TxtSolidifyEngine.Bookmark(
                    time = 42L,
                    chapterIndex = 1,
                    chapterPos = 77,
                    chapterName = "第二章",
                ),
            ),
            oldTitles = listOf("第一章", "第二章", "第三章"),
            newTitles = listOf("第一章", "第二章", "第三章", "第四章"),
        )
        assertEquals(77, result.bookmarks[0].chapterPos)
        assertEquals(42L, result.bookmarks[0].time)
        assertEquals(1, result.matchedCount)
        assertTrue(result.unmatched.isEmpty())
    }

    @Test
    fun `relocateBookmarks follows title when chapter count changes`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(
                TxtSolidifyEngine.Bookmark(chapterIndex = 3, chapterName = "第三章"),
            ),
            oldTitles = listOf("第一章", "第二章", "第三章", "第四章"),
            newTitles = listOf("第一章", "第二章", "第三章"),
        )
        assertEquals(2, result.bookmarks[0].chapterIndex)
    }

    @Test
    fun `relocateBookmarks falls back to old title when chapterName is blank`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(TxtSolidifyEngine.Bookmark(chapterIndex = 1)),
            oldTitles = listOf("第一章", "第二章"),
            newTitles = listOf("序章", "第一章", "第二章"),
        )
        assertEquals(2, result.bookmarks[0].chapterIndex)
        assertEquals(1, result.matchedCount)
    }

    @Test
    fun `relocateBookmarks picks duplicate title nearest to old index`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(
                TxtSolidifyEngine.Bookmark(chapterIndex = 8, chapterName = "重复章"),
            ),
            oldTitles = listOf("重复章", "重复章", "重复章"),
            newTitles = listOf("重复章", "甲", "乙", "丙", "丁", "戊", "己", "庚", "重复章"),
        )
        assertEquals(8, result.bookmarks[0].chapterIndex)
    }

    @Test
    fun `relocateBookmarks normalizes full width space in title`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(
                TxtSolidifyEngine.Bookmark(chapterIndex = 0, chapterName = "第一章　开始"),
            ),
            oldTitles = listOf("第一章　开始"),
            newTitles = listOf("序章", "第一章 开始"),
        )
        assertEquals(1, result.bookmarks[0].chapterIndex)
    }

    @Test
    fun `relocateBookmarks reports unmatched without changing index`() {
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(
                TxtSolidifyEngine.Bookmark(chapterIndex = 0, chapterName = "已删除的章"),
            ),
            oldTitles = listOf("已删除的章"),
            newTitles = listOf("第一章"),
        )
        assertEquals(0, result.bookmarks[0].chapterIndex)
        assertEquals(0, result.matchedCount)
        assertEquals(listOf("已删除的章"), result.unmatched)
    }

    @Test
    fun `relocateBookmarks leaves bookmark untouched when index unchanged`() {
        val bm = TxtSolidifyEngine.Bookmark(
            time = 7L, chapterIndex = 0, chapterPos = 3, chapterName = "第一章",
        )
        val result = TxtSolidifyEngine.relocateBookmarks(
            bookmarks = listOf(bm),
            oldTitles = listOf("第一章"),
            newTitles = listOf("第一章"),
        )
        assertEquals(bm, result.bookmarks[0])
    }

    // ---------- 阅读位置恢复 ----------

    @Test
    fun `restoreChapterIndex finds chapter by normalized display title`() {
        val index = TxtSolidifyEngine.restoreChapterIndex(
            title = "第三章　结局",
            newTitles = listOf("第一章", "第二章", "第三章 结局"),
        )
        assertEquals(2, index)
    }

    @Test
    fun `restoreChapterIndex falls back to old chapter title`() {
        // durChapterTitle 可能被替换规则改过，直接匹配不到时退回旧 index 对应的原始标题
        val index = TxtSolidifyEngine.restoreChapterIndex(
            title = "【三】结局",
            newTitles = listOf("第一章", "第二章", "第三章 结局"),
            oldTitles = listOf("第一章", "第二章", "第三章 结局"),
            oldIndex = 2,
        )
        assertEquals(2, index)
    }

    @Test
    fun `restoreChapterIndex returns null when nothing matches`() {
        assertNull(
            TxtSolidifyEngine.restoreChapterIndex(
                title = "不存在",
                newTitles = listOf("第一章", "第二章"),
                oldTitles = listOf("第一章", "第二章"),
                oldIndex = 1,
            ),
        )
    }

    // ---------- 回滚判定 ----------

    @Test
    fun `needsRollback rejects chapter count mismatch`() {
        assertTrue(TxtSolidifyEngine.needsRollback(10, 9, emptyList()))
    }

    @Test
    fun `needsRollback rejects missing titles`() {
        assertTrue(TxtSolidifyEngine.needsRollback(3, 3, listOf("第二章")))
    }

    @Test
    fun `needsRollback accepts consistent result`() {
        assertFalse(TxtSolidifyEngine.needsRollback(3, 3, emptyList()))
    }
}
