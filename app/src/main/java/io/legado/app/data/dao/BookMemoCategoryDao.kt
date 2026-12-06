package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.legado.app.data.entities.BookMemoCategory
import kotlinx.coroutines.flow.Flow

@Dao
interface BookMemoCategoryDao {
    @Query("select * from book_memo_categories order by sortOrder, name, id")
    fun flowAll(): Flow<List<BookMemoCategory>>

    @Query("select * from book_memo_categories order by sortOrder, name, id")
    fun all(): List<BookMemoCategory>

    @Query("select exists(select 1 from book_memo_categories)")
    fun hasAny(): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnore(categories: List<BookMemoCategory>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(category: BookMemoCategory)

    @Delete
    fun delete(category: BookMemoCategory)

    @Transaction
    fun ensureDefaults() {
        if (!hasAny()) insertIgnore(BookMemoCategory.defaults())
    }

    @Transaction
    fun restore(categories: List<BookMemoCategory>) {
        val existing = all().associateBy { it.id }
        categories.forEach { category ->
            if (category.id.isNotBlank() &&
                category.name.isNotBlank() &&
                category.updatedAt > (existing[category.id]?.updatedAt ?: -1L)
            ) {
                insert(category)
            }
        }
    }
}

