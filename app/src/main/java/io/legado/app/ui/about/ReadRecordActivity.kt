package io.legado.app.ui.about

import android.content.Intent
import android.content.Context
import android.os.Bundle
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
import io.legado.app.databinding.ViewReadRecordListHeaderBinding
import io.legado.app.databinding.ViewReadStatisticsHeaderBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.book.ReadRecordCoverCache
import io.legado.app.help.book.ReadStatisticsSnapshot
import io.legado.app.help.book.ReadStatisticsSummary
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.primaryTextColor
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.applyTint
import io.legado.app.utils.cnCompare
import io.legado.app.utils.getInt
import io.legado.app.utils.putInt
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/** 底层阅读时长的通用展示格式。 */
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
    private var sortMode
        get() = LocalConfig.getInt("readRecordSort")
        set(value) {
            LocalConfig.putInt("readRecordSort", value)
        }
    private var booksExpanded = false
    private var records: List<ReadRecordShow> = emptyList()
    private var lastSnapshot: ReadStatisticsSnapshot? = null
    private val searchView: SearchView by lazy {
        binding.titleBar.findViewById(R.id.search_view)
    }

    override val binding by viewBinding(ActivityReadRecordBinding::inflate)

    private val statisticsHeader by lazy {
        ViewReadStatisticsHeaderBinding.inflate(layoutInflater, binding.recyclerView, false)
    }
    private val listHeader by lazy {
        ViewReadRecordListHeaderBinding.inflate(layoutInflater, binding.recyclerView, false)
    }

    private val panel: ReadStatisticsPanel by lazy {
        ReadStatisticsPanel(
            this, statisticsHeader, showRankSection = false,
            object : ReadStatisticsPanel.Host {
                override fun onStatisticsRendered(summary: ReadStatisticsSummary) {
                    if (lastSnapshot !== panel.snapshot) {
                        lastSnapshot = panel.snapshot
                        updateRecordList()
                    }
                }

                override fun onRankExpandedChanged(expanded: Boolean) = Unit

                override fun scrollToTop() {
                    binding.recyclerView.scrollToPosition(0)
                }
            },
        )
    }

    private val booksByIdentity: Map<Pair<String, String>, Book>
        get() = panel.bookshelf

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        initView(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        panel.reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        panel.saveState(outState)
        outState.putBoolean("recordBooksExpanded", booksExpanded)
        super.onSaveInstanceState(outState)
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
                updateRecordList()
            }

            R.id.menu_sort_read_long -> {
                sortMode = 1
                item.isChecked = true
                updateRecordList()
            }

            R.id.menu_sort_read_time -> {
                sortMode = 2
                item.isChecked = true
                updateRecordList()
            }

            R.id.menu_enable_record -> {
                AppConfig.enableReadRecord = !item.isChecked
            }

            R.id.menu_simple_layout -> {
                AppConfig.readRecordSimpleLayout = !AppConfig.readRecordSimpleLayout
                updateRecordList()
            }

            R.id.menu_use_days -> {
                AppConfig.readRecordUseDays = !AppConfig.readRecordUseDays
                panel.refresh()
                updateRecordList()
            }

            R.id.menu_show_seconds -> {
                AppConfig.readRecordShowSeconds = !AppConfig.readRecordShowSeconds
                panel.refresh()
                updateRecordList()
            }

            R.id.menu_statistics -> startActivity(Intent(this, ReadStatisticsActivity::class.java))

            R.id.menu_manage_record -> startActivity(Intent(this, ReadRecordManageActivity::class.java)
                .putExtra("query", searchView.query.toString()))
            R.id.menu_clear_record -> clearRecords()
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun initView(savedInstanceState: Bundle?) {
        savedInstanceState?.let {
            booksExpanded = it.getBoolean("recordBooksExpanded", false)
            panel.restoreState(it)
        }
        adapter.addHeaderView { statisticsHeader }
        adapter.addHeaderView { listHeader }
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding()
        listHeader.toggleRecordBooks.setOnClickListener {
            booksExpanded = !booksExpanded
            updateRecordList()
        }
        initSearchView()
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
                updateRecordList()
                return false
            }
        })
    }

    private fun updateRecordList() {
        val query = searchView.query?.toString()?.trim().orEmpty()
        val filtered = panel.snapshot.records.filter {
            query.isEmpty() || it.bookName.contains(query, true) ||
                it.displayAuthor.contains(query, true)
        }
        records = when (sortMode) {
            1 -> filtered.sortedByDescending { it.readTime }
            2 -> filtered.sortedByDescending { it.lastRead }
            else -> filtered.sortedWith { o1, o2 ->
                o1.bookName.cnCompare(o2.bookName).takeIf { it != 0 }
                    ?: o1.displayAuthor.cnCompare(o2.displayAuthor)
            }
        }
        // 搜索时自动展开，避免结果藏在折叠的列表里
        if (query.isNotEmpty()) booksExpanded = true
        listHeader.tvListCount.text = getString(R.string.read_record_list_count, records.size)
        listHeader.toggleRecordBooks.contentDescription = getString(
            if (booksExpanded) R.string.read_record_collapse_books
            else R.string.read_record_expand_books
        )
        listHeader.tvListEmpty.isVisible = booksExpanded && records.isEmpty()
        adapter.setItems(if (booksExpanded) records else emptyList())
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
                    panel.reload()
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
                tvBookName.text = item.bookName
                tvAuthor.isVisible = true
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
                    tvBookName.text = item.bookName
                    tvAuthor.text = author
                    tvChapter.text = booksByIdentity[item.bookName to item.author]?.durChapterTitle
                        ?.takeIf { it.isNotBlank() }
                        ?: item.lastChapterTitle?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.read_record_no_chapter)
                    tvReadingTime.text = formatDuring(item.readTime, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds)
                    tvLastReadTime.text = if (item.lastRead > 0) dateFormat.format(item.lastRead) else ""
                    loadCover(ivCover, item)
                }
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemReadRecordDisplayBinding) {
            binding.apply {
                root.setOnClickListener {
                    val item = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                    openRecordedBook(item)
                }
                compact.tvRemove.setOnClickListener {
                    getItemByLayoutPosition(holder.layoutPosition)?.let { item ->
                        sureDelAlert(item)
                    }
                }
                enhanced.ivRemove.setOnClickListener {
                    getItemByLayoutPosition(holder.layoutPosition)?.let { item ->
                        sureDelAlert(item)
                    }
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
                        panel.reload()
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
                                panel.reload()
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