package io.legado.app.ui.book.toc


import android.app.Application
import android.net.Uri
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.legado.app.R
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.dao.ChapterSummaryLite
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.ChapterSummary
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isSummarySupported
import io.legado.app.help.summary.ChapterSummarizer
import io.legado.app.help.summary.CharacterExtractor
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.FileDoc
import io.legado.app.utils.GSON
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.writeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class TocViewModel(application: Application) : BaseViewModel(application) {
    var bookUrl: String = ""
    var bookData = MutableLiveData<Book>()
    var chapterListCallBack: ChapterListCallBack? = null
    var bookMarkCallBack: BookmarkCallBack? = null
    var searchKey: String? = null

    var searchChapterName: Boolean = true
    var searchBookText: Boolean = true
    var searchContent: Boolean = true

    fun initBook(bookUrl: String) {
        this.bookUrl = bookUrl
        execute {
            appDb.bookDao.getBook(bookUrl)?.let {
                bookData.postValue(it)
            }
        }
    }

    fun upBookTocRule(book: Book, complete: (Throwable?) -> Unit) {
        execute {
            appDb.bookDao.update(book)
            LocalBook.getChapterList(book).let {
                appDb.bookChapterDao.delByBook(book.bookUrl)
                appDb.bookChapterDao.insert(*it.toTypedArray())
                appDb.bookDao.update(book)
                ReadBook.onChapterListUpdated(book)
                bookData.postValue(book)
            }
        }.onSuccess {
            complete.invoke(null)
        }.onError {
            complete.invoke(it)
        }
    }

    fun reverseToc(success: (book: Book) -> Unit) {
        execute {
            bookData.value?.apply {
                setReverseToc(!getReverseToc())
                val toc = appDb.bookChapterDao.getChapterList(bookUrl)
                // 先用旧 index 创建迁移器, 记住旧缓存文件名
                val migrator = BookHelp.createChapterCacheMigrator(this, toc)
                // 反转后章节序号全部变化, 当前阅读章节的索引同步映射:
                // 旧索引 i 对应新索引 (章节总数 - 1 - i), 保证选中章节不变
                val chapterSize = toc.size
                if (durChapterIndex in 0 until chapterSize) {
                    durChapterIndex = chapterSize - 1 - durChapterIndex
                }
                // 反转并重新编号 (toc.reversed() 共享对象引用, 必须在创建 migrator 之后修改 index)
                val newToc = toc.reversed()
                newToc.forEachIndexed { index, bookChapter ->
                    bookChapter.index = index
                }
                //倒序后章节序号变化会导致缓存文件名变化, 迁移缓存文件
                migrator.migrate(newToc)
                appDb.bookChapterDao.insert(*newToc.toTypedArray())
                appDb.bookDao.update(this)
                bookData.postValue(this)
            }
        }.onSuccess {
            it?.let(success)
        }
    }

    fun startChapterListSearch(newText: String?) {
        chapterListCallBack?.upChapterList(newText)
    }

    fun startBookmarkSearch(newText: String?) {
        bookMarkCallBack?.upBookmark(newText)
    }

    fun upChapterListAdapter() {
        chapterListCallBack?.upAdapter()
    }

    fun saveBookmark(treeUri: Uri) {
        execute {
            val book = bookData.value
                ?: throw NoStackTraceException(context.getString(R.string.no_book))
            val fileName = "bookmark-${book.name} ${book.author}.json"
            val doc = FileDoc.fromUri(treeUri, true)
            doc.createFileIfNotExist(fileName).writeText(
                GSON.toJson(
                    appDb.bookmarkDao.getByBook(book.bookUrl)
                )
            )
        }.onError {
            AppLog.put("📤导出失败\n${it.localizedMessage}", it, true)
        }.onSuccess {
            context.toastOnUi("导出成功")
        }
    }

    fun saveBookmarkMd(treeUri: Uri) {
        execute {
            val book = bookData.value
                ?: throw NoStackTraceException(context.getString(R.string.no_book))
            val fileName = "bookmark-${book.name} ${book.author}.md"
            val treeDoc = FileDoc.fromUri(treeUri, true)
            val fileDoc = treeDoc.createFileIfNotExist(fileName)
                .openOutputStream()
                .getOrThrow()
            fileDoc.use { outputStream ->
                outputStream.write("## ${book.name} ${book.author}\n\n".toByteArray())
                appDb.bookmarkDao.getByBook(book.bookUrl).forEach {
                    outputStream.write("#### ${it.chapterName}\n\n".toByteArray())
                    outputStream.write("###### 原文\n ${it.bookText}\n\n".toByteArray())
                    outputStream.write("###### 摘要\n ${it.content}\n\n".toByteArray())
                }
            }
        }.onError {
            AppLog.put("📤导出失败\n${it.localizedMessage}", it, true)
        }.onSuccess {
            context.toastOnUi("导出成功")
        }
    }

    // region 章节梗概

    companion object {
        /** 每多少章落一次库，兼顾进度可见与写库次数 */
        /**
     * 生成前先扫的章节数，用来建立人名先验。
     *
     * 太小会让「只被提到、没开口」的角色漏掉（实测 30 章只有 9 个名字）；
     * 120 章大约多花几秒，能把常驻角色基本覆盖。
     */
    private const val SEED_CHAPTERS = 120

    /** 从已入库人物表里复用名字时，非硬人名至少要出现在这么多章 */
    private const val SEED_MIN_CHAPTERS = 10

    private const val BATCH_SIZE = 8
        private const val PROGRESS_INTERVAL = 150L
    }

    /** 章节序号 → 轻量梗概，目录页直接读这份内存表，不再逐章查库 */
    val summaryMap = ConcurrentHashMap<Int, ChapterSummaryLite>()

    data class SummaryUpdate(val indexes: List<Int>, val replaceAll: Boolean)

    val summaryUpdates = MutableLiveData<SummaryUpdate>()

    data class SummaryProgress(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val generated: Int = 0,
        val skippedNoCache: Int = 0,
        val skippedEmpty: Int = 0,
    )

    val summaryProgress = MutableLiveData<SummaryProgress>()

    private var summaryJob: Job? = null

    fun isSummarizing(): Boolean = summaryJob?.isActive == true

    fun loadSummaries() {
        val url = bookUrl
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { appDb.chapterSummaryDao.getLite(url) }
            summaryMap.clear()
            list.forEach { summaryMap[it.chapterIndex] = it }
            summaryUpdates.postValue(SummaryUpdate(emptyList(), true))
        }
    }

    fun loadSummaryPoints(onDone: (Map<Int, String>) -> Unit) {
        val url = bookUrl
        viewModelScope.launch {
            val map = withContext(Dispatchers.IO) {
                appDb.chapterSummaryDao.getAllPoints(url)
                    .associate { it.chapterIndex to it.pointsText }
            }
            onDone(map)
        }
    }

    fun clearSummaries(onDone: () -> Unit) {
        val url = bookUrl
        viewModelScope.launch {
            withContext(Dispatchers.IO) { appDb.chapterSummaryDao.deleteByBook(url) }
            summaryMap.clear()
            summaryUpdates.postValue(SummaryUpdate(emptyList(), true))
            onDone()
        }
    }

    fun cancelSummary() {
        summaryJob?.cancel()
    }

    /**
     * 生成章节梗概。
     *
     * 只处理能读到正文的章节：本地书直读，网络书只认已缓存文件；未下载、正文过短的跳过并计数。
     * 任务随 ViewModel 取消，已落库的部分下次会自动跳过。
     *
     * @param range 只处理该章节序号区间，null 表示全书
     * @param skipDone 同算法版本已生成的章节跳过
     */
    fun startSummary(
        range: IntRange?,
        skipDone: Boolean,
        onFinish: (SummaryProgress) -> Unit,
    ) {
        val book = bookData.value ?: return
        if (!book.isSummarySupported) {
            context.toastOnUi(context.getString(R.string.summary_unsupported))
            return
        }
        if (isSummarizing()) return
        summaryJob = viewModelScope.launch {
            var progress = SummaryProgress(running = true)
            summaryProgress.value = progress
            try {
                withContext(Dispatchers.IO) {
                    val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
                    val cachedNames = if (book.isLocal) {
                        emptySet()
                    } else {
                        BookHelp.getChapterFiles(book)
                    }
                    val doneIndexes = if (skipDone) {
                        appDb.chapterSummaryDao
                            .getDoneIndexes(book.bookUrl, ChapterSummarizer.VERSION)
                            .toHashSet()
                    } else {
                        emptySet()
                    }
                    val targets = chapters.filter { chapter ->
                        !chapter.isVolume &&
                            (range == null || chapter.index in range) &&
                            !doneIndexes.contains(chapter.index)
                    }
                    progress = progress.copy(total = targets.size)
                    summaryProgress.postValue(progress)

                    // 已入库的人物名先作为先验，重新生成部分章节时也能认出跨章主角；
                    // 生成过程中再逐章累积，越往后的人物识别越稳。
                    val knownNames = HashSet<String>(64)
                    // 书级人名表只用来把「这是个人名」的词挡在关键词之外，不参与人物识别
                    val bookNames = HashSet<String>(256)
                    runCatching {
                        // 旧版本写入的人名里混着「发男子」「连连」这类截断词，
                        // 只让硬人名或全书出现十次以上的名字进入先验
                        val freq = HashMap<String, Int>(256)
                        appDb.chapterSummaryDao.getPeopleByBook(book.bookUrl).forEach { row ->
                            row.split(' ').forEach { name ->
                                if (name.isNotEmpty()) freq[name] = (freq[name] ?: 0) + 1
                            }
                        }
                        freq.forEach { (name, count) ->
                            // 出现过两次以上就当它是人名：漏排一个会在关键词里看着突兀，
                            // 误排一个最多只是少一个关键词，代价不对称
                            if (count >= 2) bookNames.add(name)
                            if (count >= SEED_MIN_CHAPTERS || CharacterExtractor.isSolidName(name)) {
                                knownNames.add(name)
                            }
                        }
                    }.onFailure { AppLog.put("梗概:读取已有人物表出错", it) }

                    fun isReadable(chapter: BookChapter): Boolean =
                        book.isLocal || cachedNames.contains(chapter.getFileName())

                    /** 读一章正文并过一遍广告清洗，正文为空返回 null */
                    fun readBody(chapter: BookChapter): String? {
                        val raw = runCatching {
                            if (book.isLocal) {
                                LocalBook.getContent(book, chapter)
                            } else {
                                BookHelp.getContent(book, chapter)
                            }
                        }.getOrNull()
                        if (raw.isNullOrBlank()) return null
                        return runCatching {
                            ContentProcessor.get(book).getContent(
                                book, chapter, raw,
                                includeTitle = false,
                                chineseConvert = false,
                            ).toString()
                        }.getOrNull() ?: raw
                    }

                    // 先扫开头若干章建立人名先验：第 1 章生成时还不知道后面会出现谁，
                    // 先验能把「只被提到、没开口说话」的人名也挡在关键词之外。
                    var seeded = 0
                    for (chapter in targets.take(SEED_CHAPTERS)) {
                        try {
                            if (!isReadable(chapter)) continue
                            val body = readBody(chapter) ?: continue
                            if (body.count { it in '\u4e00'..'\u9fa5' } < ChapterSummarizer.MIN_BODY_CHARS) continue
                            ChapterSummarizer.collectNames(body, knownNames)
                            seeded++
                        } catch (e: Exception) {
                            // 单章失败不能拖垮整轮，否则后面所有章节都失去了人名先验
                            AppLog.put("梗概:第${chapter.index}章建立人名先验出错", e)
                        }
                    }
                    AppLog.put("梗概:人名先验 ${knownNames.size} 个（扫描 $seeded 章）")

                    val batch = ArrayList<ChapterSummary>(BATCH_SIZE)
                    val batchIndexes = ArrayList<Int>(BATCH_SIZE)
                    var lastPostAt = 0L

                    fun flush() {
                        if (batch.isEmpty()) return
                        appDb.chapterSummaryDao.upsertAll(ArrayList(batch))
                        for (item in batch) {
                            summaryMap[item.chapterIndex] = ChapterSummaryLite(
                                chapterIndex = item.chapterIndex,
                                chapterTitle = item.chapterTitle,
                                oneLine = item.oneLine,
                                people = item.people,
                                keywords = item.keywords,
                            )
                        }
                        summaryUpdates.postValue(SummaryUpdate(batchIndexes.toList(), false))
                        batch.clear()
                        batchIndexes.clear()
                    }

                    try {
                        for ((position, chapter) in targets.withIndex()) {
                            ensureActive()
                            if (!isReadable(chapter)) {
                                progress = progress.copy(
                                    skippedNoCache = progress.skippedNoCache + 1
                                )
                            } else {
                                val cleaned = readBody(chapter)
                                val charCount = cleaned?.count { it in '\u4e00'..'\u9fa5' } ?: 0
                                if (cleaned == null || charCount < ChapterSummarizer.MIN_BODY_CHARS) {
                                    progress = progress.copy(
                                        skippedEmpty = progress.skippedEmpty + 1
                                    )
                                } else {
                                    val result = ChapterSummarizer.summarize(
                                        cleaned,
                                        knownNames = knownNames,
                                        bookNames = bookNames,
                                    )
                                    if (result.solidNames.isNotEmpty()) {
                                        CharacterExtractor.mergeNames(knownNames, result.solidNames)
                                    }
                                    bookNames.addAll(result.people)
                                    bookNames.addAll(result.looseNames)
                                    batch.add(
                                        ChapterSummary(
                                            bookUrl = book.bookUrl,
                                            chapterIndex = chapter.index,
                                            chapterTitle = chapter.title.take(120),
                                            oneLine = result.oneLine,
                                            pointsText = result.points.joinToString("\n"),
                                            people = result.people.joinToString(" "),
                                            keywords = result.keywords.joinToString(" "),
                                            charCount = result.charCount,
                                            version = ChapterSummarizer.VERSION,
                                            createdAt = System.currentTimeMillis(),
                                        )
                                    )
                                    batchIndexes.add(chapter.index)
                                    progress = progress.copy(generated = progress.generated + 1)
                                    if (batch.size >= BATCH_SIZE) flush()
                                }
                            }
                            progress = progress.copy(done = position + 1)
                            val now = System.currentTimeMillis()
                            if (now - lastPostAt >= PROGRESS_INTERVAL ||
                                position == targets.lastIndex
                            ) {
                                lastPostAt = now
                                flush()
                                summaryProgress.postValue(progress)
                            }
                        }
                    } finally {
                        flush()
                    }
                }
                progress = progress.copy(running = false)
                summaryProgress.postValue(progress)
                onFinish(progress)
            } catch (e: CancellationException) {
                summaryProgress.postValue(
                    (summaryProgress.value ?: progress).copy(running = false)
                )
            } finally {
                summaryJob = null
            }
        }
    }

    // endregion

    interface ChapterListCallBack {
        fun upChapterList(searchKey: String?)

        fun clearDisplayTitle()

        fun upAdapter()

        /** 显示开关变化或梗概更新后，让列表重新绑定梗概块 */
        fun refreshSummaryDisplay()
    }

    interface BookmarkCallBack {
        fun upBookmark(searchKey: String?)
    }
}