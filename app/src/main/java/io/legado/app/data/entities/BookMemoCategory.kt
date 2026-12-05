package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "book_memo_categories")
data class BookMemoCategory(
    @PrimaryKey val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val hidden: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val UNCATEGORIZED_ID = "memo-category-uncategorized"

        fun defaults() = listOf(
            BookMemoCategory("memo-category-person", "人物", 0, updatedAt = 0),
            BookMemoCategory("memo-category-rule", "规则", 1, updatedAt = 0),
            BookMemoCategory("memo-category-setting", "设定", 2, updatedAt = 0),
            BookMemoCategory("memo-category-other", "其他", 3, updatedAt = 0),
            BookMemoCategory(UNCATEGORIZED_ID, "未分类", 4, updatedAt = 0),
        )
    }
}

