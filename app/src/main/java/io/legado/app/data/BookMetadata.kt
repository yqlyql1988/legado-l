package io.legado.app.data

import io.legado.app.data.entities.Book
import io.legado.app.help.ReadingNotes

/** Save the edit and its related identities atomically; leave everything intact on failure. */
internal fun AppDatabase.saveEditedBook(book: Book, syncMetadata: Boolean): Book {
    var original: Book? = null
    runInTransaction {
        val oldBook = checkNotNull(bookDao.getBook(book.bookUrl)) { "Book no longer exists" }
        original = oldBook
        // A deleted source may have left notes with the old title/author. Reconnect
        // those notes to this surviving book before applying the new metadata.
        ReadingNotes.adoptDeletedBookInTransaction(
            this,
            oldBook,
            bookChapterDao.getChapterList(oldBook.bookUrl),
            oldBook.name,
            oldBook.author,
        )
        bookDao.update(oldBook.copy().apply { applyEditedMetadata(book) })
        bookHighlightDao.updateBookMetadata(book.bookUrl, book.name, book.author)
        if (oldBook.name != book.name || oldBook.author != book.author) {
            bookReviewDao.updateBookMetadata(oldBook.name, oldBook.author, book.name, book.author)
        }
        if (syncMetadata && (oldBook.name != book.name || oldBook.author != book.author)) {
            bookmarkDao.updateBookMetadata(oldBook.name, oldBook.author, book.name, book.author)
            readRecordDao.updateBookMetadata(oldBook.name, oldBook.author, book.name, book.author)
        }
    }
    return checkNotNull(original)
}

/** Apply only the fields edited here so active audio/manga/text progress stays current. */
internal fun Book.applyEditedMetadata(edited: Book) {
    name = edited.name
    author = edited.author
    type = edited.type
    customTag = edited.customTag
    customCoverUrl = edited.customCoverUrl
    persistedCoverUrl = edited.persistedCoverUrl
    customIntro = edited.customIntro
}
