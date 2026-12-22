package io.legado.app.ui.book.read

import io.legado.app.data.entities.Bookmark
import org.junit.Assert.*
import org.junit.Test

class BookmarkProtectionTest {
    private val mark = Bookmark(time = 123)

    @Test fun singleQuickMarkCanStillBeRemoved() {
        assertFalse(needsBookmarkConfirmation(listOf(mark)) { false })
        assertFalse(needsBookmarkConfirmation(emptyList()) { error("no marks") })
    }

    @Test fun annotationsAndMultiMarkPagesAreProtected() {
        assertTrue(needsBookmarkConfirmation(listOf(mark.copy(content = "note"))) { error("no lookup") })
        assertTrue(needsBookmarkConfirmation(listOf(mark)) { it == 123L })
        assertTrue(needsBookmarkConfirmation(listOf(mark, mark.copy(time = 124))) { error("no lookup") })
    }
}
