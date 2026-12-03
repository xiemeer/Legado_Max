package io.legado.app.domain.model

/**
 * 本地 TXT 批量替换页面的文件信息（UI 只依赖这个模型，不碰 Book 实体）。
 */
data class TxtReplaceDocument(
    val bookUrl: String,
    val bookName: String,
    val fileName: String,
    val filePath: String,
    val charsetName: String,
    val sizeBytes: Long,
)

/**
 * 保存结果。
 *
 * @param replacedCount 实际替换处数
 * @param backupPath 落盘前备份的原文件路径，失败时为 null
 * @param readerRefreshed 是否已通知正在阅读的页面刷新（未在阅读该书时为 false，下次打开自动重载）
 */
data class TxtReplaceCommitResult(
    val replacedCount: Int,
    val backupPath: String?,
    val readerRefreshed: Boolean,
)
