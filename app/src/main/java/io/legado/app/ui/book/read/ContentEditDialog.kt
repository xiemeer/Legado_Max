package io.legado.app.ui.book.read

import android.app.Application
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.ReadBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.ui.widget.dialog.BaseContentEditDialog
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 书籍正文内容编辑
 *
 * 默认编辑阅读页当前章；也可以由 [newInstance] 指定任意章节，供全文搜索结果页直接改正文。
 * 指定章节时所有读写都走参数，不再依赖阅读进度，保存后通过 [onContentSaved] 通知宿主页面刷新。
 */
class ContentEditDialog : BaseContentEditDialog() {

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        private const val ARG_CHAPTER_INDEX = "chapterIndex"
        private const val ARG_CHAPTER_TITLE = "chapterTitle"
        private const val ARG_SCROLL_POS = "scrollPos"

        fun newInstance(
            bookUrl: String,
            chapterIndex: Int,
            chapterTitle: String,
            scrollPos: Int = 0
        ) = ContentEditDialog().apply {
            arguments = Bundle().apply {
                putString(ARG_BOOK_URL, bookUrl)
                putInt(ARG_CHAPTER_INDEX, chapterIndex)
                putString(ARG_CHAPTER_TITLE, chapterTitle)
                putInt(ARG_SCROLL_POS, scrollPos)
            }
        }
    }

    val viewModel by viewModels<ContentEditViewModel>()

    /** 保存成功后的回调，运行在主线程，参数是章节序号；阅读页直接打开时为空 */
    var onContentSaved: ((chapterIndex: Int) -> Unit)? = null

    private val externalBookUrl: String? get() = arguments?.getString(ARG_BOOK_URL)
    private val externalChapterIndex: Int get() = arguments?.getInt(ARG_CHAPTER_INDEX, -1) ?: -1
    private val externalTitle: String? get() = arguments?.getString(ARG_CHAPTER_TITLE)

    /** 由外部页面指定章节编辑（全文搜索结果页），而不是阅读页当前章 */
    private val editingExternalChapter: Boolean
        get() = !externalBookUrl.isNullOrEmpty() && externalChapterIndex >= 0

    override fun getTitle(): CharSequence {
        if (editingExternalChapter) {
            return externalTitle ?: getString(R.string.edit_content)
        }
        return ReadBook.curTextChapter?.title ?: getString(R.string.edit_content)
    }

    override fun getSourceType(): String = "chapterContent"

    override fun getSourceKey(): String = externalBookUrl ?: ReadBook.book?.bookUrl ?: ""

    override fun onContentReady() {
        if (editingExternalChapter) {
            viewModel.bookUrl = externalBookUrl
            viewModel.chapterIndex = externalChapterIndex
        }
        // 点击标题编辑章节名
        binding.toolBar.setOnClickListener {
            lifecycleScope.launch {
                val book = withContext(IO) { viewModel.getBook() } ?: return@launch
                val chapter = withContext(IO) { viewModel.getChapter(book) } ?: return@launch
                editTitle(chapter)
            }
        }
        // 加载状态指示器
        viewModel.loadStateLiveData.observe(viewLifecycleOwner) { loading ->
            if (loading) binding.rlLoading.visible() else binding.rlLoading.gone()
        }
        // 异步加载章节内容
        viewModel.initContent { content ->
            binding.contentView.setText(content)
            // 从搜索结果打开时定位到命中位置，否则回到上次阅读位置
            val offset = if (editingExternalChapter) {
                arguments?.getInt(ARG_SCROLL_POS, 0) ?: 0
            } else {
                ReadBook.durChapterPos
            }
            binding.contentView.post {
                binding.contentView.apply {
                    val lineIndex = layout.getLineForOffset(offset.coerceIn(0, length()))
                    val lineHeight = layout.getLineTop(lineIndex)
                    scrollTo(0, lineHeight)
                }
            }
        }
    }

    override fun onSave(content: String): Boolean {
        // 内容未变化时不保存，避免覆盖缓存
        if (content == viewModel.content) {
            return true
        }
        saveContent(content)
        return true
    }

    override fun onReset() {
        viewModel.initContent(true) { content ->
            binding.contentView.setText(content)
            originalContent = null
            if (!editingExternalChapter) {
                ReadBook.loadContent(ReadBook.durChapterIndex, resetPageOffset = false)
            }
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        // 取消时自动保存
        val content = binding.contentView.text?.toString() ?: return
        if (content != viewModel.content) {
            saveContent(content)
        }
    }

    /**
     * 保存正文到缓存文件。
     * 编辑的是阅读页当前章时顺带刷新阅读内容；外部章节（全文搜索）保存后交给 [onContentSaved] 处理。
     */
    private fun saveContent(content: String) {
        Coroutine.async {
            val book = viewModel.getBook() ?: return@async null
            val chapter = viewModel.getChapter(book) ?: return@async null
            BookHelp.saveText(book, chapter, content)
            if (isReadingChapter(book, chapter)) {
                ReadBook.loadContent(ReadBook.durChapterIndex, resetPageOffset = false)
            }
            chapter.index
        }.onSuccess { chapterIndex ->
            chapterIndex?.let { onContentSaved?.invoke(it) }
        }
    }

    /** 是否正好是阅读页正在读的那一章 */
    private fun isReadingChapter(book: Book, chapter: BookChapter): Boolean {
        return ReadBook.book?.bookUrl == book.bookUrl && ReadBook.durChapterIndex == chapter.index
    }

    private fun editTitle(chapter: BookChapter) {
        alert {
            setTitle(R.string.edit)
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater)
            alertBinding.editView.setText(chapter.title)
            setCustomView(alertBinding.root)
            okButton {
                chapter.title = alertBinding.editView.text.toString()
                lifecycleScope.launch {
                    withContext(IO) {
                        chapter.update()
                    }
                    binding.toolBar.title = chapter.getDisplayTitle()
                    if (!editingExternalChapter) {
                        ReadBook.loadContent(ReadBook.durChapterIndex, resetPageOffset = false)
                    }
                    onContentSaved?.invoke(chapter.index)
                }
            }
        }
    }

    class ContentEditViewModel(application: Application) : BaseViewModel(application) {
        val loadStateLiveData = MutableLiveData<Boolean>()
        var content: String? = null

        /** 由外部页面（全文搜索结果页）指定章节；为空时跟随阅读进度 */
        var bookUrl: String? = null
        var chapterIndex: Int? = null

        suspend fun getBook(): Book? {
            return bookUrl?.let { appDb.bookDao.getBook(it) } ?: ReadBook.book
        }

        suspend fun getChapter(book: Book): BookChapter? {
            val index = chapterIndex ?: ReadBook.durChapterIndex
            return appDb.bookChapterDao.getChapter(book.bookUrl, index)
        }

        fun initContent(reset: Boolean = false, success: (String) -> Unit) {
            execute {
                val book = getBook() ?: return@execute null
                val chapter = getChapter(book) ?: return@execute null

                if (reset) {
                    content = null
                    BookHelp.delContent(book, chapter)
                    if (!book.isLocal) ReadBook.bookSource?.let { bookSource ->
                        WebBook.getContentAwait(bookSource, book, chapter)
                    }
                }

                // 懒加载书源且当前章节未完全加载，提示用户稍后编辑（只对正在读的那一章成立）
                val bookSource = ReadBook.bookSource
                if (bookSource != null && bookSource.nextPageLazyLoad) {
                    val textChapter = ReadBook.curTextChapter
                    if (textChapter != null
                        && textChapter.chapter.index == chapter.index
                        && !textChapter.isFullyLoaded()
                    ) {
                        return@execute "[已开启下一页懒加载，加载完成后可编辑]"
                    }
                }

                // 从缓存文件读取（懒加载完成后已保存完整内容）
                return@execute content ?: let {
                    val contentProcessor = ContentProcessor.get(book.name, book.origin)
                    val cachedContent = BookHelp.getContent(book, chapter) ?: return@let null
                    contentProcessor.getContent(book, chapter, cachedContent, includeTitle = false)
                        .toString()
                }
            }.onStart {
                loadStateLiveData.postValue(true)
            }.onSuccess {
                content = it
                success.invoke(it ?: "")
            }.onFinally {
                loadStateLiveData.postValue(false)
            }
        }
    }
}
