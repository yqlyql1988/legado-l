package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.BookMemoCardImage
import kotlinx.coroutines.flow.Flow

@Dao
interface BookMemoCardImageDao {
    @Query("select * from book_memo_card_images where cardId = :cardId order by sortOrder, createdAt")
    fun flowForCard(cardId: String): Flow<List<BookMemoCardImage>>

    @Query("select * from book_memo_card_images where bookUrl = :bookUrl order by cardId, sortOrder, createdAt")
    fun flowByBook(bookUrl: String): Flow<List<BookMemoCardImage>>

    @Query("select * from book_memo_card_images where cardId = :cardId order by sortOrder, createdAt")
    fun forCard(cardId: String): List<BookMemoCardImage>

    @Query("select * from book_memo_card_images order by bookUrl, cardId, sortOrder, createdAt")
    fun all(): List<BookMemoCardImage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(image: BookMemoCardImage)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(images: List<BookMemoCardImage>)

    @Delete
    fun delete(image: BookMemoCardImage)

    @Query("delete from book_memo_card_images where cardId = :cardId")
    fun deleteForCard(cardId: String)

    @Query("delete from book_memo_card_images where cardId in (:cardIds)")
    fun deleteForCards(cardIds: List<String>)

    @Query("delete from book_memo_card_images where bookUrl = :bookUrl")
    fun deleteForBook(bookUrl: String)

    @Query("select coalesce(max(sortOrder), -1) from book_memo_card_images where cardId = :cardId")
    fun maxSortOrder(cardId: String): Int

    fun restore(images: List<BookMemoCardImage>) {
        images.filter { it.id.isNotBlank() && it.bookUrl.isNotBlank() && it.cardId.isNotBlank() }
            .forEach(::insert)
    }
}
