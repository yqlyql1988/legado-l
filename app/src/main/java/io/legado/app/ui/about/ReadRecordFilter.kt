package io.legado.app.ui.about

import io.legado.app.data.entities.ReadRecordShow
import java.util.regex.Pattern

/** Preserve SQLite LIKE semantics (ASCII case folding, % and _), as well as the active sort. */
internal fun filterReadRecords(records: List<ReadRecordShow>, query: String): List<ReadRecordShow> {
    if (query.isBlank()) return records
    // Each % separates ordered matches. Avoid backtracking through previous segments.
    val parts = query.split('%').filter { it.isNotEmpty() }.map { chunk ->
        val expression = chunk.split('_').joinToString(".") { Pattern.quote(it) }
        Pattern.compile(expression, Pattern.CASE_INSENSITIVE or Pattern.DOTALL).matcher("")
    }
    fun matches(text: String): Boolean {
        var start = 0
        for (part in parts) {
            if (!part.reset(text).find(start)) return false
            start = part.end()
        }
        return true
    }
    return records.filter { matches(it.bookName) || matches(it.author) }
}
