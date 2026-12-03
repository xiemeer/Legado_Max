package io.legado.app.data.dao

import androidx.room.*
import io.legado.app.data.entities.Bookmark
import kotlinx.coroutines.flow.Flow

/**
 * 书签数据访问接口
 *
 * 单本书的书签一律按 bookUrl 查：同名同作者可能对应多本不同来源的书，
 * 按书名作者查会把两本书的书签混在一起。
 */
@Dao
interface BookmarkDao {

    @get:Query(
        """
        select * from bookmarks order by bookName collate localized, bookAuthor collate localized, chapterIndex, chapterPos
    """
    )
    val all: List<Bookmark>

    @get:Query("select count(*) from bookmarks")
    val count: Int

    @Query("select * from bookmarks order by bookName collate localized, bookAuthor collate localized, chapterIndex, chapterPos")
    fun flowAll(): Flow<List<Bookmark>>

    @Query(
        """SELECT * FROM bookmarks 
        where bookName like '%'||:key||'%' or bookAuthor like '%'||:key||'%'
        or chapterName like '%'||:key||'%' or bookText like '%'||:key||'%'
        or content like '%'||:key||'%'
        order by bookName collate localized, bookAuthor collate localized, chapterIndex, chapterPos"""
    )
    fun flowSearchAll(key: String): Flow<List<Bookmark>>

    @Query(
        """select * from bookmarks 
        where bookUrl = :bookUrl 
        order by chapterIndex"""
    )
    fun flowByBook(bookUrl: String): Flow<List<Bookmark>>

    @Query(
        """SELECT * FROM bookmarks 
        where bookUrl = :bookUrl 
        and (chapterName like '%'||:key||'%' or content like '%'||:key||'%')
        order by chapterIndex"""
    )
    fun flowSearch(bookUrl: String, key: String): Flow<List<Bookmark>>

    @Query(
        """select * from bookmarks 
        where bookUrl = :bookUrl 
        order by chapterIndex"""
    )
    fun getByBook(bookUrl: String): List<Bookmark>

    @Query(
        """SELECT * FROM bookmarks 
        where bookUrl = :bookUrl 
        and (chapterName like '%'||:key||'%' or content like '%'||:key||'%')
        order by chapterIndex"""
    )
    fun search(bookUrl: String, key: String): List<Bookmark>

    @Query(
        """SELECT * FROM bookmarks 
        where bookUrl = :bookUrl 
        and chapterName like '%'||:key||'%'
        order by chapterIndex"""
    )
    fun flowSearchChapter(bookUrl: String, key: String): Flow<List<Bookmark>>

    @Query(
        """SELECT * FROM bookmarks 
        where bookUrl = :bookUrl 
        and bookText like '%'||:key||'%'
        order by chapterIndex"""
    )
    fun flowSearchBookText(bookUrl: String, key: String): Flow<List<Bookmark>>

    @Query(
        """SELECT * FROM bookmarks 
        where bookUrl = :bookUrl 
        and content like '%'||:key||'%'
        order by chapterIndex"""
    )
    fun flowSearchContent(bookUrl: String, key: String): Flow<List<Bookmark>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg bookmark: Bookmark)

    @Update
    fun update(bookmark: Bookmark)

    @Delete
    fun delete(vararg bookmark: Bookmark)

    @Query("delete from bookmarks")
    fun deleteAll()

}
