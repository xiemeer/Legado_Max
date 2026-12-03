package io.legado.app.help.book

/**
 * 书架 / 书架管理页的排序纯逻辑。
 *
 * 排序值语义（与 `arrays.xml` 的 `book_sort` 顺序对应，Spinner 选中位置 - 1）：
 * -1 跟随全局；0 阅读时间降序；1 更新时间降序；2 书名升序；3 手动；4 综合；5 作者升序；
 * 6 阅读时间升序；7 更新时间升序；8 书名降序。
 *
 * 抽成纯函数的原因：书架与书架管理页原本各写一份 `when (bookSort)`，容易改一处漏一处，
 * 而且中文名比较依赖 Android 的 Collator，无法直接做 JVM 单测。这里把「比较器」作为参数
 * 传入，生产环境传 `cnCompare`，单测传普通字符串比较，排序逻辑本身即可独立验证。
 */
object BookSortEngine {

    const val DEFAULT = -1
    const val READ_TIME_DESC = 0
    const val UPDATE_TIME_DESC = 1
    const val NAME_ASC = 2
    const val MANUAL = 3
    const val COMPREHENSIVE = 4
    const val AUTHOR_ASC = 5
    const val READ_TIME_ASC = 6
    const val UPDATE_TIME_ASC = 7
    const val NAME_DESC = 8

    /** 排序所需的键，避免让纯函数依赖 Room 实体 */
    data class SortKey(
        val name: String,
        val author: String,
        val order: Int,
        val durChapterTime: Long,
        val latestChapterTime: Long,
    )

    /**
     * 按 [bookSort] 排序。未知值回落到「阅读时间降序」，与数据库默认 SQL 一致。
     *
     * 所有分支都用稳定排序（Kotlin 的 sortedBy / sortedWith 均为稳定排序），
     * 同一时间戳的多本书保持数据库返回的相对顺序，不会在每次刷新时抖动。
     */
    fun <T> sort(
        list: List<T>,
        bookSort: Int,
        keyOf: (T) -> SortKey,
        nameCompare: (String, String) -> Int,
        authorCompare: (String, String) -> Int,
    ): List<T> = when (bookSort) {
        UPDATE_TIME_DESC -> list.sortedByDescending { keyOf(it).latestChapterTime }
        NAME_ASC -> list.sortedWith { a, b -> nameCompare(keyOf(a).name, keyOf(b).name) }
        MANUAL -> list.sortedBy { keyOf(it).order }
        COMPREHENSIVE -> list.sortedByDescending {
            val key = keyOf(it)
            maxOf(key.latestChapterTime, key.durChapterTime)
        }

        AUTHOR_ASC -> list.sortedWith { a, b ->
            authorCompare(keyOf(a).author, keyOf(b).author)
        }

        READ_TIME_ASC -> list.sortedBy { keyOf(it).durChapterTime }
        UPDATE_TIME_ASC -> list.sortedBy { keyOf(it).latestChapterTime }
        NAME_DESC -> list.sortedWith { a, b -> nameCompare(keyOf(b).name, keyOf(a).name) }
        // 0 与未知值：按阅读时间降序，与 flowShelfByGroup / flowByGroup 的 SQL 默认一致
        else -> list.sortedByDescending { keyOf(it).durChapterTime }
    }
}
