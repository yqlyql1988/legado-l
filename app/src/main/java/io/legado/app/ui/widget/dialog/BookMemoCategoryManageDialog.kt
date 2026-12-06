package io.legado.app.ui.widget.dialog

import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookMemoCategory
import io.legado.app.data.entities.BookMemoCategoryOption
import io.legado.app.data.entities.BookMemoCategoryOverride
import io.legado.app.data.entities.mergeBookMemoCategories
import io.legado.app.lib.theme.view.ThemeEditText
import io.legado.app.utils.dpToPx
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Edits global defaults or the sparse differences for the book that opened the dialog. */
class BookMemoCategoryManageDialog : DialogFragment() {
    private val bookUrl get() = requireArguments().getString(ARG_BOOK_URL).orEmpty()
    private var bookScope = false
    private lateinit var rows: LinearLayout
    private lateinit var globalButton: Button
    private lateinit var bookButton: Button
    private lateinit var addButton: Button
    private var globalCategories = emptyList<BookMemoCategory>()
    private var overrides = emptyList<BookMemoCategoryOverride>()
    private var categories = emptyList<BookMemoCategoryOption>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val scopeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        globalButton = Button(context).apply {
            setText(R.string.book_memo_category_global)
            setOnClickListener { if (bookScope) { bookScope = false; render() } }
        }
        bookButton = Button(context).apply {
            setText(R.string.book_memo_category_book)
            setOnClickListener { if (bookUrl.isNotBlank() && !bookScope) { bookScope = true; render() } }
        }
        scopeRow.addView(globalButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scopeRow.addView(bookButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dpToPx(), 4.dpToPx(), 20.dpToPx(), 4.dpToPx())
        }
        addButton = Button(context).apply {
            setText(R.string.book_memo_category_add)
            setOnClickListener { showNameDialog(null) }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(scopeRow)
            addView(ScrollView(context).apply {
                addView(rows)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                minOf(360.dpToPx(), resources.displayMetrics.heightPixels * 2 / 5)
            ))
            addView(addButton)
        }
        render()
        return AlertDialog.Builder(context)
            .setTitle(R.string.book_memo_category_manage)
            .setView(panel)
            .setNegativeButton(R.string.close, null)
            .create()
    }

    private fun render() {
        if (!::rows.isInitialized) return
        lifecycleScope.launch {
            val data = withContext(IO) {
                appDb.bookMemoCategoryDao.ensureDefaults()
                val global = appDb.bookMemoCategoryDao.all()
                val local = if (bookUrl.isBlank()) emptyList()
                else appDb.bookMemoCategoryOverrideDao.forBook(bookUrl)
                global to local
            }
            globalCategories = data.first
            overrides = data.second
            categories = if (bookScope) {
                mergeBookMemoCategories(globalCategories, overrides)
            } else {
                globalCategories.map {
                    BookMemoCategoryOption(it.id, it.name, it.sortOrder, it.hidden,
                        localOnly = false, global = it, override = null)
                }.sortedWith(compareBy<BookMemoCategoryOption> { it.sortOrder }.thenBy { it.name })
            }
            globalButton.isEnabled = true
            bookButton.isEnabled = bookUrl.isNotBlank()
            globalButton.setTextColor(
                requireContext().getColor(
                    if (!bookScope) R.color.primaryText else R.color.secondaryText
                )
            )
            bookButton.setTextColor(
                requireContext().getColor(
                    if (bookScope) R.color.primaryText else R.color.secondaryText
                )
            )
            addButton.isEnabled = true
            rows.removeAllViews()
            if (categories.isEmpty()) {
                rows.addView(TextView(requireContext()).apply {
                    setText(R.string.book_memo_category_empty)
                    setPadding(0, 12.dpToPx(), 0, 12.dpToPx())
                })
                return@launch
            }
            categories.forEachIndexed { index, category -> addRow(index, category) }
        }
    }

    private fun addRow(index: Int, category: BookMemoCategoryOption) {
        val row = LinearLayout(requireContext()).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 2.dpToPx(), 0, 2.dpToPx())
        }
        row.addView(TextView(requireContext()).apply {
            text = category.name
            textSize = 16f
            setTextColor(requireContext().getColor(R.color.primaryText))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(requireContext()).apply {
            text = "↑"
            isEnabled = index > 0
            setOnClickListener { move(index, -1) }
        })
        row.addView(Button(requireContext()).apply {
            text = "↓"
            isEnabled = index < categories.lastIndex
            setOnClickListener { move(index, 1) }
        })
        row.addView(ImageButton(requireContext()).apply {
            setImageResource(R.drawable.ic_more_vert)
            contentDescription = getString(R.string.book_memo_actions)
            setPadding(12.dpToPx(), 12.dpToPx(), 12.dpToPx(), 12.dpToPx())
            background = null
            setOnClickListener { showActions(this, category) }
        }, LinearLayout.LayoutParams(48.dpToPx(), 48.dpToPx()))
        rows.addView(row)
    }

    private fun showActions(anchor: ImageButton, category: BookMemoCategoryOption) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(if (category.hidden) R.string.book_memo_category_show
            else R.string.book_memo_category_hide).setOnMenuItemClickListener {
                if (bookScope) setBookValue(category, hidden = !category.hidden)
                else category.global?.let { global ->
                    appDb.bookMemoCategoryDao.insert(global.copy(
                        hidden = !global.hidden, updatedAt = System.currentTimeMillis()
                    ))
                }
                render()
                true
            }
            menu.add(R.string.edit).setOnMenuItemClickListener {
                showNameDialog(category)
                true
            }
            if (bookScope && !category.localOnly && category.override != null) {
                menu.add(R.string.book_memo_category_reset).setOnMenuItemClickListener {
                    appDb.bookMemoCategoryOverrideDao.deleteForCategory(bookUrl, category.id)
                    render()
                    true
                }
            }
            val canDelete = category.id != BookMemoCategory.UNCATEGORIZED_ID
            menu.add(if (bookScope && !category.localOnly) R.string.book_memo_category_remove
            else R.string.delete).apply {
                isEnabled = canDelete
                setOnMenuItemClickListener {
                    confirmDelete(category)
                    true
                }
            }
        }.show()
    }

    private fun showNameDialog(category: BookMemoCategoryOption?) {
        val input = ThemeEditText(requireContext()).apply {
            setText(category?.name.orEmpty())
            setHint(R.string.book_memo_category_name)
            setSingleLine(true)
            setPadding(20.dpToPx(), 4.dpToPx(), 20.dpToPx(), 4.dpToPx())
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(if (category == null) R.string.book_memo_category_add else R.string.book_memo_category_rename)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) return@setOnClickListener
                if (categories.any { it.id != category?.id && it.name.equals(name, true) }) {
                    input.error = getString(R.string.book_memo_category_exists)
                    return@setOnClickListener
                }
                if (bookScope) {
                    if (category == null) addBookCategory(name)
                    else setBookValue(category, name = name)
                } else {
                    val now = System.currentTimeMillis()
                    val global = category?.global
                    appDb.bookMemoCategoryDao.insert(global?.copy(name = name, updatedAt = now)
                        ?: BookMemoCategory(UUID.randomUUID().toString(), name,
                            (categories.maxOfOrNull { it.sortOrder } ?: -1) + 1, updatedAt = now))
                }
                dialog.dismiss()
                render()
            }
        }
        dialog.show()
    }

    private fun addBookCategory(name: String) {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        appDb.bookMemoCategoryOverrideDao.insert(
            BookMemoCategoryOverride(
                bookUrl = bookUrl,
                categoryId = id,
                nameOverride = name,
                sortOrderOverride = (categories.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                localOnly = true,
                updatedAt = now,
            )
        )
    }

    private fun setBookValue(
        category: BookMemoCategoryOption,
        name: String = category.name,
        hidden: Boolean = category.hidden,
        sortOrder: Int = category.sortOrder,
    ) {
        val base = category.global
        val localOnly = category.localOnly
        val override = BookMemoCategoryOverride(
            bookUrl = bookUrl,
            categoryId = category.id,
            nameOverride = if (localOnly) name else name.takeUnless { it == base?.name },
            hiddenOverride = if (localOnly) hidden else hidden.takeUnless { it == base?.hidden },
            sortOrderOverride = if (localOnly) sortOrder else sortOrder.takeUnless { it == base?.sortOrder },
            localOnly = localOnly,
            updatedAt = System.currentTimeMillis(),
        )
        if (!localOnly && override.nameOverride == null && override.hiddenOverride == null &&
            override.sortOrderOverride == null
        ) {
            appDb.bookMemoCategoryOverrideDao.deleteForCategory(bookUrl, category.id)
        } else {
            appDb.bookMemoCategoryOverrideDao.insert(override)
        }
    }

    private fun confirmDelete(category: BookMemoCategoryOption) {
        if (bookScope && !category.localOnly) {
            lifecycleScope.launch {
                withContext(IO) {
                    appDb.runInTransaction {
                        appDb.bookMemoCardDao.moveCategoryForBook(
                            bookUrl, category.id, BookMemoCategory.UNCATEGORIZED_ID
                        )
                        setBookValue(category, hidden = true)
                    }
                }
                render()
            }
            return
        }
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.book_memo_category_delete_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.book_memo_category_delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(IO) {
                        appDb.runInTransaction {
                            if (bookScope) {
                                appDb.bookMemoCardDao.moveCategoryForBook(
                                    bookUrl, category.id, BookMemoCategory.UNCATEGORIZED_ID
                                )
                                appDb.bookMemoCategoryOverrideDao.deleteForCategory(bookUrl, category.id)
                            } else {
                                appDb.bookMemoCardDao.moveCategory(
                                    category.id, BookMemoCategory.UNCATEGORIZED_ID
                                )
                                appDb.bookMemoCategoryOverrideDao.deleteGlobalCategory(category.id)
                                category.global?.let { appDb.bookMemoCategoryDao.delete(it) }
                            }
                        }
                    }
                    render()
                }
            }.show()
    }

    private fun move(index: Int, direction: Int) {
        val otherIndex = index + direction
        if (index !in categories.indices || otherIndex !in categories.indices) return
        val current = categories[index]
        val other = categories[otherIndex]
        if (bookScope) {
            lifecycleScope.launch(IO) {
                setBookValue(current, sortOrder = other.sortOrder)
                setBookValue(other, sortOrder = current.sortOrder)
                withContext(kotlinx.coroutines.Dispatchers.Main) { render() }
            }
        } else {
            val currentGlobal = current.global ?: return
            val otherGlobal = other.global ?: return
            val currentOrder = currentGlobal.sortOrder
            appDb.bookMemoCategoryDao.insert(currentGlobal.copy(sortOrder = otherGlobal.sortOrder,
                updatedAt = System.currentTimeMillis()))
            appDb.bookMemoCategoryDao.insert(otherGlobal.copy(sortOrder = currentOrder,
                updatedAt = System.currentTimeMillis()))
            render()
        }
    }

    companion object {
        private const val ARG_BOOK_URL = "bookUrl"

        fun create(bookUrl: String) = BookMemoCategoryManageDialog().apply {
            arguments = Bundle().apply { putString(ARG_BOOK_URL, bookUrl) }
        }
    }
}

