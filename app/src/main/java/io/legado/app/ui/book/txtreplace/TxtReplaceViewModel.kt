package io.legado.app.ui.book.txtreplace

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.R
import io.legado.app.data.repository.TxtReplaceRepository
import io.legado.app.help.book.TxtReplaceEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.regex.PatternSyntaxException

/**
 * 本地 TXT 批量替换 ViewModel。
 *
 * 状态全部收进 [TxtReplaceUiState]，一次性提示走 Channel（Compose 规范 §4.1）：
 * toast 类事件只留最新，用 CONFLATED 而不是默认的 RENDEZVOUS，避免页面不可见时静默丢消息。
 */
class TxtReplaceViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = TxtReplaceRepository()
    private val app: Application get() = getApplication()

    private val _uiState = MutableStateFlow(TxtReplaceUiState())
    val uiState: StateFlow<TxtReplaceUiState> = _uiState.asStateFlow()

    /** 仅承载 toast，后到覆盖先到（CONFLATED） */
    private val _events = Channel<TxtReplaceEvent>(Channel.CONFLATED)
    val events = _events.receiveAsFlow()

    private var bookUrl: String = ""

    fun load(bookUrl: String) {
        if (this.bookUrl == bookUrl && !_uiState.value.loading) return
        this.bookUrl = bookUrl
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadError = null) }
            runCatching { repository.open(bookUrl) }
                .onSuccess { doc ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            fileName = doc.fileName,
                            filePath = doc.filePath,
                            charsetName = doc.charsetName,
                            sizeBytes = doc.sizeBytes,
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(loading = false, loadError = e.toUserMessage()) }
                }
        }
    }

    fun updateFind(value: String) {
        _uiState.update { it.copy(find = value).resetPreview() }
    }

    fun updateReplacement(value: String) {
        _uiState.update { it.copy(replacement = value).resetPreview() }
    }

    fun toggleRegex() {
        _uiState.update { it.copy(regex = !it.regex).resetPreview() }
    }

    fun toggleIgnoreCase() {
        _uiState.update { it.copy(ignoreCase = !it.ignoreCase).resetPreview() }
    }

    fun toggleDotAll() {
        _uiState.update { it.copy(dotAll = !it.dotAll).resetPreview() }
    }

    fun preview() {
        val state = _uiState.value
        if (state.find.isEmpty()) {
            _events.trySend(TxtReplaceEvent.Message(app.getString(R.string.txt_replace_empty_find)))
            return
        }
        if (state.previewing) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(previewing = true, previewError = null, hint = null, suggestion = null, savedCount = null)
            }
            runCatching {
                repository.preview(
                    bookUrl = bookUrl,
                    find = state.find,
                    replacement = state.replacement,
                    options = state.options(),
                )
            }.onSuccess { preview ->
                val current = _uiState.value
                // 匹配期间用户又改了输入：结果已过期，丢弃，避免显示一个对不上的命中数
                if (current.find != state.find ||
                    current.replacement != state.replacement ||
                    current.options() != state.options()
                ) {
                    _uiState.update { it.copy(previewing = false) }
                    return@onSuccess
                }
                // 零命中时分析原因：从阅读页复制的查找串常带段首缩进或已被替换规则改写
                val diagnostic = if (preview.total == 0) {
                    runCatching { repository.diagnose(bookUrl, state.find, state.options()) }.getOrNull()
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        previewing = false,
                        preview = preview,
                        previewError = if (preview.total == 0) app.getString(R.string.txt_replace_no_match) else null,
                        hint = diagnostic?.detail?.takeIf { detail -> detail.isNotBlank() },
                        suggestion = diagnostic?.suggestion,
                    )
                }
            }.onFailure { e ->
                _uiState.update {
                    it.copy(previewing = false, preview = null, previewError = e.toUserMessage())
                }
            }
        }
    }

    fun save() {
        val state = _uiState.value
        if (state.saving || (state.preview?.total ?: 0) == 0) return
        viewModelScope.launch {
            _uiState.update { it.copy(saving = true) }
            runCatching {
                repository.commit(
                    bookUrl = bookUrl,
                    find = state.find,
                    replacement = state.replacement,
                    options = state.options(),
                )
            }.onSuccess { result ->
                _uiState.update {
                    it.copy(
                        saving = false,
                        savedCount = result.replacedCount,
                        preview = null,
                        previewError = null,
                    )
                }
                val message = if (result.readerRefreshed) {
                    app.getString(R.string.txt_replace_saved_refreshed, result.replacedCount)
                } else {
                    app.getString(R.string.txt_replace_saved, result.replacedCount)
                }
                _events.trySend(TxtReplaceEvent.Message(message))
            }.onFailure { e ->
                _uiState.update { it.copy(saving = false) }
                _events.trySend(TxtReplaceEvent.Message(e.toUserMessage()))
            }
        }
    }

    /** 采纳诊断给出的查找串并立即重新预览，不用用户手动再点一次 */
    fun applySuggestion() {
        val suggestion = _uiState.value.suggestion ?: return
        _uiState.update { it.copy(find = suggestion).resetPreview() }
        preview()
    }

    private fun TxtReplaceUiState.options() =
        TxtReplaceEngine.Options(regex = regex, ignoreCase = ignoreCase, dotAll = dotAll)

    private fun TxtReplaceUiState.resetPreview() = copy(
        preview = null, previewError = null, hint = null, suggestion = null, savedCount = null
    )

    private fun Throwable.toUserMessage(): String = when (this) {
        is PatternSyntaxException -> app.getString(R.string.txt_replace_regex_error, message.orEmpty())
        is IOException -> message ?: app.getString(R.string.txt_replace_unknown_error)
        else -> message ?: app.getString(R.string.txt_replace_unknown_error)
    }
}

/** 一次性事件：目前只有 toast，导航由 Activity 自己决定 */
sealed interface TxtReplaceEvent {
    data class Message(val text: String) : TxtReplaceEvent
}
