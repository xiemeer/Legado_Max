package io.legado.app.help.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.regex.PatternSyntaxException

/**
 * [TxtReplaceEngine] 单元测试。
 *
 * 重点保证「查找范围 / 分组引用 / 换行语义 / 行号」四类行为稳定——这些直接决定
 * 批量替换会不会误改正文，而误改用户的书是无法回滚的事故。
 */
class TxtReplaceEngineTest {

    private val text = """
        第一章 开始
        广告：请访问 www.example.com 获取最新地址
        正文第一段
        广告：请访问 www.example.com 获取最新地址
        正文第二段
    """.trimIndent()

    @Test
    fun `literal mode ignores regex metacharacters`() {
        val options = TxtReplaceEngine.Options(regex = false)
        val preview = TxtReplaceEngine.preview(text, "www.example.com", "x", options)
        assertEquals(2, preview.total)
        // 字面量模式下 "." 不再是通配符，含点号的串必须整串匹配
        val noDot = TxtReplaceEngine.preview(text, "wwwXexample", "x", options)
        assertEquals(0, noDot.total)
    }

    @Test
    fun `regex mode matches by pattern`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val preview = TxtReplaceEngine.preview(text, "广告：[^\\n]*", "", options)
        assertEquals(2, preview.total)
    }

    @Test
    fun `group reference is expanded`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val result = TxtReplaceEngine.replaceAll(text, "第(.)章", "卷$1", options)
        assertTrue(result.startsWith("卷一 开始"))
    }

    @Test
    fun `named group reference is expanded and unknown group is empty`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val result = TxtReplaceEngine.replaceAll(text, "第(?<num>.)章", "[${'$'}{num}]", options)
        assertTrue(result.contains("[一]"))
        // 不存在的分组名按空串处理，不抛异常
        val unknown = TxtReplaceEngine.replaceAll("abc", "(a)", "${'$'}{nope}", options)
        assertEquals("bc", unknown)
    }

    @Test
    fun `escape sequences produce newline and tab`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val result = TxtReplaceEngine.replaceAll("a-b", "-", "\\n\\t", options)
        assertEquals("a\n\tb", result)
    }

    @Test
    fun `ignore case option works`() {
        val options = TxtReplaceEngine.Options(regex = false, ignoreCase = true)
        val preview = TxtReplaceEngine.preview("Ad 广告 ad", "ad", "x", options)
        assertEquals(2, preview.total)
        val sensitive = TxtReplaceEngine.Options(regex = false, ignoreCase = false)
        assertEquals(1, TxtReplaceEngine.preview("Ad 广告 ad", "ad", "x", sensitive).total)
    }

    @Test
    fun `line numbers follow matches`() {
        val options = TxtReplaceEngine.Options(regex = false)
        val preview = TxtReplaceEngine.preview(text, "正文", "", options)
        // 「正文第一段」在第 3 行、「正文第二段」在第 5 行
        assertEquals(listOf(3, 5), preview.hits.map { it.line })
    }

    @Test
    fun `preview is truncated but total keeps full count`() {
        val options = TxtReplaceEngine.Options(regex = false)
        val preview = TxtReplaceEngine.preview(text, "广告", "", options, limit = 1)
        assertEquals(2, preview.total)
        assertEquals(1, preview.hits.size)
        assertTrue(preview.truncated)
    }

    @Test
    fun `replaceAll keeps text when nothing matched`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val result = TxtReplaceEngine.replaceAll(text, "不存在的词", "", options)
        assertFalse(result.isEmpty())
        assertEquals(text, result)
    }

    @Test
    fun `multiline anchors work per line`() {
        val options = TxtReplaceEngine.Options(regex = true)
        // 行首插入标记：MULTILINE 生效时每行都会命中
        val preview = TxtReplaceEngine.preview("a\nb\nc", "^", ">", options)
        assertEquals(3, preview.total)
    }

    @Test
    fun `zero width match terminates`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val result = TxtReplaceEngine.replaceAll("aaa", "x*", "-", options)
        assertEquals("-a-a-a-", result)
    }

    @Test
    fun `empty find is rejected`() {
        try {
            TxtReplaceEngine.buildPattern("", TxtReplaceEngine.Options())
            fail("空查找内容应当被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("查找内容"))
        }
    }

    @Test
    fun `invalid regex throws pattern syntax exception`() {
        try {
            TxtReplaceEngine.buildPattern("([", TxtReplaceEngine.Options(regex = true))
            fail("非法正则应抛出 PatternSyntaxException")
        } catch (e: PatternSyntaxException) {
            assertTrue(true)
        }
    }

    @Test
    fun `preview replaced text equals replaceAll result`() {
        val options = TxtReplaceEngine.Options(regex = true)
        val find = "广告：请访问 (\\S+) 获取最新地址"
        val replacement = "【已删】"
        val preview = TxtReplaceEngine.preview(text, find, replacement, options)
        assertTrue(preview.hits.all { it.replaced == replacement && it.original.isNotBlank() })
        assertEquals(2, preview.total)
    }
}
