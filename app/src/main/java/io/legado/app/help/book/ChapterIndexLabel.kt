package io.legado.app.help.book

import io.legado.app.data.entities.BookChapter

/**
 * 目录章节序号：只在界面显示，纯展示用。
 *
 * 规则：
 * - 只有卷标题（[BookChapter.isVolume]）不占号，其余章节一律按顺序占号；
 *   番外篇、序章、后记等虽然标题特殊，但都是正文章节，不能跳过。
 * - 序号锚定全量目录顺序，以 [BookChapter.index] 为键；搜索结果用同一个
 *   index 查表，因此不会在搜索视图里从 1 重新排列。
 * - 目录反转后 index 会重排，调用方重建一次映射即可。
 *
 * 这个函数没有任何 Android/DB 依赖，返回值也不写回实体，导出链路读的是
 * [BookChapter.title] / [BookChapter.getDisplayTitle]，永远不会带上这里的序号。
 */
object ChapterIndexLabel {

    /** 全量目录 -> (章节 index -> 从 1 开始的显示序号)，卷不占号 */
    fun buildOrderMap(chapters: List<BookChapter>): Map<Int, Int> {
        val result = HashMap<Int, Int>(chapters.size)
        var order = 0
        for (chapter in chapters) {
            if (chapter.isVolume) continue
            order++
            result[chapter.index] = order
        }
        return result
    }

    /** 序号前缀，查不到（卷 / 搜索结果无对应全量项）时返回空串 */
    fun prefix(order: Int?): String = if (order == null) "" else "$order. "

    /** 纯标题 + 序号前缀，只用于 TextView 显示 */
    fun decorate(title: String, order: Int?): String = prefix(order) + title
}
