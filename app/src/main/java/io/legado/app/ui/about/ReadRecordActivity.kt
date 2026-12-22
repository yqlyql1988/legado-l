package io.legado.app.ui.about

import android.content.Intent
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.ReadRecordShow
import io.legado.app.data.entities.ReadRecordAuthors
import io.legado.app.databinding.ActivityReadRecordBinding
import io.legado.app.databinding.ItemReadRecordDisplayBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.book.ReadRecordCoverCache
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.cnCompare
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.getInt
import io.legado.app.utils.putInt
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.time.LocalDate

internal fun formatDuring(mss: Long, useDays: Boolean = false, showSeconds: Boolean = true): String {
    val totalHours = mss / (1000 * 60 * 60)
    val days = if (useDays) totalHours / 24 else 0
    val hours = if (useDays) totalHours % 24 else totalHours
    val minutes = mss % (1000 * 60 * 60) / (1000 * 60)
    val seconds = mss % (1000 * 60) / 1000
    val h = if (hours > 0) "${hours}小时" else ""
    val d = if (days > 0) "${days}天" else ""
    val m = if (minutes > 0) "${minutes}分钟" else ""
    val s = if (showSeconds && seconds > 0) "${seconds}秒" else ""
    return "$d$h$m$s".ifBlank { if (showSeconds) "0秒" else "0分钟" }
}

class ReadRecordActivity : BaseActivity<ActivityReadRecordBinding>() {

    private val adapter by lazy { RecordAdapter(this) }
    private var dataJob: Job? = null
    private var filterJob: Job? = null
    private var sortedRecords: List<ReadRecordShow>? = null
    private var booksByIdentity: Map<Pair<String, String>, Book> = emptyMap()
    private var sortMode
        get() = LocalConfig.getInt("readRecordSort")
        set(value) {
            LocalConfig.putInt("readRecordSort", value)
        }
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }

    override val binding by viewBinding(ActivityReadRecordBinding::inflate)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView()
    }

    override fun onResume() {
        super.onResume()
        initData()
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_read_record, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onMenuOpened(featureId: Int, menu: Menu): Boolean {
        menu.findItem(R.id.menu_enable_record)?.isChecked = AppConfig.enableReadRecord
        menu.findItem(R.id.menu_simple_layout)?.isChecked = AppConfig.readRecordSimpleLayout
        menu.findItem(R.id.menu_use_days)?.isChecked = AppConfig.readRecordUseDays
        menu.findItem(R.id.menu_show_seconds)?.isChecked = AppConfig.readRecordShowSeconds
        menu.findItem(R.id.menu_fixed_card)?.isChecked = AppConfig.readRecordFixedCard
        when (sortMode) {
            1 -> menu.findItem(R.id.menu_sort_read_long)?.isChecked = true
            2 -> menu.findItem(R.id.menu_sort_read_time)?.isChecked = true
            else -> menu.findItem(R.id.menu_sort_name)?.isChecked = true
        }
        return super.onMenuOpened(featureId, menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_sort_name -> {
                sortMode = 0
                item.isChecked = true
                initData()
            }

            R.id.menu_sort_read_long -> {
                sortMode = 1
                item.isChecked = true
                initData()
            }

            R.id.menu_sort_read_time -> {
                sortMode = 2
                item.isChecked = true
                initData()
            }

            R.id.menu_enable_record -> {
                AppConfig.enableReadRecord = !item.isChecked
            }

            R.id.menu_simple_layout -> {
                AppConfig.readRecordSimpleLayout = !AppConfig.readRecordSimpleLayout
                if (AppConfig.readRecordFixedCard) initData() else recreate()
            }

            R.id.menu_use_days -> {
                AppConfig.readRecordUseDays = !AppConfig.readRecordUseDays
                initData()
            }

            R.id.menu_show_seconds -> {
                AppConfig.readRecordShowSeconds = !AppConfig.readRecordShowSeconds
                initData()
            }

            R.id.menu_fixed_card -> {
                AppConfig.readRecordFixedCard = !AppConfig.readRecordFixedCard
                recreate()
            }

            R.id.menu_manage_record -> startActivity(Intent(this, ReadRecordManageActivity::class.java)
                .putExtra("query", searchView.query.toString()))
            R.id.menu_clear_record -> clearRecords()
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun initView() {
        val background = backgroundColor
        binding.enhancedSummary.root.setCardBackgroundColor(
            if (ColorUtils.isColorLight(background)) background
            else ColorUtils.blendColors(background, Color.WHITE, 0.08f),
        )
        binding.compactSummary.setOnClickListener { openStatistics() }
        binding.enhancedSummary.root.setOnClickListener { openStatistics() }
        binding.tvStatistics.setTextColor(accentColor)
        binding.enhancedSummary.tvStatistics.setTextColor(accentColor)
        initSearchView()
        binding.tvBookName.setText(R.string.all_read_time)
        binding.tvRemove.setOnClickListener {
            clearRecords()
        }
        if (!AppConfig.readRecordFixedCard && !AppConfig.readRecordSimpleLayout) {
            (binding.enhancedSummary.root.parent as ViewGroup).removeView(binding.enhancedSummary.root)
            adapter.addHeaderView { binding.enhancedSummary }
        }
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding()
    }

    private fun initSearchView() {
        searchView.applyTint(primaryTextColor)
        searchView.isSubmitButtonEnabled = true
        searchView.queryHint = getString(R.string.search)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                searchView.clearFocus()
                return false
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                filterRecords(newText.orEmpty())
                return false
            }
        })
    }

    private fun filterRecords(query: String) {
        filterJob?.cancel()
        val records = sortedRecords ?: return
        if (query.isBlank()) {
            showRecords(records)
            return
        }
        filterJob = lifecycleScope.launch {
            val result = withContext(kotlinx.coroutines.Dispatchers.Default) {
                filterReadRecords(records, query)
            }
            showRecords(result)
        }
    }

    private fun showRecords(records: List<ReadRecordShow>) {
        binding.tvEmpty.isVisible = records.isEmpty()
        adapter.setItems(records)
    }

    private fun initData() {
        dataJob?.cancel()
        filterJob?.cancel()
        sortedRecords = null
        dataJob = lifecycleScope.launch {
            val (allRecords, books, yearDuration) = withContext(IO) {
                val bookshelf = appDb.bookDao.all.sortedBy { it.durChapterTime }
                    .associateBy { it.name to it.author }
                val all = appDb.readRecordDao.allShow
                val sorted = when (sortMode) {
                    1 -> all.sortedByDescending { it.readTime }
                    2 -> all.sortedByDescending { it.lastRead }
                    else -> all.sortedWith { o1, o2 ->
                        o1.bookName.cnCompare(o2.bookName).takeIf { it != 0 }
                            ?: o1.displayAuthor.cnCompare(o2.displayAuthor)
                    }
                }
                val year = LocalDate.now().year
                val duration = appDb.readRecordDao.durationBetween("$year-", "${year + 1}-")
                RecordData(sorted, bookshelf, duration)
            }
            booksByIdentity = books
            sortedRecords = allRecords
            val simple = AppConfig.readRecordSimpleLayout
            binding.compactSummary.isVisible = simple
            binding.enhancedSummary.root.isVisible = !simple
            binding.tvReadingTime.text = formatDuring(
                allRecords.sumOf { it.readTime }, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds,
            )
            val yearLabel = getString(R.string.read_statistics_this_year, formatDuring(
                yearDuration, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds,
            ))
            binding.tvYearDuration.text = yearLabel
            binding.enhancedSummary.tvYearDuration.text = yearLabel
            bindSummary(allRecords)
            filterRecords(searchView.query.toString())
        }
    }

    private fun bindSummary(records: List<ReadRecordShow>) {
        val count = records.size.toString()
        val label = getString(R.string.read_record_book_count, records.size)
        binding.enhancedSummary.tvBookCount.text = SpannableString(label).apply {
            val start = label.indexOf(count)
            if (start >= 0) {
                setSpan(ForegroundColorSpan(accentColor), start, start + count.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(1.4f), start, start + count.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        binding.enhancedSummary.tvTotalDuration.text = getString(
            R.string.read_record_total_duration,
            formatDuring(records.sumOf { it.readTime }, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds),
        )
        val top = records.sortedByDescending { it.readTime }.take(3)
        with(binding.enhancedSummary) {
            listOf(coverFirst, coverSecond, coverThird).forEachIndexed { index, image ->
                val record = top.getOrNull(index)
                image.isVisible = record != null
                if (record != null && !AppConfig.readRecordSimpleLayout) loadCover(image, record)
            }
        }
    }

    private data class RecordData(
        val sorted: List<ReadRecordShow>,
        val books: Map<Pair<String, String>, Book>, val yearDuration: Long,
    )

    private fun openStatistics() {
        startActivity(Intent(this, ReadStatisticsActivity::class.java))
    }

    private fun loadCover(image: ImageView, record: ReadRecordShow) {
        loadReadRecordCover(image, record, booksByIdentity[record.bookName to record.author])
    }

    private fun clearRecords() {
        alert(R.string.delete, R.string.sure_del) {
            yesButton {
                lifecycleScope.launch {
                    withContext(IO) {
                        appDb.readRecordDao.clear()
                        ReadRecordCoverCache.prune()
                    }
                    initData()
                }
            }
            noButton()
        }
    }

    inner class RecordAdapter(context: Context) :
        RecyclerAdapter<ReadRecordShow, ItemReadRecordDisplayBinding>(context) {

        private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

        override fun getViewBinding(parent: ViewGroup): ItemReadRecordDisplayBinding {
            return ItemReadRecordDisplayBinding.inflate(inflater, parent, false)
        }

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemReadRecordDisplayBinding,
            item: ReadRecordShow,
            payloads: MutableList<Any>,
        ) {
            val author = if (item.hasCombinedAuthors) {
                getString(R.string.read_record_legacy_authors, item.displayAuthor)
            } else {
                item.displayAuthor.ifBlank { getString(R.string.read_record_no_author) }
            }
            binding.compact.root.isVisible = AppConfig.readRecordSimpleLayout
            binding.enhanced.root.isVisible = !AppConfig.readRecordSimpleLayout
            binding.compact.apply {
                // 书籍名和作者改为单行横向滚动，复用列表项时回到起始位置
                bookNameScroll.scrollTo(0, 0)
                authorScroll.scrollTo(0, 0)
                tvBookName.text = item.bookName
                authorScroll.isVisible = true
                tvAuthor.text = context.getString(R.string.author_show, author)
                tvReadingTime.text = formatDuring(item.readTime, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds)
                if (item.lastRead > 0) {
                    tvLastReadTime.text = dateFormat.format(item.lastRead)
                } else {
                    tvLastReadTime.text = ""
                }
            }
            if (!AppConfig.readRecordSimpleLayout) {
                binding.enhanced.apply {
                    // 书名、作者、章节和阅读时长都改为单行横向滚动，长文本可左右拖动查看
                    bookNameScroll.scrollTo(0, 0)
                    authorScroll.scrollTo(0, 0)
                    chapterScroll.scrollTo(0, 0)
                    readingTimeScroll.scrollTo(0, 0)
                    tvBookName.text = item.bookName
                    tvAuthor.text = author
                    tvChapter.text = booksByIdentity[item.bookName to item.author]?.durChapterTitle
                        ?.takeIf { it.isNotBlank() }
                        ?: item.lastChapterTitle?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.read_record_no_chapter)
                    tvReadingTime.text = formatDuring(item.readTime, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds)
                    tvLastReadTime.text = if (item.lastRead > 0) dateFormat.format(item.lastRead) else ""
                    ivCover.contentDescription = item.bookName
                    loadCover(ivCover, item)
                }
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemReadRecordDisplayBinding) {
            binding.apply {
                fun currentRecord() = getItemByLayoutPosition(holder.layoutPosition)
                compact.root.setOnClickListener {
                    currentRecord()?.let { openRecordedBook(it) }
                }
                compact.tvRemove.setOnClickListener {
                    currentRecord()?.let { sureDelAlert(it) }
                }
                // 增强布局只在封面上响应：点击继续阅读，长按删除记录
                enhanced.ivCover.setOnClickListener {
                    currentRecord()?.let { openRecordedBook(it) }
                }
                enhanced.ivCover.setOnLongClickListener {
                    currentRecord()?.let { sureDelAlert(it) }
                    true
                }
            }
        }

        private fun sureDelAlert(item: ReadRecordShow) {
            alert(R.string.delete) {
                val author = item.displayAuthor.ifBlank { getString(R.string.read_record_no_author) }
                setMessage(getString(R.string.sure_del_any, "${item.bookName} · $author"))
                yesButton {
                    lifecycleScope.launch {
                        withContext(IO) {
                            appDb.readRecordDao.deleteByBook(item.bookName, item.author)
                            ReadRecordCoverCache.prune()
                        }
                        initData()
                    }
                }
                noButton()
                if (item.hasCombinedAuthors && ReadRecordAuthors.decode(item.author).size > 1) {
                    neutralButton(R.string.read_record_remove_author) { removeAuthorAlert(item) }
                }
            }
        }

        private fun removeAuthorAlert(item: ReadRecordShow) {
            val authors = ReadRecordAuthors.decode(item.author).toList()
            alert(R.string.read_record_remove_author) {
                items(authors) { _, index ->
                    val removedAuthor = authors[index]
                    alert(R.string.read_record_remove_author) {
                        setMessage(getString(R.string.read_record_remove_author_confirm, removedAuthor))
                        yesButton {
                            lifecycleScope.launch {
                                withContext(IO) {
                                    appDb.readRecordDao.removeLegacyAuthor(item.bookName, item.author, removedAuthor)
                                    ReadRecordCoverCache.prune()
                                }
                                initData()
                            }
                        }
                        noButton()
                    }
                }
                noButton()
            }
        }

    }

}
