package io.legado.app.help.summary

/**
 * 关键词抽取：2–5 字 n-gram 词频 × 长度权重，配停用词/泛称过滤与包含关系去重。
 *
 * 不引入分词库，纯字符级统计，保证 APK 体积与离线可用性。
 */
object KeywordExtractor {

    private const val MIN_GRAM = 2
    private const val MAX_GRAM = 5

    /** 常做词首的虚词/动词，出现在开头基本不是关键词 */
    private const val BAD_START =
        "的了着地得是在和与也都就又很更不没我你他她它们个这那么呢吧啊呀哦嗯把被给对向从到说看想知晓便却才只还再太最些之" +
            "刻即顿后前中内外旁边间底顶侧端处上下里起有又才便却竟仍刚一然忽猛立马连急赶终依犹似仿好越难远张条块枚份位只根支把"

    /** 常做词尾的量词/方位词/时间词 */
    private const val BAD_END = "刻即顿边上里中外内前后旁边间处底顶侧端上下天年月日次步个两之"

    private val cjkRun = Regex("[\\u4e00-\\u9fa5]{2,}")
    private val numericOnly = Regex("^[零一二三四五六七八九十百千万亿两0-9]+$")
    private val nonCjk = Regex("[^\\u4e00-\\u9fa5]")

    data class Keyword(val word: String, val count: Int)

    /** 统计 2–5 字的字频，键是可能的关键词 */
    fun countGrams(text: String): HashMap<String, Int> {
        val map = HashMap<String, Int>(text.length)
        for (match in cjkRun.findAll(text)) {
            val run = match.value
            val runLength = run.length
            for (i in 0 until runLength - 1) {
                val maxLength = minOf(MAX_GRAM, runLength - i)
                for (len in MIN_GRAM..maxLength) {
                    val gram = run.substring(i, i + len)
                    map[gram] = (map[gram] ?: 0) + 1
                }
            }
        }
        return map
    }

    /** 只看分数最高的这些候选再做互斥判断，避免全量两两比对 */
    private const val HEAD_SIZE = 64

    /** 长词词频达到短词的这个比例，就认为短词只是长词的碎片 */
    private const val FRAGMENT_RATIO = 0.6f

    /**
     * 从字频表里挑关键词。
     * @param charCount 本章去空白字数，决定最低词频阈值
     * @param limit 最多返回几个
     */
    fun pick(grams: Map<String, Int>, charCount: Int, limit: Int): List<Keyword> {
        val need = maxOf(2, Math.round(charCount / 1500f))
        val candidates = ArrayList<Keyword>(grams.size / 8)
        // 词表之外的另一份候选：只过结构过滤，用来判「碎片」。
        // 「恭喜宿主」被泛词表挡掉后，它的截断「喜宿主」就没人比对了，只能靠这份兜住。
        val structural = ArrayList<Keyword>(grams.size / 8)
        for ((word, count) in grams) {
            if (word.length !in MIN_GRAM..MAX_GRAM) continue
            if (count < need) continue
            if (word.any { SummaryLexicon.funcs.contains(it) }) continue
            if (BAD_START.indexOf(word.first()) >= 0) continue
            if (BAD_END.indexOf(word.last()) >= 0) continue
            if (numericOnly.matches(word)) continue
            if (nonCjk.containsMatchIn(word)) continue
            // 「突突」「轰轰轰」这类拟声叠词没有信息量
            if (word.length <= 3 && word.all { it == word.first() }) continue
            val keyword = Keyword(word, count)
            structural.add(keyword)
            if (SummaryLexicon.stopWords.contains(word)) continue
            if (SummaryLexicon.badNames.contains(word)) continue
            if (SummaryLexicon.phraseNoise.contains(word)) continue
            // 泛称与角色词（弟子/修士/强者/师父…）在人物栏已被挡住，关键词这边同样不该出现
            if (SummaryLexicon.roleWords.contains(word)) continue
            if (SummaryLexicon.peopleRoles.contains(word)) continue
            if (SummaryLexicon.genericWords.contains(word)) continue
            if (SummaryLexicon.abbNoise.contains(word)) continue
            // 「四品祭酒道」这类等级碎片：数字 + 品/阶/级 开头的都不是实体
            if (SummaryLexicon.rankPrefix.containsMatchIn(word)) continue
            candidates.add(keyword)
        }
        candidates.sortByDescending { score(it) }
        structural.sortByDescending { score(it) }

        val head = if (candidates.size > HEAD_SIZE) {
            ArrayList(candidates.subList(0, HEAD_SIZE))
        } else {
            candidates
        }
        val structuralHead = if (structural.size > HEAD_SIZE) {
            ArrayList(structural.subList(0, HEAD_SIZE))
        } else {
            structural
        }
        val fragments = findFragments(structuralHead)

        val picked = ArrayList<Keyword>(limit * 4)
        for (candidate in head) {
            // 「手扶拖」「书航」只是长词的截断，选长词就够了
            if (candidate.word in fragments) continue
            var drop = false
            val replaced = ArrayList<Int>()
            for (index in picked.indices) {
                val exist = picked[index]
                // 词频接近时留更长的词，避免「海神三叉」这类截断词
                if (candidate.word.length > exist.word.length &&
                    candidate.word.contains(exist.word) &&
                    candidate.count >= exist.count * 0.7
                ) {
                    replaced.add(index)
                    continue
                }
                if (exist.word.length > candidate.word.length &&
                    exist.word.contains(candidate.word) &&
                    exist.count >= candidate.count * 0.7
                ) {
                    drop = true
                    break
                }
                val hit = exist.word.contains(candidate.word) ||
                    candidate.word.contains(exist.word) ||
                    TextSegmenter.adjacentOverlap(exist.word, candidate.word) >= 2 ||
                    TextSegmenter.adjacentOverlap(candidate.word, exist.word) >= 2 ||
                    (Math.abs(exist.word.length - candidate.word.length) <= 1 &&
                        TextSegmenter.longestCommonSubstring(exist.word, candidate.word) >=
                        minOf(exist.word.length, candidate.word.length) - 1)
                if (hit && candidate.count <= exist.count * 1.5) {
                    drop = true
                    break
                }
            }
            if (drop) continue
            for (i in replaced.indices.reversed()) picked.removeAt(replaced[i])
            picked.add(candidate)
            if (picked.size >= limit * 4) break
        }
        picked.sortByDescending { score(it) }
        return if (picked.size > limit) ArrayList(picked.subList(0, limit)) else picked
    }

    /**
     * 找出「只是更长候选的前缀或后缀」的短词。
     *
     * 关键点是只比前缀/后缀，不比中间：`手扶拖` 是 `手扶拖拉机` 的前缀（碎片），
     * 而 `拖拉机` 虽然也在里面，但词频远高于长词，是本章真正的主语，不能削。
     */
    private fun findFragments(head: List<Keyword>): HashSet<String> {
        val fragments = HashSet<String>()
        for (short in head) {
            for (long in head) {
                if (long.word.length <= short.word.length) continue
                if (!long.word.startsWith(short.word) && !long.word.endsWith(short.word)) continue
                if (long.count >= short.count * FRAGMENT_RATIO) {
                    fragments.add(short.word)
                    break
                }
            }
        }
        return fragments
    }

    /** 词频 × 长度权重：长词更可能是实体 */
    private fun score(keyword: Keyword): Double =
        keyword.count * Math.pow(keyword.word.length.toDouble(), 1.3)
}
