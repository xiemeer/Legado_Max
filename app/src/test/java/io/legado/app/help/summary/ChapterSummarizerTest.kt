package io.legado.app.help.summary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 梗概算法的核心契约。
 *
 * 这里锁的不是「摘要好不好看」，而是几条会直接影响线上表现的边界：
 * 分句不能把句子切碎、引号必须配对、空/短正文要有兜底、要点不能重复堆叠。
 */
class ChapterSummarizerTest {

    private val sample = """
        第一章 出山

        清晨的山雾还没散，韩立已经把药篓背在了肩上。
        他沿着石阶往下走，脚下的青苔滑得很，每一步都要扶一下旁边的老松。
        走到半山腰时，他忽然停住，看见山道尽头站着一个人。
        那人穿着青布长衫，手里提着一柄没有剑鞘的铁剑，正低头看着地上的血迹。
        「你是谁？」韩立握紧了药锄，退后半步。
        青衫人抬起头，露出一张苍白得没有血色的脸，淡淡道：「路过的人。」
        韩立不信，这条山道只有七里铺的人才知道，外人根本进不来。
        他想起昨夜村里的狗叫了整整一宿，心里忽然发凉。
        青衫人没有再多说，抬脚往山上走去，血顺着他的袖口滴在石阶上。
        韩立站在原地，直到那人的背影消失在雾里，才发觉自己的后背已经湿透。
        他咬了咬牙，转身朝山下跑去，药篓在背后一下一下地撞着腰。
        这一跑，他再没回头。
    """.trimIndent()

    @Test
    fun `generates one line and points for normal chapter`() {
        val result = ChapterSummarizer.summarize(sample)
        assertTrue("一句话不能为空", result.oneLine.isNotEmpty())
        assertTrue("要点不能为空", result.points.isNotEmpty())
        assertTrue("要点应有 3 条以上，实际 ${result.points.size}", result.points.size >= 3)
        // 字数按汉字计（纯图片章节要判成空正文），样本约 240 个汉字
        assertTrue("汉字数应大于 200，实际 ${result.charCount}", result.charCount > 200)
    }

    @Test
    fun `points are capped at ten and never blank`() {
        val long = buildString {
            repeat(60) { index ->
                append("第${index}件事发生在山道上，他握紧手里的铁剑，转身看向身后的黑影。")
            }
        }
        val result = ChapterSummarizer.summarize(long)
        assertTrue("要点不超过 10 条，实际 ${result.points.size}", result.points.size <= 10)
        assertTrue(result.points.none { it.isBlank() })
    }

    @Test
    fun `extracts people from speech anchors`() {
        val result = ChapterSummarizer.summarize(sample)
        assertTrue("应能抽出韩立，实际 ${result.people}", result.people.contains("韩立"))
    }

    @Test
    fun `keeps keywords away from people names`() {
        val result = ChapterSummarizer.summarize(sample)
        for (keyword in result.keywords) {
            for (person in result.people) {
                assertFalse(
                    "关键词 $keyword 与人物 $person 重复",
                    keyword.contains(person) || person.contains(keyword),
                )
            }
        }
    }

    @Test
    fun `quotes are always balanced`() {
        val text = "「你来了。」他说完就转身走了，留下一句没头没尾的话：「山下的路，封了。"
        val result = ChapterSummarizer.summarize(text)
        val all = result.points + result.oneLine
        for (sentence in all) {
            val open = sentence.count { it == '“' || it == '「' || it == '『' }
            val close = sentence.count { it == '”' || it == '」' || it == '』' }
            assertEquals("引号不配对：$sentence", open, close)
        }
    }

    @Test
    fun `falls back to opening text when chapter has no usable sentence`() {
        val result = ChapterSummarizer.summarize("嗯。\n啊。\n哦。\n好。")
        assertTrue("短章也要给出一句话", result.oneLine.isNotEmpty())
        assertTrue("短章也要给出一条要点", result.points.isNotEmpty())
    }

    @Test
    fun `long sentence is split into readable clauses`() {
        val oneLong = "他沿着石阶一路往下走，脚下的青苔滑得很，每走一步都要扶一下旁边的老松，" +
            "而山雾越来越浓，到了半山腰时已经看不清三丈以外的路，只能听见远处传来的水声，" +
            "那声音忽远忽近，像是有人在溪边敲着石头，又像是有人在低声念着什么古怪的咒语，" +
            "他停下脚步，把药篓放在石阶上，侧着耳朵听了很久，却什么也没有听出来，" +
            "等到雾气稍稍散开一些，他才发现山道两侧的松树上都系着一根褪色的红绳，" +
            "那些红绳被雨水浸得发黑，在风里轻轻地晃，看上去像是谁在很久以前留下的记号，" +
            "他伸手想解开其中一根，指尖刚碰到绳子，就听见身后传来一声极轻的咳嗽。"
        assertTrue("样本本身要超过 220 字，实际 ${oneLong.length}", oneLong.length > 220)
        val sentences = TextSegmenter.splitSentences(oneLong)
        assertTrue("长句应被切开，实际 ${sentences.size} 段", sentences.size >= 2)
        assertTrue(
            "每段都不该超过 100 字，实际 ${sentences.map { it.length }}",
            sentences.all { it.length <= 100 },
        )
    }

    @Test
    fun `deduplicates near identical points`() {
        val repeated = buildString {
            repeat(12) {
                append("韩立握紧药锄退后半步，看着山道尽头那个人，心里忽然发凉。")
            }
        }
        val result = ChapterSummarizer.summarize(repeated)
        assertEquals("重复内容只应留一条", 1, result.points.size)
    }

    @Test
    fun `strips verb modifier glued to person name`() {
        // 「惊道」「询问道」都会让锚点把动词修饰字吞进人名，线上曾出现「宋书航询」35 次
        val text = buildString {
            repeat(4) {
                append("宋书航惊道：“这不太对劲。”")
                append("宋书航询问道：“真的没人知道吗？”")
                append("白尊者微笑道：“随你。”")
                append("白尊者心中暗道：“罢了。”")
            }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("应抽出宋书航，实际 ${result.people}", result.people.contains("宋书航"))
        assertTrue("应抽出白尊者，实际 ${result.people}", result.people.contains("白尊者"))
        assertFalse(
            "人名不该带动词尾字，实际 ${result.people}",
            result.people.any { it.endsWith("询") || it.endsWith("惊") || it.endsWith("微") },
        )
        assertFalse(
            "人名不该带部位词，实际 ${result.people}",
            result.people.any { it.endsWith("心中") },
        )
    }

    @Test
    fun `drops truncated prefix fragments from keywords`() {
        // 「一号群」只在「九洲一号群」里出现，属于同一实体的截断，展示时只留长词
        val text = buildString {
            repeat(6) {
                append("北河散人摇头道：“还是先回一趟九洲一号群吧。”")
                append("他把九洲一号群里那些消息又翻来覆去看了很久。")
                append("最后九洲一号群里还是没人接他的话。")
            }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("应保留完整称谓，实际 ${result.keywords}", result.keywords.contains("九洲一号群"))
        assertFalse(
            "不该留下截断的碎片，实际 ${result.keywords}",
            result.keywords.any { word ->
                word != "九洲一号群" &&
                    (("九洲一号群".startsWith(word) || "九洲一号群".endsWith(word)))
            },
        )
    }

    @Test
    fun `drops repeated sound words from keywords`() {        val text = buildString {
            repeat(10) {
                append("手扶拖拉机突突突地吼着，黑烟轰轰轰地往外冒。")
                append("宋书航捂住耳朵，还是能听见突突突的动静。")
                append("白尊者却很享受，说这声音轰轰轰才有意思。")
            }
        }
        val result = ChapterSummarizer.summarize(text)
        assertFalse(
            "拟声叠词不该进关键词，实际 ${result.keywords}",
            result.keywords.any { it.length <= 3 && it.all { c -> c == it.first() } },
        )
    }

    @Test
    fun `merges dangling attribution sentence into the quote`() {
        // 引号里的问号会把「宋书航转过头来……道。」切出来，单独成条读起来没头没尾
        val text = "“白前辈，来个隐形法术可好？”宋书航转过头来，对玩得很嗨的白尊者道。\n" +
            "他实在是受不了众人的目光了，那些目光犹如万箭向他射来。\n"
        val sentences = TextSegmenter.splitSentences(text)
        assertTrue(
            "问句应与归属句合并，实际 $sentences",
            sentences.any { it.contains("隐形法术") && it.contains("宋书航转过头来") },
        )
        assertTrue(
            "不该留下悬空的归属句，实际 $sentences",
            sentences.none { it.length < 32 && it.endsWith("道。") },
        )
    }

    @Test
    fun `finds names that only appear in narration`() {
        // 人名大多不在「XX道」这种锚点里，而是叙述句的主语位
        val text = buildString {
            repeat(4) { append("宋书航伸手拿起桌上的手机，看了一眼屏幕。") }
            repeat(3) { append("宋书航保持着潜水状态，绝对不发言。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("叙述句里的人名也要认出来，实际 ${result.people}", result.people.contains("宋书航"))
    }

    @Test
    fun `keeps names out of keywords`() {
        val text = buildString {
            repeat(4) { append("北河散人笑道：“此事不妥。”") }
            repeat(3) { append("北河散人摇头，把铜卦仙师的话又想了想。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("应认出称谓结尾的人名，实际 ${result.people}", result.people.contains("北河散人"))
        assertFalse(
            "人名不该同时出现在关键词里，实际 ${result.keywords}",
            result.keywords.any { it.contains("北河散人") || "北河散人".contains(it) },
        )
    }

    @Test
    fun `uses known names as prior`() {
        // 只有叙述句、没有锚点时，靠前面章节累积的人名表补召回
        val text = buildString {
            repeat(3) { append("韩立望着远处的云雾，山道上没有别人。") }
        }
        val alone = ChapterSummarizer.summarize(text)
        assertFalse("没有先验时不该凭空认出两字名，实际 ${alone.people}", alone.people.contains("韩立"))
        val withPrior = ChapterSummarizer.summarize(text, knownNames = setOf("韩立"))
        assertTrue("给了先验就应该认出来，实际 ${withPrior.people}", withPrior.people.contains("韩立"))
    }

    @Test
    fun `merges name fragments into the full name`() {
        val target = HashSet<String>()
        CharacterExtractor.mergeNames(target, listOf("宋书"))
        CharacterExtractor.mergeNames(target, listOf("宋书航"))
        assertTrue("碎片要能补全成全名，实际 $target", target.contains("宋书航"))
        CharacterExtractor.mergeNames(target, listOf("宋书航突然"))
        assertFalse("多粘一个字的变体不该进人名表，实际 $target", target.contains("宋书航突然"))
        val withJunk = HashSet<String>()
        CharacterExtractor.mergeNames(withJunk, listOf("羽柔子"))
        CharacterExtractor.mergeNames(withJunk, listOf("皮羽柔子"))
        assertFalse("前面多粘一个字的变体不该进人名表，实际 $withJunk", withJunk.contains("皮羽柔子"))
        assertTrue("原有的人名要留下，实际 $withJunk", withJunk.contains("羽柔子"))
    }

    @Test
    fun `ignores manner adverb before speech verb`() {
        // 「一脸严肃道」的主语被省略了，抓到的是状语，线上曾把「严肃」当人名 156 章
        val text = buildString {
            repeat(5) { append("他一脸严肃道：“此事还需从长计议。”") }
            repeat(3) { append("韩立看着山道，没有说话。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertFalse(
            "神态状语不该当人名，实际 ${result.people}",
            result.people.contains("严肃"),
        )
    }

    @Test
    fun `ignores cultivation rank titles`() {
        // 「七品尊者」是等级称谓，与真名「七修尊者」只差一个字
        val text = buildString {
            repeat(4) { append("这是一位七品尊者，实力远超常人。") }
            repeat(3) { append("那位六品真君只是淡淡看了一眼。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertFalse(
            "品阶称谓不该当人名，实际 ${result.people}",
            result.people.any { name ->
                name.startsWith("七品") || name.startsWith("六品")
            },
        )
    }

    @Test
    fun `recognizes surname-less names in subject position`() {
        // 「庆尘」既不是百家姓开头也没有称谓结尾，只能靠主语位认出来
        val text = buildString {
            repeat(4) { append("庆尘坐在床上，低头看了一眼手机。") }
            repeat(3) { append("庆尘走到胡同口，看着雨棚下下棋的老头。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("主语位的主角要认出来，实际 ${result.people}", result.people.contains("庆尘"))
    }

    @Test
    fun `does not use a question as the one line`() {
        val text = buildString {
            repeat(6) { append("镇天王究竟是怎么知道张涛有前途的？") }
            repeat(2) { append("方平把茶碗放下，起身走出了屋子。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("一句话不能为空", result.oneLine.isNotEmpty())
        assertFalse("疑问句不该当一句话，实际 ${result.oneLine}", result.oneLine.trimEnd().endsWith("？"))
    }

    @Test
    fun `drops the possessive prefix in front of a name`() {
        // 乡土/家庭题材里「咱家果儿」「我家果儿」比正式称呼还多；
        // 锚点会从第二个字起再匹配一次，于是「家」被当成姓氏，出来一个「家果儿」
        val text = buildString {
            repeat(3) { append("咱家果儿道：「我不嫁。」") }
            repeat(2) { append("我家果儿笑道：「哥，你回来了。」") }
            repeat(3) { append("媒人站在灶房门口，咱家果儿躲在里面不肯出来。") }
        }
        val result = ChapterSummarizer.summarize(text)
        assertTrue("应认出果儿，实际 ${result.people}", result.people.contains("果儿"))
        assertTrue(
            "不能带「家」这类所属前缀，实际 ${result.people}",
            result.people.none { it.contains("家果") },
        )
    }

    @Test
    fun `drops family collective nouns`() {
        // 家族的合称指的是「一群人」，不是某个人；职位称呼（管家 / 舵主）仍指代具体某人，要留着
        val text = buildString {
            repeat(3) { append("王家老者道：「此事需从长计议。」") }
            repeat(3) { append("自家少爷道：「不必了。」") }
            repeat(3) { append("王家众人道：「都听家主的。」") }
            repeat(3) { append("王管家道：「车已经备好了。」") }
        }
        val result = ChapterSummarizer.summarize(text)
        for (bad in listOf("王家老者", "自家少爷", "王家众人", "王家", "老者", "众人")) {
            assertFalse("$bad 不是人名，实际 ${result.people}", result.people.contains(bad))
        }
        assertTrue("姓 + 职位仍是有效称呼，实际 ${result.people}", result.people.contains("王管家"))
    }

    @Test
    fun `counts only chinese characters as body`() {
        // 图片站的正文就是一堆 img 标签，按字符数能过百，按汉字数是 0
        val html = buildString {
            repeat(6) { append("<img src=\"https://example.com/a.jpg\">\n") }
        }
        val result = ChapterSummarizer.summarize(html)
        assertTrue(
            "纯图片章节应判成空正文，实际 ${result.charCount}",
            result.charCount < ChapterSummarizer.MIN_BODY_CHARS,
        )
    }
}
