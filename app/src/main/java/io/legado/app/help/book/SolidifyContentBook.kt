package io.legado.app.help.book

import io.legado.app.data.entities.Book

/**
 * 给内容处理造一份只用于本次固化的书配置。
 *
 * [ContentProcessor.getContent] 内部还会再和 book.getUseReplaceRule()/getReSegment()
 * 取交集，因此只在调用处传 useReplace/reSegment 并不总能生效。这里在副本上覆盖
 * 这两个开关，让确认页看到的状态与实际写入的正文一致；原书实体不受影响。
 */
fun Book.withSolidifyContentOptions(useReplace: Boolean, reSegment: Boolean): Book {
    if (getUseReplaceRule() == useReplace && getReSegment() == reSegment) return this
    return copy(
        readConfig = config.copy(
            useReplaceRule = useReplace,
            reSegment = reSegment,
        ),
    )
}
