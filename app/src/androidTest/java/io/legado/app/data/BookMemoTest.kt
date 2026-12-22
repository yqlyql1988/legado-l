package io.legado.app.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.constant.BookType
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookMemo
import io.legado.app.data.entities.Bookmark
import io.legado.app.data.entities.ReadRecord
import io.legado.app.data.entities.ReadRecordDaily
import io.legado.app.help.storage.BookMemoDraft
import io.legado.app.help.storage.BookMemoDraftStore
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.data.entities.mergeBookMemoCategories
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BookMemoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "book-memo-${UUID.randomUUID()}"
    private var database: AppDatabase? = null
    @get:Rule val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory(),
    )

    private fun open(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*DatabaseMigrations.migrations).allowMainThreadQueries().build()
        .also { database = it }

    @After fun cleanUp() {
        database?.close()
        context.deleteDatabase(name)
    }

    @Test fun reorderedCardsMergeWithoutChangingUnmovedRowsOrRevivingOldOrder() {
        val db = open()
        val book = Book(bookUrl = "https://memo/order", name = "order")
        db.bookDao.insert(book)
        val dao = db.bookMemoCardDao
        val before = (0..2).map { index ->
            BookMemoCard(id = "$index", bookUrl = book.bookUrl, title = "card $index",
                updatedAt = 100, sortOrder = index.toLong()).also(dao::insert)
        }
        dao.reorder(book.bookUrl, listOf("1", "0", "2"))
        val after = dao.byBook(book.bookUrl)
        assertEquals(before.last(), after.last())
        assertTrue(after.take(2).all { it.updatedAt > 100 })
        before.forEach(dao::insert)
        dao.restore(after)
        dao.restore(before)
        assertEquals(after, dao.byBook(book.bookUrl))
    }

    @Test fun pageRangeAndAnnualSummaryKeepIdentityAndCalendarBoundaries() {
        val db = open()
        val mark = Bookmark(1, "book", "author", 3, 10)
        db.bookmarkDao.insert(mark, mark.copy(time = 2, chapterPos = 20),
            mark.copy(time = 3, bookAuthor = "other"), mark.copy(time = 4, chapterIndex = 4))
        assertEquals(listOf(mark), db.bookmarkDao.onPage("book", "author", 3, 10, 20))
        val daily = ReadRecordDaily("d", "book", "author", "2026-12-31", 150)
        val dao = db.readRecordDao
        dao.insert(ReadRecord("d", "book", "author"), ReadRecord("d2", "book", "author"))
        dao.insertDaily(daily, daily.copy(date = "2025-12-31"), daily.copy(date = "2027-01-01"),
            daily.copy(deviceId = "d2", date = "2026-01-01"), daily.copy(author = "orphan"))
        assertEquals(300L, dao.durationBetween("2026-", "2027-"))
        assertEquals(0L, dao.durationBetween("2028-", "2029-"))
    }

    @Test fun draftsArePrivateAndIndependentFromSavedAttachments() {
        val draft = BookMemoDraft("名", "内容", "tag", "人物", 10L,
            listOf(BookMemoCardImage(fileName = "new.png", thumbnailFileName = "new.thumb.jpg")),
            setOf("removed"), "选段")
        val store = BookMemoDraftStore(context, name, "")
        try {
            store.write(draft)
            val dir = store.directory
            dir.resolve("interrupted.jpg").writeText("incomplete")
            dir.resolve("new.png").writeText("pending")
            assertEquals(draft, BookMemoDraftStore(context, name, "").load())
            assertNull(BookMemoDraftStore(context, name, name).load())
            assertTrue(dir.resolve("new.png").exists())
            assertFalse(dir.resolve("interrupted.jpg").exists())
        } finally {
            store.clear()
        }
        assertFalse(store.directory.exists())
    }

    @Test fun migrationPreservesExistingReadingHistory() {
        helper.createDatabase(name, 107).use {
            it.execSQL("insert into readRecord (deviceId, bookName, author, readTime) values ('d', 'book', 'author', 123)")
        }
        helper.runMigrationsAndValidate(name, 108, true, *DatabaseMigrations.migrations).close()
        val db = open()
        assertEquals(123L, db.readRecordDao.getRecord("d", "book", "author")!!.readTime)
        assertTrue(db.bookMemoDao.all().isEmpty())
    }

    @Test fun reimportAndReopenPreserveMarkdownAndTimestamp() {
        var db = open()
        val book = Book(bookUrl = "https://memo/one", name = "one")
        db.bookDao.insert(book)
        db.bookMemoDao.save(book.bookUrl, "# 标题\n\n**备忘**", 100)
        db.bookDao.insert(book.copy(intro = "Imported again"))
        db.bookDao.replace(book, book.copy(intro = "Same URL replacement"))
        database!!.close()
        db = open()
        assertEquals(BookMemo(book.bookUrl, "# 标题\n\n**备忘**", 100), db.bookMemoDao.get(book.bookUrl))
    }

    @Test fun sourceReplacementMovesMemoAndPreservesNewerDestination() {
        val db = open()
        val old = Book(bookUrl = "https://memo/old", name = "old")
        val next = Book(bookUrl = "https://memo/new", name = "new")
        db.bookDao.insert(old)
        db.bookMemoDao.save(old.bookUrl, "original", 100)
        db.bookDao.replace(old, next)
        assertNull(db.bookMemoDao.get(old.bookUrl))
        assertEquals("original", db.bookMemoDao.get(next.bookUrl)!!.content)
        db.bookDao.insert(old)
        db.bookMemoDao.save(old.bookUrl, "newer destination", 200)
        db.bookDao.replace(next, old)
        assertNull(db.bookMemoDao.get(next.bookUrl))
        assertEquals("newer destination", db.bookMemoDao.get(old.bookUrl)!!.content)
    }

    @Test fun memoCardsFollowSourceReplacementAndDeletion() {
        val db = open()
        val old = Book(bookUrl = "https://memo/card-old", name = "card-old")
        val next = Book(bookUrl = "https://memo/card-new", name = "card-new")
        db.bookDao.insert(old)
        db.bookMemoCategoryDao.ensureDefaults()
        val card = BookMemoCard(
            id = "card-source-change",
            bookUrl = old.bookUrl,
            categoryId = BookMemoCategory.defaults().first().id,
            title = "李一",
            content = "人物资料",
            updatedAt = 100,
        )
        db.bookMemoCardDao.save(card)
        val image = BookMemoCardImage(bookUrl = old.bookUrl, cardId = card.id, fileName = "test.jpg")
        db.bookMemoCardImageDao.insert(image)
        db.bookDao.replace(old, next)
        assertEquals(image.copy(bookUrl = next.bookUrl), db.bookMemoCardImageDao.forCard(card.id).single())
        assertTrue(db.bookMemoCardDao.byBook(old.bookUrl).isEmpty())
        assertEquals(next.bookUrl, db.bookMemoCardDao.get(card.id)!!.bookUrl)
        val reimported = next.copy(bookUrl = next.bookUrl + "-reimport")
        db.bookDao.insert(reimported)
        assertEquals(reimported.bookUrl, db.bookMemoCardDao.get(card.id)!!.bookUrl)
        assertEquals(reimported.bookUrl, db.bookMemoCardImageDao.forCard(card.id).single().bookUrl)
        db.bookDao.delete(reimported)
        assertNull(db.bookMemoCardDao.get(card.id))
    }

    @Test fun memoCardsRestoreOnlyNewerOwnedCards() {
        val db = open()
        val book = Book(bookUrl = "https://memo/card-restore", name = "card-restore")
        db.bookDao.insert(book)
        val old = BookMemoCard(id = "card-restore-id", bookUrl = book.bookUrl,
            title = "旧", content = "旧内容", updatedAt = 100)
        val newer = old.copy(title = "新", content = "新内容", updatedAt = 101)
        db.bookMemoCardDao.restore(listOf(old, BookMemoCard(id = "orphan", bookUrl = "missing",
            title = "孤立", updatedAt = 999)))
        assertEquals("旧", db.bookMemoCardDao.get(old.id)!!.title)
        db.bookMemoCardDao.restore(listOf(old, newer))
        assertEquals("新", db.bookMemoCardDao.get(old.id)!!.title)
        assertNull(db.bookMemoCardDao.get("orphan"))
    }

    @Test fun categoryOverridesKeepOnlyBookDifferencesAndGlobalDeleteMovesCardsToUncategorized() {
        val db = open()
        val first = Book(bookUrl = "https://memo/category-first", name = "first")
        val second = Book(bookUrl = "https://memo/category-second", name = "second")
        db.bookDao.insert(first, second)
        db.bookMemoCategoryDao.ensureDefaults()
        val person = BookMemoCategory.defaults().first()
        db.bookMemoCardDao.save(BookMemoCard(
            id = "category-first-card", bookUrl = first.bookUrl,
            categoryId = person.id, content = "first", updatedAt = 100,
        ))
        db.bookMemoCardDao.save(BookMemoCard(
            id = "category-second-card", bookUrl = second.bookUrl,
            categoryId = person.id, content = "second", updatedAt = 100,
        ))
        db.bookMemoCategoryOverrideDao.insert(BookMemoCategoryOverride(
            bookUrl = first.bookUrl, categoryId = person.id, nameOverride = "主角",
            updatedAt = 100,
        ))
        val merged = mergeBookMemoCategories(
            db.bookMemoCategoryDao.all(), db.bookMemoCategoryOverrideDao.forBook(first.bookUrl)
        ).first { it.id == person.id }
        assertEquals("主角", merged.name)
        assertNull(merged.override!!.hiddenOverride)
        assertNull(merged.override!!.sortOrderOverride)
        assertEquals("人物", db.bookMemoCategoryDao.all().first { it.id == person.id }.name)

        db.runInTransaction {
            db.bookMemoCardDao.moveCategory(person.id, BookMemoCategory.UNCATEGORIZED_ID)
            db.bookMemoCategoryOverrideDao.deleteGlobalCategory(person.id)
            db.bookMemoCategoryDao.delete(person)
        }
        assertEquals(BookMemoCategory.UNCATEGORIZED_ID,
            db.bookMemoCardDao.get("category-first-card")!!.categoryId)
        assertEquals(BookMemoCategory.UNCATEGORIZED_ID,
            db.bookMemoCardDao.get("category-second-card")!!.categoryId)
        assertTrue(db.bookMemoCategoryOverrideDao.forBook(first.bookUrl).isEmpty())
        assertTrue(db.bookMemoCategoryOverrideDao.forBook(second.bookUrl).isEmpty())
        assertNull(db.bookMemoCategoryDao.all().firstOrNull { it.id == person.id })
    }

    @Test fun deletingOneDefaultCategoryDoesNotRecreateItOnRefresh() {
        val db = open()
        db.bookMemoCategoryDao.ensureDefaults()
        val person = BookMemoCategory.defaults().first()
        db.bookMemoCategoryDao.delete(person)
        db.bookMemoCategoryDao.ensureDefaults()
        assertNull(db.bookMemoCategoryDao.all().firstOrNull { it.id == person.id })
    }

    @Test fun clearAndRestoreDoNotResurrectOlderTextOrCreateOrphans() {
        val db = open()
        val book = Book(bookUrl = "https://memo/clear", name = "clear")
        db.bookDao.insert(book)
        db.bookMemoDao.save(book.bookUrl, "old text", 100)
        val backup = db.bookMemoDao.all()
        db.bookMemoDao.save(book.bookUrl, "", 101)
        db.bookMemoDao.restore(backup + BookMemo("https://memo/missing", "orphan", 999))
        assertEquals("", db.bookMemoDao.get(book.bookUrl)!!.content)
        assertNull(db.bookMemoDao.get("https://memo/missing"))
        db.bookMemoDao.restore(listOf(BookMemo(book.bookUrl, "newer", 102)))
        assertEquals("newer", db.bookMemoDao.get(book.bookUrl)!!.content)
    }

    @Test fun deletionCleansOnlyOwnedMemosAndFailedTransactionKeepsOldState() {
        val db = open()
        val saved = Book(bookUrl = "https://memo/saved", name = "saved")
        val temporary = Book(bookUrl = "https://memo/temporary", name = "temporary", type = BookType.text or BookType.notShelf)
        db.bookDao.insert(saved, temporary)
        db.bookMemoDao.save(saved.bookUrl, "saved", 100)
        db.bookMemoDao.save(temporary.bookUrl, "temporary", 100)
        assertThrows(IllegalStateException::class.java) {
            db.runInTransaction {
                db.bookDao.replace(saved, saved.copy(bookUrl = "https://memo/replacement"))
                error("Abort source change")
            }
        }
        assertEquals("saved", db.bookMemoDao.get(saved.bookUrl)!!.content)
        assertNull(db.bookMemoDao.get("https://memo/replacement"))
        db.bookDao.deleteNotShelfBook()
        assertNull(db.bookMemoDao.get(temporary.bookUrl))
        assertNotNull(db.bookMemoDao.get(saved.bookUrl))
        db.bookDao.delete(saved)
        assertTrue(db.bookMemoDao.all().isEmpty())
        assertThrows(IllegalStateException::class.java) { db.bookMemoDao.save(saved.bookUrl, "late callback") }
    }
}
