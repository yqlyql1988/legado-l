package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.legado.app.data.entities.BookMemoCategoryOverride
import kotlinx.coroutines.flow.Flow

@Dao
interface BookMemoCategoryOverrideDao {
    @Query("select * from book_memo_category_overrides where bookUrl = :bookUrl order by updatedAt, categoryId")
    fun flowForBook(bookUrl: String): Flow<List<BookMemoCategoryOverride>>

    @Query("select * from book_memo_category_overrides where bookUrl = :bookUrl")
    fun forBook(bookUrl: String): List<BookMemoCategoryOverride>

    @Query("select * from book_memo_category_overrides order by bookUrl, categoryId")
    fun all(): List<BookMemoCategoryOverride>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(override: BookMemoCategoryOverride)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(overrides: List<BookMemoCategoryOverride>)

    @Delete
    fun delete(override: BookMemoCategoryOverride)

    @Query("delete from book_memo_category_overrides where bookUrl = :bookUrl")
    fun deleteForBook(bookUrl: String)

    @Query("delete from book_memo_category_overrides where bookUrl = :bookUrl and categoryId = :categoryId")
    fun deleteForCategory(bookUrl: String, categoryId: String)

    @Query("delete from book_memo_category_overrides where categoryId = :categoryId")
    fun deleteGlobalCategory(categoryId: String)

    @Transaction
    fun restore(overrides: List<BookMemoCategoryOverride>) {
        val existing = all().associateBy { it.bookUrl to it.categoryId }
        overrides.forEach { item ->
            if (item.bookUrl.isNotBlank() && item.categoryId.isNotBlank() &&
                item.updatedAt > (existing[item.bookUrl to item.categoryId]?.updatedAt ?: -1L)
            ) insert(item)
        }
    }
}

