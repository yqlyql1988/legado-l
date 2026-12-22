package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.legado.app.data.entities.BookMemoCard
import kotlinx.coroutines.flow.Flow

@Dao
interface BookMemoCardDao {
    @Query("select * from book_memo_cards where bookUrl = :bookUrl order by sortOrder, updatedAt desc, createdAt desc")
    fun flowByBook(bookUrl: String): Flow<List<BookMemoCard>>

    @Query("select * from book_memo_cards where bookUrl = :bookUrl order by sortOrder, updatedAt desc, createdAt desc")
    fun byBook(bookUrl: String): List<BookMemoCard>

    @Query("select * from book_memo_cards where id = :id")
    fun get(id: String): BookMemoCard?

    @Query("select * from book_memo_cards order by updatedAt desc, createdAt desc")
    fun all(): List<BookMemoCard>

    @Query("select coalesce(max(sortOrder), -1) from book_memo_cards where bookUrl = :bookUrl")
    fun maxSortOrder(bookUrl: String): Long

    @Query("select exists(select 1 from books where bookUrl = :bookUrl)")
    fun hasBook(bookUrl: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(card: BookMemoCard)

    @Delete
    fun delete(card: BookMemoCard)

    @Query("delete from book_memo_cards where bookUrl = :bookUrl and id in (:ids)")
    fun deleteByIds(bookUrl: String, ids: List<String>)

    @Transaction
    fun save(card: BookMemoCard) {
        check(hasBook(card.bookUrl)) { "The memo's book no longer exists" }
        val previous = get(card.id)
        insert(card.copy(
            createdAt = previous?.createdAt ?: card.createdAt,
            sortOrder = previous?.sortOrder ?: (maxSortOrder(card.bookUrl) + 1),
            updatedAt = maxOf(card.updatedAt, (previous?.updatedAt ?: 0L) + 1),
        ))
    }

    @Query("""update book_memo_cards set sortOrder = :sortOrder, updatedAt = max(:now, updatedAt + 1)
        where id = :id and bookUrl = :bookUrl and sortOrder != :sortOrder""")
    fun setSortOrder(bookUrl: String, id: String, sortOrder: Long, now: Long)

    @Transaction
    fun reorder(bookUrl: String, orderedIds: List<String>) {
        // Restore uses updatedAt to merge each card, including changes to its position.
        val now = System.currentTimeMillis()
        orderedIds.forEachIndexed { index, id -> setSortOrder(bookUrl, id, index.toLong(), now) }
    }

    @Transaction
    fun restore(cards: List<BookMemoCard>) {
        cards.forEach { card ->
            if (card.id.isNotBlank() && hasBook(card.bookUrl) &&
                card.updatedAt > (get(card.id)?.updatedAt ?: -1L)
            ) insert(card)
        }
    }

    @Query("delete from book_memo_cards where bookUrl = :bookUrl")
    fun deleteForBook(bookUrl: String)

    @Query("update book_memo_cards set categoryId = :categoryId where categoryId = :oldCategoryId")
    fun moveCategory(oldCategoryId: String, categoryId: String)

    @Query("update book_memo_cards set categoryId = :categoryId where bookUrl = :bookUrl and categoryId = :oldCategoryId")
    fun moveCategoryForBook(bookUrl: String, oldCategoryId: String, categoryId: String)

}

