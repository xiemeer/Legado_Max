package io.legado.app.data.entities.readRecord

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * 单本书的阅读汇总。
 *
 * 主键是 (deviceId, bookUrl)：唯一索引放宽到 (name, author, origin) 后，
 * 同名同作者可能有多本书，用 bookUrl 区分才不会把两本的时长混在一起。
 */
@Entity(tableName = "readRecord", primaryKeys = ["deviceId", "bookUrl"])
data class ReadRecord(
    var deviceId: String = "",
    @ColumnInfo(defaultValue = "")
    var bookUrl: String = "",
    var bookName: String = "",
    @ColumnInfo(defaultValue = "")
    var bookAuthor: String = "",
    @ColumnInfo(defaultValue = "0")
    var readTime: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    var lastRead: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "")
    var durChapterTitle: String = "",
    @ColumnInfo(defaultValue = "0")
    var durChapterIndex: Int = 0
)
