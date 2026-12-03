package io.legado.app.ui.book.txtsolidify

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

class TxtSolidifyActivity : BaseComposeActivity() {

    private val viewModel by viewModels<TxtSolidifyViewModel>()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val bookUrl = intent.getStringExtra(EXTRA_BOOK_URL).orEmpty()
        if (bookUrl.isEmpty()) {
            finish()
            return
        }
        val useReplace = intent.takeIf { it.hasExtra(EXTRA_USE_REPLACE) }
            ?.getBooleanExtra(EXTRA_USE_REPLACE, true)
        val reSegment = intent.takeIf { it.hasExtra(EXTRA_RE_SEGMENT) }
            ?.getBooleanExtra(EXTRA_RE_SEGMENT, false)
        viewModel.load(bookUrl, useReplace, reSegment)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect { event ->
                    when (event) {
                        is TxtSolidifyEvent.Message -> toastOnUi(event.text)
                    }
                }
            }
        }
    }

    @Composable
    override fun ComposeContent() {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        TxtSolidifyScreen(
            state = state,
            onBack = { finish() },
            onToggleChineseConvert = viewModel::toggleChineseConvert,
            onToggleReSegment = viewModel::toggleReSegment,
            onCommit = viewModel::commit,
        )
    }

    companion object {
        private const val EXTRA_BOOK_URL = "bookUrl"
        private const val EXTRA_USE_REPLACE = "useReplace"
        private const val EXTRA_RE_SEGMENT = "reSegment"

        fun start(context: Context, bookUrl: String, useReplace: Boolean, reSegment: Boolean) {
            context.startActivity(
                Intent(context, TxtSolidifyActivity::class.java)
                    .putExtra(EXTRA_BOOK_URL, bookUrl)
                    .putExtra(EXTRA_USE_REPLACE, useReplace)
                    .putExtra(EXTRA_RE_SEGMENT, reSegment),
            )
        }
    }
}
