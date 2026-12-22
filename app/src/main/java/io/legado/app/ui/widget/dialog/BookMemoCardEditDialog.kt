package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnPreDraw
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookMemoCard
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.data.entities.BookMemoCategoryOption
import io.legado.app.data.entities.mergeBookMemoCategories
import io.legado.app.databinding.DialogBookMemoCardEditBinding
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.storage.BookMemoImageStore
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.utils.setLayout
import io.legado.app.utils.showSoftInput
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.dpToPx
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class BookMemoCardEditDialog : BaseDialogFragment(R.layout.dialog_book_memo_card_edit) {
    private val binding by viewBinding(DialogBookMemoCardEditBinding::bind)
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private val cardId get() = requireArguments().getString(ARG_CARD_ID).orEmpty()
    private val initialContent get() = requireArguments().getString(ARG_INITIAL_CONTENT).orEmpty()
    private val initialCategoryId get() = requireArguments().getString(ARG_INITIAL_CATEGORY_ID)
    private val appendContent get() = requireArguments().getString(ARG_APPEND_CONTENT)
    private var card: BookMemoCard? = null
    private var categories = emptyList<BookMemoCategoryOption>()
    private var saving = false
    private var readerActivity: ReadBookActivity? = null
    private var existingImages = emptyList<BookMemoCardImage>()
    private val pendingImages = mutableListOf<PendingImage>()
    private val removedImageIds = mutableSetOf<String>()
    private val selectImage = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { addImage(it) }
    }

    private data class PendingImage(
        val id: String,
        val stored: io.legado.app.help.storage.StoredBookMemoImage,
    )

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
        bindContentScrollBar()
        binding.memoCardContentInput.setText(savedInstanceState?.getString(ARG_CONTENT).orEmpty())
        binding.memoCardTagsInput.setText(savedInstanceState?.getString(ARG_TAGS).orEmpty())
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(IO) {
                appDb.bookMemoCategoryDao.ensureDefaults()
                val saved = appDb.bookMemoCardDao.get(cardId).also { card = it }
                existingImages = saved?.let { appDb.bookMemoCardImageDao.forCard(it.id) }.orEmpty()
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
            val selectedId = source?.categoryId
                ?: initialCategoryId?.takeIf { id -> categories.any { it.id == id } }
                ?: BookMemoCategory.UNCATEGORIZED_ID
            val selected = categories.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
            binding.memoCardCategorySpinner.setSelection(selected)
            renderImages()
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
        binding.memoCardAddImage.setOnClickListener {
            selectImage.launch { mode = HandleFileContract.IMAGE }
        }
        binding.memoCardSave.setOnClickListener { save() }
    }

    private fun bindContentScrollBar() {
        val input = binding.memoCardContentInput
        val container = binding.memoCardContentScroll
        val bar = binding.memoCardContentScrollBar

        // Keep the outer ScrollView from intercepting the first vertical move.
        val keepGesture = View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.parent.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.parent.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        input.setOnTouchListener(keepGesture)
        bar.setOnTouchListener(keepGesture)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) input.scrollTo(0, progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })

        fun syncRange() {
            val layout = input.layout ?: return
            val viewport = input.height - input.totalPaddingTop - input.totalPaddingBottom
            bar.max = (layout.height - viewport).coerceAtLeast(0)
            bar.progress = input.scrollY
            // Keep the text width stable when a change in wrapping toggles the bar.
            container.isInvisible = bar.max == 0
        }
        input.setOnScrollChangeListener { _, _, y, _, _ -> bar.progress = y }
        input.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncRange() }
        input.doAfterTextChanged { input.doOnPreDraw { syncRange() } }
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
                withContext(IO) {
                    appDb.runInTransaction {
                        appDb.bookMemoCardDao.save(draft)
                        removedImageIds.forEach { imageId ->
                            appDb.bookMemoCardImageDao.forCard(draft.id)
                                .firstOrNull { it.id == imageId }
                                ?.let { appDb.bookMemoCardImageDao.delete(it) }
                        }
                        val nextOrder = appDb.bookMemoCardImageDao.maxSortOrder(draft.id) + 1
                        pendingImages.forEachIndexed { index, pending ->
                            appDb.bookMemoCardImageDao.insert(
                                BookMemoCardImage(
                                    id = pending.id,
                                    bookUrl = bookUrl,
                                    cardId = draft.id,
                                    fileName = pending.stored.fileName,
                                    thumbnailFileName = pending.stored.thumbnailFileName,
                                    width = pending.stored.width,
                                    height = pending.stored.height,
                                    sortOrder = nextOrder + index,
                                )
                            )
                        }
                    }
                    existingImages.filter { it.id in removedImageIds }
                        .forEach { BookMemoImageStore.delete(requireContext(), it) }
                }
                dismiss()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                toastOnUi(getString(R.string.book_memo_save_failed, error.localizedMessage.orEmpty()))
                saving = false
            }
        }
    }

    private fun addImage(uri: android.net.Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            val pending = withContext(IO) {
                val id = UUID.randomUUID().toString()
                BookMemoImageStore.copyFromUri(requireContext(), uri, id)?.let {
                    PendingImage(id, it)
                }
            }
            if (pending != null) {
                pendingImages += pending
                renderImages()
            } else {
                toastOnUi(getString(R.string.book_memo_image_failed))
            }
        }
    }

    private fun renderImages() {
        if (!isAdded || view == null) return
        binding.memoCardImages.removeAllViews()
        val visibleImages = existingImages.filterNot { it.id in removedImageIds }
        visibleImages.forEach { image ->
            addImageView(
                BookMemoImageStore.file(requireContext(), image.thumbnailFileName),
                onRemove = {
                    removedImageIds += image.id
                    renderImages()
                },
            ) {
                showDialogFragment(PhotoDialog(
                    BookMemoImageStore.file(requireContext(), image.fileName).absolutePath
                ))
            }
        }
        pendingImages.forEach { image ->
            addImageView(
                BookMemoImageStore.file(requireContext(), image.stored.thumbnailFileName),
                onRemove = {
                    pendingImages.remove(image)
                    BookMemoImageStore.delete(
                        requireContext(),
                        BookMemoCardImage(
                            id = image.id,
                            fileName = image.stored.fileName,
                            thumbnailFileName = image.stored.thumbnailFileName,
                        )
                    )
                    renderImages()
                },
            ) {
                showDialogFragment(PhotoDialog(
                    BookMemoImageStore.file(requireContext(), image.stored.fileName).absolutePath
                ))
            }
        }
        binding.memoCardImages.isVisible = visibleImages.isNotEmpty() || pendingImages.isNotEmpty()
    }

    private fun addImageView(
        file: java.io.File,
        onRemove: () -> Unit,
        onClick: () -> Unit,
    ) {
        val imageView = ImageView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(88.dpToPx(), 88.dpToPx()).apply {
                marginEnd = 8.dpToPx()
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            setOnClickListener { onClick() }
            setOnLongClickListener {
                onRemove()
                true
            }
        }
        ImageLoader.load(requireContext(), file).into(imageView)
        binding.memoCardImages.addView(imageView)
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
        private const val ARG_INITIAL_CATEGORY_ID = "initialCategoryId"
        private const val ARG_APPEND_CONTENT = "appendContent"
        private const val ARG_TITLE_VALUE = "titleValue"
        private const val ARG_CONTENT = "content"
        private const val ARG_TAGS = "tags"

        fun create(
            bookUrl: String,
            initialContent: String = "",
            card: BookMemoCard? = null,
            initialCategoryId: String? = null,
        ) =
            BookMemoCardEditDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_BOOK_URL, bookUrl)
                    putString(ARG_CARD_ID, card?.id.orEmpty())
                    putString(ARG_INITIAL_CONTENT, initialContent)
                    putString(ARG_INITIAL_CATEGORY_ID, initialCategoryId)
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

