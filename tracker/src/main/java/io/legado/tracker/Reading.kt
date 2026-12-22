package io.legado.tracker

internal const val FANQIE = "com.dragon.read"
private val chapterPattern = Regex("""^(?:正文\s*)?第.{1,12}[章节回卷篇].*""")
private val pages = Regex("""(\d+)\s*/\s*(\d+)""")

/** Metadata from a click is short lived. A bare chapter from a different window is never a title. */
internal class ReaderIdentity {
    private var clicked: Book? = null
    private var clickedAt = 0L
    private var window = -1
    private var current: Book? = null
    private var manual: Book? = null

    fun click(book: Book, now: Long) {
        clicked = book
        clickedAt = now
    }

    fun assign(book: Book?) {
        clicked = null
        manual = book
        current = null
    }

    fun reader(
        id: Int, now: Long, header: String, counter: String, detail: Book?,
        paused: Boolean,
    ): Book? {
        if (id != window || clicked != null) {
            window = id
            current = clicked?.takeIf { now - clickedAt in 0..15_000 }
            if (current != null) manual = null
            clicked = null
        }
        if (detail != null) {
            current = detail
            manual = null
        }
        val match = pages.matchEntire(counter) ?: return null
        val page = match.groupValues[1].toIntOrNull() ?: return null
        val count = match.groupValues[2].toIntOrNull() ?: return null
        if (page !in 1..count || header.isBlank()) return null
        if (chapterPattern.matches(header)) {
            current = (current ?: manual)?.copy(chapter = header)
            manual = null
        } else if (page == 1) {
            val previous = current
            current = if (previous != null && (previous.title == header || previous.title.startsWith("$header（"))) {
                previous.copy(title = header)
            } else Book(header)
            manual = null
        } else if (current == null) {
            current = manual
            manual = null
        }
        return current.takeUnless { paused }
    }
}

internal class ReadingTimer(private val save: (Book, Long, Long) -> Unit) {
    private var active: Book? = null
    private var since = 0L
    private var last = 0L

    fun observe(book: Book?, elapsed: Long, wall: Long) {
        val old = active
        if (old != null && (old != book || elapsed - since >= 20_000 || elapsed - last > 6_000)) {
            // Don't count a long scheduling gap or time spent asleep as reading.
            val end = if (elapsed - last > 6_000) last else elapsed
            if (end > since) save(old, wall - (elapsed - end), end - since)
            since = elapsed
        }
        if (old == null) since = elapsed
        last = elapsed
        active = book
    }
}
