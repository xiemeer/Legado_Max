package io.legado.app.help.book

import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SolidifyContentBookTest {

    private fun book(
        useReplace: Boolean?,
        reSegment: Boolean,
        reverseToc: Boolean = false,
    ) = Book(
        bookUrl = "/sdcard/test.txt",
        name = "测试书",
        readConfig = Book.ReadConfig(
            reverseToc = reverseToc,
            reSegment = reSegment,
            useReplaceRule = useReplace,
        ),
    )

    @Test
    fun `开关一致时不产生副本`() {
        val original = book(useReplace = false, reSegment = false)
        assertSame(original, original.withSolidifyContentOptions(false, false))
    }

    @Test
    fun `开启净化与分段后内容书按新开关取值`() {
        val original = book(useReplace = false, reSegment = false)
        val effective = original.withSolidifyContentOptions(true, true)
        assertTrue(effective.getUseReplaceRule())
        assertTrue(effective.getReSegment())
    }

    @Test
    fun `关闭净化与分段后内容书按新开关取值`() {
        val original = book(useReplace = true, reSegment = true)
        val effective = original.withSolidifyContentOptions(false, false)
        assertFalse(effective.getUseReplaceRule())
        assertFalse(effective.getReSegment())
    }

    @Test
    fun `原书配置不被修改`() {
        val original = book(useReplace = false, reSegment = false)
        original.withSolidifyContentOptions(true, true)
        assertFalse(original.getUseReplaceRule())
        assertFalse(original.getReSegment())
    }

    @Test
    fun `副本保留书籍身份与其它阅读配置`() {
        val original = book(useReplace = false, reSegment = false, reverseToc = true)
        val effective = original.withSolidifyContentOptions(true, true)
        assertEquals(original.bookUrl, effective.bookUrl)
        assertEquals(original.name, effective.name)
        assertTrue(effective.getReverseToc())
    }
}
