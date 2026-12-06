package io.legado.app.help

import com.google.gson.Gson
import io.legado.app.ui.book.read.ReaderBarItem

/**
 * The user-facing partition and order of reader overflow and action-bar actions.
 *
 * Actions that are unavailable for the current book are simply omitted when
 * the menu is rendered; they remain in this config so a later book can use the
 * same preference without migration.
 */
data class ReaderMenuConfig(
    val primary: List<String> = emptyList(),
    val more: List<String> = emptyList(),
    val top: List<String> = emptyList(),
    val bottom: List<String> = emptyList(),
    val hidden: List<String> = emptyList()
) {

    fun toJson(): String = gson.toJson(this)

    fun normalized(knownKeys: List<String> = ALL_KEYS): ReaderMenuConfig {
        val known = knownKeys.toHashSet()
        val seen = LinkedHashSet<String>()
        val normalizedPrimary = primary.filterTo(ArrayList()) {
            it in known && seen.add(it)
        }
        val normalizedMore = more.filterTo(ArrayList()) {
            it in known && seen.add(it)
        }
        // New actions default to the first-level menu, matching the initial
        // configuration where every supported action is selected.
        knownKeys.filterTo(normalizedPrimary) { seen.add(it) }
        return ReaderMenuConfig(
            primary = normalizedPrimary,
            more = normalizedMore,
            top = normalizeBar(top),
            bottom = normalizeBar(bottom),
            hidden = normalizeBar(hidden)
        )
    }

    fun restoreActionBarDefaultsIfEmpty(): ReaderMenuConfig {
        return if (primary.isEmpty() && more.isEmpty() &&
            top.isEmpty() && bottom.isEmpty() && hidden.isEmpty()
        ) {
            copy(
                top = ReaderBarItem.DEFAULT_TOP,
                bottom = ReaderBarItem.DEFAULT_BOTTOM,
                hidden = ReaderBarItem.DEFAULT_HIDDEN
            )
        } else this
    }

    private fun normalizeBar(values: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()
        values.filterTo(result) { it in ReaderBarItem.ALL_KEYS && seen.add(it) }
        return result
    }

    companion object {
        private val gson = Gson()

        val ALL_KEYS = listOf(
            "bookmark",
            "highlightRule",
            "editContent",
            "pageAnim",
            "getProgress",
            "coverProgress",
            "reverseContent",
            "simulatedReading",
            "replace",
            "sameTitleRemoved",
            "reSegment",
            "delRubyTag",
            "delHTag",
            "imageStyle",
            "reimportSource",
            "updateToc",
            "effectiveReplaces",
            "log",
            "help"
        )

        fun default(): ReaderMenuConfig = ReaderMenuConfig(
            primary = ALL_KEYS,
            top = ReaderBarItem.DEFAULT_TOP,
            bottom = ReaderBarItem.DEFAULT_BOTTOM,
            hidden = ReaderBarItem.DEFAULT_HIDDEN
        )

        fun fromJson(json: String?): ReaderMenuConfig {
            if (json.isNullOrBlank()) return default()
            val parsed = runCatching {
                gson.fromJson(json, ReaderMenuConfig::class.java)
            }.getOrNull() ?: return default()
            @Suppress("USELESS_ELVIS")
            return ReaderMenuConfig(
                primary = parsed.primary ?: emptyList(),
                more = parsed.more ?: emptyList(),
                top = parsed.top ?: ReaderBarItem.DEFAULT_TOP,
                bottom = parsed.bottom ?: ReaderBarItem.DEFAULT_BOTTOM,
                hidden = parsed.hidden ?: ReaderBarItem.DEFAULT_HIDDEN
            )
        }
    }
}
