package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 章节梗概（离线抽取式）。
 *
 * 独立成表而不是挂在 [BookChapter] 上：目录刷新走 `delByBook` + 重插，
 * 挂在章节表里的派生数据每次更新目录都会丢。
 *
 * 主键用 (bookUrl, chapterIndex)，另外存一份 chapterTitle 用于识别目录漂移：
 * 换源或重新拉目录后章节可能整体位移，标题对不上就当作没有梗概，不显示错内容。
 *
 * 派生数据不进备份，删书时随外键级联删除。
 */
@Entity(
    tableName = "chapter_summaries",
    primaryKeys = ["bookUrl", "chapterIndex"],
    indices = [Index(value = ["bookUrl"])],
    foreignKeys = [
        ForeignKey(
            entity = Book::class,
            parentColumns = ["bookUrl"],
            childColumns = ["bookUrl"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
data class ChapterSummary(
    val bookUrl: String = "",
    val chapterIndex: Int = 0,
    /** 生成时的章节标题，用于校验目录是否位移 */
    val chapterTitle: String = "",
    /** 一句话摘要，目录精简模式只显示这一条 */
    val oneLine: String = "",
    /** 要点，换行分隔 */
    val pointsText: String = "",
    /** 人物，空格分隔 */
    val people: String = "",
    /** 关键词，空格分隔 */
    val keywords: String = "",
    /** 本章去空白字数 */
    val charCount: Int = 0,
    /** 算法版本，升级后可整体作废 */
    val version: Int = 1,
    val createdAt: Long = 0L,
) {

    /** 展示用要点列表 */
    fun points(): List<String> =
        if (pointsText.isEmpty()) emptyList() else pointsText.split('\n').filter { it.isNotEmpty() }

    /** 展示用人物列表 */
    fun peopleList(): List<String> =
        if (people.isEmpty()) emptyList() else people.split(' ').filter { it.isNotEmpty() }

    /** 展示用关键词列表 */
    fun keywordList(): List<String> =
        if (keywords.isEmpty()) emptyList() else keywords.split(' ').filter { it.isNotEmpty() }
}
