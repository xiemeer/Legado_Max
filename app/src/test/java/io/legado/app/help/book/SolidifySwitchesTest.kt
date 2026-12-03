package io.legado.app.help.book

import org.junit.Assert.assertEquals
import org.junit.Test

class SolidifySwitchesTest {

    @Test
    fun `useReplace 入口快照优先于阅读页与数据库`() {
        assertEquals(true, SolidifySwitches.useReplace(true, false, false))
        assertEquals(false, SolidifySwitches.useReplace(false, true, true))
    }

    @Test
    fun `useReplace 无入口快照时取阅读页当前状态`() {
        assertEquals(false, SolidifySwitches.useReplace(null, false, true))
        assertEquals(true, SolidifySwitches.useReplace(null, true, false))
    }

    @Test
    fun `useReplace 阅读页也不在时回退数据库状态`() {
        assertEquals(true, SolidifySwitches.useReplace(null, null, true))
        assertEquals(false, SolidifySwitches.useReplace(null, null, false))
    }

    @Test
    fun `useReplace 三处都缺席时默认开启`() {
        assertEquals(true, SolidifySwitches.useReplace(null, null, null))
    }

    @Test
    fun `reSegment chip 的 false 不会被当成未设置`() {
        assertEquals(false, SolidifySwitches.reSegment(false, true, true))
        assertEquals(true, SolidifySwitches.reSegment(true, false, false))
    }

    @Test
    fun `reSegment 无 chip 值时跟随阅读页再回退数据库`() {
        assertEquals(true, SolidifySwitches.reSegment(null, true, false))
        assertEquals(false, SolidifySwitches.reSegment(null, null, false))
    }

    @Test
    fun `关闭净化时预览规则数归零`() {
        assertEquals(0, SolidifySwitches.activeRuleCount(false, 7))
    }

    @Test
    fun `开启净化时预览规则数保留真实值`() {
        assertEquals(7, SolidifySwitches.activeRuleCount(true, 7))
        assertEquals(0, SolidifySwitches.activeRuleCount(true, 0))
    }
}
