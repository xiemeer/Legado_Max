package io.legado.app.ui.book.txtsolidify

import io.legado.app.domain.model.SolidifyPreview
import io.legado.app.domain.model.SolidifyResult

data class TxtSolidifyUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val preview: SolidifyPreview? = null,
    /** 由阅读页开关决定，确认页只展示、不提供第二个开关 */
    val useReplace: Boolean = true,
    val chineseConvert: Boolean = false,
    /** 初值跟随阅读页，确认页仍可用 chip 覆盖 */
    val reSegment: Boolean = false,
    val committing: Boolean = false,
    val result: SolidifyResult? = null,
) {
    val canCommit: Boolean
        get() = preview != null && !committing && !loading && loadError == null
}
