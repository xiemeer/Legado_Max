package io.legado.app.data.entities

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize

@Parcelize
@Entity(
    tableName = "bookmarks",
    indices = [
        Index(value = ["bookName", "bookAuthor"], unique = false),
        // 书名作者可能重复（同一本书在不同来源），书签归属按 bookUrl 区分
        Index(value = ["bookUrl"], unique = false),
    ]
)
data class Bookmark(
    @PrimaryKey
    val time: Long = System.currentTimeMillis(),
    val bookName: String = "",
    val bookAuthor: String = "",
    @ColumnInfo(defaultValue = "")
    val bookUrl: String = "",
    var chapterIndex: Int = 0,
    var chapterPos: Int = 0,
    var chapterName: String = "",
    var bookText: String = "",
    var content: String = ""
) : Parcelable