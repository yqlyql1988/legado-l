package io.legado.app.ui.about

import io.legado.app.data.entities.ReadRecordShow
import org.junit.Assert.*
import org.junit.Test

class ReadRecordFilterTest {
    private val first = ReadRecordShow("Book [1]", 500, 2, "小明")
    private val second = ReadRecordShow("春天", 300, 1, "Book Writer")
    private val records = listOf(first, second)

    @Test fun matchesNamesAndAuthorsWithoutReorderingOrChangingTotals() {
        assertSame(records, filterReadRecords(records, "  "))
        assertEquals(records, filterReadRecords(records, "book"))
        assertEquals(listOf(first), filterReadRecords(records, "明"))
        assertEquals(listOf(second), filterReadRecords(records, "wRiteR"))
        assertEquals(800L, records.sumOf { it.readTime })
    }

    @Test fun preservesSqlWildcardsAndLiteralRegexCharacters() {
        assertEquals(listOf(first), filterReadRecords(records, "[1]"))
        assertEquals(listOf(second), filterReadRecords(records, "B__k%%ter"))
        assertEquals(records, filterReadRecords(records, "%"))
        assertTrue(filterReadRecords(records, "o%oo").isEmpty())
    }
}
