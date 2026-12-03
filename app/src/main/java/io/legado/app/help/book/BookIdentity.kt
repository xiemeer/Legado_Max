package io.legado.app.help.book

import io.legado.app.data.entities.Book

/**
 * 书籍身份规则。
 *
 * books 表的唯一索引是 (name, author, origin)：
 * 同名同作者但来源不同的书（例如本地 TXT 与某个书源里的同名书）是两条独立条目，
 * 各自持有章节、进度、封面、分组等数据；bookUrl 仍是主键，bookUrl 相同必然是同一行。
 *
 * 这里集中放纯规则与迁移 SQL，便于 JVM 单测固定行为。
 */
object BookIdentity {

    const val KEY_SEPARATOR = "\u0000"

    /** 旧索引：只认 (name, author)，会让同名不同来源的书互相覆盖 */
    const val LEGACY_INDEX_NAME = "index_books_name_author"

    /** 新索引：加入 origin，支持多来源共存 */
    const val INDEX_NAME = "index_books_name_author_origin"

    val INDEX_COLUMNS = listOf("name", "author", "origin")

    fun key(name: String, author: String, origin: String): String =
        "$name$KEY_SEPARATOR$author$KEY_SEPARATOR$origin"

    fun key(book: Book): String = key(book.name, book.author, book.origin)

    /** 同一条目：主键相同，或唯一索引三列相同 */
    fun isSameEntry(a: Book, b: Book): Boolean =
        a.bookUrl == b.bookUrl || key(a) == key(b)

    /**
     * 缓存恢复时需要补回的书。
     *
     * 与旧实现 `it.bookUrl == book.bookUrl || it.name == book.name` 的区别：
     * 只比书名会把「同名不同作者」「同名不同来源」误判成已存在，导致本地与网络同名书少恢复一份。
     */
    fun missing(cached: List<Book>, existing: List<Book>): List<Book> {
        if (cached.isEmpty() || existing.isEmpty()) return cached
        val urls = existing.mapTo(HashSet()) { it.bookUrl }
        val keys = existing.mapTo(HashSet()) { key(it) }
        return cached.filter { it.bookUrl !in urls && key(it) !in keys }
    }

    /** 是否来自网络书源（http/https）。本地文件与 WebDAV 不算 */
    fun isWebOrigin(origin: String): Boolean =
        origin.startsWith("http://", ignoreCase = true) ||
            origin.startsWith("https://", ignoreCase = true)

    /**
     * 「按书名作者添加书籍」时的去重判断。
     *
     * 只把同名同作者的网络书视为已存在：本地书、WebDAV 书不阻断再次从书源添加，
     * 否则本地书会挡住同名的网络书，与多来源共存相冲突。
     */
    fun hasWebEntry(books: List<Book>, name: String, author: String): Boolean =
        books.any { it.name == name && it.author == author && isWebOrigin(it.origin) }

    /**
     * 迁移前清理重复行时，挑出应删除的条目。
     *
     * 正常库不可能出现重复（旧唯一索引已经保证 (name, author) 唯一），
     * 这里是防御：万一存在，同一 (name, author, origin) 只保留阅读时间最新的一条，
     * 时间相同则按 bookUrl 取较大者，保证结果确定。
     */
    fun duplicatesToDrop(rows: List<Book>): List<Book> {
        val keepIndex = LinkedHashMap<String, Int>()
        rows.forEachIndexed { index, row ->
            val key = key(row)
            val current = keepIndex[key]
            if (current == null) {
                keepIndex[key] = index
            } else if (isPreferred(row, rows[current])) {
                keepIndex[key] = index
            }
        }
        val keep = keepIndex.values.toHashSet()
        return rows.filterIndexed { index, _ -> index !in keep }
    }

    private fun isPreferred(a: Book, b: Book): Boolean =
        a.durChapterTime > b.durChapterTime ||
            (a.durChapterTime == b.durChapterTime && a.bookUrl > b.bookUrl)

    // ---------------- 迁移 SQL（DatabaseMigrations 与本文件的单测共用） ----------------

    fun dropLegacyIndexSql(): String = "DROP INDEX IF EXISTS `$LEGACY_INDEX_NAME`"

    fun createUniqueIndexSql(): String =
        "CREATE UNIQUE INDEX IF NOT EXISTS `$INDEX_NAME` ON `books` " +
            INDEX_COLUMNS.joinToString(prefix = "(", postfix = ")") { "`$it`" }

    fun countDuplicatesSql(): String =
        "SELECT count(*) FROM (SELECT 1 FROM `books` GROUP BY " +
            INDEX_COLUMNS.joinToString { "`$it`" } +
            " HAVING count(*) > 1)"

    /** 与 [duplicatesToDrop] 同一规则：保留阅读时间最新的一条，同时间取 bookUrl 较大者 */
    fun dropDuplicatesSql(): String {
        val match = INDEX_COLUMNS.joinToString(" AND ") { "k.`$it` = `books`.`$it`" }
        return "DELETE FROM `books` WHERE EXISTS (" +
            "SELECT 1 FROM `books` AS k WHERE $match AND (" +
            "k.`durChapterTime` > `books`.`durChapterTime` OR " +
            "(k.`durChapterTime` = `books`.`durChapterTime` AND k.`bookUrl` > `books`.`bookUrl`)" +
            "))"
    }
}
