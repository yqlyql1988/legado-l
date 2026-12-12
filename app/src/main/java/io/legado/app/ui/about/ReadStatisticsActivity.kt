package io.legado.app.ui.about

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.ReadRecordShow
import io.legado.app.databinding.ActivityReadStatisticsBinding
import io.legado.app.databinding.ItemReadStatisticsBinding
import io.legado.app.databinding.ViewReadStatisticsHeaderBinding
import io.legado.app.help.book.ReadStatisticsSummary
import io.legado.app.utils.applyNavigationBarPadding
import io.legado.app.utils.viewbindingdelegate.viewBinding

class ReadStatisticsActivity : BaseActivity<ActivityReadStatisticsBinding>() {
    private var singleBookName: String? = null
    private var singleBookAuthor = ""
    private val isSingleBook get() = singleBookName != null

    override val binding by viewBinding(ActivityReadStatisticsBinding::inflate)
    private val header by lazy {
        ViewReadStatisticsHeaderBinding.inflate(layoutInflater, binding.recyclerView, false)
    }
    private val adapter by lazy { StatisticsAdapter(this) }
    private var summary: ReadStatisticsSummary? = null

    private val panel: ReadStatisticsPanel by lazy {
        ReadStatisticsPanel(this, header, showRankSection = true, object : ReadStatisticsPanel.Host {
            override fun onStatisticsRendered(summary: ReadStatisticsSummary) {
                this@ReadStatisticsActivity.summary = summary
                updateRankList()
            }

            override fun scrollToTop() {
                binding.recyclerView.scrollToPosition(0)
            }
        })
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        singleBookName = intent.getStringExtra(EXTRA_BOOK_NAME)?.takeIf { it.isNotBlank() }
        singleBookAuthor = intent.getStringExtra(EXTRA_BOOK_AUTHOR).orEmpty()
        panel.setSingleBook(singleBookName, singleBookAuthor)
        singleBookName?.let {
            binding.titleBar.title = getString(R.string.read_statistics_book_title, it)
        }
        adapter.addHeaderView { header }
        binding.recyclerView.adapter = adapter
        binding.recyclerView.applyNavigationBarPadding()
        savedInstanceState?.let { panel.restoreState(it) }
    }

    override fun onResume() {
        super.onResume()
        panel.reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        panel.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.read_statistics, menu)
        menu.findItem(R.id.menu_statistics_ranking)?.isVisible = !isSingleBook
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_statistics_ranking) {
            panel.showRankingSettings()
            return true
        }
        if (item.itemId == R.id.menu_statistics_help) {
            panel.showHelp()
            return true
        }
        return super.onCompatOptionsItemSelected(item)
    }

    private fun updateRankList() {
        val current = summary ?: return
        adapter.setItems(current.books)
    }

    private inner class StatisticsAdapter(context: Context) :
        RecyclerAdapter<ReadRecordShow, ItemReadStatisticsBinding>(context) {
        override fun getViewBinding(parent: ViewGroup) =
            ItemReadStatisticsBinding.inflate(inflater, parent, false)

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemReadStatisticsBinding,
            item: ReadRecordShow,
            payloads: MutableList<Any>,
        ) {
            panel.bindBook(
                binding, item, holder.layoutPosition - getHeaderCount(),
                getItems().firstOrNull()?.readTime ?: 1, panel.bookSpeed(item),
            )
            binding.ivCover.contentDescription = item.bookName
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemReadStatisticsBinding) {
            // 只在封面上响应：点击继续阅读，长按删除该书阅读记录
            binding.ivCover.setOnClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let { openRecordedBook(it) }
            }
            binding.ivCover.setOnLongClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let { panel.deleteRecordDialog(it) }
                true
            }
        }
    }

    companion object {
        private const val EXTRA_BOOK_NAME = "bookName"
        private const val EXTRA_BOOK_AUTHOR = "bookAuthor"

        fun intent(context: Context, book: Book) =
            Intent(context, ReadStatisticsActivity::class.java).apply {
                putExtra(EXTRA_BOOK_NAME, book.name)
                putExtra(EXTRA_BOOK_AUTHOR, book.author)
            }
    }
}
