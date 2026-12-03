package io.legado.app.data.repository

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.domain.model.TxtReplaceCommitResult
import io.legado.app.domain.model.TxtReplaceDocument
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.TxtReplaceEngine
import io.legado.app.help.book.getLocalUri
import io.legado.app.help.book.isLocalTxt
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.localBook.TextFile
import io.legado.app.utils.EncodingDetect
import io.legado.app.utils.Utf8BomUtils
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.isContentScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

/**
 * 本地 TXT 整文件查找/替换的数据访问层。
 *
 * 负责四件事：读全文（含编码与 BOM 还原）、预览、备份并写回、通知阅读页重载。
 * UI 只拿到 [TxtReplaceDocument] / 预览结果，不接触 [Book] 实体。
 *
 * ## 为什么缓存正文
 * 预览与保存各需要一个全文对象，10MB 的书重复解码既慢又费内存；缓存以
 * 「书 + 最后修改时间」为键，外部改动文件后自动失效。
 *
 * ## 为什么保存后要重载目录
 * 替换会改变字符数，章节的字节区间全部偏移；只刷新正文而不重算目录，后续章节会从
 * 错误的偏移切开。因此保存后清缓存 → 置 latestChapterTime=0 → 由阅读页重新解析目录。
 */
class TxtReplaceRepository {

    private data class CachedDocument(
        val bookUrl: String,
        val lastModified: Long,
        val charset: Charset,
        val hasBom: Boolean,
        val sizeBytes: Long,
        val text: String,
    )

    private var cache: CachedDocument? = null

    suspend fun open(bookUrl: String): TxtReplaceDocument = withContext(Dispatchers.IO) {
        val book = requireBook(bookUrl)
        val doc = loadDocument(book)
        TxtReplaceDocument(
            bookUrl = book.bookUrl,
            bookName = book.name,
            fileName = book.originName.ifBlank { book.name },
            filePath = book.getLocalUri().toString(),
            charsetName = doc.charset.name(),
            sizeBytes = doc.sizeBytes,
        )
    }

    suspend fun preview(
        bookUrl: String,
        find: String,
        replacement: String,
        options: TxtReplaceEngine.Options,
        limit: Int = 50,
    ): TxtReplaceEngine.Preview = withContext(Dispatchers.IO) {
        val book = requireBook(bookUrl)
        val doc = loadDocument(book)
        TxtReplaceEngine.preview(doc.text, find, replacement, options, limit)
    }

    /** 零命中时分析输入与原文的差异（复用 [loadDocument] 缓存，不重复解码） */
    suspend fun diagnose(
        bookUrl: String,
        find: String,
        options: TxtReplaceEngine.Options,
    ): TxtReplaceEngine.Diagnostic = withContext(Dispatchers.IO) {
        val doc = loadDocument(requireBook(bookUrl))
        TxtReplaceEngine.diagnose(doc.text, find, options)
    }

    /**
     * 应用替换并写回原文件。
     *
     * 调用方需保证 [find] 非空（预览阶段已校验）；无命中时不写文件，直接返回 0。
     */
    suspend fun commit(
        bookUrl: String,
        find: String,
        replacement: String,
        options: TxtReplaceEngine.Options,
    ): TxtReplaceCommitResult = withContext(Dispatchers.IO) {
        val book = requireBook(bookUrl)
        val doc = loadDocument(book)
        val replacedCount = TxtReplaceEngine.preview(doc.text, find, replacement, options, limit = 0).total
        if (replacedCount == 0) {
            return@withContext TxtReplaceCommitResult(0, null, false)
        }
        val newText = TxtReplaceEngine.replaceAll(doc.text, find, replacement, options)
        val backupPath = backup(book)
        writeBack(book, encode(newText, doc.charset, doc.hasBom))
        cache = null
        val refreshed = refreshReader(book)
        TxtReplaceCommitResult(replacedCount, backupPath, refreshed)
    }

    private fun requireBook(bookUrl: String): Book {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw IOException("书籍不存在，可能已被删除")
        if (!book.isLocalTxt) throw IOException("只有本地 TXT 书籍支持整文件替换")
        return book
    }

    private fun loadDocument(book: Book): CachedDocument {
        val lastModified = LocalBook.getLastModified(book).getOrDefault(0L)
        cache?.takeIf { it.bookUrl == book.bookUrl && it.lastModified == lastModified }?.let {
            return it
        }
        val bytes = LocalBook.getBookInputStream(book).use { it.readBytes() }
        if (bytes.isEmpty()) throw IOException("文件为空")
        if (bytes.size > MAX_EDIT_SIZE) {
            throw IOException("文件 ${bytes.size / 1024 / 1024}MB 超过 ${MAX_EDIT_SIZE / 1024 / 1024}MB，暂不支持整文件编辑")
        }
        val charset = resolveCharset(book, bytes)
        val hasBom = Utf8BomUtils.hasBom(bytes)
        val contentBytes = if (hasBom) Utf8BomUtils.removeUTF8BOM(bytes) else bytes
        return CachedDocument(
            bookUrl = book.bookUrl,
            lastModified = lastModified,
            charset = charset,
            hasBom = hasBom,
            sizeBytes = bytes.size.toLong(),
            text = String(contentBytes, charset),
        ).also { cache = it }
    }

    private fun resolveCharset(book: Book, bytes: ByteArray): Charset {
        val name = book.charset?.takeIf { it.isNotBlank() }
            ?: EncodingDetect.getEncode(bytes.copyOf(minOf(bytes.size, SAMPLE_SIZE)))
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    private fun encode(text: String, charset: Charset, withBom: Boolean): ByteArray {
        val body = text.toByteArray(charset)
        // 原文件带 UTF-8 BOM 时补回去，否则部分阅读器/编辑器会把首个章节名和 BOM 粘在一起
        if (!withBom || charset != Charsets.UTF_8) return body
        return byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body
    }

    /**
     * 备份原文件。逐字节流式复制，避免为备份再复制一份全文到内存。
     */
    private fun backup(book: Book): String? {
        return runCatching {
            val dir = appCtx.externalFiles.getFile(BACKUP_FOLDER)
            dir.mkdirs()
            val file = File(dir, "${book.getFolderName()}_${System.currentTimeMillis()}.txt")
            LocalBook.getBookInputStream(book).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            file.absolutePath
        }.getOrNull()
    }

    private fun writeBack(book: Book, bytes: ByteArray) {
        val uri = book.getLocalUri()
        if (uri.isContentScheme()) {
            val resolver = appCtx.contentResolver
            val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: runCatching { resolver.openOutputStream(uri) }.getOrNull()
                ?: throw IOException("没有写入权限，请用系统的「另存为」或授权后再试")
            out.use { it.write(bytes) }
        } else {
            val path = uri.path ?: throw IOException("无法解析文件路径")
            File(path).writeBytes(bytes)
        }
    }

    /**
     * 让改动立即生效：清章节缓存 → 重算目录 → 同步阅读页。
     *
     * 替换改变了字符数，旧章节的字节区间全部失效，必须重建目录，否则从第二章开始就是错位正文。
     * - 正在读这本书：直接让阅读页重载目录与正文（用户回到阅读页即见新内容）
     * - 没在读：删掉目录行，下次打开触发重建；同时把 latestChapterTime 置 0，
     *   避免 `isLocalModified` 依赖文件 mtime（content:// 供应商可能返回 0）而漏判
     */
    private suspend fun refreshReader(book: Book): Boolean {
        BookHelp.clearCache(book)
        TextFile.clear()
        book.latestChapterTime = 0
        appDb.bookDao.update(book)
        // 「正在阅读」要求界面还在：进程里残留 ReadBook.book 但回调已注销时，走下面的删目录分支，
        // 否则回到阅读页会拿着旧字节区间去读新文件，正文从第二章开始整体错位
        val liveReading = ReadBook.book?.bookUrl == book.bookUrl && ReadBook.callBack != null
        if (!liveReading) {
            appDb.bookChapterDao.delByBook(book.bookUrl)
            return false
        }
        return withContext(Dispatchers.Main) {
            runCatching {
                ReadBook.callBack?.loadChapterList(book)
                true
            }.getOrDefault(false)
        }
    }

    companion object {
        private const val MAX_EDIT_SIZE = 64 * 1024 * 1024
        private const val SAMPLE_SIZE = 512 * 1024
        private const val BACKUP_FOLDER = "txt_edit_backup"
    }
}
