package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.data.entities.BookMemoCategoryOption
import io.legado.app.data.entities.mergeBookMemoCategories
import io.legado.app.databinding.DialogBookMemoCardEditBinding
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.setLayout
import io.legado.app.utils.showSoftInput
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookMemoCardEditDialog : BaseDialogFragment(R.layout.dialog_book_memo_card_edit) {
    private val binding by viewBinding(DialogBookMemoCardEditBinding::bind)
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private val cardId get() = requireArguments().getString(ARG_CARD_ID).orEmpty()
    private val initialContent get() = requireArguments().getString(ARG_INITIAL_CONTENT).orEmpty()
    private val appendContent get() = requireArguments().getString(ARG_APPEND_CONTENT)
    private var card: BookMemoCard? = null
    private var categories = emptyList<BookMemoCategoryOption>()
    private var saving = false
    private var readerActivity: ReadBookActivity? = null

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        readerActivity?.let { it.bottomDialog-- }
        readerActivity = null
        super.onDismiss(dialog)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        readerActivity = activity as? ReadBookActivity
        readerActivity?.let { it.bottomDialog++ }
        binding.root.setBackgroundColor(requireContext().getColor(R.color.background))
        binding.memoCardTitleInput.doAfterTextChanged { binding.memoCardTitleInput.error = null }
        binding.memoCardContentInput.setText(savedInstanceState?.getString(ARG_CONTENT).orEmpty())
        binding.memoCardTagsInput.setText(savedInstanceState?.getString(ARG_TAGS).orEmpty())
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(IO) {
                appDb.bookMemoCategoryDao.ensureDefaults()
                val saved = appDb.bookMemoCardDao.get(cardId).also { card = it }
                val global = appDb.bookMemoCategoryDao.all()
                val overrides = appDb.bookMemoCategoryOverrideDao.forBook(bookUrl)
                categories = mergeBookMemoCategories(global, overrides).filter {
                    !it.hidden || it.id == saved?.categoryId ||
                        it.id == BookMemoCategory.UNCATEGORIZED_ID
                }
                saved
            }
            if (!isAdded) return@launch
            binding.root.setBackgroundColor(requireContext().getColor(R.color.background))
            val source = loaded ?: card
            binding.memoCardTitleInput.setText(savedInstanceState?.getString(ARG_TITLE_VALUE)
                ?: source?.title.orEmpty())
            val content = savedInstanceState?.getString(ARG_CONTENT) ?: if (appendContent != null) {
                appendMemoContent(source?.content.orEmpty(), appendContent.orEmpty())
            } else {
                source?.content ?: initialContent
            }
            binding.memoCardContentInput.setText(content)
            binding.memoCardTagsInput.setText(savedInstanceState?.getString(ARG_TAGS)
                ?: source?.tags.orEmpty())
            val names = categories.map { it.name }
            binding.memoCardCategorySpinner.adapter = ArrayAdapter(
                requireContext(), android.R.layout.simple_spinner_item, names
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            val selectedId = source?.categoryId ?: BookMemoCategory.UNCATEGORIZED_ID
            val selected = categories.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
            binding.memoCardCategorySpinner.setSelection(selected)
            if (initialContent.isNotBlank() || appendContent?.isNotBlank() == true) {
                binding.memoCardContentInput.requestFocus()
                binding.memoCardContentInput.post { binding.memoCardContentInput.showSoftInput() }
            } else {
                binding.memoCardTitleInput.requestFocus()
            }
        }
        binding.memoCardTitleInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) binding.memoCardTitleInput.error = null
        }
        binding.memoCardDialogTitle.setText(
            when {
                appendContent != null -> R.string.book_memo_append_title
                cardId.isBlank() -> R.string.book_memo_new_title
                else -> R.string.book_memo_edit_title
            }
        )
        binding.memoCardCancel.setOnClickListener { dismiss() }
        binding.memoCardSave.setOnClickListener { save() }
    }

    private fun save() {
        if (saving) return
        val title = binding.memoCardTitleInput.text?.toString()?.trim().orEmpty()
        val category = categories.getOrNull(binding.memoCardCategorySpinner.selectedItemPosition)
            ?: categories.firstOrNull()
            ?: return
        val previous = card
        val now = System.currentTimeMillis()
        val draft = BookMemoCard(
            id = previous?.id ?: cardId.takeIf(String::isNotBlank)
                ?: java.util.UUID.randomUUID().toString(),
            bookUrl = bookUrl,
            categoryId = category.id,
            title = title,
            content = binding.memoCardContentInput.text?.toString().orEmpty(),
            tags = binding.memoCardTagsInput.text?.toString()?.trim().orEmpty(),
            createdAt = previous?.createdAt ?: now,
            updatedAt = now,
        )
        saving = true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(IO) { appDb.bookMemoCardDao.save(draft) }
                dismiss()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                toastOnUi(getString(R.string.book_memo_save_failed, error.localizedMessage.orEmpty()))
                saving = false
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(ARG_TITLE_VALUE, binding.memoCardTitleInput.text?.toString().orEmpty())
        outState.putString(ARG_CONTENT, binding.memoCardContentInput.text?.toString().orEmpty())
        outState.putString(ARG_TAGS, binding.memoCardTagsInput.text?.toString().orEmpty())
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"
        private const val ARG_CARD_ID = "cardId"
        private const val ARG_INITIAL_CONTENT = "initialContent"
        private const val ARG_APPEND_CONTENT = "appendContent"
        private const val ARG_TITLE_VALUE = "titleValue"
        private const val ARG_CONTENT = "content"
        private const val ARG_TAGS = "tags"

        fun create(bookUrl: String, initialContent: String = "", card: BookMemoCard? = null) =
            BookMemoCardEditDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_BOOK_URL, bookUrl)
                    putString(ARG_CARD_ID, card?.id.orEmpty())
                    putString(ARG_INITIAL_CONTENT, initialContent)
                    putString(ARG_TITLE_VALUE, card?.title)
                    putString(ARG_CONTENT, card?.content)
                    putString(ARG_TAGS, card?.tags)
                }
            }

        fun createAppend(bookUrl: String, appendContent: String, card: BookMemoCard) =
            BookMemoCardEditDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_BOOK_URL, bookUrl)
                    putString(ARG_CARD_ID, card.id)
                    putString(ARG_APPEND_CONTENT, appendContent)
                    putString(ARG_TITLE_VALUE, card.title)
                    putString(ARG_CONTENT, card.content)
                    putString(ARG_TAGS, card.tags)
                }
            }

        private fun appendMemoContent(existing: String, addition: String): String {
            val text = addition.trim()
            if (text.isBlank()) return existing
            if (existing.isBlank()) return text
            return existing.trimEnd() + "\n\n" + text
        }
    }
}

