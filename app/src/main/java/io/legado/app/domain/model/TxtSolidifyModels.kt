package io.legado.app.domain.model

/** 固化净化到原文件时的可选效果；useReplace 由阅读页开关决定，不经调用方猜默认值 */
data class SolidifyOptions(
    val useReplace: Boolean,
    val chineseConvert: Boolean = false,
    val reSegment: Boolean = false,
)

data class SolidifyPreview(
    val bookName: String,
    val filePath: String,
    val chapterCount: Int,
    val volumeCount: Int,
    val editedCount: Int,
    val useReplace: Boolean,
    val reSegment: Boolean,
    val ruleCount: Int,
    val estimatedBytes: Long,
)

data class SolidifyResult(
    val ok: Boolean,
    val message: String,
    val backupPath: String? = null,
    val newChapterCount: Int = 0,
    val matchedBookmarks: Int = 0,
    val unmatchedBookmarks: List<String> = emptyList(),
    val restoredPosition: Boolean = false,
    val rolledBack: Boolean = false,
)
