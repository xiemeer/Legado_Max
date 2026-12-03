package io.legado.app.help.book

import kotlin.math.abs

/**
 * 把「阅读页实际显示的正文」固化回原 TXT 时的纯逻辑。
 *
 * 这一层只处理字符串与索引，不依赖 Android / Room / 文件 IO，因此既能被
 * [io.legado.app.data.repository.TxtSolidifyRepository] 复用，也能在 JVM 单测里
 * 把写坏目录、书签错位这类不可撤销的后果钉死。
 *
 * ## 为什么章节文本由调用方给定
 * - 手工编辑过的章节：缓存（.nb）里已经是净化终态，**不能再跑一次规则**（规则不一定幂等）。
 * - 没编辑过的章节：调用方先读原文再跑 [ContentProcessor.getContent]。
 * 两条路径的差别属于 IO 与业务编排，本 engine 只接收「最终要写进文件的正文」。
 */
object TxtSolidifyEngine {

    data class Options(
        /** 阅读排版给每段加的前缀，写回原文时必须剥掉，否则排版污染会被永久写进文件 */
        val paragraphIndent: String = "　　",
    )

    data class Chapter(
        val title: String,
        /** 最终正文；null 或空串表示无正文。卷标题即使带了 text 也不会写入 */
        val text: String? = null,
        val isVolume: Boolean = false,
        /** 仅用于统计提示，不参与内容生成 */
        val edited: Boolean = false,
    )

    data class BuiltDocument(
        val text: String,
        val chapterCount: Int,
        val editedCount: Int,
    )

    data class TitleCheck(
        val missing: List<String>,
    ) {
        val ok: Boolean get() = missing.isEmpty()
    }

    /** 与 Room 实体解耦的书签投影：time / chapterPos 必须原样保留 */
    data class Bookmark(
        val time: Long = 0L,
        val chapterIndex: Int = 0,
        val chapterPos: Int = 0,
        val chapterName: String = "",
    )

    data class RelocatedBookmarks(
        val bookmarks: List<Bookmark>,
        /** 成功按标题找到新位置的书签数（index 没变也算） */
        val matchedCount: Int,
        /** 没找到新位置的章节名，展示给用户 */
        val unmatched: List<String>,
    )

    /**
     * 逐章拼出完整文档：`章节标题\n正文\n\n`，卷标题只保留标题行。
     *
     * 这个格式和 TXT 目录规则期待的结构一致——写回后重建目录必须还能扫出同样多的章节。
     */
    fun build(chapters: List<Chapter>, options: Options = Options()): BuiltDocument {
        val sb = StringBuilder()
        var editedCount = 0
        chapters.forEach { chapter ->
            sb.append(chapter.title).append('\n')
            if (chapter.edited) editedCount++
            if (!chapter.isVolume && !chapter.text.isNullOrEmpty()) {
                sb.append(stripIndent(chapter.text, options.paragraphIndent)).append('\n')
            }
            sb.append('\n')
        }
        return BuiltDocument(sb.toString(), chapters.size, editedCount)
    }

    /** 剥掉每段行首的排版缩进；段内空格（含全角空格）保持不动 */
    fun stripIndent(text: String, indent: String): String {
        if (indent.isEmpty()) return text
        return text.lines().joinToString("\n") { line ->
            var s = line
            while (s.startsWith(indent)) s = s.substring(indent.length)
            // 阅读排版可能按宽度削减缩进，出现不足一个完整缩进的半截空格；
            // 这类行首空白同样是排版产物，不能写回原文，否则用户每次打开都多一层缩进
            s.trimStart { it == ' ' || it == '\u3000' || it == '\t' }
        }
    }

    /**
     * 写回前的轻量预检：确认每个章节标题都没在拼装过程中丢失。
     *
     * 标题按普通字符串查找，绝不能用正则——标题里出现 `[`、`(` 是常态。
     */
    fun checkTitles(document: String, titles: List<String>): TitleCheck {
        val missing = titles
            .filter { it.isNotBlank() && !document.contains(it) }
            .distinct()
        return TitleCheck(missing)
    }

    /**
     * 章节数变化后，按章节名把书签的 [Bookmark.chapterIndex] 重新定位。
     *
     * 优先用书签自己记的 `chapterName`，取不到时退回旧 index 对应的原始标题；
     * 同名章节多处出现时取离旧 index 最近的那个，避免重名章节的书签全挤到第一处。
     * 匹配不到的书签保持原样（不猜），并把章节名报给 UI。
     */
    fun relocateBookmarks(
        bookmarks: List<Bookmark>,
        oldTitles: List<String>,
        newTitles: List<String>,
    ): RelocatedBookmarks {
        val newKeys = newTitles.map(::normalize)
        val result = mutableListOf<Bookmark>()
        val unmatched = mutableListOf<String>()
        var matchedCount = 0
        bookmarks.forEach { bm ->
            val keys = listOf(bm.chapterName, oldTitles.getOrNull(bm.chapterIndex).orEmpty())
                .map(::normalize)
                .filter { it.isNotEmpty() }
            var target: Int? = null
            for (key in keys) {
                val candidates = newKeys.indices.filter { newKeys[it] == key }
                if (candidates.isNotEmpty()) {
                    target = candidates.minByOrNull { abs(it - bm.chapterIndex) }
                    break
                }
            }
            if (target == null) {
                result += bm
                if (bm.chapterName.isNotBlank()) unmatched += bm.chapterName
            } else {
                result += bm.copy(chapterIndex = target)
                matchedCount++
            }
        }
        return RelocatedBookmarks(result, matchedCount, unmatched)
    }

    /**
     * 重建目录后恢复阅读位置。
     *
     * `durChapterTitle` 可能已被替换规则改写，先在原始标题里按规范化文本找；
     * 找不到时用旧 index 对应的原始标题再找一次。仍找不到返回 null，调用方保持原进度不动。
     */
    fun restoreChapterIndex(
        title: String,
        newTitles: List<String>,
        oldTitles: List<String> = emptyList(),
        oldIndex: Int = -1,
    ): Int? {
        fun find(raw: String): Int? {
            if (raw.isBlank()) return null
            val key = normalize(raw)
            val candidates = newTitles.indices.filter { normalize(newTitles[it]) == key }
            return candidates.minByOrNull { abs(it - oldIndex) }
        }
        find(title)?.let { return it }
        // 兜底只在「传入的显示标题确实可能是这一章」时生效。否则用户随手输入的词
        // 也会按旧 index 跳过去，覆盖掉本应保留的阅读位置。
        if (oldIndex in oldTitles.indices && plausiblySameChapter(title, oldTitles[oldIndex])) {
            return find(oldTitles[oldIndex])
        }
        return null
    }

    /** 章节数不符，或预检发现标题丢失，都必须回滚，不能留一个目录残缺的书给用户 */
    fun needsRollback(expectedCount: Int, actualCount: Int, missingTitles: List<String>): Boolean =
        expectedCount != actualCount || missingTitles.isNotEmpty()

    /**
     * 判断被替换规则改写过的显示标题，是否还可能是旧 index 对应的那一章。
     * 只比较字母/数字/汉字，忽略标点与空白；要求传入标题的多数字符都出现在旧标题里。
     */
    private fun plausiblySameChapter(displayTitle: String, oldTitle: String): Boolean {
        val a = normalize(displayTitle).filter { it.isLetterOrDigit() }.toSet()
        val b = normalize(oldTitle).filter { it.isLetterOrDigit() }.toSet()
        if (a.isEmpty() || b.isEmpty()) return false
        val overlap = a.count { it in b }
        return overlap >= minOf(2, a.size) && overlap.toDouble() / a.size >= 0.5
    }

    /** 标题匹配忽略首尾与段内空白（含全角空格），但不做模糊包含，避免误定位 */
    private fun normalize(title: String): String =
        title.trim().replace(Regex("[\\s\\u3000]+"), "")
}
