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

    enum class DiagnosticKind {
        /** 查找串首尾混进了排版空白或零宽字符（阅读页会给段落加缩进） */
        INVISIBLE_EDGE,

        /** 肉眼看一样但码点不同，如 · U+00B7 / ・ U+30FB、： U+FF1A / : U+003A */
        CHAR_FORM,

        /** 找不到完整串，但能找到开头，把附近原文列出来供用户比对 */
        NEARBY,

        /** 确实没有，没有任何近似线索 */
        NONE,
    }

    data class Diagnostic(
        val kind: DiagnosticKind,
        val suggestion: String? = null,
        val detail: String = "",
    )

    private const val SNIPPET_MAX = 60

    /** 净化替换是最常见的「看着有、搜不到」原因，零命中时始终提醒一次 */
    private const val RULE_TIP_HINT = "若阅读页开启了净化/替换规则，复制来的文字可能与原文不同"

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
     * 零命中时诊断「为什么肉眼看着一样却搜不到」。
     *
     * 阅读页显示的正文并不是 txt 原文：它会加段首缩进、逐行 trim、跑用户净化规则、
     * 简繁转换，还会把 U+00A0 换成普通空格。用户从阅读页长按复制再去整文件替换，
     * 查找串里就可能带着排版空白或已被改写的字符。这里依次试探三种最常见的原因，
     * 只在预览为 0 时调用，不参与真正的匹配与替换。
     */
    fun diagnose(text: String, find: String, options: Options): Diagnostic {
        if (find.isEmpty()) return Diagnostic(DiagnosticKind.NONE)

        // ① 首尾排版空白 / 零宽字符：最常见，复制段落时把「　　」缩进一起带过来了
        val trimmed = find.trim { isInvisible(it) }
        if (trimmed.isNotEmpty() && trimmed != find && matches(trimmed, options, text)) {
            return Diagnostic(
                DiagnosticKind.INVISIBLE_EDGE,
                trimmed,
                "查找内容首尾带有排版空白或不可见字符，文件里实际是「$trimmed」",
            )
        }
        val probe = if (trimmed.isEmpty()) find else trimmed

        // ② 字形相近但码点不同：· / ・ / • 、： / : 在手机上几乎看不出差别
        val loose = loosePattern(probe)
        val matcher = runCatching { loose.matcher(text) }.getOrNull()
        if (matcher != null && matcher.find()) {
            val actual = matcher.group()
            if (actual != find && actual != probe) {
                return Diagnostic(
                    DiagnosticKind.CHAR_FORM,
                    actual,
                    "文件里是「$actual」(${codePoints(actual)})，输入的是「$find」(${codePoints(find)})，字形相近但码点不同",
                )
            }
        }

        // ③ 连近似串都没有：把含开头字符的原文片段亮出来，让用户直接比对并复制
        val head = probe.take(2)
        val index = if (head.isEmpty()) -1 else text.indexOf(head)
        if (index >= 0) {
            val from = maxOf(0, index - 10)
            val to = minOf(text.length, index + head.length + 24)
            return Diagnostic(
                DiagnosticKind.NEARBY,
                null,
                "文件中相近的内容：「${snippet(text.substring(from, to))}」；输入码点：${codePoints(find)}。$RULE_TIP_HINT",
            )
        }
        return Diagnostic(DiagnosticKind.NONE, null, RULE_TIP_HINT)
    }

    private fun matches(find: String, options: Options, text: String): Boolean =
        runCatching { buildPattern(find, options).matcher(text).find() }.getOrDefault(false)

    /** 把常见易混字符合成字符类，仅用于诊断提示，绝不用于替换 */
    private fun loosePattern(find: String): Pattern {
        val sb = StringBuilder()
        find.forEach { c ->
            val equivalents = linkedSetOf<Char>()
            equivalents.add(c)
            FORM_EQUIVALENTS[c]?.let { equivalents.addAll(it) }
            listOf(java.text.Normalizer.Form.NFKC, java.text.Normalizer.Form.NFKD).forEach { form ->
                val normalized = java.text.Normalizer.normalize(c.toString(), form)
                if (normalized.length == 1) equivalents.add(normalized[0])
            }
            sb.append('[')
            // 一律写成 \uXXXX，避免等价字符里的 ] - \ 破坏字符类
            equivalents.forEach { sb.append("\\u").append("%04X".format(it.code)) }
            sb.append(']')
        }
        return Pattern.compile(sb.toString())
    }

    private fun isInvisible(c: Char): Boolean =
        c.isWhitespace() || c == '\u00A0' || c == '\uFEFF' ||
            c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\u2060'

    private fun codePoints(s: String) = s.map { "U+%04X".format(it.code) }.joinToString(" ")

    private val FORM_EQUIVALENTS: Map<Char, List<Char>> = mapOf(
        '·' to listOf('・', '•', '∙', '･', '．'),
        '・' to listOf('·', '•', '∙', '･'),
        '•' to listOf('·', '・', '∙'),
        '∙' to listOf('·', '・', '•'),
        '：' to listOf(':', '﹕', 'ː'),
        ':' to listOf('：', '﹕'),
        '；' to listOf(';', '﹔'),
        ';' to listOf('；', '﹔'),
        '，' to listOf(',', '﹐'),
        ',' to listOf('，', '﹐'),
        '。' to listOf('.', '．'),
        '．' to listOf('。', '.'),
        '　' to listOf(' '),
        ' ' to listOf('　'),
        '（' to listOf('(', '︵'),
        '）' to listOf(')', '︶'),
    )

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

    /** 命名分组取值是 Java 7 的 API，Android 上要到 API 26 才有；低版本优雅降级为空串 */
    private val supportsNamedGroup: Boolean by lazy {
        try {
            Matcher::class.java.getMethod("group", String::class.java)
            true
        } catch (e: NoSuchMethodException) {
            false
        }
    }

    @Suppress("NewApi")
    private fun group(matcher: Matcher, name: String): String {
        if (!supportsNamedGroup) return ""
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
