package io.legado.app.ui.main.bookshelf

import io.legado.app.data.dao.BookShelfDisplay
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookTagHelper

/**
 * 书架「按标签搜索」的关键词解析与匹配。
 *
 * 背景：书架的二级标签栏只能筛「自定义标签（customTag）」与「智能标签（未读/在读…）」，
 * 书源在详情页抓到的来源标签（[BookShelfDisplay.kind]，形如「玄幻,热血」）从来没有参与过筛选，
 * 用户在书架里无法用「玄幻」这类标签找书。这里把 kind 一并纳入匹配范围。
 *
 * 书架主页用的是 Room 投影 [BookShelfDisplay]，书架管理界面用的是 [Book] 实体，
 * 两者都委托给同一个 [matches] 通用重载，保证同一关键词在两个界面得到一致结果。
 *
 * 匹配口径（多个关键词之间是「与」关系，全部命中才保留）：
 * - 书名 / 作者 / 附加字段：包含关键词即命中，不区分大小写；
 * - 自定义标签 / 来源标签：按标签分隔符切开后，任一标签**包含**关键词即命中。
 *   用包含而不是整词相等，是因为用户输入「玄」期望能搜到「玄幻」，这更符合搜索直觉；
 * - 地址字段（书源地址 / 书籍地址 / 目录地址）：先去掉协议头、查询串、尾斜杠再比较，
 *   双向包含都算命中。这样输入「https://a.com」能筛出该源的所有书，
 *   输入「https://a.com/book/12」也能定位到具体那本，便于选中后批量改地址。
 */
internal object BookshelfTagSearch {

    /**
     * 一级分隔符：空白、中英文逗号、顿号、分号、竖线。
     * 与 [BookTagHelper] 的分隔口径一致，只差一个「/」——斜杠要留给地址，见 [parse]。
     */
    private val coarseSplitter = Regex("[\\s,，;；、|]+")

    /** 带协议头的完整地址，如 https://www.a.com/book/12 */
    private val schemeUrl = Regex("^[a-zA-Z][a-zA-Z0-9+.\\-]*://\\S+$")

    /** 不带协议头的域名（可带端口与路径），如 www.a.com、a.com:8080/book */
    private val bareUrl = Regex("^(?:[\\w-]+\\.)+[a-zA-Z]{2,}(?::\\d+)?(?:/\\S*)?$")

    /**
     * 把输入框内容拆成去重后的关键词列表；空白输入返回空列表，代表不筛选。
     *
     * 斜杠既是标签分隔符（「玄幻/热血」），也是地址的一部分。整段像地址时不再按斜杠拆，
     * 否则「https://www.a.com/book」会变成「https:」「www.a.com」「book」三个关键词，
     * 「book」几乎不可能出现在书源地址里，用户就会觉得「按地址搜不到书」。
     */
    fun parse(key: String?): List<String> = key.orEmpty()
        .trim()
        .split(coarseSplitter)
        .flatMap { part ->
            val text = part.trim()
            when {
                text.isEmpty() -> emptyList()
                looksLikeAddress(text) -> listOf(text)
                else -> text.split('/')
            }
        }
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .distinct()

    /**
     * 通用匹配。关键词为空时直接返回 true，调用方无需额外判空。
     *
     * @param extraFields 调用方额外要参与匹配的文本。书架管理界面用它保留原有的
     *   书源名 / 简介，避免换成标签匹配后这几项反而搜不到了。
     * @param addressFields 地址型字段（书源地址、书籍地址、目录地址）。用 [addressMatches]
     *   比较，允许「少写域名后的路径」或「多写路径」两种输入方向。
     */
    fun matches(
        name: String,
        author: String,
        customTag: String?,
        kind: String?,
        keywords: List<String>,
        extraFields: List<String?> = emptyList(),
        addressFields: List<String?> = emptyList(),
    ): Boolean {
        if (keywords.isEmpty()) return true
        // 标签解析是这本书里最贵的一步，用 lazy 保证「书名已命中」时不做无谓解析
        val tagWords by lazy(LazyThreadSafetyMode.NONE) {
            (BookTagHelper.parse(customTag) + BookTagHelper.parse(kind))
                .map { it.lowercase() }
        }
        return keywords.all { keyword ->
            val kw = keyword.lowercase()
            name.contains(kw, ignoreCase = true) ||
                author.contains(kw, ignoreCase = true) ||
                tagWords.any { it.contains(kw) } ||
                extraFields.any { it?.contains(kw, ignoreCase = true) == true } ||
                addressFields.any { addressMatches(it, kw) }
        }
    }

    /** 书架主页：Room 投影 [BookShelfDisplay]。 */
    fun matches(display: BookShelfDisplay, keywords: List<String>): Boolean =
        matches(display.name, display.author, display.customTag, display.kind, keywords)

    /**
     * 书架管理界面：[Book] 实体。
     *
     * 除标签外还带上书源名 / 简介（原先由 Book.contains 覆盖，换成标签匹配后不能丢），
     * 以及书源地址 / 书籍地址 / 目录地址——后者是「按书源筛一批书，再批量改地址」的入口。
     */
    fun matches(book: Book, keywords: List<String>): Boolean =
        matches(
            book.name,
            book.author,
            book.customTag,
            book.kind,
            keywords,
            extraFields = listOf(book.originName, book.intro),
            addressFields = listOf(book.origin, book.bookUrl, book.tocUrl),
        )

    private fun looksLikeAddress(text: String): Boolean =
        schemeUrl.matches(text) || bareUrl.matches(text)

    /**
     * 地址归一：小写、去协议头、去查询串与锚点、去尾斜杠。
     * origin 通常只有域名，bookUrl 带完整路径，只有归一后才能互相比较。
     */
    private fun canonicalAddress(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        var result = text.lowercase()
        result = result.substringAfter("://", result)
        result = result.substringBefore('#').substringBefore('?')
        return result.trimEnd('/').ifEmpty { null }
    }

    /** 地址匹配：书源地址与输入互为前缀都算命中，容忍用户多写或少写路径。 */
    private fun addressMatches(address: String?, keyword: String): Boolean {
        val addr = canonicalAddress(address) ?: return false
        val kw = canonicalAddress(keyword) ?: return false
        return addr.contains(kw) || kw.contains(addr)
    }
}
