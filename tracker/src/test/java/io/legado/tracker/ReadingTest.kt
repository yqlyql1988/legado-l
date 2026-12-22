package io.legado.tracker

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.zip.ZipInputStream

class ReadingTest {
    @Test fun introAndReaderUseOneIdentity() {
        val id = ReaderIdentity()
        assertNull(id.reader(1, 0, "", "", Book("甲", "作者"), false))
        assertEquals(Book("甲", "作者"), id.reader(1, 1, "甲", "1/456", null, false))
        assertNull(id.reader(1, 2, "第1章 初见", "2/456", null, true))
        assertEquals(Book("甲", "作者", "第1章 初见"), id.reader(1, 3, "第1章 初见", "2/456", null, false))
        assertNull(id.reader(2, 4, "第1章 初见", "2/456", null, false))
    }

    @Test fun resumeRequiresRecentSelectionOrAssignment() {
        val id = ReaderIdentity()
        id.click(Book("甲"), 20)
        assertEquals("甲", id.reader(2, 100, "第十章", "60/90", null, false)?.title)
        id.click(Book("乙"), 120)
        assertNull(id.reader(3, 30_000, "第十章", "60/90", null, false))
        id.assign(Book("丙"))
        assertEquals("丙", id.reader(3, 30_100, "第十章", "60/90", null, false)?.title)
        assertNull(id.reader(3, 30_200, "第十章", "广告", null, false))
    }

    @Test fun pausedTimeAndScreenOffAreNeverBackfilled() {
        val writes = mutableListOf<Pair<String, Long>>()
        val timer = ReadingTimer { book, _, time -> writes += book.title to time }
        timer.observe(Book("甲"), 100, 0)
        timer.observe(Book("甲"), 2100, 10)
        timer.observe(Book("乙"), 3100, 100000)
        timer.observe(null, 6100, 110000)
        timer.observe(Book("乙"), 9999, 120000)
        timer.observe(Book("乙"), 11000, 122000)
        timer.observe(null, 91000, 202000)
        assertEquals(listOf("甲" to 3000L, "乙" to 3000L, "乙" to 1001L), writes)
    }

    @Test fun periodicFlushDoesNotCountTwice() {
        var duration = 0L
        val timer = ReadingTimer { _, _, time -> duration += time }
        for (i in 0..21) timer.observe(Book("甲"), 2000L*i, 2000L*i)
        timer.observe(null, 43000, 43000)
        assertEquals(43000L, duration)
    }

    @Test fun cumulativeDoesNotDoubleCount() {
        assertEquals(40000L, historyPart(60000, 20000, true))
        assertEquals(0L, historyPart(60000, 62000, true))
        assertEquals(60000L, historyPart(60000, 20000, false))
    }

    @Test fun repeatedHourAtDaylightSavingsEnd() {
        val start = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
        assertEquals(mapOf(Hour("2026-11-01", 1) to 3600000L),
            splitHours(start, start + 3600000, ZoneId.of("America/New_York")))
    }

    @Test fun matchesReadingLFilesWithMidnightAndHistoryOnlyBooks() {
        val start = Instant.parse("2026-12-01T15:59:59Z").toEpochMilli()
        val hours = splitHours(start, start + 3500, ZoneId.of("Asia/Shanghai"))
        val records = listOf(
            Record(1, Book("甲", "作\"者", "第一章"), 5000, start + 3500, hours),
            Record(2, Book("甲", "乙"), 7000),
            Record(3, Book("待确认"))
        )
        val bytes = ByteArrayOutputStream()
        writeBackup(bytes, "fanqie-test", records)
        val entries = ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.associate { entry ->
                entry.name.removeSuffix(".json") to JsonParser.parseString(zip.readBytes().decodeToString()).asJsonArray
            }
        }
        assertEquals(setOf("readRecord", "readRecordHistory", "readRecordDaily", "readRecordHourly",
            "readStatisticsState"), entries.keys)
        entries.values.forEach { rows -> rows.forEach { assertEquals("fanqie-test", it.asJsonObject["deviceId"].asString) } }
        val parent = entries.getValue("readRecord")
        assertEquals(2, parent.size())
        assertEquals(8500, parent[0].asJsonObject["readTime"].asInt)
        assertEquals("作\"者", parent[0].asJsonObject["author"].asString)
        assertEquals(-1, parent[0].asJsonObject["lastChapterIndex"].asInt)
        assertEquals(listOf(5000, 7000), entries.getValue("readRecordHistory").map { it.asJsonObject["readTime"].asInt })
        assertEquals(listOf(1000, 2500), entries.getValue("readRecordDaily").map { it.asJsonObject["readTime"].asInt })
        assertEquals(listOf(23, 0), entries.getValue("readRecordHourly").map { it.asJsonObject["hour"].asInt })
    }
}
