package io.legado.app.ui.book.toc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import io.legado.app.R
import io.legado.app.base.adapter.DiffRecyclerAdapter
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.data.dao.ChapterSummaryLite
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.databinding.ItemChapterListBinding
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ChapterIndexLabel
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.theme.ThemeUtils
import io.legado.app.lib.theme.accentColor
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.gone
import io.legado.app.utils.longToastOnUi
import io.legado.app.utils.visible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class ChapterListAdapter(context: Context, val callback: Callback) :
    DiffRecyclerAdapter<BookChapter, ItemChapterListBinding>(context) {

    val cacheFileNames = hashSetOf<String>()
    /** 格式化章节名 -> 已导出图片数；由目录 Fragment 整书一次扫描填充，渲染时只读内存表。 */
    val downloadedChapters = ConcurrentHashMap<String, Int>()
    private val displayTitleMap = ConcurrentHashMap<String, String>()
    private val handler = Handler(Looper.getMainLooper())

    private var fullItems: List<BookChapter> = emptyList()
    /** 全书序号表：只由全量目录重建，搜索结果视图沿用同一份表保持全书编号 */
    private var chapterOrderMap: Map<Int, Int> = emptyMap()
    private val collapsedVolumes = mutableSetOf<Int>()
    private var pendingVolumeToggleIndex: Int? = null

    /** 章节序号 → 梗概，直接引用 ViewModel 的实时表，避免整表复制 */
    var summarySource: Map<Int, ChapterSummaryLite> = emptyMap()
    /** 章节序号 → 要点原文，详细模式下一次性载入，滚动时零查询 */
    var pointsByIndex: Map<Int, String> = emptyMap()
    var showSummary: Boolean = AppConfig.tocShowChapterSummary
    /** 搜索关键词，用于梗概内高亮 */
    var highlightKey: String? = null
    /** 开关关闭时，长按临时展开的章节序号 */
    private val peekExpanded = mutableSetOf<Int>()

    private val highlightColor by lazy {
        (context.accentColor and 0x00FFFFFF) or 0x40000000
    }

    override val diffItemCallback: DiffUtil.ItemCallback<BookChapter>
        get() = object : DiffUtil.ItemCallback<BookChapter>() {

            override fun areItemsTheSame(
                oldItem: BookChapter,
                newItem: BookChapter
            ): Boolean {
                return oldItem.index == newItem.index
            }

            override fun areContentsTheSame(
                oldItem: BookChapter,
                newItem: BookChapter
            ): Boolean {
                return oldItem.bookUrl == newItem.bookUrl
                        && oldItem.url == newItem.url
                        && oldItem.isVip == newItem.isVip
                        && oldItem.isPay == newItem.isPay
                        && oldItem.title == newItem.title
                        && oldItem.tag == newItem.tag
                        && oldItem.wordCount == newItem.wordCount
                        && oldItem.isVolume == newItem.isVolume
            }

        }

    private var upDisplayTileJob: Coroutine<*>? = null

    override fun onCurrentListChanged() {
        super.onCurrentListChanged()
        pendingVolumeToggleIndex?.let { volumeIndex ->
            handler.post {
                val index = getItems().indexOfFirst { it.index == volumeIndex }
                if (index >= 0) {
                    notifyItemChanged(index)
                }
            }
            pendingVolumeToggleIndex = null
        }
        callback.onListChanged()
    }

    fun setChapterItems(
        items: List<BookChapter>,
        applyCollapse: Boolean = true,
        rebuildOrder: Boolean = true,
    ) {
        // 序号表只认全量目录；搜索结果命中全量中的若干章，沿用全量序号
        if (rebuildOrder) {
            chapterOrderMap = ChapterIndexLabel.buildOrderMap(items)
        }
        fullItems = items
        if (applyCollapse) {
            resetCollapsedVolumes()
            autoExpandVolumeForChapter(callback.durChapterIndex())
            applyFilter()
        } else {
            setItems(items)
        }
    }

    private fun resetCollapsedVolumes() {
        collapsedVolumes.clear()
        if (!AppConfig.tocCollapseVolumeName) return
        fullItems.forEachIndexed { index, item ->
            if (item.isVolume && index < fullItems.lastIndex && !fullItems[index + 1].isVolume) {
                collapsedVolumes.add(item.index)
            }
        }
    }

    private fun autoExpandVolumeForChapter(chapterIndex: Int) {
        var volumeIndex = -1
        for (item in fullItems) {
            if (item.isVolume) {
                volumeIndex = item.index
            }
            if (item.index == chapterIndex) {
                break
            }
        }
        if (volumeIndex >= 0) {
            collapsedVolumes.remove(volumeIndex)
        }
    }

    private fun applyFilter() {
        if (collapsedVolumes.isEmpty()) {
            setItems(fullItems)
            return
        }
        val filtered = mutableListOf<BookChapter>()
        var skipUntilNextVolume = false
        for (item in fullItems) {
            if (item.isVolume) {
                skipUntilNextVolume = item.index in collapsedVolumes
                filtered.add(item)
            } else if (!skipUntilNextVolume) {
                filtered.add(item)
            }
        }
        setItems(filtered)
    }

    fun toggleVolume(volumeIndex: Int) {
        if (volumeIndex in collapsedVolumes) {
            collapsedVolumes.remove(volumeIndex)
        } else {
            collapsedVolumes.add(volumeIndex)
        }
        pendingVolumeToggleIndex = volumeIndex
        applyFilter()
    }

    fun isVolumeCollapsed(volumeIndex: Int): Boolean {
        return volumeIndex in collapsedVolumes
    }

    private fun volumeHasChapters(volumeIndex: Int): Boolean {
        var found = false
        for (item in fullItems) {
            if (item.index == volumeIndex) {
                found = true
                continue
            }
            if (found) {
                if (item.isVolume) return false
                return true
            }
        }
        return false
    }

    private fun isCurrentVolume(volumeIndex: Int): Boolean {
        val durChapterIndex = callback.durChapterIndex()
        var inVolume = false
        for (item in fullItems) {
            if (item.isVolume) {
                inVolume = item.index == volumeIndex
            }
            if (item.index == durChapterIndex) {
                return inVolume
            }
        }
        return false
    }

    fun notifyChapterChanged(chapterIndex: Int) {
        getItems().forEachIndexed { index, bookChapter ->
            if (bookChapter.index == chapterIndex) {
                notifyItemChanged(index, true)
            }
        }
    }

    /** 关闭总开关时清掉长按临时展开，否则这些行会留着一块梗概 */
    fun clearPeek() {
        peekExpanded.clear()
    }

    /** 梗概批量更新：只刷新变化的行，避免整表重绑 */
    fun onSummariesChanged(indexes: List<Int>, replaceAll: Boolean) {
        if (replaceAll || indexes.isEmpty()) {
            notifyItemRangeChanged(0, itemCount)
            return
        }
        val positions = HashMap<Int, Int>(indexes.size)
        getItems().forEachIndexed { position, chapter ->
            if (chapter.index in indexes) positions[chapter.index] = position
        }
        indexes.forEach { chapterIndex ->
            positions[chapterIndex]?.let { notifyItemChanged(it) }
        }
    }

    /** 渲染梗概块：标题对不上（目录位移）就不显示，宁缺勿错 */
    private fun bindSummary(binding: ItemChapterListBinding, chapter: BookChapter) {
        if (chapter.isVolume) {
            binding.llSummary.gone()
            return
        }
        val summary = summarySource[chapter.index]
        val matched = summary != null && summary.chapterTitle == chapter.title.take(120)
        if (!matched) {
            peekExpanded.remove(chapter.index)
            binding.llSummary.gone()
            return
        }
        if (!showSummary && chapter.index !in peekExpanded) {
            binding.llSummary.gone()
            return
        }
        binding.llSummary.visible()
        binding.tvSummaryOne.text = highlight(summary.oneLine)

        val points = pointsByIndex[chapter.index]
        if (points.isNullOrBlank()) {
            binding.tvSummaryPoints.gone()
        } else {
            binding.tvSummaryPoints.visible()
            val text = points.lines()
                .filter { it.isNotBlank() }
                .joinToString("\n") { "· $it" }
            binding.tvSummaryPoints.text = highlight(text)
        }

        if (summary.people.isBlank()) {
            binding.tvSummaryPeople.gone()
        } else {
            binding.tvSummaryPeople.visible()
            binding.tvSummaryPeople.text = highlight(
                context.getString(
                    R.string.summary_people_prefix,
                    summary.people.replace(" ", "　")
                )
            )
        }

        if (summary.keywords.isBlank()) {
            binding.tvSummaryKeywords.gone()
        } else {
            binding.tvSummaryKeywords.visible()
            binding.tvSummaryKeywords.text = highlight(
                context.getString(
                    R.string.summary_keywords_prefix,
                    summary.keywords.replace(" ", "　")
                )
            )
        }
    }

    /** 命中词高亮，只看梗概块，不动标题 */
    private fun highlight(text: String): CharSequence {
        val key = highlightKey
        if (key.isNullOrBlank() || text.isEmpty()) return text
        val spannable = SpannableString(text)
        var from = text.indexOf(key, 0, true)
        var guard = 0
        while (from >= 0 && guard < 200) {
            spannable.setSpan(
                BackgroundColorSpan(highlightColor),
                from,
                from + key.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            from = text.indexOf(key, from + key.length, true)
            guard++
        }
        return spannable
    }

    fun clearDisplayTitle() {
        upDisplayTileJob?.cancel()
        displayTitleMap.clear()
    }

    fun upDisplayTitles(startIndex: Int) {
        upDisplayTileJob?.cancel()
        upDisplayTileJob = Coroutine.async(callback.scope) {
            val book = callback.book ?: return@async
            val replaceRules = ContentProcessor.get(book.name, book.origin).getTitleReplaceRules()
            val replaceBook = book.toReplaceBook()
            val useReplace = AppConfig.tocUiUseReplace && book.getUseReplaceRule()
            val items = getItems()
            // 收集需要刷新的位置, 计算完后批量 notifyItemRangeChanged, 避免逐项刷新引发闪烁
            val changedForward = mutableListOf<Int>()
            val changedBackward = mutableListOf<Int>()
            launch {
                for (i in startIndex until items.size) {
                    val item = items[i]
                    if (displayTitleMap[item.title] == null) {
                        ensureActive()
                        val displayTitle = item.getDisplayTitle(replaceRules, useReplace, replaceBook = replaceBook)
                        ensureActive()
                        displayTitleMap[item.title] = displayTitle
                        changedForward.add(i)
                    }
                }
                flushChangedItems(changedForward)
            }
            launch {
                for (i in startIndex downTo 0) {
                    val item = items[i]
                    if (displayTitleMap[item.title] == null) {
                        ensureActive()
                        val displayTitle = item.getDisplayTitle(replaceRules, useReplace, replaceBook = replaceBook)
                        ensureActive()
                        displayTitleMap[item.title] = displayTitle
                        changedBackward.add(i)
                    }
                }
                flushChangedItems(changedBackward)
            }
        }
    }

    /**
     * 将分散的 [notifyItemChanged] 合并为连续区间的 [notifyItemRangeChanged],
     * 减少 RecyclerView 的刷新次数, 避免逐项刷新动画造成的视觉闪烁。
     */
    private fun flushChangedItems(positions: List<Int>) {
        if (positions.isEmpty()) return
        handler.post {
            val sorted = positions.sorted()
            var rangeStart = sorted.first()
            var prev = rangeStart
            for (i in 1 until sorted.size) {
                val cur = sorted[i]
                if (cur == prev + 1) {
                    prev = cur
                    continue
                }
                notifyItemRangeChanged(rangeStart, prev - rangeStart + 1, true)
                rangeStart = cur
                prev = cur
            }
            notifyItemRangeChanged(rangeStart, prev - rangeStart + 1, true)
        }
    }

    private fun getDisplayTitle(chapter: BookChapter): String {
        return displayTitleMap[chapter.title] ?: chapter.title
    }

    /** 仅供 TextView 展示：开关打开时加全书序号，关闭时与纯标题完全一致 */
    private fun visibleTitle(chapter: BookChapter): String {
        if (!AppConfig.tocShowChapterIndex) return getDisplayTitle(chapter)
        return ChapterIndexLabel.decorate(
            getDisplayTitle(chapter),
            chapterOrderMap[chapter.index],
        )
    }

    override fun getViewBinding(parent: ViewGroup): ItemChapterListBinding {
        return ItemChapterListBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemChapterListBinding,
        item: BookChapter,
        payloads: MutableList<Any>
    ) {
        binding.run {
            val isDur = callback.durChapterIndex() == item.index
            val cached = callback.isLocalBook
                    || item.isVolume
                    || cacheFileNames.contains(item.getFileName())
            val downloaded = if (item.isVolume) null
            else downloadedChapters[BookHelp.formatChapterName(item.title)]
            if (payloads.isEmpty()) {
                val isCurrentVol = isCurrentVolume(item.index)
                val textColor = if (isDur || (item.isVolume && isCurrentVol)) {
                    context.accentColor
                } else {
                    context.getCompatColor(R.color.primaryText)
                }
                tvChapterName.setTextColor(textColor)
                tvChapterName.text = visibleTitle(item)
                tvChapterName.isSingleLine = !AppConfig.tocShowFullChapterName
                if (item.isVolume) {
                    if (isCurrentVol) {
                        tvChapterItem.setBackgroundColor(context.getCompatColor(R.color.btn_bg_press))
                    } else {
                        tvChapterItem.background =
                            ThemeUtils.resolveDrawable(context, android.R.attr.selectableItemBackground)
                    }
                    if (volumeHasChapters(item.index)) {
                        ivVolumeIndicator.visible()
                        ivVolumeIndicator.rotation =
                            if (isVolumeCollapsed(item.index)) 0f else 90f
                        ivVolumeIndicator.setColorFilter(textColor)
                    } else {
                        ivVolumeIndicator.gone()
                    }
                } else {
                    tvChapterItem.background =
                        ThemeUtils.resolveDrawable(context, android.R.attr.selectableItemBackground)
                    ivVolumeIndicator.gone()
                }

                if (!item.tag.isNullOrEmpty()) {
                    tvTag.text = item.tag
                    tvTag.visible()
                } else {
                    tvTag.gone()
                }
                if (AppConfig.tocCountWords && !item.wordCount.isNullOrEmpty() && !item.isVolume) {
                    tvWordCount.text = item.wordCount
                    tvWordCount.visible()
                } else {
                    tvWordCount.gone()
                }

                if (item.isVip && !item.isPay) {
                    ivLocked.visible()
                } else {
                    ivLocked.gone()
                }

                upHasCache(binding, isDur, cached, downloaded)
            } else {
                // 仅当展示文本与当前文本不同时才赋值, 避免无意义重绘
                val displayTitle = visibleTitle(item)
                if (tvChapterName.text?.toString() != displayTitle) {
                    tvChapterName.text = displayTitle
                }
                tvChapterName.isSingleLine = !AppConfig.tocShowFullChapterName
                upHasCache(binding, isDur, cached, downloaded)
            }
        }
        bindSummary(binding, item)
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemChapterListBinding) {
        holder.itemView.setOnClickListener {
            getItem(holder.layoutPosition)?.let {
                if (it.isVolume) {
                    toggleVolume(it.index)
                } else {
                    callback.openChapter(it)
                }
            }
        }
        holder.itemView.setOnLongClickListener {
            getItem(holder.layoutPosition)?.let { item ->
                if (item.isVolume) return@let
                val summary = summarySource[item.index]
                val matched = summary != null && summary.chapterTitle == item.title.take(120)
                if (!showSummary && matched) {
                    // 开关关闭时，长按单章临时展开/收起梗概
                    if (!peekExpanded.remove(item.index)) peekExpanded.add(item.index)
                    notifyChapterChanged(item.index)
                } else {
                    context.longToastOnUi(getDisplayTitle(item))
                }
            }
            true
        }
    }

    private fun upHasCache(
        binding: ItemChapterListBinding,
        isDur: Boolean,
        cached: Boolean,
        downloaded: Int?
    ) = binding.apply {
        when {
            isDur -> {
                ivChecked.clearColorFilter()
                ivChecked.setImageResource(R.drawable.ic_check)
                ivChecked.visible()
            }
            // 独立「已下载」标记：与云朵(未缓存)、对勾(当前章)、无图标(已缓存正文)区分
            downloaded != null && downloaded > 0 -> {
                ivChecked.setImageResource(R.drawable.ic_download_line)
                ivChecked.setColorFilter(context.getCompatColor(R.color.secondaryText))
                ivChecked.visible()
            }
            cached -> ivChecked.gone()
            else -> {
                ivChecked.clearColorFilter()
                ivChecked.setImageResource(R.drawable.ic_outline_cloud_24)
                ivChecked.visible()
            }
        }
    }

    interface Callback {
        val scope: CoroutineScope
        val book: Book?
        val isLocalBook: Boolean
        fun openChapter(bookChapter: BookChapter)
        fun durChapterIndex(): Int
        fun onListChanged()
    }

}
