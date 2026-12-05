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
     * v5：新增主语位通道（非百家姓主角此前永远进不了人物栏）；
     *     神态状语与品阶称谓否决；泛称词不再进关键词；摘要避开问句并收短；
     *     字数改按汉字计，纯图片章节不再被当成有正文
     * v6：人物剥离所属前缀（「X家 + 名」不再整串当人名）；要点保留单人上限
     */
    const val VERSION = 6

    /** 默认要点上限 */
    const val MAX_POINTS = 10

    /**
     * 正文少于这个汉字数就不生成，扫描版 PDF、插图页会走到这里。
     *
     * 必须按汉字计而不是「非空白字符」：纯图片章节的正文是一串 `<img src=…>`，
     * 按字符数轻松过百，会生成一段图片 URL 当梗概。
     */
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
        /** 弱证据人名（主语位通道），只用来扩充书级人名表以便关键词排除 */
        val looseNames: Set<String> = emptySet(),
    )

    /**
     * @param knownNames 已确认的人名（前面章节累积），用来稳定识别叙述句里的主角。
     *   不传也能用，只是少了跨章那一票。
     */
    fun summarize(
        raw: String,
        maxPoints: Int = MAX_POINTS,
        knownNames: Set<String> = emptySet(),
        /**
         * 书级人名表：只用于把「这是个人名」的词从关键词里排掉。
         *
         * 与 [knownNames] 分开是有意的：knownNames 会参与人物识别（权重更高、能拉起碎片），
         * 一旦混进误判就会在整本书里越滚越大；这里只是个黑名单，错一个只脏一个词。
         */
        bookNames: Set<String> = emptySet(),
    ): Result {
        val body = TextSegmenter.normalize(raw)
        val charCount = body.count { it in '\u4e00'..'\u9fa5' }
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
        // 展示用的关键词排除本章识别到的全部人名，不只是进了人物栏的前 6 位；
        // 书级人名库里的名字也不进关键词——人物栏没位置放的人，读者仍会当人名看
        val keywords = rawKeywords
            .map { it.word }
            .filter { word -> scan.names.none { it.contains(word) || word.contains(it) } }
            .filter { word -> knownNames.none { name -> name.length >= 2 && word.contains(name) } }
            .filter { word -> bookNames.none { name -> name.length >= 2 && word.contains(name) } }
            .filter { word -> word.length < 3 || !hasPhraseHead(word) }
            // 族称（王家众人、家长会成员）既不是人名也不该占关键词位；与人物识别共用同一判定
            .filter { word -> !SummaryLexicon.isFamilyCollective(word) }

        // 350 是「非空白字符」时的除数；改成按汉字计后同比例收窄，保持每章要点数与之前相当
        val target = minOf(maxPoints, maxOf(3, charCount / 300))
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
            looseNames = scan.loose,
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

    /**
     * 前半截是虚词/泛称/动作短语的词多半是碎片：`手中长剑` `直接倒飞出` `进入潜龙棺`。
     *
     * 只看前两个字：这些词做词首时基本是状语或动宾短语，不是实体名。
     */
    private fun hasPhraseHead(word: String): Boolean {
        val head = word.take(2)
        return SummaryLexicon.stopWords.contains(head) ||
            SummaryLexicon.genericWords.contains(head) ||
            SummaryLexicon.roleWords.contains(head) ||
            SummaryLexicon.peopleRoles.contains(head) ||
            SummaryLexicon.phraseNoise.contains(head) ||
            SummaryLexicon.abbNoise.contains(word)
    }
}
