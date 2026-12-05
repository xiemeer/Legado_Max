package io.legado.app.help.summary

/**
 * 选句打分：关键词权重 → 位置/人物/事件加权 → 去冗余并沿全章铺开。
 *
 * 输出「一句话」与 N 条要点，全部为原文抽取，不改写。
 */
object SentenceScorer {

    data class Picked(val oneLine: String, val points: List<String>)

    /** 同一个人物最多占几条要点 */
    private const val PERSON_CAP = 3

    private class Candidate(
        val index: Int,
        val text: String,
        val score: Double,
    ) {
        var grams: Set<String>? = null
    }

    private val poemStart = Regex("^[—\\-－]{2}")
    private val daggerStart = Regex("^[—\\-－·]")
    private val badEnding = Regex("[：:，,、；;]$")
    private val bookTitle = Regex("《[^》]{2,20}》")
    private val softEnding = Regex("[啊呀吧呢嘛哦]$")
    private val quotePairs = Regex("[“「『][^”」』]*[”」』]")

    fun choose(
        sentences: List<String>,
        weights: Map<String, Double>,
        people: List<String>,
        k: Int,
    ): Picked {
        if (sentences.isEmpty()) return Picked("", emptyList())
        val n = sentences.size
        val maxIndex = n - 1

        // 章首题记/卷首语：以「——」开头且很短，整段跳过，不占要点位
        var poemEnd = -1
        for (i in 0 until minOf(n, 20)) {
            val s = sentences[i]
            if (poemStart.containsMatchIn(s) && s.length < 80) {
                poemEnd = i
                break
            }
        }

        val scored = ArrayList<Candidate>(n)
        for (i in 0 until n) {
            val text = TextSegmenter.balanceQuotes(sentences[i])
            val length = text.length
            if (poemEnd >= 0 && i <= poemEnd) continue
            if (length < 10) continue
            if (daggerStart.containsMatchIn(text)) continue
            if (badEnding.containsMatchIn(text)) continue
            if (text.contains("——") && length < 60) continue

            var score = 0.0
            for ((word, weight) in weights) {
                if (text.contains(word)) score += weight
            }
            score /= Math.sqrt(maxOf(12, length) / 12.0)

            // 首尾略加权，章中不再被系统性压低
            score += when {
                i == 0 -> 0.9
                i < 3 -> 0.5
                i < 8 -> 0.2
                else -> 0.0
            }
            score += when {
                i == maxIndex -> 0.7
                i >= maxIndex - 2 -> 0.3
                else -> 0.0
            }

            var peopleHits = 0
            for (person in people) if (text.contains(person)) peopleHits++
            score += minOf(2, peopleHits) * 0.35
            if (SummaryLexicon.eventRegex.containsMatchIn(text)) score += 0.5

            // 章首常见的短题记/卷首语，压一压
            if (i < maxOf(2, Math.round(n * 0.06f)) &&
                length < 20 && peopleHits == 0 && text.first() !in "“「『"
            ) {
                score -= 0.9
            }
            if (text.contains("——")) score -= 1.2
            if (length < 40 && bookTitle.containsMatchIn(text)) score -= 0.9
            if (length < 26 && softEnding.containsMatchIn(text.replace(Regex("[”」。！？…，,]"), ""))) {
                score -= 0.6
            }
            if (length > 110) score -= 0.4
            when {
                length < 10 -> score -= 2.5
                length < 16 -> score -= 1.2
                length < 20 -> score -= 0.4
            }
            if (text.count { it == '！' || it == '!' } >= 2) score -= 0.3
            if (text.count { it == '…' } >= 3) score -= 0.2
            // 整句都是对白的句子做「要点」价值低：不知道谁在说，也读不出本章发生了什么
            if (quoteRatio(text) > 0.7) score -= 0.6

            scored.add(Candidate(i, text, score))
        }
        if (scored.isEmpty()) return Picked("", emptyList())
        scored.sortByDescending { it.score }

        // 一句话是目录里最扎眼的那行，太短的句子（「宋书航重新爬上了拖拉机。」）没有信息量，
        // 所以先按 16 字起挑，实在没有长句再退到 12 字。问句（「镇天王如何知道张涛有前途的？」）
        // 只提出问题不交代事件，不该占这一行。
        val onePick = scored.firstOrNull {
            it.score > 0 && quoteRatio(it.text) < 0.5 && !isQuestion(it.text) &&
                it.text.last() !in "”」』“" && it.text.length >= 16
        } ?: scored.firstOrNull {
            it.score > 0 && quoteRatio(it.text) < 0.5 && !isQuestion(it.text) &&
                it.text.last() !in "”」』“" && it.text.length >= 12
        } ?: scored.firstOrNull {
            it.score > 0 && it.text.last() !in "”」』“" && it.text.length >= 12
        } ?: scored.firstOrNull {
            it.score > 0 && !isQuestion(it.text) && it.text.length >= 12
        } ?: scored.first()

        // 选句：既要不重复，也要沿全章铺开，别全挤在开头或结尾
        val selected = ArrayList<Candidate>(k)
        val gap = maxOf(1, minOf(n / (k + 1), Math.round(n / (k * 1.7f + 2))))

        // 每条要点命中的人物，用来给同一个人物限流：
        // 一章 10 条要点里 6 条都是「王腾……」读起来等于只有一条。
        val owners = HashMap<Candidate, List<String>>(scored.size)
        fun ownersOf(candidate: Candidate): List<String> =
            owners.getOrPut(candidate) { people.filter { candidate.text.contains(it) } }

        fun gramsOf(candidate: Candidate): Set<String> =
            candidate.grams ?: TextSegmenter.bigrams(candidate.text).also { candidate.grams = it }

        fun take(candidate: Candidate, minGap: Int): Boolean {
            if (selected.size >= k) return false
            if (candidate.index == onePick.index) return false
            if (TextSegmenter.similarity(gramsOf(candidate), gramsOf(onePick)) > 0.8) return false
            // 同一个人物已经占满 PERSON_CAP 条时先让位给别的人物，
            // 但要点还不到三分之二时不能挑食，否则宁滥勿缺
            val mine = ownersOf(candidate)
            if (mine.isNotEmpty() && selected.size < k * 2 / 3) {
                val saturated = mine.all { person ->
                    selected.count { ownersOf(it).contains(person) } >= PERSON_CAP
                }
                if (saturated) return false
            }
            for (chosen in selected) {
                if (TextSegmenter.similarity(gramsOf(candidate), gramsOf(chosen)) > 0.5) return false
                if (Math.abs(chosen.index - candidate.index) < minGap) return false
            }
            selected.add(candidate)
            return true
        }

        for (candidate in scored) {
            if (selected.size >= k) break
            if (candidate.score <= 0) break
            take(candidate, gap)
        }
        if (selected.size < k) {
            for (candidate in scored) {
                if (selected.size >= k) break
                if (candidate.score <= 0) break
                take(candidate, maxOf(1, gap / 2))
            }
        }
        if (selected.size < k) {
            for (candidate in scored) {
                if (selected.size >= k) break
                if (candidate.score <= 0) break
                take(candidate, 1)
            }
        }
        if (selected.isEmpty()) {
            // 兜底：全部被去重规则挡掉时（例如整章都是重复句），至少给一条，
            // 但仍要与已选的做相似度比较，避免同一句话重复占位。
            for (candidate in scored) {
                if (candidate.index == onePick.index) continue
                if (selected.any {
                        TextSegmenter.similarity(gramsOf(candidate), gramsOf(it)) > 0.5
                    }
                ) continue
                selected.add(candidate)
                if (selected.size >= k) break
            }
            if (selected.isEmpty()) selected.add(onePick)
        }
        selected.sortBy { it.index }

        val oneLine = TextSegmenter.clip(onePick.text, 44)
        return Picked(oneLine, selected.map { it.text })
    }

    /** 疑问句：目录里的一行摘要要交代事件，不是抛出问题 */
    private fun isQuestion(text: String): Boolean {
        val tail = text.trimEnd().trimEnd('”', '」', '』', '’', '"', '\'')
        return tail.endsWith('？') || tail.endsWith('?')
    }

    /** 引号内文字占比：整句都是对白的不适合当一句话摘要 */
    private fun quoteRatio(text: String): Double {
        var quoted = 0
        for (match in quotePairs.findAll(text)) quoted += match.value.length
        return if (text.isEmpty()) 0.0 else quoted.toDouble() / text.length
    }
}
