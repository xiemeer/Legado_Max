package io.legado.app.ui.book.txtreplace

import io.legado.app.help.book.TxtReplaceEngine

/**
 * 本地 TXT 批量替换页面状态。
 *
 * [preview] 为「上次预览」的结果：用户一改查找/替换内容就置空，避免把已经过期的
 * 命中数量当成保存结果展示。
 */
data class TxtReplaceUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val fileName: String = "",
    val filePath: String = "",
    val charsetName: String = "",
    val sizeBytes: Long = 0L,
    val find: String = "",
    val replacement: String = "",
    val regex: Boolean = true,
    val ignoreCase: Boolean = false,
    val dotAll: Boolean = false,
    val previewing: Boolean = false,
    val preview: TxtReplaceEngine.Preview? = null,
    val previewError: String? = null,
    /** 零命中时告诉用户「为什么看着一样却搜不到」，并给出可一键重试的查找串 */
    val hint: String? = null,
    val suggestion: String? = null,
    val saving: Boolean = false,
    val savedCount: Int? = null,
) {

    val canPreview: Boolean
        get() = find.isNotEmpty() && !previewing && !saving && loadError == null && !loading

    val canSave: Boolean
        get() = (preview?.total ?: 0) > 0 && !saving && !previewing
}
