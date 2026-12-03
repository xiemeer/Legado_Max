package io.legado.app.data.repository

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.domain.model.SolidifyOptions
import io.legado.app.domain.model.SolidifyPreview
import io.legado.app.domain.model.SolidifyResult
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.CacheManifestHelper
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.SolidifySwitches
import io.legado.app.help.book.TxtSolidifyEngine
import io.legado.app.help.book.getLocalUri
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.book.withSolidifyContentOptions
import io.legado.app.help.config.ReadBookConfig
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
import java.io.OutputStreamWriter
import java.nio.charset.Charset

/**
 * 「固化净化到原文件」流水线。
 *
 * 与整文件替换不同：这里的内容来源是章节表 + 缓存，而不是原文全文，
 * 因此会改变每个章节的字符数，目录字节区间必须整体重建。书本身（bookUrl、书名、
 * 分组、阅读配置、封面、简介）原地不动，书签只按章节名重新定位 index。
 */
class TxtSolidifyRepository {

    suspend fun preview(
        bookUrl: String,
        useReplaceFromIntent: Boolean? = null,
        reSegmentFromIntent: Boolean? = null,
    ): SolidifyPreview = withContext(Dispatchers.IO) {
        val book = requireBook(bookUrl)
        val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
        if (chapters.isEmpty()) throw IOException("这本书还没有目录，无法固化")
        val total = LocalBook.getBookInputStream(book).use { it.available().toLong() }
        if (total > MAX_EDIT_SIZE) {
            throw IOException("文件 ${total / 1024 / 1024}MB 超过 ${MAX_EDIT_SIZE / 1024 / 1024}MB，暂不支持固化")
        }
        val edited = chapters.count { CacheManifestHelper.cachedTextFile(book, it) != null }
        // 阅读页刚切换过开关时 saveRead() 还在异步写库，内存里的 ReadBook.book 才是当前状态
        val live = ReadBook.book?.takeIf { it.bookUrl == bookUrl }
        val useReplace = SolidifySwitches.useReplace(
            useReplaceFromIntent,
            live?.getUseReplaceRule(),
            book.getUseReplaceRule(),
        )
        val reSegment = SolidifySwitches.reSegment(
            reSegmentFromIntent,
            live?.getReSegment(),
            book.getReSegment(),
        )
        val enabledRules = ContentProcessor.get(book).getContentReplaceRules().count { it.isEnabled }
        SolidifyPreview(
            bookName = book.name,
            filePath = book.getLocalUri().toString(),
            chapterCount = chapters.count { !it.isVolume },
            volumeCount = chapters.count { it.isVolume },
            editedCount = edited,
            useReplace = useReplace,
            reSegment = reSegment,
            ruleCount = SolidifySwitches.activeRuleCount(useReplace, enabledRules),
            estimatedBytes = total,
        )
    }

    /**
     * 执行固化；所有失败都转换成 [SolidifyResult]，让 UI 能停留在页面展示原因与备份路径。
     */
    suspend fun commit(
        bookUrl: String,
        options: SolidifyOptions,
    ): SolidifyResult = withContext(Dispatchers.IO) {
        var book: Book? = null
        var oldChapters: List<BookChapter>? = null
        var backupPath: String? = null
        var written = false
        var temp: File? = null
        try {
            book = requireBook(bookUrl)
            val currentBook = book
            val chapters = appDb.bookChapterDao.getChapterList(currentBook.bookUrl)
            if (chapters.isEmpty()) return@withContext failure("这本书还没有目录，无法固化")

            val oldTitles = chapters.map { it.title }
            val bookmarks = appDb.bookmarkDao.getByBook(currentBook.bookUrl)
            val oldIndex = currentBook.durChapterIndex
            val oldTitle = currentBook.durChapterTitle.orEmpty()
            val oldPos = currentBook.durChapterPos
            val before = chapters.map { it.copy() }
            oldChapters = before

            val bytes = LocalBook.getBookInputStream(currentBook).use { it.readBytes() }
            if (bytes.isEmpty()) return@withContext failure("原文件为空")
            if (bytes.size > MAX_EDIT_SIZE) {
                return@withContext failure("文件 ${bytes.size / 1024 / 1024}MB 超过 ${MAX_EDIT_SIZE / 1024 / 1024}MB，暂不支持固化")
            }
            val charset = resolveCharset(currentBook, bytes)
            val hasBom = Utf8BomUtils.hasBom(bytes)

            // 逐章流式写入临时文件，不把整本书再拼成一个 String
            val tempFile = File.createTempFile("txt_solidify_", ".tmp", appCtx.cacheDir)
            temp = tempFile
            val processor = ContentProcessor.get(currentBook)
            // ContentProcessor 内部还会再取交集，副本上覆盖开关才能让确认页与实际写入一致
            val contentBook = currentBook.withSolidifyContentOptions(
                useReplace = options.useReplace,
                reSegment = options.reSegment,
            )
            val indentOptions = TxtSolidifyEngine.Options(ReadBookConfig.paragraphIndent)
            tempFile.outputStream().use { out ->
                if (hasBom) out.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                OutputStreamWriter(out, charset).use { writer ->
                    chapters.forEach { chapter ->
                        val cached = CacheManifestHelper.cachedTextFile(currentBook, chapter)
                        val body = if (cached != null) {
                            // 编辑缓存已是净化终态，二次应用规则会产生不可预期的结果
                            cached.readText()
                        } else {
                            val raw = LocalBook.getContent(currentBook, chapter).orEmpty()
                            processor.getContent(
                                contentBook,
                                chapter,
                                raw,
                                includeTitle = false,
                                useReplace = options.useReplace,
                                chineseConvert = options.chineseConvert,
                                reSegment = options.reSegment,
                            ).toString()
                        }
                        writer.write(
                            TxtSolidifyEngine.build(
                                listOf(
                                    TxtSolidifyEngine.Chapter(
                                        title = chapter.title,
                                        text = body,
                                        isVolume = chapter.isVolume,
                                        edited = cached != null,
                                    ),
                                ),
                                indentOptions,
                            ).text,
                        )
                    }
                }
            }

            // 备份必须成功，否则不写回（写回后就没有退路了）
            backupPath = backup(currentBook)
            writeBack(currentBook, tempFile)
            written = true

            BookHelp.clearCache(currentBook)
            TextFile.clear()
            currentBook.latestChapterTime = 0
            appDb.bookDao.update(currentBook)

            val newChapters = LocalBook.getChapterList(currentBook)
            val newTitles = newChapters.map { it.title }
            if (TxtSolidifyEngine.needsRollback(before.size, newChapters.size, emptyList())) {
                rollback(currentBook, backupPath, before)
                tempFile.delete()
                return@withContext failure(
                    "目录重建后章节数不一致（${before.size} → ${newChapters.size}），已回滚",
                    backupPath,
                    rolledBack = true,
                )
            }

            appDb.bookChapterDao.delByBook(currentBook.bookUrl)
            appDb.bookChapterDao.insert(*newChapters.toTypedArray())

            // bookUrl 没变，分组/配置/封面等原样保留；只需按标题找回阅读位置
            val restoredIndex = TxtSolidifyEngine.restoreChapterIndex(
                oldTitle, newTitles, oldTitles, oldIndex,
            )
            if (restoredIndex != null) {
                currentBook.durChapterIndex = restoredIndex
                currentBook.durChapterTitle = newTitles[restoredIndex]
                // onChapterListUpdated 会立刻 loadContent，先把阅读页内存进度同步过去，
                // 否则界面还停在旧 index，看到的是另一个章节
                if (ReadBook.book?.bookUrl == currentBook.bookUrl) {
                    ReadBook.durChapterIndex = restoredIndex
                    ReadBook.durChapterPos = oldPos
                }
            }
            currentBook.durChapterPos = oldPos
            ReadBook.onChapterListUpdated(currentBook)
            appDb.bookDao.update(currentBook)

            val relocated = TxtSolidifyEngine.relocateBookmarks(
                bookmarks.map {
                    TxtSolidifyEngine.Bookmark(
                        time = it.time,
                        chapterIndex = it.chapterIndex,
                        chapterPos = it.chapterPos,
                        chapterName = it.chapterName,
                    )
                },
                oldTitles,
                newTitles,
            )
            relocated.bookmarks.forEach { bm ->
                // 在原实体上改，保留书签正文（content / bookText）不被清空
                bookmarks.firstOrNull { it.time == bm.time }?.let { original ->
                    appDb.bookmarkDao.update(
                        original.copy(
                            chapterIndex = bm.chapterIndex,
                            chapterPos = bm.chapterPos,
                        ),
                    )
                }
            }

            tempFile.delete()
            val live = ReadBook.book?.bookUrl == currentBook.bookUrl && ReadBook.callBack != null
            if (live) {
                withContext(Dispatchers.Main) {
                    ReadBook.callBack?.loadChapterList(currentBook)
                }
            }
            val tail = if (relocated.unmatched.isEmpty()) {
                ""
            } else {
                "；${relocated.unmatched.size} 条书签未找到对应章节"
            }
            return@withContext SolidifyResult(
                ok = true,
                message = "已固化 ${newChapters.size} 章，恢复 ${relocated.matchedCount} 条书签$tail",
                backupPath = backupPath,
                newChapterCount = newChapters.size,
                matchedBookmarks = relocated.matchedCount,
                unmatchedBookmarks = relocated.unmatched,
                restoredPosition = restoredIndex != null,
            )
        } catch (e: Exception) {
            if (written && book != null && backupPath != null) {
                runCatching {
                    oldChapters?.let { rollback(book, backupPath, it) }
                }
            }
            temp?.delete()
            return@withContext failure(e.message ?: "固化失败：未知错误", backupPath, written)
        }
    }

    private fun requireBook(bookUrl: String): Book {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw IOException("书籍不存在，可能已被删除")
        if (!book.isLocalTxt) throw IOException("只有本地 TXT 书籍支持固化")
        return book
    }

    private fun resolveCharset(book: Book, bytes: ByteArray): Charset {
        val name = book.charset?.takeIf { it.isNotBlank() }
            ?: EncodingDetect.getEncode(bytes.copyOf(minOf(bytes.size, SAMPLE_SIZE)))
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    /** 备份原文件：逐字节流式复制，不额外制造一份全文内存 */
    private fun backup(book: Book): String {
        val dir = appCtx.externalFiles.getFile(BACKUP_FOLDER)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建备份目录")
        val file = File(dir, "${book.getFolderName()}_${System.currentTimeMillis()}.txt")
        LocalBook.getBookInputStream(book).use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        return file.absolutePath
    }

    /** 临时文件已含 BOM 与正确编码，这里只做字节级原子替换 */
    private fun writeBack(book: Book, temp: File) {
        val uri = book.getLocalUri()
        if (uri.isContentScheme()) {
            val resolver = appCtx.contentResolver
            val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: runCatching { resolver.openOutputStream(uri) }.getOrNull()
                ?: throw IOException("没有写入权限，请用系统的「另存为」或授权后再试")
            out.use { temp.inputStream().use { input -> input.copyTo(it) } }
        } else {
            val path = uri.path ?: throw IOException("无法解析文件路径")
            val target = File(path)
            val swap = File(target.parentFile, "${target.name}.solidify.tmp")
            temp.inputStream().use { input -> swap.outputStream().use { input.copyTo(it) } }
            if (!swap.renameTo(target)) {
                target.delete()
                if (!swap.renameTo(target)) throw IOException("无法替换原文件")
            }
        }
    }

    /** 从备份恢复原文件与旧目录，尽量把书还原到固化前的状态 */
    private suspend fun rollback(book: Book, backupPath: String, oldChapters: List<BookChapter>) {
        val source = File(backupPath)
        if (source.exists()) {
            val uri = book.getLocalUri()
            if (uri.isContentScheme()) {
                val out = appCtx.contentResolver.openOutputStream(uri, "wt")
                    ?: appCtx.contentResolver.openOutputStream(uri)
                out?.use { source.inputStream().use { input -> input.copyTo(it) } }
            } else {
                val path = uri.path ?: return
                val target = File(path)
                val swap = File(target.parentFile, "${target.name}.rollback.tmp")
                source.inputStream().use { input -> swap.outputStream().use { input.copyTo(it) } }
                if (!swap.renameTo(target)) {
                    target.delete()
                    swap.renameTo(target)
                }
            }
        }
        BookHelp.clearCache(book)
        TextFile.clear()
        book.latestChapterTime = 0
        appDb.bookChapterDao.delByBook(book.bookUrl)
        appDb.bookChapterDao.insert(*oldChapters.toTypedArray())
        appDb.bookDao.update(book)
        if (ReadBook.book?.bookUrl == book.bookUrl && ReadBook.callBack != null) {
            withContext(Dispatchers.Main) {
                ReadBook.callBack?.loadChapterList(book)
            }
        }
    }

    private fun failure(
        message: String,
        backupPath: String? = null,
        rolledBack: Boolean = false,
    ) = SolidifyResult(
        ok = false,
        message = message,
        backupPath = backupPath,
        rolledBack = rolledBack,
    )

    companion object {
        private const val MAX_EDIT_SIZE = 64 * 1024 * 1024
        private const val SAMPLE_SIZE = 512 * 1024
        private const val BACKUP_FOLDER = "txt_edit_backup"
    }
}
