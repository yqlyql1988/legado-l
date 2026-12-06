package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.Index

/** Sparse per-book overrides; absent properties inherit the global category. */
@Entity(
    tableName = "book_memo_category_overrides",
    primaryKeys = ["bookUrl", "categoryId"],
    indices = [Index(value = ["bookUrl", "updatedAt"])]
)
data class BookMemoCategoryOverride(
    val bookUrl: String,
    val categoryId: String,
    val nameOverride: String? = null,
    val hiddenOverride: Boolean? = null,
    val sortOrderOverride: Int? = null,
    val localOnly: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class BookMemoCategoryOption(
    val id: String,
    val name: String,
    val sortOrder: Int,
    val hidden: Boolean,
    val localOnly: Boolean,
    val global: BookMemoCategory?,
    val override: BookMemoCategoryOverride?,
)

fun mergeBookMemoCategories(
    global: List<BookMemoCategory>,
    overrides: List<BookMemoCategoryOverride>,
): List<BookMemoCategoryOption> {
    val overridesById = overrides.associateBy { it.categoryId }
    val globalIds = global.mapTo(hashSetOf()) { it.id }
    val options = global.map { category ->
        val override = overridesById[category.id]
        BookMemoCategoryOption(
            id = category.id,
            name = override?.nameOverride?.takeIf(String::isNotBlank) ?: category.name,
            sortOrder = override?.sortOrderOverride ?: category.sortOrder,
            hidden = override?.hiddenOverride ?: category.hidden,
            localOnly = false,
            global = category,
            override = override,
        )
    }.toMutableList()
    val localStart = options.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
    overrides.filter { it.localOnly && it.categoryId !in globalIds }
        .forEachIndexed { index, override ->
            options += BookMemoCategoryOption(
                id = override.categoryId,
                name = override.nameOverride.orEmpty(),
                sortOrder = override.sortOrderOverride ?: localStart + index,
                hidden = override.hiddenOverride ?: false,
                localOnly = true,
                global = null,
                override = override,
            )
        }
    return options.sortedWith(compareBy<BookMemoCategoryOption> { it.sortOrder }.thenBy { it.name })
}

