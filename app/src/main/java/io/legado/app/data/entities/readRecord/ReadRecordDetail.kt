package io.legado.app.data.entities.readRecord

import androidx.room.ColumnInfo
import androidx.room.Entity
// 阅读记录详情
// 主键含 bookUrl：同名同作者的不同来源书籍各自统计，不再合并到同一天同一行
@Entity(
    tableName = "readRecordDetail",
    primaryKeys = ["deviceId", "bookUrl", "date"]
)
data class ReadRecordDetail(
    val deviceId: String = "",
    @ColumnInfo(defaultValue = "")
    val bookUrl: String = "",
    var bookName: String = "",
    @ColumnInfo(defaultValue = "")
    val bookAuthor: String = "",
    val date: String = "",

    @ColumnInfo(defaultValue = "0")
    var readTime: Long = 0L,

    @ColumnInfo(defaultValue = "0")
    var readWords: Long = 0L,

    @ColumnInfo(defaultValue = "0")
    var firstReadTime: Long = 0L,

    @ColumnInfo(defaultValue = "0")
    var lastReadTime: Long = 0L
)
