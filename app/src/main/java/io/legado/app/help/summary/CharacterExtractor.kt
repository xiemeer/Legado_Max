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
 * 三路结果最后统一过一遍「所属前缀」归一：`咱家果儿` `我家果儿` 里「X家」是“谁家的”，
 * 名字只有后面那截；这两类写法在乡土/家庭题材里出现得比正式称呼还多。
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

    /** 主语位通道：候选至少要在本章这么多次出现在主语位置 */
    private const val SUBJECT_MIN = 5

    /** 出现在这些字符之后，说明候选处在分句开头的主语位 */
    private val subjectPrev = "。！？…“”「」『』\n\u3000，、；：）》】 ".toSet()

    /** 主语之后的常见动词/助词首字 */
    private val subjectNext =
        "说道看想问笑点走站坐抬低伸皱冷摇拿把微忽却便才已正也都就的在不没很将从向被让给".toSet()

    /** 主语通道里以这些字开头的候选是量词/指示词拼出来的（一位仙人 → 位仙人） */
    private val subjectBadFirst =
        "位名个只条群些几两三四五六七八九十一半众某每各全数这那哪几诸".toSet()

    /** 形容词/副词用法特征：能被这些字修饰、或后面跟这些字 */
    private val adjectivePrev = "很太更最挺怪极甚颇好真".toSet()
    private val adjectiveNext = "地得了着起来".toSet()

    /** 尾字连在一起出现的次数达到候选这个比例，就认为候选只是长词的一截 */
    private const val CUT_RATIO = 0.5f

    /**
     * 这些字跟在名字后头时是动词，不是名字的一部分。
     *
     * 「庆尘道：」在一章里连出十几次很正常，若把「道」当成名字的延伸就会把主角判成半截。
     * 像「笑」这种既是动词又常做人名末字的字刻意不收在这里。
     */
    private val cutExemptChars = "道说道问喝叫喊答看走站坐点摇抬低转伸皱冷微忽哼叹".toSet()

    /**
     * 主语位占比下限。
     *
     * 不能定得太高：主角大量出现在宾语位（「老头骂骂咧咧的看着庆尘」），
     * 一章 24 次里只有 5 次做主语是常态，卡 0.6 会让主角永远进不来。
     */
    private const val SUBJECT_RATIO = 0.2


    private val appearanceNoise = Regex("^(白衣|黑衣|青衣|灰衣|红袍|黑袍|锦袍|白发|老者|少女|少年)")

    /**
     * 称谓前只挂一个「子」时是碎片（`子管家`），不是名字。
     *
     * 这里刻意只收「子」：`大管家` `老管家` `总舵主` 虽然也是职位，但它们确实指代某个具体的人，
     * 在人物栏里有信息量；一刀切掉反而会把「替总舵主」这种吞了前一字的候选顶上来。
     */
    private const val TITLE_HEAD_NOISE = "子"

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
        /** 弱证据人名（主语位通道），只供书级关键词排除使用 */
        val loose: Set<String> = emptySet(),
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
            val candidate = known ?: trimmed
            // 锚点会把「咱家果儿笑道」从第二个字起再匹配一次，得到「家果儿」；
            // 「家」又恰好在百家姓里，于是这半截能过所有正向判据。先剥前缀再判形状。
            val word = stripOwnerPrefix(candidate, grams, text)
            val ownerStripped = word != candidate
            // 「一脸严肃道」「面色平静道」抓到的是神态状语，主语被省略了，不是人名
            val before = if (match.range.first >= 3) {
                text.substring(match.range.first - 3, match.range.first)
            } else {
                ""
            }
            if (SummaryLexicon.mannerPrefixes.any { before.endsWith(it) }) continue
            // 锚点本身是弱证据：「无法看向」「疑惑道」这类也会命中。
            // 只有姓氏开头、已知人名、称谓结尾，或者确实削掉了神态词（「羽柔子嘻嘻」）才算人名。
            // 剥掉过所属前缀的也算：那是「X家的某某」结构，说明前面那截是“谁家的”而不是名字。
            val shapeOk = ownerStripped ||
                SummaryLexicon.surnames.contains(word.first()) ||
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
        // 4. 主语位通道：`庆尘坐在床上` `羽柔子用的就是后一种方法`
        //
        // 既不是百家姓开头、也没有称谓结尾的名字（庆尘、羽柔子）在前三条通道里全是死锁：
        // 锚点要求「姓氏/已知/称谓/削过神态」其一，先验又只收 solid 名，于是永远进不来，
        // 整本书的主角反而被顶到关键词里。这里用「标点后 + 动词前」这个句法位置兜住它们，
        // 证据分只有 1，压不过锚点与已知名，只在前几路都空着时补位。
        val subjectNames = subjectScan(text, grams, knownNames)
        for ((word, extra) in subjectNames) {
            if (word in hits) continue
            if (SummaryLexicon.roleWords.contains(word)) continue
            hits[word] = (hits[word] ?: 0) + extra
        }
        // 收口①：所属前缀归一，「咱家果儿」「我家果儿」「家果儿」都归到「果儿」
        val ownerless = HashMap<String, Int>(hits.size)
        for ((word, score) in hits) {
            val name = stripOwnerPrefix(word, grams, text)
            ownerless[name] = (ownerless[name] ?: 0) + score
        }
        // 收口②：「主黄山真君」这类把前一个字带进来的，归一到已知人名
        val normalized = HashMap<String, Int>(ownerless.size)
        for ((word, score) in ownerless) {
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
        // 主语通道来的名字证据最弱，只用来做书级「这是个人名」的排除，不进识别先验
        val loose = subjectNames.keys
            .map { stripOwnerPrefix(it, grams, text) }
            .filterTo(HashSet()) { normalized.containsKey(it) }
        return Scan(normalized, excluded, solid, loose)
    }

    /** 自称：「X家」里的 X 表示“谁家的”，不是名字的一部分 */
    private val ownerHeads = "咱我你他她俺人自谁"

    /**
     * 剥掉所属前缀：`咱家果儿` / `我家果儿` / 只剩半截的 `家果儿` 都该是 `果儿`。
     *
     * 之所以要处理「X家 + 名」，是因为 X 常是代词或姓氏字，整串照样过得了姓氏开头、
     * 锚点形状这些正向判据，词频还很高——一章里出现十几次的写法，会被当成主角记进人名表。
     *
     * 反向的坑也要躲：`陈家桥` `张家界` 剥完只剩一个字，`自家少爷` 剥完是称谓，
     * 都不算名字，宁可保持原样交给后面的词表去挡。
     */
    private fun stripOwnerPrefix(word: String, grams: Map<String, Int>, text: String): String {
        if (word.length < 3) return word
        // ①「X家 + 名」：X 是自称或姓氏
        if (word[1] == '家') {
            val head = word[0]
            if (ownerHeads.indexOf(head) >= 0 || SummaryLexicon.surnames.contains(head)) {
                ownerRest(word.substring(2))?.let { return it }
            }
        }
        // ② 前缀已被削掉、只剩「家果儿」：正文里它前面多半还站着自称，才敢确定「家」是残留
        if (word[0] == '家' && ownedByOthers(text, word)) {
            ownerRest(word.substring(1))?.let { return it }
        }
        return word
    }

    /**
     * 剥离后的残段必须本身像个名字：够长、不是称谓词、过得了负向表。
     *
     * 这里不要求它在本章独立出现过——`果儿` 只在 `咱家果儿` 里出现时依然是名字，
     * 词频表里也会有它（n-gram 按子串统计），拿词频当门槛等于恒真，没有区分力。
     */
    private fun ownerRest(rest: String): String? {
        if (rest.length !in 2..MAX_NAME_LEN) return null
        if (SummaryLexicon.titleSuffixes.contains(rest)) return null
        if (!passesFilters(rest)) return null
        return rest
    }

    /** `家果儿` 在正文里是否多半紧跟着自称/姓氏（「咱家果儿」「我家果儿」） */
    private fun ownedByOthers(text: String, word: String): Boolean {
        var total = 0
        var owned = 0
        var from = 0
        while (true) {
            val at = text.indexOf(word, from)
            if (at < 0) break
            from = at + 1
            total++
            if (at > 0) {
                val prev = text[at - 1]
                if (ownerHeads.indexOf(prev) >= 0 || SummaryLexicon.surnames.contains(prev)) owned++
            }
        }
        return total >= 2 && owned * 2 >= total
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

    /**
     * 主语位扫描：谁在句子开头做动作。
     *
     * 判据是「前一个字是句读、后一个字是动词/助词」这种位置特征，而不是词形，
     * 所以对百家姓之外的名字同样成立。要求出现次数够多、且多数落在主语位，
     * 避免把偶发的普通词带进来。
     */
    private fun subjectScan(
        text: String,
        grams: Map<String, Int>,
        knownNames: Set<String>,
    ): Map<String, Int> {
        val result = HashMap<String, Int>(16)
        val length = text.length
        for ((word, count) in grams) {
            if (word.length !in 2..3 || count < SUBJECT_MIN || count > 60) continue
            if (word in knownNames) continue
            // 「一位仙人」→「位仙人」：量词开头的候选不是名字
            if (subjectBadFirst.contains(word.first())) continue
            if (!passesFilters(word)) continue
            var subject = 0
            var seen = 0
            var additive = 0
            // 出现过「文净道人」这种带称谓的写法时，简短形式由称谓通道负责，这里不重复占位
            var titled = false
            var from = 0
            val nextChars = HashMap<Char, Int>(4)
            val prevChars = HashMap<Char, Int>(4)
            while (true) {
                val at = text.indexOf(word, from)
                if (at < 0) break
                from = at + 1
                seen++
                if (at > 0) {
                    prevChars[text[at - 1]] = (prevChars[text[at - 1]] ?: 0) + 1
                    // 「天色阴沉下来」「相互地帮助」：能被程度副词修饰、带地/得/了，是形容词/副词
                    if (text[at - 1] in adjectivePrev) additive++
                }
                if (at + word.length < length) {
                    val next = text[at + word.length]
                    nextChars[next] = (nextChars[next] ?: 0) + 1
                    if (next in adjectiveNext) additive++
                }
                if (!titled && at + word.length < length) {
                    titled = SummaryLexicon.titleSuffixes.any { text.startsWith(it, at + word.length) }
                }
                val prevOk = at == 0 || text[at - 1] in subjectPrev
                val nextOk = at + word.length < length &&
                    text[at + word.length] in subjectNext
                if (prevOk && nextOk) subject++
            }
            if (titled) continue
            if (subject < SUBJECT_MIN) continue
            if (subject.toDouble() / seen < SUBJECT_RATIO) continue
            if (additive >= 2) continue
            // 只是更长名字的一截（「君莫笑」→「君莫」、「文净道人」→「文净」）就丢掉：
            // 名字后面紧跟的字如果也常常连在一起出现，说明它没说完
            if (isCutPiece(word, count, nextChars, prevChars, grams)) continue
            result[word] = 1
        }
        return result
    }

    /** 候选是否只是更长高频词的前缀/后缀，用一个字频表查询判断，避免全量两两比对 */
    private fun isCutPiece(
        word: String,
        count: Int,
        nextChars: Map<Char, Int>,
        prevChars: Map<Char, Int>,
        grams: Map<String, Int>,
    ): Boolean {
        val need = count * CUT_RATIO
        for ((ch, hit) in nextChars) {
            if (hit < need || ch in cutExemptChars) continue
            val longer = grams[word + ch] ?: 0
            if (longer >= need) return true
        }
        for ((ch, hit) in prevChars) {
            if (hit < need) continue
            val longer = grams["$ch$word"] ?: 0
            if (longer >= need) return true
        }
        return false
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
        if (SummaryLexicon.abbNoise.contains(word)) return false
        if (SummaryLexicon.genericWords.contains(word)) return false
        // 「七品尊者」「六品真君」是等级称谓，不是具体的人
        if (SummaryLexicon.rankPrefix.containsMatchIn(word)) return false
        // 「位真人」「两位长老」「七长老」是量词拼出来的
        if (SummaryLexicon.quantifierName.containsMatchIn(word)) return false
        if (SummaryLexicon.tailPhrases.contains(word)) return false
        if (hasNoisePhrase(word)) return false
        if (looksNotName(word)) return false
        if (SummaryLexicon.weakBadPrefix.contains(word.take(2))) return false
        if (SummaryLexicon.isFamilyCollective(word)) return false
        // 「子管家」这类把称谓前挂一个虚字的碎片；姓氏 + 称谓（「王管家」）要留着
        if (word.length == 3 &&
            SummaryLexicon.titleSuffixes.contains(word.takeLast(2)) &&
            TITLE_HEAD_NOISE.indexOf(word.first()) >= 0
        ) return false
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
