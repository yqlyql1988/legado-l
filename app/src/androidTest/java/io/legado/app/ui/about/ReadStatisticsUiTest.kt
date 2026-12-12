package io.legado.app.ui.about

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.ReadRecord
import io.legado.app.data.entities.ReadRecordDaily
import io.legado.app.help.book.BookHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.search.SearchActivity
import io.legado.app.utils.defaultSharedPreferences
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReadStatisticsUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val id = UUID.randomUUID().toString()
    private val name = "统计验证 $id"
    private val removedName = "移出书架 $id"
    private val today = LocalDate.now()
    private val originalSimple = AppConfig.readRecordSimpleLayout
    private val originalFixed = AppConfig.readRecordFixedCard
    private val originalQualifiedOnly = AppConfig.readStatisticsQualifiedOnly
    private val minimumKeys = listOf("readStatisticsDayMinimum", "readStatisticsMonthMinimum",
        "readStatisticsYearMinimum", "readStatisticsAllMinimum")
    private val originalMinimums = minimumKeys.associateWith { context.defaultSharedPreferences.getLong(it, 0) }
    private val source = BookSource(bookSourceUrl = "https://example.invalid/statistics-source/$id")
    private val book = Book(bookUrl = "https://example.invalid/statistics-book/$id",
        tocUrl = "https://example.invalid/statistics-book/$id/toc", name = name, author = "统计作者",
        origin = source.bookSourceUrl, type = BookType.text, totalChapterNum = 1, canUpdate = false)
    private val chapter = BookChapter(bookUrl = book.bookUrl, url = "${book.bookUrl}/0", title = "继续阅读的章节")

    @Before fun before() {
        AppConfig.readStatisticsQualifiedOnly = false
        context.defaultSharedPreferences.edit().apply {
            minimumKeys.forEach { putLong(it, 0) }
        }.commit()
        appDb.bookSourceDao.insert(source)
        appDb.bookDao.insert(book)
        appDb.bookChapterDao.insert(chapter)
        BookHelp.saveText(book, chapter, (1..40).joinToString("\n") { "阅读统计验证的第${it}行正文。" })
        appDb.readRecordDao.insert(
            ReadRecord("statistics-ui", name, book.author, 7_200_000, System.currentTimeMillis(), "历史章节", 7),
            ReadRecord("statistics-ui", removedName, "另一作者", 1_800_000, System.currentTimeMillis()),
        )
        appDb.readRecordDao.insertDaily(
            ReadRecordDaily("statistics-ui", name, book.author, today.toString(), 600_000, 0, 0, 12_000),
            ReadRecordDaily("statistics-ui", removedName, "另一作者", today.toString(), 300_000, 0, 0, 6_000),
        )
    }

    @After fun after() {
        AppConfig.readStatisticsQualifiedOnly = originalQualifiedOnly
        AppConfig.readRecordSimpleLayout = originalSimple
        AppConfig.readRecordFixedCard = originalFixed
        context.defaultSharedPreferences.edit().apply {
            originalMinimums.forEach { (key, value) -> putLong(key, value) }
        }.commit()
        appDb.readRecordDao.deleteByBook(name, book.author)
        appDb.readRecordDao.deleteByBook(removedName, "另一作者")
        appDb.bookChapterDao.delByBook(book.bookUrl)
        appDb.bookDao.delete(book)
        appDb.bookSourceDao.delete(source)
    }

    /** 原有简洁／增强阅读卡片保留，点击卡片进入独立阅读统计页。 */
    @Test fun bothRecordLayoutsKeepTopSearchAndOpenStatistics() {
        for ((simple, fixed) in listOf(true to true, false to true, false to false)) {
            AppConfig.readRecordSimpleLayout = simple
            AppConfig.readRecordFixedCard = fixed
            val monitor = instrumentation.addMonitor(ReadStatisticsActivity::class.java.name, null, false)
            try {
                ActivityScenario.launch<ReadRecordActivity>(Intent(context, ReadRecordActivity::class.java)).use { scenario ->
                    await(scenario) { it.findViewById<TextView>(R.id.tv_year_duration)?.text?.contains("今年已记录") == true }
                    scenario.onActivity { activity ->
                        val search = activity.findViewById<SearchView>(R.id.search_view)
                        assertNotNull(search)
                        assertSame(search, activity.findViewById<View>(R.id.title_bar).findViewById(R.id.search_view))
                        search.isIconified = false
                        search.setQuery(id, false)
                    }
                    await(scenario) {
                        it.findViewById<RecyclerView>(R.id.recycler_view).adapter?.itemCount ==
                            if (!simple && !fixed) 3 else 2
                    }
                    scenario.onActivity { activity ->
                        val entry = if (simple) activity.findViewById<View>(R.id.compact_summary)
                            else activity.findViewById(R.id.enhanced_summary)
                        assertTrue(entry.isClickable)
                        entry.performClick()
                    }
                    val stats = monitor.waitForActivityWithTimeout(5000)
                    assertNotNull("Statistics entry must open its own activity", stats)
                    instrumentation.runOnMainSync { stats.finish() }
                }
            } finally { instrumentation.removeMonitor(monitor) }
        }
    }

    /** 统计页默认不选中任何日期或时段，点击后才显示时长、字数和速度。 */
    @Test fun statisticsSelectionDefaultsAndDetails() {
        ActivityScenario.launch<ReadStatisticsActivity>(Intent(context, ReadStatisticsActivity::class.java)).use { scenario ->
            await(scenario) { it.findViewById<TextView>(R.id.tv_duration)?.text?.isNotEmpty() == true }
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.tab_day).isSelected)
                // 未选中时不显示提示文字，也不显示时段详情面板
                assertFalse(activity.findViewById<View>(R.id.hour_details).isVisible)
                assertFalse(activity.findViewById<View>(R.id.previous_hour).isVisible)
                val chart = activity.findViewById<ReadStatisticsChartView>(R.id.chart)
                assertTrue(chart.bars.isNotEmpty())
                chart.selectedIndex = 0
                chart.performClick()
                assertTrue(activity.findViewById<View>(R.id.hour_details).isVisible)
                assertTrue(activity.findViewById<TextView>(R.id.tv_selected_hour).text.contains("·"))
                assertTrue(activity.findViewById<View>(R.id.previous_hour).isVisible)
                // 选中时段后直接显示该时段的书籍列表，无需把手
                assertTrue(activity.findViewById<View>(R.id.hour_books).isVisible)
                assertTrue(activity.findViewById<LinearLayout>(R.id.hour_books).childCount >= 1)
            }
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.tab_all).performClick()
                assertEquals(View.VISIBLE, activity.findViewById<TextView>(R.id.tv_history).visibility)
                // 排行列表默认显示，不再需要把手
                assertTrue((activity.findViewById<RecyclerView>(R.id.recycler_view).adapter?.itemCount ?: 0) > 1)
                assertFalse(activity.findViewById<View>(R.id.selected_trend_panel).isVisible)
                activity.findViewById<View>(R.id.tab_year).performClick()
                assertTrue(activity.findViewById<TextView>(R.id.tv_period).text.contains(today.year.toString()))
                val chart = activity.findViewById<ReadStatisticsChartView>(R.id.chart)
                chart.selectedIndex = 0
                chart.performClick()
                assertTrue(activity.findViewById<View>(R.id.selected_trend_panel).isVisible)
                assertTrue(activity.findViewById<TextView>(R.id.tv_selected_trend).text.contains("·"))
                activity.findViewById<View>(R.id.tab_month).performClick()
                assertFalse(activity.findViewById<View>(R.id.selected_trend_panel).isVisible)
            }
            scenario.onActivity { activity ->
                val grid = activity.findViewById<GridLayout>(R.id.calendar_grid)
                val day = (0 until grid.childCount).map { grid.getChildAt(it) }.first {
                    it.contentDescription?.startsWith(today.toString()) == true
                }
                assertFalse(day.isSelected)
                assertTrue(activity.findViewById<TextView>(R.id.tv_calendar_peak).text.startsWith("阅读最多"))
                day.performClick()
                assertTrue(activity.findViewById<View>(R.id.selected_day_panel).isVisible)
                assertFalse(activity.findViewById<View>(R.id.day_rank_header).isVisible)
                assertTrue(activity.findViewById<TextView>(R.id.tv_selected_day).text.startsWith("${today.monthValue}月"))
                assertTrue(activity.findViewById<TextView>(R.id.tv_selected_day).text.contains("字"))
                // 选中日期后直接显示当天书籍列表，无需把手
                assertTrue(activity.findViewById<View>(R.id.day_books).isVisible)
                assertTrue(activity.findViewById<LinearLayout>(R.id.day_books).childCount >= 2)
            }
            scenario.recreate()
            await(scenario) {
                it.findViewById<TextView>(R.id.tv_selected_day)?.text?.startsWith("${today.monthValue}月") == true
            }
            val monitor = instrumentation.addMonitor(ReadBookActivity::class.java.name, null, false)
            try {
                scenario.onActivity { activity -> clickDailyBook(activity, name) }
                val reader = monitor.waitForActivityWithTimeout(8000)
                assertNotNull("Book on shelf opens its reader", reader)
                instrumentation.runOnMainSync { reader.finish() }
            } finally { instrumentation.removeMonitor(monitor) }
            instrumentation.waitForIdleSync()
            val searchMonitor = instrumentation.addMonitor(SearchActivity::class.java.name, null, false)
            try {
                await(scenario) { (it.findViewById<LinearLayout>(R.id.day_books)?.childCount ?: 0) >= 2 }
                scenario.onActivity { activity -> clickDailyBook(activity, removedName) }
                val search = searchMonitor.waitForActivityWithTimeout(5000)
                assertNotNull("Removed book opens existing name search", search)
                instrumentation.runOnMainSync { search.finish() }
            } finally { instrumentation.removeMonitor(searchMonitor) }
        }
    }

    private fun clickDailyBook(activity: ReadStatisticsActivity, title: String) {
        val rows = activity.findViewById<LinearLayout>(R.id.day_books)
        val row = (0 until rows.childCount).map { rows.getChildAt(it) }.first {
            it.findViewById<TextView>(R.id.tv_book_name)?.text == title
        }
        row.findViewById<View>(R.id.iv_cover).performClick()
    }

    private fun <T : androidx.activity.ComponentActivity> await(scenario: ActivityScenario<T>, predicate: (T) -> Boolean) {
        repeat(100) {
            var ready = false
            scenario.onActivity { ready = predicate(it) }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Page did not finish loading")
    }
}
