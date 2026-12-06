package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "book_memo_card_images",
    indices = [Index(value = ["bookUrl", "cardId", "sortOrder"])]
)
data class BookMemoCardImage(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val bookUrl: String = "",
    val cardId: String = "",
    val fileName: String = "",
    val thumbnailFileName: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)
