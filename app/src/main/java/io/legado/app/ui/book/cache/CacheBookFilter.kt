package io.legado.app.ui.book.cache

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.book.isLocal

/**
 * 缓存导出界面的书籍可见性规则。
 *
 * 这个界面原本只关心网络书的下载缓存，因此把本地书一概过滤；但导出链路本身
 * 支持本地书（列表项会显示「本地书籍」标签并隐藏下载按钮），所以在本地分组
 * 下应当放行，让用户能把本地 TXT 重新导出并备份到 WebDAV。
 */
object CacheBookFilter {

    /**
     * 返回当前分组在缓存导出界面中可见的书。
     *
     * 仅本地分组放行本地书，其他分组维持原有过滤，避免「导出全部」误伤本地书。
     */
    fun visibleBooks(books: List<Book>, groupId: Long): List<Book> =
        if (groupId == BookGroup.IdLocal || groupId == BookGroup.IdLocalNone) {
            books
        } else {
            books.filter { !it.isLocal }
        }
}
