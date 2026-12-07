package io.legado.app.ui.widget.dialog

import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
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
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOption
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.data.entities.mergeBookMemoCategories
import io.legado.app.databinding.DialogBookMemoCardsBinding
import io.legado.app.databinding.ItemBookMemoCardBinding
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.primaryColor
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.storage.BookMemoImageStore
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin

class BookMemoCardsDialog : BaseDialogFragment(R.layout.dialog_book_memo_cards) {
    private val binding by viewBinding(DialogBookMemoCardsBinding::bind)
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private val initialContent get() = requireArguments().getString(ARG_INITIAL_CONTENT).orEmpty()
    private val selectionOnly get() = requireArguments().getBoolean(ARG_SELECTION_ONLY)
    private val adapter by lazy { MemoAdapter() }
    private var globalCategories = emptyList<BookMemoCategory>()
    private var categoryOverrides = emptyList<BookMemoCategoryOverride>()
    private var cards = emptyList<BookMemoCard>()
    private var cardImages = emptyList<BookMemoCardImage>()
    private var selectedCategory: String? = null
    private var query = ""
    private var selectionMode = false
    private val selectedCardIds = linkedSetOf<String>()
    private val moveJobs = mutableMapOf<View, Job>()
    private var readerActivity: ReadBookActivity? = null
    private lateinit var markwon: Markwon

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

    override fun onDestroyView() {
        moveJobs.values.forEach(Job::cancel)
        moveJobs.clear()
        super.onDestroyView()
    }

    private fun updateLayout() {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 0.86f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        readerActivity = activity as? ReadBookActivity
        readerActivity?.let { it.bottomDialog++ }
        binding.memoCardsTitle.setTextColor(requireContext().getColor(R.color.primaryText))
        binding.memoCardsToolbar.setBackgroundColor(primaryColor)
        markwon = Markwon.builder(requireContext())
            .usePlugin(TablePlugin.create(requireContext()))
            .build()
        if (selectionOnly) {
            binding.memoCardsEmpty.setText(R.string.book_memo_append_empty)
            binding.memoCardsBookMemo.isVisible = false
            binding.memoCardsCategoryManage.isVisible = false
            binding.memoCardsAdd.isVisible = false
            binding.memoCardsBatch.isVisible = false
        }
        binding.memoCardsList.layoutManager = LinearLayoutManager(requireContext())
        binding.memoCardsList.adapter = adapter
        binding.memoCardsSearch.doAfterTextChanged {
            query = it?.toString().orEmpty()
            selectedCardIds.clear()
            renderCards()
        }
        binding.memoCardsAdd.setOnClickListener {
            if (selectionMode) confirmBatchDelete() else openEditor("")
        }
        binding.memoCardsBatch.setOnClickListener {
            if (selectionMode) exitSelectionMode() else enterSelectionMode()
        }
        binding.memoCardsCategoryManage.setOnClickListener {
            BookMemoCategoryManageDialog.create(bookUrl).show(childFragmentManager, "memo-categories")
        }
        binding.memoCardsBookMemo.setOnClickListener {
            showDialogFragment<BookMemoDialog> { putString("bookUrl", bookUrl) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(IO) { appDb.bookMemoCategoryDao.ensureDefaults() }
            launch {
                appDb.bookMemoCategoryDao.flowAll().collectLatest {
                    globalCategories = it
                    renderCategories()
                    renderCards()
                }
            }
            launch {
                appDb.bookMemoCategoryOverrideDao.flowForBook(bookUrl).collectLatest {
                    categoryOverrides = it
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
            launch {
                appDb.bookMemoCardImageDao.flowByBook(bookUrl).collectLatest {
                    cardImages = it
                    renderCards()
                }
            }
        }
    }

    private fun renderCategories() {
        val shown = categoryOptions.filterNot { it.hidden }
        binding.memoCardsCategories.removeAllViews()
        addCategoryChip(getString(R.string.all), null)
        shown.forEach { addCategoryChip(it.name, it.id) }
        if (!selectionOnly) {
            addCategoryChip("＋", CATEGORY_MANAGE) {
                BookMemoCategoryManageDialog.create(bookUrl).show(childFragmentManager, "memo-categories")
            }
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
                    selectedCardIds.clear()
                    renderCategories()
                    renderCards()
                }
            }
        })
    }

    private fun renderCards() {
        if (!isAdded || view == null) return
        selectedCardIds.retainAll(cards.mapTo(hashSetOf()) { it.id })
        val categoryIds = categoryOptions.mapTo(hashSetOf()) { it.id }
        val visible = cards.filter { card ->
            (selectedCategory == null || card.categoryId == selectedCategory) &&
                (query.isBlank() || listOf(card.title, card.content, card.tags)
                    .any { it.contains(query.trim(), true) })
        }
        adapter.setCategories(categoryOptions.associate { it.id to it.name })
        adapter.setImages(cardImages.groupBy { it.cardId })
        adapter.setItems(visible)
        binding.memoCardsList.isVisible = visible.isNotEmpty()
        binding.memoCardsEmpty.isVisible = visible.isEmpty()
        if (selectionMode && cards.isEmpty()) {
            selectionMode = false
            selectedCardIds.clear()
        }
        binding.memoCardsTitle.text = getString(
            when {
                selectionOnly -> R.string.book_memo_append_select_title
                selectionMode -> R.string.book_memo_batch_select_title
                else -> R.string.book_memo
            }
        )
        binding.memoCardsAdd.text = if (selectionMode) {
            getString(R.string.book_memo_batch_confirm, selectedCardIds.size)
        } else {
            getString(R.string.book_memo_add)
        }
        binding.memoCardsAdd.isVisible = !selectionOnly && (!selectionMode || visible.isNotEmpty())
        binding.memoCardsAdd.isEnabled = !selectionMode || selectedCardIds.isNotEmpty()
        binding.memoCardsBatch.text = getString(
            if (selectionMode) R.string.book_memo_batch_cancel else R.string.book_memo_batch_delete
        )
        binding.memoCardsBatch.isVisible = !selectionOnly
        binding.memoCardsBatch.isEnabled = selectionMode || visible.isNotEmpty()
        // A deleted category leaves an old ID only until its card is edited. Keep it visible
        // under All so that users can recover it instead of losing the card.
        if (selectedCategory != null && selectedCategory !in categoryIds) {
            selectedCategory = null
            renderCategories()
        }
    }

    private fun enterSelectionMode() {
        if (cards.isEmpty()) return
        selectionMode = true
        selectedCardIds.clear()
        renderCards()
    }

    private fun exitSelectionMode() {
        selectionMode = false
        selectedCardIds.clear()
        renderCards()
    }

    private fun toggleSelection(card: BookMemoCard, holder: ItemViewHolder) {
        if (!selectedCardIds.add(card.id)) selectedCardIds.remove(card.id)
        binding.memoCardsAdd.text = getString(
            R.string.book_memo_batch_confirm, selectedCardIds.size
        )
        binding.memoCardsAdd.isEnabled = selectedCardIds.isNotEmpty()
        val position = holder.bindingAdapterPosition
        if (position >= 0) adapter.notifyItemChanged(position)
    }

    private fun confirmBatchDelete() {
        val ids = selectedCardIds.toList()
        if (ids.isEmpty()) return
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setMessage(getString(R.string.book_memo_batch_delete_confirm, ids.size))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(IO) {
                    val images = ids.flatMap { appDb.bookMemoCardImageDao.forCard(it) }
                    appDb.runInTransaction {
                        appDb.bookMemoCardImageDao.deleteForCards(ids)
                        appDb.bookMemoCardDao.deleteByIds(bookUrl, ids)
                    }
                    images.forEach { BookMemoImageStore.delete(requireContext(), it) }
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        exitSelectionMode()
                    }
                }
            }.show()
    }

    private fun openEditor(title: String, card: BookMemoCard? = null) {
        showDialogFragment(
            BookMemoCardEditDialog.create(
                bookUrl,
                initialContent = title,
                card = card,
                initialCategoryId = selectedCategory,
            )
        )
    }

    private fun openAppendEditor(card: BookMemoCard) {
        val manager = parentFragmentManager
        dismiss()
        manager.executePendingTransactions()
        BookMemoCardEditDialog.createAppend(bookUrl, initialContent, card)
            .show(manager, "book-memo-card-append")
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
                            val images = appDb.bookMemoCardImageDao.forCard(card.id)
                            appDb.bookMemoCardImageDao.deleteForCard(card.id)
                            appDb.bookMemoCardDao.delete(card)
                            images.forEach { BookMemoImageStore.delete(requireContext(), it) }
                        }
                    }.show()
                true
            }
        }.show()
    }

    private fun moveCard(cardId: String, direction: Int) {
        viewLifecycleOwner.lifecycleScope.launch(IO) {
            moveCardNow(cardId, direction)
        }
    }

    private fun startRepeatingMove(button: View, cardId: String, direction: Int) {
        stopRepeatingMove(button)
        moveJobs[button] = viewLifecycleOwner.lifecycleScope.launch(IO) {
            if (!moveCardNow(cardId, direction)) return@launch
            delay(350)
            while (isActive) {
                if (!moveCardNow(cardId, direction)) break
                delay(140)
            }
        }
    }

    private fun stopRepeatingMove(button: View) {
        moveJobs.remove(button)?.cancel()
    }

    private fun moveCardNow(cardId: String, direction: Int): Boolean {
        val current = appDb.bookMemoCardDao.byBook(bookUrl)
        val currentIndex = current.indexOfFirst { it.id == cardId }
        val targetIndex = currentIndex + direction
        if (currentIndex < 0 || targetIndex !in current.indices) return false
        val ordered = current.map { it.id }.toMutableList()
        ordered[currentIndex] = ordered[targetIndex]
        ordered[targetIndex] = cardId
        appDb.bookMemoCardDao.reorder(bookUrl, ordered)
        return true
    }

    private inner class MemoAdapter : RecyclerAdapter<BookMemoCard, ItemBookMemoCardBinding>(requireContext()) {
        private var categoryNames: Map<String, String> = emptyMap()
        private var imagesByCard: Map<String, List<BookMemoCardImage>> = emptyMap()
        private val expanded = hashSetOf<String>()

        fun setCategories(categories: Map<String, String>) {
            categoryNames = categories
        }

        fun setImages(images: Map<String, List<BookMemoCardImage>>) {
            imagesByCard = images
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
            binding.memoCardCategory.text = categoryNames[item.categoryId]
                ?: getString(R.string.book_memo_category_empty)
            binding.memoCardTitle.text = item.title
            binding.memoCardSelect.isVisible = selectionMode
            binding.memoCardSelect.isChecked = item.id in selectedCardIds
            binding.memoCardMore.isVisible = !selectionMode && !selectionOnly
            binding.memoCardMoveUp.isVisible = !selectionMode && !selectionOnly
            binding.memoCardMoveDown.isVisible = !selectionMode && !selectionOnly
            val itemIndex = cards.indexOfFirst { it.id == item.id }
            binding.memoCardMoveUp.isEnabled = itemIndex > 0
            binding.memoCardMoveDown.isEnabled = itemIndex >= 0 && itemIndex < cards.lastIndex
            markwon.setMarkdown(binding.memoCardContent, item.content)
            binding.memoCardContent.maxLines = if (isExpanded) Int.MAX_VALUE else 3
            binding.memoCardContent.ellipsize = if (isExpanded) null else android.text.TextUtils.TruncateAt.END
            binding.memoCardContent.isVisible = item.content.isNotBlank()
            binding.memoCardTags.text = item.tags
            binding.memoCardTags.isVisible = item.tags.isNotBlank()
            binding.memoCardImages.removeAllViews()
            val images = imagesByCard[item.id].orEmpty()
            binding.memoCardImages.isVisible = images.isNotEmpty()
            images.forEach { image ->
                val imageView = ImageView(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(72.dpToPx(), 72.dpToPx()).apply {
                        marginEnd = 6.dpToPx()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setOnClickListener {
                        showDialogFragment(PhotoDialog(
                            BookMemoImageStore.file(requireContext(), image.fileName).absolutePath
                        ))
                    }
                }
                ImageLoader.load(
                    requireContext(),
                    BookMemoImageStore.file(requireContext(), image.thumbnailFileName),
                ).into(imageView)
                binding.memoCardImages.addView(imageView)
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemBookMemoCardBinding) {
            fun handleCardClick() {
                val card = getItemByLayoutPosition(holder.layoutPosition) ?: return
                if (selectionOnly) {
                    openAppendEditor(card)
                } else if (selectionMode) {
                    toggleSelection(card, holder)
                } else {
                    if (!expanded.add(card.id)) expanded.remove(card.id)
                    notifyItemChanged(holder.bindingAdapterPosition)
                }
            }
            binding.memoCardRoot.setOnClickListener { handleCardClick() }
            // Markwon may install a movement method for Markdown links. In that
            // case the content TextView consumes the touch before it reaches the
            // card root, so forward its click to the same card handler.
            binding.memoCardContent.setOnClickListener { handleCardClick() }
            binding.memoCardSelect.setOnClickListener {
                val card = getItemByLayoutPosition(holder.layoutPosition) ?: return@setOnClickListener
                if (selectionMode) toggleSelection(card, holder)
            }
            setupMoveButton(binding.memoCardMoveUp, holder, -1)
            setupMoveButton(binding.memoCardMoveDown, holder, 1)
            binding.memoCardMore.setOnClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let { showCardActions(it, binding.memoCardMore) }
            }
        }

        private fun setupMoveButton(button: View, holder: ItemViewHolder, direction: Int) {
            button.setOnClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let { moveCard(it.id, direction) }
            }
            button.setOnLongClickListener {
                getItemByLayoutPosition(holder.layoutPosition)?.let {
                    startRepeatingMove(button, it.id, direction)
                }
                true
            }
            button.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> stopRepeatingMove(button)
                }
                false
            }
        }
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        private const val ARG_INITIAL_CONTENT = "initialContent"
        private const val ARG_SELECTION_ONLY = "selectionOnly"
        private const val CATEGORY_MANAGE = "__manage__"

        fun create(
            bookUrl: String,
            initialContent: String = "",
            selectionOnly: Boolean = false,
        ) = BookMemoCardsDialog().apply {
            arguments = Bundle().apply {
                putString(ARG_BOOK_URL, bookUrl)
                putString(ARG_INITIAL_CONTENT, initialContent)
                putBoolean(ARG_SELECTION_ONLY, selectionOnly)
            }
        }
    }

    private val categoryOptions: List<BookMemoCategoryOption>
        get() = mergeBookMemoCategories(globalCategories, categoryOverrides)
}

