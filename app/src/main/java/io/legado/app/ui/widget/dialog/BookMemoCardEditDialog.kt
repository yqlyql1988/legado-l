package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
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
import io.legado.app.data.entities.BookMemoCategoryOption
import io.legado.app.data.entities.mergeBookMemoCategories
import io.legado.app.databinding.DialogBookMemoCardEditBinding
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.storage.BookMemoDraft
import io.legado.app.help.storage.BookMemoDraftStore
import io.legado.app.help.storage.BookMemoImageStore
import io.legado.app.help.storage.commitMemoImages
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.utils.dpToPx
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.showSoftInput
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private val store by lazy { BookMemoDraftStore(requireContext(), bookUrl, cardId) }
    private val pendingImages = mutableListOf<BookMemoCardImage>()
    private var baseline: BookMemoDraft? = null
    private var selection = ""
    private var writeJob: Job? = null
    private var ready = false
    private val removedImageIds = mutableSetOf<String>()
    private val selectImage = registerForActivityResult(HandleFileContract()) { result ->
        result.uri?.let { addImage(it) }
    }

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
        setBusy(true)
        val url = bookUrl
        val id = cardId
        val drafts = store
        viewLifecycleOwner.lifecycleScope.launch {
            val restored = try {
                withContext(draftIO) {
                    appDb.bookMemoCategoryDao.ensureDefaults()
                    val saved = appDb.bookMemoCardDao.get(id)
                    check(id.isBlank() || saved?.bookUrl == url) { getString(R.string.memo_changed) }
                    card = saved
                    existingImages = saved?.let { appDb.bookMemoCardImageDao.forCard(it.id) }.orEmpty()
                    categories = mergeBookMemoCategories(
                        appDb.bookMemoCategoryDao.all(), appDb.bookMemoCategoryOverrideDao.forBook(url)
                    ).filter {
                        !it.hidden || it.id == saved?.categoryId || it.id == BookMemoCategory.UNCATEGORIZED_ID
                    }
                    drafts.load()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastOnUi(getString(R.string.book_memo_save_failed, e.localizedMessage.orEmpty()))
                dismissAllowingStateLoss()
                return@launch
            }
            val original = BookMemoDraft(
                card?.title.orEmpty(), card?.content.orEmpty(), card?.tags.orEmpty(),
                card?.categoryId ?: initialCategoryId ?: BookMemoCategory.UNCATEGORIZED_ID,
                card?.updatedAt ?: 0L
            )
            baseline = original
            if (restored != null && restored.baseUpdatedAt != original.baseUpdatedAt) {
                AlertDialog.Builder(requireContext())
                    .setMessage(R.string.memo_draft_conflict)
                    .setPositiveButton(R.string.memo_continue_draft) { _, _ -> bindDraft(restored) }
                    .setNegativeButton(R.string.memo_use_saved) { _, _ ->
                        clearDraft()
                        bindDraft(original)
                    }
                    .setOnCancelListener { dismiss() }
                    .show()
            } else {
                bindDraft(restored ?: original)
                if (restored != null && savedInstanceState == null) toastOnUi(R.string.memo_draft_restored)
            }
        }
        binding.memoCardDialogTitle.setText(
            when {
                appendContent != null -> R.string.book_memo_append_title
                cardId.isBlank() -> R.string.book_memo_new_title
                else -> R.string.book_memo_edit_title
            }
        )
        binding.memoCardCancel.setOnClickListener {
            if (currentDraft() == baseline) {
                dismiss()
            } else {
                AlertDialog.Builder(requireContext())
                    .setMessage(R.string.book_memo_discard)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.memo_discard_draft) { _, _ ->
                        ready = false
                        clearDraft()
                        dismiss()
                    }.show()
            }
        }
        binding.memoCardAddImage.setOnClickListener {
            selectImage.launch { mode = HandleFileContract.IMAGE }
        }
        binding.memoCardSave.setOnClickListener { save() }
    }

    private fun setBusy(busy: Boolean) = binding.run {
        isCancelable = !busy
        memoCardTitleInput.isEnabled = !busy
        memoCardContentInput.isEnabled = !busy
        memoCardTagsInput.isEnabled = !busy
        memoCardCategorySpinner.isEnabled = !busy
        memoCardSave.isEnabled = !busy
        memoCardAddImage.isEnabled = !busy
        memoCardCancel.isEnabled = !busy
    }

    private fun bindDraft(value: BookMemoDraft) = binding.run {
        val draft = value.withSelection(appendContent ?: initialContent)
        selection = draft.selection
        pendingImages.clear()
        pendingImages.addAll(draft.images)
        removedImageIds.clear()
        removedImageIds.addAll(draft.removed)
        memoCardTitleInput.setText(draft.title)
        memoCardContentInput.setText(draft.content)
        memoCardTagsInput.setText(draft.tags)
        memoCardCategorySpinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, categories.map { it.name }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        val selected = categories.indexOfFirst { it.id == draft.categoryId }
        memoCardCategorySpinner.setSelection(if (selected >= 0) selected else
            categories.indexOfFirst { it.id == BookMemoCategory.UNCATEGORIZED_ID }.coerceAtLeast(0))
        memoCardCategorySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                scheduleDraft()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        memoCardTitleInput.doAfterTextChanged { scheduleDraft() }
        memoCardContentInput.doAfterTextChanged { scheduleDraft() }
        memoCardTagsInput.doAfterTextChanged { scheduleDraft() }
        renderImages()
        ready = true
        saving = false
        setBusy(false)
        if (initialContent.isNotBlank() || appendContent?.isNotBlank() == true) {
            memoCardContentInput.requestFocus()
            memoCardContentInput.post { memoCardContentInput.showSoftInput() }
        } else memoCardTitleInput.requestFocus()
        if (draft != value) persistDraft()
    }

    private fun currentDraft(): BookMemoDraft? = binding.run {
        baseline?.copy(
            title = memoCardTitleInput.text.toString(),
            content = memoCardContentInput.text.toString(),
            tags = memoCardTagsInput.text.toString(),
            categoryId = categories.getOrNull(memoCardCategorySpinner.selectedItemPosition)?.id
                ?: BookMemoCategory.UNCATEGORIZED_ID,
            images = pendingImages.toList(), removed = removedImageIds.toSet(), selection = selection
        )
    }

    private fun scheduleDraft() {
        if (!ready || saving) return
        writeJob?.cancel()
        writeJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(500)
            persistDraft()
        }
    }

    private fun persistDraft() {
        if (!ready || saving) return
        val value = currentDraft() ?: return
        val drafts = store
        val changed = value.copy(selection = "") != baseline
        val context = requireContext().applicationContext
        // The last write must survive dismissal. Queue it before the next editor reads this draft.
        CoroutineScope(draftIO).launch {
            try {
                if (changed) drafts.write(value) else drafts.clear()
            } catch (e: Exception) {
                context.toastOnUi(context.getString(R.string.book_memo_save_failed, e.localizedMessage.orEmpty()))
            }
        }
    }

    private fun clearDraft() {
        writeJob?.cancel()
        val drafts = store
        CoroutineScope(draftIO).launch { drafts.clear() }
    }

    override fun onPause() {
        writeJob?.cancel()
        persistDraft()
        super.onPause()
    }

    override fun onCancel(dialog: android.content.DialogInterface) {
        if (ready && currentDraft() != baseline) toastOnUi(R.string.memo_draft_kept)
        super.onCancel(dialog)
    }

    override fun onDestroyView() {
        ready = false
        super.onDestroyView()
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
        if (saving || !ready) return
        val value = currentDraft() ?: return
        val previous = card
        val draft = BookMemoCard(
            id = previous?.id ?: UUID.randomUUID().toString(),
            bookUrl = bookUrl, categoryId = value.categoryId,
            title = value.title.trim(), content = value.content, tags = value.tags.trim(),
        )
        val context = requireContext().applicationContext
        val drafts = store
        val removed = existingImages.filter { it.id in value.removed }
        writeJob?.cancel()
        saving = true
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(draftIO) {
                    drafts.write(value)
                    commitMemoImages(drafts.directory, BookMemoImageStore.root(context), value.images) {
                        appDb.runInTransaction {
                            val current = appDb.bookMemoCardDao.get(draft.id)
                            check(current == previous) { context.getString(R.string.memo_changed) }
                            appDb.bookMemoCardDao.save(draft)
                            val images = appDb.bookMemoCardImageDao
                            removed.forEach { images.delete(it) }
                            val nextOrder = images.maxSortOrder(draft.id) + 1
                            value.images.forEachIndexed { index, pending ->
                                images.insert(pending.copy(
                                    bookUrl = draft.bookUrl, cardId = draft.id, sortOrder = nextOrder + index
                                ))
                            }
                        }
                    }
                    drafts.clear()
                    removed.forEach { BookMemoImageStore.delete(context, it) }
                }
                ready = false
                dismissAllowingStateLoss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toastOnUi(getString(R.string.book_memo_save_failed, e.localizedMessage.orEmpty()))
                saving = false
                setBusy(false)
            }
        }
    }

    private fun addImage(uri: android.net.Uri) {
        val context = requireContext().applicationContext
        val directory = store.directory
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val id = UUID.randomUUID().toString()
            val stored = try {
                withContext(draftIO) { BookMemoImageStore.copyFromUri(context, uri, id, directory) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            setBusy(false)
            if (stored != null) {
                pendingImages += BookMemoCardImage(
                    id = id, fileName = stored.fileName, thumbnailFileName = stored.thumbnailFileName,
                    width = stored.width, height = stored.height,
                )
                persistDraft()
                renderImages()
            } else toastOnUi(getString(R.string.book_memo_image_failed))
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
                    persistDraft()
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
                File(store.directory, image.thumbnailFileName),
                onRemove = {
                    pendingImages.remove(image)
                    persistDraft()
                    val directory = store.directory
                    CoroutineScope(draftIO).launch {
                        File(directory, image.fileName).delete()
                        File(directory, image.thumbnailFileName).delete()
                    }
                    renderImages()
                },
            ) {
                showDialogFragment(PhotoDialog(File(store.directory, image.fileName).absolutePath))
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
                if (binding.memoCardSave.isEnabled) onRemove()
                true
            }
        }
        ImageLoader.load(requireContext(), file).into(imageView)
        binding.memoCardImages.addView(imageView)
    }

    companion object {
        private val draftIO = IO.limitedParallelism(1)
        private const val ARG_BOOK_URL = "bookUrl"
        private const val ARG_CARD_ID = "cardId"
        private const val ARG_INITIAL_CONTENT = "initialContent"
        private const val ARG_INITIAL_CATEGORY_ID = "initialCategoryId"
        private const val ARG_APPEND_CONTENT = "appendContent"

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
                }
            }

        fun createAppend(bookUrl: String, appendContent: String, card: BookMemoCard) =
            BookMemoCardEditDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_BOOK_URL, bookUrl)
                    putString(ARG_CARD_ID, card.id)
                    putString(ARG_APPEND_CONTENT, appendContent)
                }
            }
    }
}
