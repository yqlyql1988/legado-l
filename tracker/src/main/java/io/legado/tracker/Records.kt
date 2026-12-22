package io.legado.tracker

import com.google.gson.stream.JsonWriter
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class Book(val title: String, val author: String = "", val chapter: String = "")
internal data class Hour(val date: String, val hour: Int)
internal data class Record(
    val id: Long,
    val book: Book,
    val history: Long = 0,
    val lastRead: Long = 0,
    val hours: Map<Hour, Long> = emptyMap(),
    val exported: Boolean = false,
) {
    val tracked = hours.values.sum()
    val total = history + tracked
}

internal fun splitHours(start: Long, end: Long, zone: ZoneId): Map<Hour, Long> {
    var time = start
    val result = linkedMapOf<Hour, Long>()
    while (time < end) {
        val at = Instant.ofEpochMilli(time).atZone(zone)
        val hour = Hour(at.toLocalDate().toString(), at.hour)
        val next = minOf(end, at.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli())
        result[hour] = (result[hour] ?: 0L) + (next - time)
        time = next
    }
    return result
}

// A duration from the history page may include time that we have already measured.
internal fun historyPart(millis: Long, tracked: Long, cumulative: Boolean): Long =
    if (cumulative) (millis - tracked).coerceAtLeast(0) else millis

/** No reflection or class names on the wire. The fields must survive release shrinking. */
internal fun writeBackup(out: OutputStream, device: String, records: List<Record>) {
    val saved = records.filter { it.total > 0 }
    require(saved.isNotEmpty() && device.isNotBlank())
    ZipOutputStream(out.buffered()).use { zip ->
        fun array(name: String, body: JsonWriter.() -> Unit) {
            zip.putNextEntry(ZipEntry("$name.json"))
            // Each entry is a separate JSON document.
            val writer = JsonWriter(zip.writer(Charsets.UTF_8))
            writer.beginArray()
            writer.body()
            writer.endArray()
            writer.flush()
            zip.closeEntry()
        }
        fun JsonWriter.row(r: Record, duration: Long, extra: JsonWriter.() -> Unit = {}) {
            beginObject()
            name("deviceId").value(device)
            name("bookName").value(r.book.title)
            name("author").value(r.book.author)
            name("readTime").value(duration)
            extra()
            endObject()
        }
        array("readRecord") {
            for (r in saved) row(r, r.total) {
                name("lastRead").value(r.lastRead)
                if (r.book.chapter.isNotBlank()) name("lastChapterTitle").value(r.book.chapter)
                name("lastChapterIndex").value(-1)
                name("lastChapterPos").value(0)
                name("readWords").value(0)
            }
        }
        array("readRecordHistory") { for (r in saved) row(r, r.history) }
        array("readRecordDaily") {
            for (r in saved) {
                val days = r.hours.entries.groupingBy { it.key.date }.fold(0L) { sum, e -> sum + e.value }
                for ((date, time) in days) row(r, time) { name("date").value(date) }
            }
        }
        array("readRecordHourly") {
            for (r in saved) for ((key, time) in r.hours) row(r, time) {
                name("date").value(key.date)
                name("hour").value(key.hour)
            }
        }
        array("readStatisticsState") {
            val first = saved.flatMap { it.hours.keys }.minWithOrNull(compareBy({ it.date }, { it.hour }))
            if (first != null) {
                val start = java.time.LocalDate.parse(first.date).atTime(first.hour, 0).atZone(ZoneId.systemDefault())
                beginObject()
                name("deviceId").value(device)
                name("startedAt").value(start.toInstant().toEpochMilli())
                endObject()
            }
        }
    }
}
