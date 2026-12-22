package io.legado.app.ui.widget.dialog

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.action.ViewActions.swipeDown
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.constant.PageAnim
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookMemo
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.BackupConfig
import io.legado.app.help.storage.Restore
import io.legado.app.model.localBook.TextFile
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.GSON
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.fromJsonArray
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class BookMemoCardDialogTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = context.defaultSharedPreferences
    private val savedMemoPref = preferences.all[PreferKey.showBookMemo] as? Boolean
    private val savedComic = ReadBookConfig.isComic
    private val savedIgnore = HashMap(BackupConfig.ignoreConfig)
    private val savedLastBackup = LocalConfig.lastBackup
    private lateinit var file: File
    private lateinit var book: Book
    private var archive: File? = null
    private var scenario: ActivityScenario<ReadBookActivity>? = null

    @Before fun setUp() {
        preferences.edit().remove(PreferKey.showBookMemo).commit()
        file = File.createTempFile("memo-reader-", ".txt", context.cacheDir)
        file.writeText((1..40).joinToString("\n") { "Line $it: a book with an independent memo." })
        book = Book(bookUrl = file.absolutePath, originName = file.name, name = file.name,
            charset = "UTF-8", type = BookType.local or BookType.text, totalChapterNum = 1)
            .apply { setPageAnim(PageAnim.noAnim) }
        appDb.bookDao.insert(book)
        appDb.bookChapterDao.insert(BookChapter(bookUrl = book.bookUrl, url = "memo-chapter",
            title = "Memo chapter", start = 0L, end = file.length()))
        instrumentation.runOnMainSync { ReadBookConfig.isComic = false }
    }

    @After fun cleanUp() {
        scenario?.close()
        appDb.bookDao.delete(book)
        appDb.bookDao.delete(book.copy(bookUrl = book.bookUrl + "-changed"))
        file.delete()
        archive?.parentFile?.deleteRecursively()
        TextFile.clear()
        instrumentation.runOnMainSync { ReadBookConfig.isComic = savedComic }
        preferences.edit().apply {
            if (savedMemoPref == null) remove(PreferKey.showBookMemo)
            else putBoolean(PreferKey.showBookMemo, savedMemoPref)
        }.commit()
        BackupConfig.ignoreConfig.clear()
        BackupConfig.ignoreConfig.putAll(savedIgnore)
        LocalConfig.lastBackup = savedLastBackup
    }

    @Test fun memoDetailThumbDragsBothWaysAndTracksEdits() {
        val text = (1..120).joinToString("\n") { "详细内容第 $it 行" }
        val card = BookMemoCard(bookUrl = book.bookUrl, content = text)
        appDb.bookMemoCardDao.save(card)
        scenario = ActivityScenario.launch(Intent(context, ReadBookActivity::class.java)
            .putExtra("bookUrl", book.bookUrl))
        val dialog = BookMemoCardEditDialog.create(book.bookUrl, card = card)
        scenario!!.onActivity {
            dialog.showNow(it.supportFragmentManager, "memo-detail-scroll")
        }
        await { dialog.view?.findViewById<View>(R.id.memo_card_content_scroll)?.isShown == true }

        // Swipe on the upright container so events pass through the outer ScrollView.
        val track = onView(withId(R.id.memo_card_content_scroll)).inRoot(isDialog())
        track.perform(closeSoftKeyboard(), scrollTo())
        val root = dialog.requireView()
        val input = root.findViewById<EditText>(R.id.memo_card_content_input)
        val bar = root.findViewById<SeekBar>(R.id.memo_card_content_scroll_bar)
        val outerScroll = root.scrollY
        track.perform(swipeDown())
        scenario!!.onActivity {
            assertTrue(input.scrollY > bar.max * 3 / 4)
            assertEquals(outerScroll, root.scrollY)
        }
        track.perform(swipeUp())
        scenario!!.onActivity {
            assertTrue(input.scrollY < bar.max / 4)
            assertEquals(outerScroll, root.scrollY)
            input.scrollTo(0, bar.max / 2)
            assertEquals(input.scrollY, bar.progress)
            assertEquals(text, input.text.toString())
            input.setText("短备忘")
        }
        await { !bar.isShown }
        scenario!!.onActivity { input.setText(text) }
        await { bar.isShown && bar.max > 0 }
        onView(withId(R.id.memo_card_save)).inRoot(isDialog()).perform(scrollTo(), click())
        await { !dialog.isAdded }
        assertEquals(text, appDb.bookMemoCardDao.get(card.id)?.content)
    }

    @Test fun longMemoCardTitleCanScrollHorizontally() {
        val title = "这是一个很长的备忘标题，用来验证标题区域可以左右拖动查看完整内容。".repeat(3)
        appDb.bookMemoCardDao.save(BookMemoCard(
            bookUrl = book.bookUrl,
            title = title,
            content = "备忘内容",
        ))
        scenario = ActivityScenario.launch(Intent(context, ReadBookActivity::class.java)
            .putExtra("bookUrl", book.bookUrl))
        val dialog = BookMemoCardsDialog.create(book.bookUrl)
        scenario!!.onActivity { dialog.showNow(it.supportFragmentManager, "memo-title-scroll") }
        await {
            val scroll = dialog.view?.findViewById<HorizontalScrollView>(R.id.memo_card_title_scroll)
            scroll?.let { it.width > 0 && it.getChildAt(0).width > it.width } == true
        }
        val scroll = dialog.requireView().findViewById<HorizontalScrollView>(R.id.memo_card_title_scroll)
        val titleView = dialog.requireView().findViewById<TextView>(R.id.memo_card_title)
        scenario!!.onActivity {
            scroll.scrollTo(scroll.getChildAt(0).width, 0)
            assertTrue(scroll.scrollX > 0)
            assertEquals(title, titleView.text.toString())
        }
        dialog.dismiss()
    }

    @Test fun actualLanArchiveRestoresMemoWithoutResurrectingClearedContent() = runBlocking {
        BackupConfig.contentKeys.forEach { BackupConfig.ignoreConfig[it] = it != BackupConfig.bookshelfContentKey }
        BackupConfig.ignoreConfig["localBook"] = false
        appDb.bookMemoDao.save(book.bookUrl, "# Saved in the archive", 100)
        appDb.bookMemoCategoryDao.ensureDefaults()
        appDb.bookMemoCardDao.save(BookMemoCard(
            id = "archive-card-${book.bookUrl}", bookUrl = book.bookUrl,
            categoryId = BookMemoCategory.defaults().first().id,
            title = "李一", content = "人物资料", updatedAt = 100,
        ))
        val backup = Backup.backupForLanTransferLocked(context).also { archive = it }
        ZipFile(backup).use { zip ->
            val entry = checkNotNull(zip.getEntry("bookMemo.json"))
            val json = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            val memos = GSON.fromJsonArray<BookMemo>(json).getOrThrow()
            assertEquals("# Saved in the archive", memos.single { it.bookUrl == book.bookUrl }.content)
            assertNotNull(zip.getEntry("bookMemoCard.json"))
            assertNotNull(zip.getEntry("bookMemoCategory.json"))
            assertNotNull(zip.getEntry("bookMemoCategoryOverride.json"))
        }
        appDb.bookDao.delete(book)
        Restore.restoreOrThrow(context, backup.toUri(), lanTransfer = true)
        assertEquals("# Saved in the archive", appDb.bookMemoDao.get(book.bookUrl)!!.content)
        assertEquals("人物资料", appDb.bookMemoCardDao.get("archive-card-${book.bookUrl}")!!.content)
        val changed = book.copy(bookUrl = book.bookUrl + "-changed")
        appDb.bookDao.replace(book, changed)
        appDb.bookMemoDao.save(changed.bookUrl, "New memo after changing source", 101)
        // Restoring the old shelf URL also replaces the row through its name/author index.
        Restore.restoreOrThrow(context, backup.toUri(), lanTransfer = true)
        assertNull(appDb.bookMemoDao.get(changed.bookUrl))
        assertEquals("New memo after changing source", appDb.bookMemoDao.get(book.bookUrl)!!.content)
        appDb.bookMemoDao.save(book.bookUrl, "", 102)
        Restore.restoreOrThrow(context, backup.toUri(), lanTransfer = true)
        assertEquals("", appDb.bookMemoDao.get(book.bookUrl)!!.content)
    }

    private fun await(condition: (ReadBookActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        do {
            var ready = false
            scenario!!.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Book memo did not reach the expected state")
    }
}
