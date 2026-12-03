package io.legado.app.ui.book.txtreplace

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.legado.app.base.BaseComposeActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.launch

/**
 * 本地 TXT 整文件批量替换页。
 *
 * 只处理本地 TXT（`Book.isLocalTxt`）：替换直接写回原文件，随后清章节缓存并让阅读页
 * 重新解析目录，因此保存完不需要退出重进就能看到改动。
 */
class TxtReplaceActivity : BaseComposeActivity() {

    private val viewModel by viewModels<TxtReplaceViewModel>()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val bookUrl = intent.getStringExtra(EXTRA_BOOK_URL).orEmpty()
        if (bookUrl.isEmpty()) {
            finish()
            return
        }
        viewModel.load(bookUrl)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect { event ->
                    when (event) {
                        is TxtReplaceEvent.Message -> toastOnUi(event.text)
                    }
                }
            }
        }
    }

    @Composable
    override fun ComposeContent() {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        TxtReplaceScreen(
            state = state,
            onBack = { finish() },
            onFindChange = viewModel::updateFind,
            onReplacementChange = viewModel::updateReplacement,
            onToggleRegex = viewModel::toggleRegex,
            onToggleIgnoreCase = viewModel::toggleIgnoreCase,
            onToggleDotAll = viewModel::toggleDotAll,
            onPreview = viewModel::preview,
            onSave = viewModel::save,
            onApplySuggestion = viewModel::applySuggestion
        )
    }

    companion object {
        private const val EXTRA_BOOK_URL = "bookUrl"

        fun start(context: Context, bookUrl: String) {
            context.startActivity(
                Intent(context, TxtReplaceActivity::class.java)
                    .putExtra(EXTRA_BOOK_URL, bookUrl)
            )
        }
    }
}
