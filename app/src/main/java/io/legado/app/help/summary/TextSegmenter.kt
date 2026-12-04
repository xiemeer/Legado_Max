package io.legado.app.help.summary

/**
 * 分句与文本清洗。
 *
 * 规则来自离线工具「小说章节速览」：
 * - 以 `。！？!?…` 结尾切句，保留紧跟的右引号；
 * - 换行也作为句子边界；
 * - 超过 220 字的句子按 `，、；` 再切，单段不超过 90 字；
 * - 被切断的引号补齐，避免摘要出现半截引号。
 */
object TextSegmenter {

    private const val SPLIT_MARK = "\u0001"
    private const val MAX_SENTENCE = 220
    private const val MIN_SENTENCE = 8
    private const val CLAUSE_BUDGET = 90
    private const val MIN_CLAUSE = 10

    private val endMarks = Regex("([。！？!?…]+[”’」』\"]?)")
    private val newLines = Regex("\\n+")
    private val spaces = Regex("[\\s\\u3000]+")
    private val clauseSeps = Regex("[，,；;]")

    private const val OPEN_QUOTES = "“‘「『"
    private const val CLOSE_QUOTES = "”’」』"

    /** 去掉 BOM、统一换行、把不换行空格换掉 */
    fun normalize(raw: String): String {
        var text = raw
        if (text.isNotEmpty() && text[0] == '\uFEFF') text = text.substring(1)
        text = text.replace("\r\n", "\n").replace('\r', '\n')
        text = text.replace('\u00a0', ' ')
        return text
    }

    /** 悬空的说话归属句，如「宋书航努力保持着镇定，问道。」 */
    private val attributionTail =
        Regex("^.{0,30}(?:道|说道|问道|答道|笑道|喊道|叫道|叹道|哼道|吼道|说|问)[。]$")

    fun splitSentences(body: String): List<String> {
        val marked = body
            .replace(endMarks, "${'$'}1$SPLIT_MARK")
            .replace(newLines, SPLIT_MARK)
        val out = ArrayList<String>()
        for (part in marked.split(SPLIT_MARK)) {
            var sentence = part.replace(spaces, " ").trim()
            if (sentence.isEmpty()) continue
            // 只有开引号没有闭引号的，先把开引号去掉，避免整句残留半个引号
            if (sentence.first() in OPEN_QUOTES && sentence.none { it in CLOSE_QUOTES }) {
                sentence = sentence.substring(1)
            }
            if (sentence.length > MAX_SENTENCE) {
                pushLongSentence(sentence, out)
                continue
            }
            if (sentence.length < MIN_SENTENCE) continue
            out.add(sentence)
        }
        return mergeAttribution(out)
    }

    /**
     * 把悬空的说话归属句并回上一句。
     *
     * 「“……可好？”宋书航转过头来，对白尊者道。」会被问号切成两段，
     * 后一段只剩「宋书航转过头来，对白尊者道。」，单独成条读起来没头没尾。
     * 句号切出来的归属句占实测要点的 3% 左右，并回去才通顺。
     */
    private fun mergeAttribution(list: List<String>): List<String> {
        val out = ArrayList<String>(list.size)
        for (sentence in list) {
            val prev = out.lastOrNull()
            if (prev != null &&
                prev.last() in CLOSE_QUOTES &&
                attributionTail.matches(sentence)
            ) {
                out[out.size - 1] = prev + sentence
            } else {
                out.add(sentence)
            }
        }
        return out
    }

    /** 长句按逗号/分号切成不超过 90 字的小段，保证选句粒度可用 */
    private fun pushLongSentence(sentence: String, out: MutableList<String>) {
        val buffer = StringBuilder()
        for (piece in sentence.split(clauseSeps)) {
            val part = piece.trim()
            if (part.isEmpty()) continue
            if (buffer.isNotEmpty() && buffer.length + part.length > CLAUSE_BUDGET) {
                if (buffer.length >= MIN_CLAUSE) out.add(buffer.toString() + "，")
                buffer.clear()
                buffer.append(part)
            } else {
                if (buffer.isNotEmpty()) buffer.append('，')
                buffer.append(part)
            }
        }
        if (buffer.length >= MIN_CLAUSE) out.add(buffer.toString())
    }

    /** 补齐不配对的引号；结尾误写成开引号的先改回闭引号 */
    fun balanceQuotes(input: String): String {
        var text = input
        if (text.isNotEmpty()) {
            text = when (text.last()) {
                '“' -> text.dropLast(1) + "”"
                '「' -> text.dropLast(1) + "」"
                '『' -> text.dropLast(1) + "』"
                else -> text
            }
        }
        val useCjkQuote = text.indexOf('「') >= 0
        repeat(8) {
            val open = text.count { it == '“' || it == '「' || it == '『' }
            val close = text.count { it == '”' || it == '」' || it == '』' }
            if (open == close) return text
            text = if (close > open) {
                (if (useCjkQuote) "「" else "“") + text
            } else {
                text + (if (useCjkQuote) "」" else "”")
            }
        }
        return text
    }

    /** 截断到指定长度，尽量停在逗号处，并补省略号 */
    fun clip(text: String, max: Int): String {
        if (text.length <= max) return text
        var cut = text.substring(0, max)
        val p = maxOf(cut.lastIndexOf('，'), cut.lastIndexOf('、'))
        if (p > max * 0.55) cut = cut.substring(0, p)
        return balanceQuotes(cut + "…")
    }

    fun bigrams(text: String): Set<String> {
        if (text.length < 2) return emptySet()
        val set = HashSet<String>(text.length)
        for (i in 0 until text.length - 1) set.add(text.substring(i, i + 2))
        return set
    }

    /** 两个字符串的二元组 Jaccard 相似度 */
    fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var inter = 0
        for (item in a) if (b.contains(item)) inter++
        return inter.toDouble() / (a.size + b.size - inter).toDouble()
    }

    /** a 的后缀与 b 的前缀重叠长度（最多 4） */
    fun adjacentOverlap(a: String, b: String): Int {
        val max = minOf(a.length, b.length, 4)
        for (k in max downTo 2) {
            if (a.substring(a.length - k) == b.substring(0, k)) return k
        }
        return 0
    }

    /** 最长公共子串长度，用来识别「史莱克学 / 史莱克学院」这类截断词 */
    fun longestCommonSubstring(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var best = 0
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (x in 1..a.length) {
            for (y in 1..b.length) {
                cur[y] = if (a[x - 1] == b[y - 1]) prev[y - 1] + 1 else 0
                if (cur[y] > best) best = cur[y]
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return best
    }
}
