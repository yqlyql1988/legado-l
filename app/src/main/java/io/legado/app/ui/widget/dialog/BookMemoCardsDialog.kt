package io.legado.app.ui.widget.dialog

import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.databinding.DialogBookMemoCardsBinding
import io.legado.app.databinding.ItemBookMemoCardBinding
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookMemoCardsDialog : BaseDialogFragment(R.layout.dialog_book_memo_cards) {
    private val binding by viewBinding(DialogBookMemoCardsBinding::bind)
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private val adapter by lazy { MemoAdapter() }
    private var categories = emptyList<BookMemoCategory>()
    private var cards = emptyList<BookMemoCard>()
    private var selectedCategory: String? = null
    private var query = ""
    private var readerActivity: ReadBookActivity? = null

    override fun onStart() {
        super.onStart()
        dialog?.window?.setGravity(Gravity.BOTTOM)
        updateLayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.post { if (view != null) updateLayout() }
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        readerActivity?.let { it.bottomDialog-- }
        readerActivity = null
        super.onDismiss(dialog)
    }

    private fun updateLayout() {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.86f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        readerActivity = activity as? ReadBookActivity
        readerActivity?.let { it.bottomDialog++ }
        binding.memoCardsTitle.setTextColor(requireContext().getColor(R.color.primaryText))
        binding.memoCardsToolbar.setBackgroundColor(primaryColor)
        binding.memoCardsList.layoutManager = LinearLayoutManager(requireContext())
        binding.memoCardsList.adapter = adapter
        binding.memoCardsSearch.doAfterTextChanged {
            query = it?.toString().orEmpty()
            renderCards()
        }
        binding.memoCardsClose.setOnClickListener { dismiss() }
        binding.memoCardsAdd.setOnClickListener { openEditor("") }
        binding.memoCardsCategoryManage.setOnClickListener {
            BookMemoCategoryManageDialog().show(childFragmentManager, "memo-categories")
        }
        binding.memoCardsBookMemo.setOnClickListener {
            showDialogFragment<BookMemoDialog> { putString("bookUrl", bookUrl) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(IO) { appDb.bookMemoCategoryDao.ensureDefaults() }
            launch {
                appDb.bookMemoCategoryDao.flowAll().collectLatest {
                    categories = it
                    renderCategories()
                    renderCards()
                }
            }
            launch {
                appDb.bookMemoCardDao.flowByBook(bookUrl).collectLatest {
                    cards = it
                    renderCards()
                }
            }
        }
    }

    private fun renderCategories() {
        val shown = categories.filterNot { it.hidden }
        binding.memoCardsCategories.removeAllViews()
        addCategoryChip(getString(R.string.all), null)
        shown.forEach { addCategoryChip(it.name, it.id) }
        addCategoryChip("＋", CATEGORY_MANAGE) {
            BookMemoCategoryManageDialog().show(childFragmentManager, "memo-categories")
        }
    }

    private fun addCategoryChip(
        label: String,
        id: String?,
        click: (() -> Unit)? = null,
    ) {
        binding.memoCardsCategories.addView(TextView(requireContext()).apply {
            text = label
            textSize = 13f
            minHeight = 40.dpToPx()
            gravity = Gravity.CENTER
            setPadding(12.dpToPx(), 0, 12.dpToPx(), 0)
            val active = id == selectedCategory || id == null && selectedCategory == null
            setTextColor(if (active) accentColor else requireContext().getColor(R.color.secondaryText))
            setOnClickListener {
                if (click != null) click() else {
                    selectedCategory = id
                    renderCategories()
                    renderCards()
                }
            }
        })
    }

    private fun renderCards() {
        if (!isAdded || view == null) return
        val categoryIds = categories.mapTo(hashSetOf()) { it.id }
        val visible = cards.filter { card ->
            (selectedCategory == null || card.categoryId == selectedCategory) &&
                (query.isBlank() || listOf(card.title, card.content, card.tags)
                    .any { it.contains(query.trim(), true) })
        }
        adapter.setCategories(categories.associateBy { it.id })
        adapter.setItems(visible)
        binding.memoCardsList.isVisible = visible.isNotEmpty()
        binding.memoCardsEmpty.isVisible = visible.isEmpty()
        // A deleted category leaves an old ID only until its card is edited. Keep it visible
        // under All so that users can recover it instead of losing the card.
        if (selectedCategory != null && selectedCategory !in categoryIds) {
            selectedCategory = null
            renderCategories()
        }
    }

    private fun openEditor(title: String, card: BookMemoCard? = null) {
        showDialogFragment(BookMemoCardEditDialog.create(bookUrl, title, card))
    }

    private fun showCardActions(card: BookMemoCard, anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(R.string.edit).setOnMenuItemClickListener {
                openEditor("", card)
                true
            }
            menu.add(R.string.delete).setOnMenuItemClickListener {
                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setMessage(R.string.book_memo_delete_confirm)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        viewLifecycleOwner.lifecycleScope.launch(IO) {
                            appDb.bookMemoCardDao.delete(card)
                        }
                    }.show()
                true
            }
        }.show()
    }

    private inner class MemoAdapter : RecyclerAdapter<BookMemoCard, ItemBookMemoCardBinding>(requireContext()) {
        private var categoryNames: Map<String, BookMemoCategory> = emptyMap()
        private val expanded = hashSetOf<String>()

        fun setCategories(categories: Map<String, BookMemoCategory>) {
            categoryNames = categories
        }

        override fun getViewBinding(parent: ViewGroup) =
            ItemBookMemoCardBinding.inflate(inflater, parent, false)

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemBookMemoCardBinding,
            item: BookMemoCard,
            payloads: MutableList<Any>
        ) {
            val isExpanded = item.id in expanded
            binding.memoCardCategory.text = categoryNames[item.categoryId]?.name
                ?: getString(R.string.book_memo_category_empty)
            binding.memoCardTitle.text = item.title
            binding.memoCardContent.text = item.content
            binding.memoCardContent.maxLines = if (isExpanded) Int.MAX_VALUE else 3
            binding.memoCardContent.ellipsize = if (isExpanded) null else android.text.TextUtils.TruncateAt.END
            binding.memoCardContent.isVisible = item.content.isNotBlank()
            binding.memoCardTags.text = item.tags
            binding.memoCardTags.isVisible = item.tags.isNotBlank()
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemBookMemoCardBinding) {
            binding.memoCardRoot.setOnClickListener {
                val card = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (!expanded.add(card.id)) expanded.remove(card.id)
                notifyItemChanged(holder.bindingAdapterPosition)
            }
            binding.memoCardMore.setOnClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let { showCardActions(it, binding.memoCardMore) }
            }
        }
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        private const val CATEGORY_MANAGE = "__manage__"

        fun create(bookUrl: String) = BookMemoCardsDialog().apply {
            arguments = Bundle().apply {
                putString(ARG_BOOK_URL, bookUrl)
            }
        }
    }
}

