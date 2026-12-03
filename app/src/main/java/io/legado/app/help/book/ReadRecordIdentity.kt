package io.legado.app.help.book

import io.legado.app.data.entities.Book

/**
 * 旧数据回填 bookUrl 的规则。
 *
 * 书签与阅读记录在旧版本里只按「书名 + 作者」归属，数据库升到「多来源共存」之后，
 * 同名同作者可能对应多本书，必须补出 bookUrl 才能把数据挂回具体的书。
 *
 * 匹配顺序：
 * 1. 同名同作者 —— 取最近阅读的那本（durChapterTime 最大，相同则取 bookUrl 较大者）；
 * 2. 只有同名 —— 同上；
 * 3. 都匹配不到（书已删除）—— 用 `legacy:` 前缀的合成键，保证主键仍唯一、数据不丢。
 *
 * 与 DatabaseMigrations 里的回填 SQL 保持同一口径。
 */
object ReadRecordIdentity {

    const val LEGACY_PREFIX = "legacy:"

    fun legacyKey(name: String, author: String): String = "$LEGACY_PREFIX$name|$author"

    fun isLegacy(bookUrl: String): Boolean = bookUrl.startsWith(LEGACY_PREFIX)

    fun resolveBookUrl(name: String, author: String, books: List<Book>): String {
        if (books.isEmpty()) return legacyKey(name, author)
        val sameIdentity = books.filter { it.name == name && it.author == author }
        if (sameIdentity.isNotEmpty()) return pickNewest(sameIdentity).bookUrl
        val sameName = books.filter { it.name == name }
        if (sameName.isNotEmpty()) return pickNewest(sameName).bookUrl
        return legacyKey(name, author)
    }

    /** 与 SQL `ORDER BY durChapterTime DESC, bookUrl DESC LIMIT 1` 等价 */
    private fun pickNewest(books: List<Book>): Book =
        books.maxWith(
            compareBy<Book> { it.durChapterTime }.thenBy { it.bookUrl },
        )
}
