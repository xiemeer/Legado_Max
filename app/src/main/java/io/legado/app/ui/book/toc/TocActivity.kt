@file:Suppress("DEPRECATION")

package io.legado.app.ui.book.toc

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import com.google.android.material.tabs.TabLayout
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityChapterListBinding
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.book.isSummarySupported
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.AndroidAlertBuilder
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.about.AppLogDialog
import io.legado.app.ui.book.toc.rule.TxtTocRuleDialog
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.applyTint
import io.legado.app.utils.gone
import io.legado.app.utils.longToastOnUi
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible

/**
 * 目录
 */
class TocActivity : VMBaseActivity<ActivityChapterListBinding, TocViewModel>(),
    TxtTocRuleDialog.CallBack {

    override val binding by viewBinding(ActivityChapterListBinding::inflate)
    override val viewModel by viewModels<TocViewModel>()

    private lateinit var tabLayout: TabLayout
    private var menu: Menu? = null
    private var searchView: SearchView? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private var pendingSearch: Runnable? = null
    private val waitDialog by lazy { WaitDialog(this) }
    private val exportDir = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { uri ->
            when (it.requestCode) {
                1 -> viewModel.saveBookmark(uri)
                2 -> viewModel.saveBookmarkMd(uri)
            }
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        tabLayout = binding.titleBar.findViewById(R.id.tab_layout)
        tabLayout.isTabIndicatorFullWidth = false
        tabLayout.setSelectedTabIndicatorColor(accentColor)
        binding.viewPager.adapter = TabFragmentPageAdapter()
        tabLayout.setupWithViewPager(binding.viewPager)
        tabLayout.tabGravity = TabLayout.GRAVITY_CENTER
        viewModel.bookData.observe(this) {
            menu?.setGroupVisible(R.id.menu_group_text, it.isLocalTxt)
        }
        intent.getStringExtra("bookUrl")?.let {
            viewModel.initBook(it)
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_toc, menu)
        this.menu = menu
        val search = menu.findItem(R.id.menu_search)
        searchView = (search.actionView as SearchView).apply {
            applyTint(primaryTextColor)
            maxWidth = resources.displayMetrics.widthPixels
            onActionViewCollapsed()
            setOnCloseListener {
                tabLayout.visible()
                false
            }
            setOnSearchClickListener { tabLayout.gone() }
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean {
                    viewModel.searchKey = query
                    runSearchNow(query)
                    return false
                }

                override fun onQueryTextChange(newText: String): Boolean {
                    viewModel.searchKey = newText
                    // 梗概参与搜索后单次查询要扫几 MB 文本，逐字符直查会明显掉帧
                    pendingSearch?.let { searchHandler.removeCallbacks(it) }
                    val task = Runnable { runSearchNow(newText) }
                    pendingSearch = task
                    searchHandler.postDelayed(task, SEARCH_DEBOUNCE_MS)
                    return false
                }
            })
            setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchView?.isIconified = true
                }
            }
        }
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        if (tabLayout.selectedTabPosition == 1) {
            menu.setGroupVisible(R.id.menu_group_bookmark, true)
            menu.setGroupVisible(R.id.menu_group_toc, false)
            menu.setGroupVisible(R.id.menu_group_text, false)
            menu.findItem(R.id.menu_bookmark_search_chapter_name)?.isChecked =
                viewModel.searchChapterName
            menu.findItem(R.id.menu_bookmark_search_book_text)?.isChecked =
                viewModel.searchBookText
            menu.findItem(R.id.menu_bookmark_search_content)?.isChecked =
                viewModel.searchContent
        } else {
            menu.setGroupVisible(R.id.menu_group_bookmark, false)
            menu.setGroupVisible(R.id.menu_group_toc, true)
            menu.setGroupVisible(R.id.menu_group_text, viewModel.bookData.value?.isLocalTxt == true)
            // 梗概只对文字书开放，音频/图片/下载站的书连菜单都不出现
            val supported = viewModel.bookData.value?.isSummarySupported == true
            val hasSummary = viewModel.summaryMap.isNotEmpty()
            menu.findItem(R.id.menu_generate_summary)?.apply {
                isVisible = supported
                title = getString(
                    if (viewModel.isSummarizing()) R.string.summary_stop else R.string.summary_generate
                )
            }
            menu.findItem(R.id.menu_show_summary)?.isVisible = supported && hasSummary
            menu.findItem(R.id.menu_clear_summary)?.isVisible = supported && hasSummary
        }
        menu.findItem(R.id.menu_use_replace)?.isChecked =
            AppConfig.tocUiUseReplace
        menu.findItem(R.id.menu_load_word_count)?.isChecked =
            AppConfig.tocCountWords
        menu.findItem(R.id.menu_collapse_volume_name)?.isChecked =
            AppConfig.tocCollapseVolumeName
        menu.findItem(R.id.menu_show_full_chapter_name)?.isChecked =
            AppConfig.tocShowFullChapterName
        menu.findItem(R.id.menu_show_chapter_index)?.isChecked =
            AppConfig.tocShowChapterIndex
        menu.findItem(R.id.menu_show_summary)?.isChecked =
            AppConfig.tocShowChapterSummary
        menu.findItem(R.id.menu_split_long_chapter)?.isChecked =
            viewModel.bookData.value?.getSplitLongChapter() == true
        return super.onMenuOpened(featureId, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_toc_regex -> showDialogFragment(
                TxtTocRuleDialog(viewModel.bookData.value?.tocUrl)
            )

            R.id.menu_split_long_chapter -> {
                viewModel.bookData.value?.let { book ->
                    item.isChecked = !item.isChecked
                    book.setSplitLongChapter(item.isChecked)
                    upBookAndToc(book)
                }
            }

            R.id.menu_reverse_toc -> viewModel.reverseToc {
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
                setResult(RESULT_OK, Intent().apply {
                    putExtra("index", it.durChapterIndex)
                    putExtra("chapterPos", 0)
                })
            }

            R.id.menu_use_replace -> {
                AppConfig.tocUiUseReplace = !item.isChecked
                viewModel.chapterListCallBack?.clearDisplayTitle()
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
            }

            R.id.menu_load_word_count -> {
                AppConfig.tocCountWords = !item.isChecked
                viewModel.upChapterListAdapter()
            }

            R.id.menu_collapse_volume_name -> {
                AppConfig.tocCollapseVolumeName = !item.isChecked
                viewModel.chapterListCallBack?.upChapterList(searchView?.query?.toString())
            }

            R.id.menu_show_full_chapter_name -> {
                AppConfig.tocShowFullChapterName = !item.isChecked
                viewModel.upChapterListAdapter()
            }

            R.id.menu_show_chapter_index -> {
                AppConfig.tocShowChapterIndex = !item.isChecked
                viewModel.upChapterListAdapter()
            }

            R.id.menu_generate_summary -> {
                if (viewModel.isSummarizing()) {
                    viewModel.cancelSummary()
                    longToastOnUi(getString(R.string.summary_stopped))
                    // 已生成的部分要能看见，否则用户会以为白跑了
                    if (viewModel.summaryMap.isNotEmpty()) {
                        AppConfig.tocShowChapterSummary = true
                        menu?.findItem(R.id.menu_show_summary)?.isChecked = true
                        viewModel.chapterListCallBack?.refreshSummaryDisplay()
                    }
                } else {
                    showSummaryRangeDialog()
                }
            }

            R.id.menu_show_summary -> {
                val next = !AppConfig.tocShowChapterSummary
                AppConfig.tocShowChapterSummary = next
                item.isChecked = next
                viewModel.chapterListCallBack?.refreshSummaryDisplay()
            }

            R.id.menu_clear_summary -> confirmClearSummary()

            R.id.menu_export_bookmark -> exportDir.launch {
                requestCode = 1
            }

            R.id.menu_export_md -> exportDir.launch {
                requestCode = 2
            }

            R.id.menu_bookmark_search_chapter_name -> {
                item.isChecked = !item.isChecked
                viewModel.searchChapterName = item.isChecked
                viewModel.startBookmarkSearch(searchView?.query?.toString())
            }

            R.id.menu_bookmark_search_book_text -> {
                item.isChecked = !item.isChecked
                viewModel.searchBookText = item.isChecked
                viewModel.startBookmarkSearch(searchView?.query?.toString())
            }

            R.id.menu_bookmark_search_content -> {
                item.isChecked = !item.isChecked
                viewModel.searchContent = item.isChecked
                viewModel.startBookmarkSearch(searchView?.query?.toString())
            }

            R.id.menu_log -> showDialogFragment<AppLogDialog>()
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun runSearchNow(key: String) {
        pendingSearch?.let { searchHandler.removeCallbacks(it) }
        pendingSearch = null
        if (tabLayout.selectedTabPosition == 1) {
            viewModel.startBookmarkSearch(key)
        } else {
            viewModel.startChapterListSearch(key)
        }
    }

    /**
     * 生成范围选择。
     *
     * 默认「全书已缓存」：首次生成一把扫完，之后每次都会跳过已生成的章节，只补新下载的部分。
     */
    private fun showSummaryRangeDialog() {
        val book = viewModel.bookData.value ?: return
        if (!book.isSummarySupported) {
            longToastOnUi(getString(R.string.summary_unsupported))
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_summary_range, null)
        val rangeGroup = view.findViewById<RadioGroup>(R.id.rg_summary_range)
        val inputs = view.findViewById<View>(R.id.ll_summary_range_inputs)
        val startInput = view.findViewById<EditText>(R.id.et_summary_start)
        val endInput = view.findViewById<EditText>(R.id.et_summary_end)
        val skipDone = view.findViewById<CheckBox>(R.id.cb_summary_skip_done)
        val total = book.totalChapterNum.coerceAtLeast(0)
        startInput.setText("1")
        endInput.setText(total.toString())
        rangeGroup.setOnCheckedChangeListener { _, checkedId ->
            inputs.visibility =
                if (checkedId == R.id.rb_summary_range) View.VISIBLE else View.GONE
        }
        inputs.visibility = View.GONE
        // 注意：本应用主题不是 MaterialComponents 派生，MaterialAlertDialogBuilder 会在
        // 构造时读取 attr/colorSurface 并抛 IllegalArgumentException，必须用项目自带封装。
        AndroidAlertBuilder(this).apply {
            setTitle(R.string.summary_generate)
            setCustomView(view)
            negativeButton(R.string.cancel)
            positiveButton(R.string.ok) {                val range = when (rangeGroup.checkedRadioButtonId) {
                    R.id.rb_summary_range -> {
                        val start = startInput.text.toString().toIntOrNull()
                        val end = endInput.text.toString().toIntOrNull()
                        if (start == null || end == null || start < 1 ||
                            end < start || end > total
                        ) {
                            longToastOnUi(getString(R.string.summary_range_invalid))
                            return@positiveButton
                        }
                        (start - 1)..(end - 1)
                    }

                    R.id.rb_summary_current -> {
                        val index = book.durChapterIndex.coerceAtLeast(0)
                        index..index
                    }

                    else -> null
                }
                startSummary(range, skipDone.isChecked)
            }
        }.show()
    }

    private fun startSummary(range: IntRange?, skipDone: Boolean) {
        viewModel.startSummary(range, skipDone) { progress ->
            // 首次生成完自动打开显示开关，省得用户再点一次
            if (progress.generated > 0) {
                AppConfig.tocShowChapterSummary = true
                menu?.findItem(R.id.menu_show_summary)?.isChecked = true
            }
            viewModel.chapterListCallBack?.refreshSummaryDisplay()
            longToastOnUi(
                getString(
                    R.string.summary_done,
                    progress.generated,
                    progress.skippedNoCache,
                    progress.skippedEmpty,
                )
            )
        }
    }

    private fun confirmClearSummary() {
        AndroidAlertBuilder(this).apply {
            setTitle(R.string.summary_clear)
            setMessage(R.string.summary_clear_confirm)
            negativeButton(R.string.cancel)
            positiveButton(R.string.ok) {
                viewModel.clearSummaries {
                    viewModel.chapterListCallBack?.refreshSummaryDisplay()
                    longToastOnUi(getString(R.string.summary_cleared))
                }
            }
        }.show()
    }

    override fun onTocRegexDialogResult(tocRegex: String) {
        viewModel.bookData.value?.let { book ->
            book.tocUrl = tocRegex
            upBookAndToc(book)
        }
    }

    private fun upBookAndToc(book: Book) {
        waitDialog.show()
        viewModel.upBookTocRule(book) {
            waitDialog.dismiss()
            if (ReadBook.book == book) {
                if (it == null) {
                    ReadBook.upMsg(null)
                } else {
                    ReadBook.upMsg("LoadTocError:${it.localizedMessage}")
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private inner class TabFragmentPageAdapter :
        FragmentPagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

        override fun getItem(position: Int): Fragment {
            return when (position) {
                1 -> BookmarkFragment()
                else -> ChapterListFragment()
            }
        }

        override fun getCount(): Int {
            return 2
        }

        override fun getPageTitle(position: Int): CharSequence {
            return when (position) {
                1 -> getString(R.string.bookmark)
                else -> getString(R.string.chapter_list)
            }
        }

    }

    override fun onDestroy() {
        pendingSearch?.let { searchHandler.removeCallbacks(it) }
        pendingSearch = null
        super.onDestroy()
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 200L
    }

}
