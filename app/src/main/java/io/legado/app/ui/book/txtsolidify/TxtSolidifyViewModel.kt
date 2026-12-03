package io.legado.app.ui.book.txtsolidify

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.R
import io.legado.app.data.repository.TxtSolidifyRepository
import io.legado.app.domain.model.SolidifyOptions
import io.legado.app.domain.model.SolidifyResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TxtSolidifyViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = TxtSolidifyRepository()
    private val app: Application get() = getApplication()

    private val _uiState = MutableStateFlow(TxtSolidifyUiState())
    val uiState: StateFlow<TxtSolidifyUiState> = _uiState.asStateFlow()

    private val _events = Channel<TxtSolidifyEvent>(Channel.CONFLATED)
    val events = _events.receiveAsFlow()

    private var bookUrl: String = ""

    fun load(
        bookUrl: String,
        useReplaceFromIntent: Boolean? = null,
        reSegmentFromIntent: Boolean? = null,
    ) {
        if (this.bookUrl == bookUrl && !_uiState.value.loading && _uiState.value.preview != null) return
        this.bookUrl = bookUrl
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadError = null) }
            runCatching { repository.preview(bookUrl, useReplaceFromIntent, reSegmentFromIntent) }
                .onSuccess { preview ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            preview = preview,
                            useReplace = preview.useReplace,
                            reSegment = preview.reSegment,
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(loading = false, loadError = e.message ?: app.getString(R.string.txt_solidify_unknown_error))
                    }
                }
        }
    }

    fun toggleChineseConvert() {
        _uiState.update { it.copy(chineseConvert = !it.chineseConvert, result = null) }
    }

    fun toggleReSegment() {
        _uiState.update { it.copy(reSegment = !it.reSegment, result = null) }
    }

    fun commit() {
        val state = _uiState.value
        if (state.committing || state.preview == null) return
        viewModelScope.launch {
            _uiState.update { it.copy(committing = true, result = null) }
            val result = runCatching {
                repository.commit(
                    bookUrl = bookUrl,
                    options = SolidifyOptions(
                        useReplace = state.useReplace,
                        chineseConvert = state.chineseConvert,
                        reSegment = state.reSegment,
                    ),
                )
            }.getOrDefault(
                SolidifyResult(
                    ok = false,
                    message = app.getString(R.string.txt_solidify_unknown_error),
                ),
            )
            _uiState.update { it.copy(committing = false, result = result) }
            val text = if (result.ok) {
                app.getString(R.string.txt_solidify_done, result.newChapterCount, result.matchedBookmarks)
            } else {
                app.getString(R.string.txt_solidify_failed, result.message)
            }
            _events.trySend(TxtSolidifyEvent.Message(text))
        }
    }
}

sealed interface TxtSolidifyEvent {
    data class Message(val text: String) : TxtSolidifyEvent
}
