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
import io.legado.app.lib.theme.view.ThemeEditText
import io.legado.app.utils.dpToPx
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class BookMemoCategoryManageDialog : DialogFragment() {
    private lateinit var rows: LinearLayout
    private var categories = emptyList<BookMemoCategory>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dpToPx(), 4.dpToPx(), 20.dpToPx(), 4.dpToPx())
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(context).apply {
                addView(rows)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, minOf(360.dpToPx(),
                    resources.displayMetrics.heightPixels * 2 / 5)
            ))
            addView(Button(context).apply {
                setText(R.string.book_memo_category_add)
                setOnClickListener { showNameDialog(null) }
            })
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
        appDb.bookMemoCategoryDao.ensureDefaults()
        categories = appDb.bookMemoCategoryDao.all().sortedWith(
            compareBy<BookMemoCategory> { it.sortOrder }.thenBy { it.name }
        )
        rows.removeAllViews()
        if (categories.isEmpty()) {
            rows.addView(TextView(requireContext()).apply {
                setText(R.string.book_memo_category_empty)
                setPadding(0, 12.dpToPx(), 0, 12.dpToPx())
            })
            return
        }
        categories.forEachIndexed { index, category ->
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
                setOnClickListener {
                    PopupMenu(requireContext(), this).apply {
                        menu.add(if (category.hidden) R.string.book_memo_category_show
                        else R.string.book_memo_category_hide).setOnMenuItemClickListener {
                            appDb.bookMemoCategoryDao.insert(category.copy(
                                hidden = !category.hidden, updatedAt = System.currentTimeMillis()
                            ))
                            render()
                            true
                        }
                        menu.add(R.string.edit).setOnMenuItemClickListener {
                            showNameDialog(category)
                            true
                        }
                        menu.add(R.string.delete).apply {
                            isEnabled = category.id != BookMemoCategory.UNCATEGORIZED_ID
                            setOnMenuItemClickListener {
                                confirmDelete(category)
                                true
                            }
                        }
                    }.show()
                }
            }, LinearLayout.LayoutParams(48.dpToPx(), 48.dpToPx()))
            rows.addView(row)
        }
    }

    private fun showNameDialog(category: BookMemoCategory?) {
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
                val now = System.currentTimeMillis()
                appDb.bookMemoCategoryDao.insert(category?.copy(name = name, updatedAt = now)
                    ?: BookMemoCategory(UUID.randomUUID().toString(), name,
                        (categories.maxOfOrNull { it.sortOrder } ?: -1) + 1, updatedAt = now))
                dialog.dismiss()
                render()
            }
        }
        dialog.show()
    }

    private fun confirmDelete(category: BookMemoCategory) {
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.book_memo_category_delete_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.book_memo_category_delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(IO) {
                        appDb.runInTransaction {
                            appDb.bookMemoCardDao.moveCategory(
                                category.id, BookMemoCategory.UNCATEGORIZED_ID
                            )
                            appDb.bookMemoCategoryDao.delete(category)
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
        val currentOrder = current.sortOrder
        appDb.bookMemoCategoryDao.insert(current.copy(sortOrder = other.sortOrder,
            updatedAt = System.currentTimeMillis()))
        appDb.bookMemoCategoryDao.insert(other.copy(sortOrder = currentOrder,
            updatedAt = System.currentTimeMillis()))
        render()
    }
}

