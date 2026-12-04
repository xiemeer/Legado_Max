package io.legado.app.help.summary

/**
 * 单章梗概生成入口。
 *
 * 流程：清洗正文 → 分句 → 抽关键词 → 抽人物 → 关键词加权选句 → 兜底。
 * 全流程离线、无改写，输出的是原文摘录 + 关键词 + 人物。
 *
 * 注意：这里只做「章内」统计，不跨章算 IDF。
 * 原因是生成要能逐章入库、边算边显示，跨章统计需要扫两遍正文；
 * 词表已覆盖常见泛词，章内权重的质量损失在可接受范围内。
 */
object ChapterSummarizer {

    /**
     * 算法版本，升级后旧结果会按版本重新生成。
     * v2：修人物尾字污染、关键词前缀碎片、拟声叠词
     * v3：合并「……道。」这类悬空说话归属句
     * v4：人物改为锚点+已知人名+姓氏/称谓三通道召回，关键词排除全部人名而非仅前 6 位
     */
    const val VERSION = 4

    /** 默认要点上限 */
    const val MAX_POINTS = 10

    /** 正文少于这个字数就不生成，扫描版 PDF、插图页会走到这里 */
    const val MIN_BODY_CHARS = 50

    private const val MAX_KEYWORDS = 8
    private const val MAX_PEOPLE = 6
    private val blank = Regex("[\\s\\u3000]+")

    data class Result(
        val oneLine: String,
        val points: List<String>,
        val people: List<String>,
        val keywords: List<String>,
        val charCount: Int,
        /** 高置信人名（姓氏开头或称谓结尾），供跨章累积，弱证据的名字不进这里 */
        val solidNames: Set<String> = emptySet(),
    )

    /**
     * @param knownNames 已确认的人名（前面章节累积），用来稳定识别叙述句里的主角。
     *   不传也能用，只是少了跨章那一票。
     */
    fun summarize(
        raw: String,
        maxPoints: Int = MAX_POINTS,
        knownNames: Set<String> = emptySet(),
    ): Result {
        val body = TextSegmenter.normalize(raw)
        val charCount = body.count { !it.isWhitespace() }
        val sentences = TextSegmenter.splitSentences(body)
        val grams = KeywordExtractor.countGrams(body)
        val rawKeywords = KeywordExtractor.pick(grams, charCount, MAX_KEYWORDS)
        val scan = CharacterExtractor.scan(body, grams, knownNames)
        val people = CharacterExtractor.pickPeople(scan.hits, grams, MAX_PEOPLE)

        // 打权重时保留人物名，人物在句子里出现本身就是强信号
        val weights = HashMap<String, Double>(rawKeywords.size)
        for (keyword in rawKeywords) {
            weights[keyword.word] = weightOf(keyword)
        }
        // 展示用的关键词排除本章识别到的全部人名，不只是进了人物栏的前 6 位
        val keywords = rawKeywords
            .map { it.word }
            .filter { word -> scan.names.none { it.contains(word) || word.contains(it) } }

        val target = minOf(maxPoints, maxOf(3, charCount / 350))
        val picked = SentenceScorer.choose(sentences, weights, people, target)

        var oneLine = picked.oneLine
        var points = picked.points
        if (points.isEmpty()) {
            val fallback = TextSegmenter.clip(body.replace(blank, " ").trim(), 54)
            if (fallback.isNotEmpty()) {
                if (oneLine.isEmpty()) oneLine = fallback
                points = listOf(fallback)
            }
        }
        if (oneLine.isEmpty() && points.isNotEmpty()) {
            oneLine = TextSegmenter.clip(points.first(), 54)
        }

        return Result(
            oneLine = oneLine,
            points = points,
            people = people,
            keywords = keywords,
            charCount = charCount,
            solidNames = scan.solid,
        )
    }

    /**
     * 只做人名采集，供生成前的先验扫描使用：
     * 不选句、不抽关键词，成本只有一次分句表和锚点扫描。
     */
    fun collectNames(raw: String, out: MutableSet<String>) {
        val body = TextSegmenter.normalize(raw)
        val grams = KeywordExtractor.countGrams(body)
        CharacterExtractor.mergeNames(out, CharacterExtractor.scan(body, grams, out).solid)
    }

    /** 词频 × 长度：长词更可能是实体 */
    private fun weightOf(keyword: KeywordExtractor.Keyword): Double =
        (1.0 + Math.log(keyword.count.toDouble())) * (1.0 + 0.2 * (keyword.word.length - 2))
}
