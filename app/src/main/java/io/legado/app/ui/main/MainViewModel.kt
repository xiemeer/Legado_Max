package io.legado.app.ui.main

import android.app.Application
import android.os.Build
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.help.AppWebDav
import io.legado.app.help.DefaultData
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.addType
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isUpError
import io.legado.app.help.book.removeType
import io.legado.app.help.book.sync
import io.legado.app.help.config.AppConfig
import io.legado.app.model.CacheBook
import io.legado.app.model.ReadBook
import io.legado.app.model.debug.SourceSubCategory
import io.legado.app.model.webBook.WebBook
import io.legado.app.service.CacheBookService
import io.legado.app.utils.onEachParallel
import io.legado.app.utils.postEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import java.util.Collections
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.collections.forEach
import kotlin.math.min
import io.legado.app.model.RuleUpdate
import io.legado.app.model.SourceCallBack

class MainViewModel(application: Application) : BaseViewModel(application) {
    private var threadCount = AppConfig.threadCount
    private var poolSize = min(threadCount, AppConst.MAX_THREAD)
    private var upTocPool = Executors.newFixedThreadPool(poolSize).asCoroutineDispatcher()
    private val waitUpTocBooks = LinkedList<String>()
    private val onUpTocBooks = ConcurrentHashMap.newKeySet<String>()
    private val eventListenerSource = ConcurrentHashMap<BookSource, Boolean>()
    private val sourceSemaphores = ConcurrentHashMap<String, Semaphore>()
    // 分组刷新 / 下拉刷新需要顺带更新简介，按 bookUrl 打标记，由 updateToc 消费
    // 用 newSetFromMap 而非 ConcurrentHashMap.newKeySet：后者的 clear() 在 API 24 才可用，
    // minSdk 23 上会崩（lint NewApi）
    private val introRefreshBooks: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    val onUpBooksLiveData = MutableLiveData<Int>()
    private var upTocJob: Job? = null
    private var cacheBookJob: Job? = null
    var callback: CallBack? = null
    fun setActivityCallback(callback: CallBack) {
        this.callback = callback
    }

    private fun logUpdate(message: String, throwable: Throwable? = null, verbose: Boolean = false) {
        if (!verbose || AppConfig.verboseUpdateLog) {
            if (throwable != null) {
                AppLog.putSource(message, throwable, SourceSubCategory.UPDATE)
            } else {
                AppLog.putSource(message, subCategory = SourceSubCategory.UPDATE)
            }
        }
    }

    init {
        deleteNotShelfBook()
    }

    override fun onCleared() {
        super.onCleared()
        upTocPool.close()
    }

    fun upPool() {
        threadCount = AppConfig.threadCount
        if (upTocJob?.isActive == true || cacheBookJob?.isActive == true) {
            return
        }
        val newPoolSize = min(threadCount, AppConst.MAX_THREAD)
        if (poolSize == newPoolSize) {
            return
        }
        poolSize = newPoolSize
        upTocPool.close()
        upTocPool = Executors.newFixedThreadPool(poolSize).asCoroutineDispatcher()
    }

    fun isUpdate(bookUrl: String): Boolean {
        return onUpTocBooks.contains(bookUrl)
    }

    fun upAllBookToc() {
        execute {
            // 开机自动刷新只更新目录/封面，不更新简介
            addToWaitUp(appDb.bookDao.hasUpdateBooks, AppConfig.onlyUpdateRead, refreshIntro = false)
        }
    }

    fun ruleSubsUp() {
        execute {
            val ruleSubs = appDb.ruleSubDao.all
            for (ruleSub in ruleSubs) {
                if (ruleSub.autoUpdate) {
                    val checkResult = RuleUpdate.cacheSource(ruleSub)
                    if(checkResult) {
                        callback?.openImportUi(ruleSub.type, ruleSub.url)
                    }
                }
            }
        }
    }

    fun upToc(books: List<Book>, onlyUpdateRead: Boolean, refreshIntro: Boolean = false) {
        execute(context = upTocPool) {
            books.filter {
                !it.isLocal && it.canUpdate
            }.let {
                addToWaitUp(it, onlyUpdateRead, refreshIntro)
            }
        }
    }

    @Synchronized
    private fun addToWaitUp(books: List<Book>, onlyUpdateRead: Boolean, refreshIntro: Boolean) {
        val addedBooks = mutableListOf<Book>()
        books.forEach { book ->
            if (onlyUpdateRead && book.getUnreadChapterNum() > 0) return@forEach
            if (refreshIntro && !onUpTocBooks.contains(book.bookUrl)) {
                // 分组菜单 / 下拉刷新：标记本次需要顺带更新简介的书，updateToc 里消费。
                // 正在更新中的书本次来不及处理，跳过以免标记残留到下一轮自动刷新。
                introRefreshBooks.add(book.bookUrl)
            }
            if (!waitUpTocBooks.contains(book.bookUrl) && !onUpTocBooks.contains(book.bookUrl)) {
                waitUpTocBooks.add(book.bookUrl)
                addedBooks.add(book)
            }
        }
        if (addedBooks.isNotEmpty()) {
            logUpdate("📚 更新队列：新增 ${addedBooks.size} 本书到更新队列，当前队列总数：${waitUpTocBooks.size}")
        }
        if (upTocJob == null) {
            logUpdate("🚀 更新启动：开始处理更新队列，并发数：$threadCount")
            startUpTocJob()
        }
    }

    private fun startUpTocJob() {
        upPool()
        postUpBooksLiveData()
        upTocJob = viewModelScope.launch(upTocPool) {
            flow {
                while (true) {
                    emit(waitUpTocBooks.poll() ?: break)
                }
            }.onEachParallel(threadCount) {
                onUpTocBooks.add(it)
                postEvent(EventBus.UP_BOOKSHELF, it)
                updateToc(it)
            }.onEach {
                onUpTocBooks.remove(it)
                postEvent(EventBus.UP_BOOKSHELF, it)
                postUpBooksLiveData()
            }.onCompletion {
                upTocJob = null
                if (waitUpTocBooks.isNotEmpty()) {
                    logUpdate("🔄 更新继续：队列中还有 ${waitUpTocBooks.size} 本书待更新", verbose = true)
                    startUpTocJob()
                } else {
                    logUpdate("✨ 更新完成：所有书籍更新任务已完成")
                    // 队列已清空，清掉未被消费的简介标记，避免影响下一轮自动刷新
                    introRefreshBooks.clear()
                }
                if (it == null && cacheBookJob == null && !CacheBookService.isRun) {
                    logUpdate("📖 开始缓存：准备缓存章节内容")
                    cacheBook()
                }
            }.catch {
                logUpdate("❌ 更新出错：${it.localizedMessage}", it)
            }.collect()
        }
    }

    private suspend fun updateToc(bookUrl: String) {
        // 先取出并消费标记，后面的提前 return 也不会留下残留
        val refreshIntro = introRefreshBooks.remove(bookUrl)
        val book = appDb.bookDao.getBook(bookUrl) ?: return
        val source = appDb.bookSourceDao.getBookSource(book.origin)
        if (source == null) {
            if (!book.isUpError) {
                book.addType(BookType.updateError)
                appDb.bookDao.update(book)
            }
            logUpdate("⚠️ 书籍《${book.name}》未找到对应书源")
            return
        }
        
        val semaphore = sourceSemaphores.getOrPut(source.bookSourceUrl) { Semaphore(1) }
        
        if (semaphore.availablePermits == 0) {
            logUpdate("⏸️ 任务等待（书源${source.bookSourceName}，书籍《${book.name}》）：等待书源信号量...", verbose = true)
        }
        
        semaphore.acquire()
        
        try {
            logUpdate("✅ 任务开始（书源${source.bookSourceName}，书籍《${book.name}》）：获取信号量成功，开始更新", verbose = true)
            
            if (source.eventListener) {
                if (eventListenerSource.putIfAbsent(source, true) == null) {
                    SourceCallBack.callBackSource(viewModelScope, SourceCallBack.START_SHELF_REFRESH, source)
                }
            }
            kotlin.runCatching {
                val oldBook = book.copy()
                if (book.tocUrl.isBlank()) {
                    WebBook.getBookInfoAwait(source, book)
                    if (!refreshIntro) {
                        // 自动刷新沿用旧逻辑用详情页取目录，但不改动简介
                        book.intro = oldBook.intro
                    }
                } else {
                    WebBook.runPreUpdateJs(source, book)
                }
                val toc = WebBook.getChapterListAwait(source, book).getOrThrow()
                // 目录刷新只请求 tocUrl，而封面 / 简介规则都在详情页。
                // 单独解析一次详情页，按需写回封面与简介；失败不影响本次目录更新结果。
                refreshBookInfo(source, book, refreshIntro)
                book.sync(oldBook)
                book.removeType(BookType.updateError)
                if (book.bookUrl == bookUrl) {
                    appDb.bookDao.update(book)
                } else {
                    appDb.bookDao.replace(oldBook, book)
                    BookHelp.updateCacheFolder(oldBook, book)
                }
                appDb.bookChapterDao.delByBook(bookUrl)
                appDb.bookChapterDao.insert(*toc.toTypedArray())
                ReadBook.onChapterListUpdated(book)
                addDownload(source, book)
                logUpdate("✅ 任务完成（书源${source.bookSourceName}，书籍《${book.name}》）：更新成功")
            }.onFailure {
                currentCoroutineContext().ensureActive()
                logUpdate("❌ 任务失败（书源${source.bookSourceName}，书籍《${book.name}》）：${it.localizedMessage}", it)
                appDb.bookDao.getBook(book.bookUrl)?.let { book ->
                    book.addType(BookType.updateError)
                    appDb.bookDao.update(book)
                }
            }
        } finally {
            semaphore.release()
            logUpdate("🔓 信号量释放（书源${source.bookSourceName}，书籍《${book.name}》）：允许下一个任务执行", verbose = true)
        }
    }

    /**
     * 批量更新目录时顺带刷新详情页字段（封面 + 按需简介）。
     *
     * 封面与简介都来自详情页的 ruleBookInfo（BookInfo.analyzeBookInfo），
     * 而 updateToc 只有 tocUrl 为空时才会请求详情页，所以绝大多数在架书
     * 的封面/简介长期停留在加入书架时的旧值。这里用副本单独走一次详情解析：
     * - 副本隔离：详情解析会改书名/作者/简介/分类/tocUrl/type，只取需要的字段写回；
     * - 强制网络：清掉 infoHtml 缓存，否则解析的是加书架时的旧页面；
     * - 单列语义：只改内存中的字段，由后面的 bookDao.update/replace 一并落库；
     * - 失败静默：拉不到不影响目录更新成功，也不标记 updateError。
     *
     * @param refreshIntro 仅分组刷新 / 下拉刷新传 true；开机自动刷新不更新简介
     */
    private suspend fun refreshBookInfo(source: BookSource, book: Book, refreshIntro: Boolean) {
        val infoRule = source.getBookInfoRule()
        // 封面：用户自定义封面（含 localCover: 本地封面）优先展示，刷新看不到效果就跳过
        val needCover = book.customCoverUrl.isNullOrEmpty() && !infoRule.coverUrl.isNullOrBlank()
        // 简介：仅手动刷新开启；用户手动编辑过的简介不覆盖；书源没配简介规则也跳过
        val needIntro = refreshIntro
                && book.customIntro.isNullOrEmpty()
                && !infoRule.intro.isNullOrBlank()
        if (!needCover && !needIntro) return
        kotlin.runCatching {
            val probe = book.copy().apply {
                infoHtml = null
            }
            WebBook.getBookInfoAwait(source, probe, canReName = false)
            if (needCover) {
                val newCover = probe.coverUrl
                if (!newCover.isNullOrBlank() && newCover != book.coverUrl) {
                    book.coverUrl = newCover
                    logUpdate("🖼️ 封面已更新《${book.name}》", verbose = true)
                }
            }
            if (needIntro) {
                // analyzeBookInfo 仅在解析出非空内容时写 intro，
                // <usehtml>/<md>/<useweb> 等格式前缀会原样保留，直接写回即可。
                val newIntro = probe.intro
                if (!newIntro.isNullOrBlank() && newIntro != book.intro) {
                    book.intro = newIntro
                    logUpdate("📝 简介已更新《${book.name}》", verbose = true)
                }
            }
        }.onFailure {
            // 协程取消要正常传播，不能当成普通失败吞掉。
            currentCoroutineContext().ensureActive()
            logUpdate(
                "⚠️ 详情页字段更新失败《${book.name}》：${it.localizedMessage}",
                verbose = true
            )
        }
    }

    fun postUpBooksLiveData(reset: Boolean = false) {
        if (AppConfig.showWaitUpCount) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                onUpBooksLiveData.postValue(waitUpTocBooks.size + onUpTocBooks.size)
            } else {
                var count = 0
                onUpTocBooks.forEach { _ -> count++ }
                onUpBooksLiveData.postValue(waitUpTocBooks.size + count)
            }
        } else if (reset) {
            onUpBooksLiveData.postValue(0)
        }
    }

    @Synchronized
    private fun addDownload(source: BookSource, book: Book) {
        if (AppConfig.preDownloadNum == 0) return
        val endIndex = min(
            book.totalChapterNum - 1,
            book.durChapterIndex.plus(AppConfig.preDownloadNum)
        )
        val cacheBook = CacheBook.getOrCreate(source, book)
        cacheBook.addDownload(book.durChapterIndex, endIndex)
    }

    /**
     * 缓存书籍
     */
    private fun cacheBook() {
        //开始缓存前，通知监听事件的书源，书架刷新已完成
        eventListenerSource.toList().forEach {
            SourceCallBack.callBackSource(viewModelScope, SourceCallBack.END_SHELF_REFRESH, it.first)
        }
        eventListenerSource.clear()
        if (AppConfig.preDownloadNum == 0) return
        cacheBookJob?.cancel()
        cacheBookJob = viewModelScope.launch(upTocPool) {
            launch {
                while (isActive && CacheBook.isRun) {
                    val isOnUpTocBooksEmpty = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        onUpTocBooks.isEmpty()
                    } else {
                        var isEmpty = true
                        onUpTocBooks.forEach { _ ->
                            isEmpty = false
                            return@forEach
                        }
                        isEmpty
                    }
                    //有目录更新是不缓存,优先更新目录,现在更多网站限制并发
                    CacheBook.setWorkingState(waitUpTocBooks.isEmpty() && isOnUpTocBooksEmpty)
                    delay(1000)
                }
            }
            CacheBook.startProcessJob(upTocPool)
        }
    }

    fun postLoad() {
        execute {
            if (appDb.httpTTSDao.count == 0) {
                DefaultData.httpTTS.let {
                    appDb.httpTTSDao.insert(*it.toTypedArray())
                }
            }
        }
    }

    fun restoreWebDav(name: String) {
        execute {
            AppWebDav.restoreWebDav(name)
        }
    }

    private fun deleteNotShelfBook() {
        execute {
            appDb.bookDao.deleteNotShelfBook()
        }
    }

    interface CallBack {
        fun openImportUi(type: Int, source: String)
    }

}