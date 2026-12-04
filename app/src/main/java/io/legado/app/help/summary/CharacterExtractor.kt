package io.legado.app.help.summary

/**
 * 人物抽取。
 *
 * 只用「人名 + 说话/动作动词」的锚点结构召回率太低：一章两千多字里，
 * 人名大多出现在叙述主语位（「宋书航正好因为手机落地…」「羽柔子用的就是后一种方法。」），
 * 锚点只命中两三次，整章人物就会是空的。
 *
 * 所以这里走三条通道合并：
 * 1. 锚点（`韩立说道`）——最高证据，说明这个人确实在说话/行动；
 * 2. 已知人名表（前面章节确认过的名字）——本章出现即认可，解决跨章稳定召回；
 * 3. 称谓结尾的高频词（`北河散人` `七修尊者`）——补前两路漏掉的。
 *
 * 纯「姓氏开头 + 高频」这条没有用：中文姓氏与常用字重合太多，
 * 「满意点头」「安慰道」「江南大学」全都能骗过词频，只会把普通人名栏搞脏。
 *
 * 三条通道的结果都会进 [Scan.names]，关键词用它做排除，
 * 避免出现「人物：宋书航 / 关键词：宋书航 北河散人」这种重复。
 */
object CharacterExtractor {

    /** 锚点证据分：一次「XX道」比一次单纯出现可靠得多 */
    private const val ANCHOR_WEIGHT = 3

    /** 已知人名证据分：已确认过的名字，本章出现就是强证据 */
    private const val KNOWN_WEIGHT = 2

    /** 称谓结尾的候选至少出现两次，压掉偶发的一次性称呼 */
    private const val TITLE_MIN = 2

    /** 中文人名上限，含「苏氏阿十六」这类五字名 */
    private const val MAX_NAME_LEN = 5

    /** 长词词频达到短词这个比例，短词只算它的碎片 */
    private const val FRAGMENT_RATIO = 0.6f


    private val appearanceNoise = Regex("^(白衣|黑衣|青衣|灰衣|红袍|黑袍|锦袍|白发|老者|少女|少年)")

    /** 句尾不能是人名的字（动作/语气） */
    private const val BAD_LAST = "的了着地得是在和与也都就又很更不没我你他她它们个这那么呢吧啊呀哦嗯"
    private const val BAD_LAST_VERB = "说道笑问喝叫喊答点摇皱冷哼转抬低看望走站坐伸出拔一"

    private val titles = setOf(
        "殿下", "陛下", "大人", "公子", "姑娘", "小姐", "夫人",
        "先生", "太太", "老板", "老师", "阁下", "前辈", "晚辈"
    )

    /**
     * @param hits 名字 → 证据分，供 [pickPeople] 排序
     */
    data class Scan(
        val hits: Map<String, Int>,
        /** 关键词排除集：含未进人物栏的候选，口径比 [hits] 宽 */
        val names: Set<String>,
        /** 高置信人名，才允许作为跨章先验传播，避免误判越滚越大 */
        val solid: Set<String>,
    )

    /**
     * @param grams 本章 2–5 字词频表，由 [KeywordExtractor.countGrams] 得到，直接复用
     * @param knownNames 本会话/已入库的已知人名，可为空
     */
    fun scan(
        text: String,
        grams: Map<String, Int>,
        knownNames: Set<String> = emptySet(),
    ): Scan {
        val hits = HashMap<String, Int>()
        // 1. 锚点通道
        for (match in SummaryLexicon.anchorRegex.findAll(text)) {
            val end = match.range.last + 1
            val window = text.substring(maxOf(0, end - MAX_NAME_LEN - 2), end)
            // 锚点正则从动词往回数，容易把名字后面的话截断（「羽柔子嘻嘻」→「柔子」）；
            // 先在这段窗口里找最长的已知人名，找不到才用正则抓到的那截。
            val known = knownNames
                .filter { it.length in 2..MAX_NAME_LEN && window.contains(it) }
                .maxByOrNull { it.length }
            val raw = match.groupValues[1]
            val trimmed = trimVerbTail(raw)
            val word = known ?: trimmed
            // 锚点本身是弱证据：「无法看向」「疑惑道」这类也会命中。
            // 只有姓氏开头、已知人名、称谓结尾，或者确实削掉了神态词（「羽柔子嘻嘻」）才算人名。
            val shapeOk = SummaryLexicon.surnames.contains(word.first()) ||
                knownNames.contains(word) ||
                SummaryLexicon.titleSuffixes.any { word.length > it.length && word.endsWith(it) } ||
                (trimmed.length < raw.length && trimmed.length >= 3 && trimmed != raw)
            if (!shapeOk) continue
            if (!okName(word, weak = true)) continue
            // 只出现过一次的词多半是「出言安慰」「热情介绍」这类动作短语，不是人名
            if ((grams[word] ?: 0) < 2) continue
            hits[word] = (hits[word] ?: 0) + ANCHOR_WEIGHT
        }
        // 2. 已知人名通道：词频直接从 n-gram 表取，不额外扫正文
        for (name in knownNames) {
            if (name.length !in 2..MAX_NAME_LEN) continue
            val count = grams[name] ?: 0
            if (count <= 0) continue
            hits[name] = (hits[name] ?: 0) + count * KNOWN_WEIGHT
        }
        // 3. 姓氏/称谓通道
        val pattern = ArrayList<String>()
        val excluded = HashSet<String>()
        for ((word, count) in grams) {
            if (word.length !in 2..MAX_NAME_LEN || count < 2) continue
            if (!passesFilters(word)) continue
            // 姓氏开头的高频词误判太多（江南、凌晨、冷静、成熟、封印…），
            // 纯词频撑不起这条证据，只保留称谓结尾这种强特征。
            if (SummaryLexicon.surnames.contains(word.first())) continue
            if (!SummaryLexicon.titleSuffixes.any { word.length > it.length && word.endsWith(it) }) continue
            if (count < TITLE_MIN) continue
            // 「羽柔子仙子」这类称谓叠用的，词干已经在人名表里就直接用短的
            val suffix = SummaryLexicon.titleSuffixes.firstOrNull { word.length > it.length && word.endsWith(it) }
            val stem = if (suffix != null) word.dropLast(suffix.length) else word
            val candidate = if (stem.length >= 2 && knownNames.contains(stem)) stem else word
            pattern.add(candidate)
            excluded.add(candidate)
        }
        val fragments = fragmentsOf(pattern, grams)
        for (word in pattern) {
            if (word in fragments) continue
            hits[word] = (hits[word] ?: 0) + (grams[word] ?: 0)
        }
        // 收口：「主黄山真君」这类把前一个字带进来的，归一到已知人名
        val normalized = HashMap<String, Int>(hits.size)
        for ((word, score) in hits) {
            val name = if (knownNames.contains(word)) {
                word
            } else {
                knownNames
                    .filter { it.length in 2..MAX_NAME_LEN && it.length < word.length && word.contains(it) }
                    .maxByOrNull { it.length } ?: word
            }
            normalized[name] = (normalized[name] ?: 0) + score
        }
        // 关键词排除用得宽一点：即使只是候选、没进人物栏，也不该再出现在关键词里
        excluded.addAll(normalized.keys)
        val solid = normalized.keys.filterTo(HashSet()) { isSolidName(it) }
        return Scan(normalized, excluded, solid)
    }

    /**
     * 能当作跨章先验的「硬」人名：姓氏开头或称谓结尾。
     *
     * 「羽柔子」这类既非姓氏开头、也没有称谓的名字不在其中，
     * 它们靠锚点在本章直接命中，不需要跨章传播。
     */
    fun isSolidName(name: String): Boolean {
        if (name.length < 2) return false
        return SummaryLexicon.surnames.contains(name.first()) ||
            SummaryLexicon.titleSuffixes.any { name.length > it.length && name.endsWith(it) }
    }

    /**
     * 把本章识别到的人名并进人名表。
     *
     * 长名优先：「宋书」和「宋书航」同时出现时只留后者，
     * 否则碎片会在后续章节里反过来把全名归一成碎片。
     */
    fun mergeNames(target: MutableSet<String>, names: Collection<String>) {
        for (name in names) {
            // 表里已经有包含它的长名，说明它是碎片，直接跳过
            if (target.any { it.length > name.length && it.contains(name) }) continue
            // 只比已有的完整名字多一两个字，多半是「宋书航突然」「皮羽柔子」这种粘连。
            // 两字名不参与，否则「宋书」永远补不成「宋书航」。
            if (target.any { it.length >= 3 && name.length - it.length in 1..2 && name.contains(it) }) continue
            // 只增不删：删掉短名会让它在后续章节里失去先验，
            // 归一化时「已知人名优先」会保证用全长名展示。
            target.add(name)
        }
    }

    /**
     * 从单章候选里挑出最终人物列表。
     *
     * @param grams 本章词频，用来判断「宋书航反」是「宋书航」多粘了一个字
     */
    fun pickPeople(hits: Map<String, Int>, grams: Map<String, Int> = emptyMap(), limit: Int = 6): List<String> {
        if (hits.isEmpty()) return emptyList()
        val ordered = hits.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenByDescending { it.key.length }
        )
        return ordered
            .filter { entry ->
                // 「尊者」是「白尊者」的截断，出现次数不比长词多时直接丢掉，避免同一人占两行
                ordered.none { other ->
                    other !== entry && other.key.length > entry.key.length &&
                        other.key.contains(entry.key) && other.value >= entry.value
                }
            }
            .filter { entry ->
                // 「宋书航反」「宋书航突然」「发女子」是完整名字前后多吞了一两个字，
                // 词频明显比原名低时丢掉
                ordered.none { other ->
                    other !== entry &&
                        entry.key.length - other.key.length in 1..2 &&
                        (entry.key.startsWith(other.key) || entry.key.endsWith(other.key)) &&
                        (grams[entry.key] ?: 0) <= (grams[other.key] ?: 0) * 0.5
                }
            }
            .take(limit)
            .map { it.key }
    }

    /** 削掉粘在人名后面的说话/动作短语，如「韩立沉声」→「韩立」 */
    private fun trimVerbTail(raw: String): String {
        var word = raw
        while (word.length > 2) {
            val phrase = SummaryLexicon.tailPhrases.firstOrNull {
                word.length > it.length && word.endsWith(it)
            }
            if (phrase != null) {
                word = word.dropLast(phrase.length)
                continue
            }
            if (SummaryLexicon.tailVerbs.contains(word.last())) {
                word = word.dropLast(1)
                continue
            }
            break
        }
        return word
    }

    private fun looksNotName(word: String): Boolean {
        if (SummaryLexicon.notNamePrefix.contains(word)) return true
        return SummaryLexicon.notNamePrefix.contains(word.take(2))
    }

    /**
     * @param weak 为 true 时允许「非百家姓开头」的名字，但仍要过全部负向表
     */
    private fun okName(word: String, weak: Boolean): Boolean {
        if (!passesFilters(word)) return false
        if (SummaryLexicon.surnames.contains(word.first())) return true
        return weak
    }

    /** 负向表统一入口，锚点通道与姓氏/称谓通道共用 */
    private fun passesFilters(word: String): Boolean {
        if (word.length !in 2..MAX_NAME_LEN) return false
        if (word.any { SummaryLexicon.funcs.contains(it) }) return false
        if (BAD_LAST.indexOf(word.last()) >= 0) return false
        if (BAD_LAST_VERB.indexOf(word.last()) >= 0) return false
        if (word.length > 2 && titles.contains(word.takeLast(2))) return false
        if (SummaryLexicon.stopWords.contains(word)) return false
        if (SummaryLexicon.badNames.contains(word)) return false
        if (SummaryLexicon.commonWords.contains(word)) return false
        if (SummaryLexicon.roleWords.contains(word)) return false
        if (SummaryLexicon.peopleRoles.contains(word)) return false
        if (SummaryLexicon.phraseNoise.contains(word)) return false
        if (SummaryLexicon.tailPhrases.contains(word)) return false
        if (hasNoisePhrase(word)) return false
        if (looksNotName(word)) return false
        if (SummaryLexicon.weakBadPrefix.contains(word.take(2))) return false
        return true
    }

    private fun hasNoisePhrase(word: String): Boolean {
        if (SummaryLexicon.phraseNoise.any { word.contains(it) }) return true
        return appearanceNoise.containsMatchIn(word)
    }

    /**
     * 只留长词：`宋书` `书航` 都是 `宋书航` 的截断，长词词频不比短词低时短词就是碎片。
     *
     * 长词要到整章词频表里找，不能只看候选集合：`白前辈` 会被称谓表否掉，
     * 于是 `白前` 就漏成了「人名」；只有拿全量 n-gram 比对才能把它认回碎片。
     */
    private fun fragmentsOf(pattern: List<String>, grams: Map<String, Int>): Set<String> {
        if (pattern.isEmpty()) return emptySet()
        val strong = grams.entries.filter { it.value >= 2 && it.key.length in 2..5 }
        val fragments = HashSet<String>()
        for (short in pattern) {
            val shortCount = grams[short] ?: 0
            if (shortCount == 0) continue
            for (long in strong) {
                if (long.key.length <= short.length) continue
                if (!long.key.startsWith(short) && !long.key.endsWith(short)) continue
                if (long.value >= shortCount * FRAGMENT_RATIO) {
                    fragments.add(short)
                    break
                }
            }
        }
        return fragments
    }
}
