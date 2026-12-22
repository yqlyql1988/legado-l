package io.legado.app.help.storage

import io.legado.app.data.entities.BookMemoCardImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookMemoDraftTest {
    @get:Rule val folder = TemporaryFolder()
    private val image = BookMemoCardImage(fileName = "a.jpg", thumbnailFileName = "a.thumb.jpg")

    @Test fun restoringAnAppendDoesNotDuplicateTheSelectionOrLoseText() {
        val draft = BookMemoDraft("title", "text", "tag", "category", 1L, listOf(image))
        val added = draft.withSelection(" plus ")
        assertEquals("text\n\nplus", added.content)
        assertSame(added, added.withSelection("plus"))
        assertEquals(listOf(image), added.withSelection("more").images)
        assertEquals("text\n\nplus\n\nmore", added.withSelection("more").content)
    }

    @Test fun failureCleansBothCopiesAndKeepsDraftForRetry() {
        val source = folder.newFolder()
        val target = folder.newFolder()
        File(source, image.fileName).writeText("original")
        File(source, image.thumbnailFileName).writeText("thumbnail")
        assertTrue(runCatching {
            commitMemoImages(source, target, listOf(image)) { error("rollback") }
        }.isFailure)
        assertTrue(target.list()!!.isEmpty())
        commitMemoImages(source, target, listOf(image)) {
            assertEquals("original", File(target, image.fileName).readText())
            assertEquals("thumbnail", File(target, image.thumbnailFileName).readText())
        }
    }

    @Test fun missingThumbnailDoesNotCommitOrOverwriteASavedFile() {
        val source = folder.newFolder()
        val target = folder.newFolder()
        File(source, image.fileName).writeText("pending")
        var committed = false
        assertTrue(runCatching {
            commitMemoImages(source, target, listOf(image)) { committed = true }
        }.isFailure)
        assertFalse(committed)
        assertTrue(target.list()!!.isEmpty())
        File(target, image.fileName).writeText("existing")
        assertTrue(runCatching {
            commitMemoImages(source, target, listOf(image)) { committed = true }
        }.isFailure)
        assertEquals("existing", File(target, image.fileName).readText())
    }

    @Test fun backupOmitsUnreferencedImagesAndIncludesBothSavedFiles() {
        val include = memoBackupFilter(listOf(image))
        fun path(name: String) = File("memo-images", name).path
        assertTrue(include(path(image.fileName)))
        assertTrue(include(path(image.thumbnailFileName)))
        assertFalse(include(path("abandoned.png")))
        assertTrue(include("covers"))
        assertTrue(include("memo-images"))
    }
}
