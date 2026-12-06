package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import java.util.UUID

/** A lightweight, book-scoped memo card. It deliberately has no chapter location. */
@Entity(
    tableName = "book_memo_cards",
    indices = [
        Index(value = ["bookUrl", "updatedAt"]),
        Index(value = ["bookUrl", "categoryId"]),
    ]
)
data class BookMemoCard(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val bookUrl: String = "",
    val categoryId: String = BookMemoCategory.UNCATEGORIZED_ID,
    val title: String = "",
    val content: String = "",
    val tags: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    @ColumnInfo(defaultValue = "0") val sortOrder: Long = 0,
)

