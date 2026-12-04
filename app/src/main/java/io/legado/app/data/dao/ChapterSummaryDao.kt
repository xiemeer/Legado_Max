package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.ChapterSummary

/**
 * 章节梗概数据访问。
 *
 * 目录页首屏只读轻量列（一句话/人物/关键词），要点在展开时才单独取，
 * 保证长书打开目录不受梗概体量影响。
 */
@Dao
interface ChapterSummaryDao {

    /** 目录首屏用：不含要点，2–4 KB / 千章量级 */
    @Query(
        """SELECT chapterIndex AS chapterIndex, chapterTitle AS chapterTitle,
                  oneLine AS oneLine, people AS people, keywords AS keywords
           FROM chapter_summaries WHERE bookUrl = :bookUrl"""
    )
    fun getLite(bookUrl: String): List<ChapterSummaryLite>

    /** 详细模式用：一次取全部要点 */
    @Query(
        """SELECT chapterIndex AS chapterIndex, pointsText AS pointsText
           FROM chapter_summaries WHERE bookUrl = :bookUrl"""
    )
    fun getAllPoints(bookUrl: String): List<ChapterSummaryPoints>

    @Query("SELECT chapterIndex FROM chapter_summaries WHERE bookUrl = :bookUrl AND version = :version")
    fun getDoneIndexes(bookUrl: String, version: Int): List<Int>

    /**
     * 已入库的人物名（空格分隔），用于重新生成时给人物抽取提供「已知人名」先验。
     * 只取有内容的行，避免长书读回一堆空串。
     */
    @Query("SELECT people FROM chapter_summaries WHERE bookUrl = :bookUrl AND people != ''")
    fun getPeopleByBook(bookUrl: String): List<String>

    @Query("SELECT COUNT(*) FROM chapter_summaries WHERE bookUrl = :bookUrl")
    fun countByBook(bookUrl: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(summaries: List<ChapterSummary>)

    @Query("DELETE FROM chapter_summaries WHERE bookUrl = :bookUrl")
    fun deleteByBook(bookUrl: String)

    @Query("DELETE FROM chapter_summaries WHERE bookUrl = :bookUrl AND chapterIndex = :chapterIndex")
    fun deleteOne(bookUrl: String, chapterIndex: Int)
}

data class ChapterSummaryLite(
    val chapterIndex: Int,
    val chapterTitle: String,
    val oneLine: String,
    val people: String,
    val keywords: String,
)

data class ChapterSummaryPoints(
    val chapterIndex: Int,
    val pointsText: String,
)
