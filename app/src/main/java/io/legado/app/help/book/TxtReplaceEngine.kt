package io.legado.app.help.book

import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * 本地 TXT 批量查找 / 替换引擎。
 *
 * 只做纯文本计算，不碰文件与 Android API，便于单元测试。预览与真正落盘共用同一套
 * 匹配（[buildPattern]）与替换展开（[expand]）逻辑，保证「预览看到什么，保存后就是什么」。
 *
 * 替换串语法（与常见编辑器一致）：
 * - `$1` / `${name}`：引用分组
 * - `\n` `\t` `\\` `\$`：换行 / 制表符 / 反斜杠 / 美元符
 * - 其余 `\x` 原样保留，避免误吞用户输入
 */
object TxtReplaceEngine {

    data class Options(
        val regex: Boolean = true,
        val ignoreCase: Boolean = false,
        val dotAll: Boolean = false,
    )

    /** 一条命中：行号从 1 开始，原文与替换结果都做过单行化与截断，仅用于展示 */
    data class Hit(
        val line: Int,
        val original: String,
        val replaced: String,
    )

    data class Preview(
        val total: Int,
        val hits: List<Hit>,
    ) {
        val truncated: Boolean get() = total > hits.size
    }

    private const val SNIPPET_MAX = 60

    /**
     * 编译查找表达式。
     *
     * 正则模式固定带 [Pattern.MULTILINE]，让 `^`/`$` 按行生效——批量替换几乎都是按行改的；
     * 字面量模式用 [Pattern.quote] 包住，用户输入的 `.` `*` 不再当元字符。
     */
    fun buildPattern(find: String, options: Options): Pattern {
        require(find.isNotEmpty()) { "查找内容不能为空" }
        var flags = 0
        if (options.ignoreCase) {
            flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        }
        if (!options.regex) {
            return Pattern.compile(Pattern.quote(find), flags)
        }
        flags = flags or Pattern.MULTILINE
        if (options.dotAll) {
            flags = flags or Pattern.DOTALL
        }
        return Pattern.compile(find, flags)
    }

    /**
     * 统计命中并给出前 [limit] 条预览。
     *
     * 计数始终覆盖全文（不受 [limit] 影响），用户才能判断「保存会改多少处」。
     */
    fun preview(
        text: String,
        find: String,
        replacement: String,
        options: Options,
        limit: Int = 50,
    ): Preview {
        val matcher = buildPattern(find, options).matcher(text)
        val hits = ArrayList<Hit>(minOf(limit, 32))
        var total = 0
        var scannedTo = 0
        var line = 1
        while (matcher.find()) {
            total++
            if (hits.size >= limit) continue
            line += countNewlines(text, scannedTo, matcher.start())
            scannedTo = matcher.start()
            hits.add(
                Hit(
                    line = line,
                    original = snippet(matcher.group() ?: ""),
                    replaced = snippet(expand(matcher, replacement))
                )
            )
        }
        return Preview(total, hits)
    }

    /** 全文替换；无命中时返回原串（不产生新对象拷贝） */
    fun replaceAll(
        text: String,
        find: String,
        replacement: String,
        options: Options,
    ): String {
        val matcher = buildPattern(find, options).matcher(text)
        if (!matcher.find()) return text
        val sb = StringBuilder(text.length + 64)
        var last = 0
        do {
            sb.append(text, last, matcher.start())
            sb.append(expand(matcher, replacement))
            last = matcher.end()
        } while (matcher.find())
        sb.append(text, last, text.length)
        return sb.toString()
    }

    /**
     * 按本文档约定的语法展开替换串。
     * 公开仅为便于单测，业务代码请用 [replaceAll] / [preview]。
     */
    fun expand(matcher: Matcher, replacement: String): String {
        if (replacement.isEmpty()) return ""
        val sb = StringBuilder(replacement.length)
        var i = 0
        while (i < replacement.length) {
            val c = replacement[i]
            when {
                c == '\\' && i + 1 < replacement.length -> {
                    when (val next = replacement[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        '\\' -> sb.append('\\')
                        '$' -> sb.append('$')
                        else -> sb.append('\\').append(next)
                    }
                    i += 2
                }

                c == '$' && i + 1 < replacement.length -> {
                    if (replacement[i + 1] == '{') {
                        val end = replacement.indexOf('}', i + 2)
                        if (end > i + 2) {
                            sb.append(group(matcher, replacement.substring(i + 2, end)))
                            i = end + 1
                        } else {
                            sb.append(c)
                            i++
                        }
                    } else {
                        var j = i + 1
                        while (j < replacement.length && replacement[j].isDigit()) j++
                        val index = if (j > i + 1) replacement.substring(i + 1, j).toIntOrNull() else null
                        if (index != null && index <= matcher.groupCount()) {
                            sb.append(matcher.group(index) ?: "")
                            i = j
                        } else {
                            sb.append(c)
                            i++
                        }
                    }
                }

                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun group(matcher: Matcher, name: String): String {
        return try {
            matcher.group(name) ?: ""
        } catch (e: IllegalArgumentException) {
            // 分组名不存在时按空串处理，与 $n 越界的行为保持一致
            ""
        }
    }

    private fun countNewlines(text: String, from: Int, to: Int): Int {
        var count = 0
        var i = from
        while (i < to) {
            if (text[i] == '\n') count++
            i++
        }
        return count
    }

    private fun snippet(raw: String): String {
        val oneLine = raw.replace("\r\n", "\n")
            .replace('\n', '⏎')
            .replace('\t', ' ')
            .trim()
        return if (oneLine.length <= SNIPPET_MAX) oneLine else oneLine.take(SNIPPET_MAX) + "…"
    }
}
