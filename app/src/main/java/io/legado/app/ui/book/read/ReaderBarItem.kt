package io.legado.app.ui.book.read

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.legado.app.R

/** Actions that can be placed in either visible reader action bar. */
enum class ReaderBarItem(
    val key: String,
    @DrawableRes val iconRes: Int,
    @StringRes val titleRes: Int
) {
    Search("search", R.drawable.ic_search, R.string.search_content),
    AutoPage("autoPage", R.drawable.ic_auto_page, R.string.auto_next_page),
    ReplaceRule("replaceRule", R.drawable.ic_find_replace, R.string.replace_rule_title),
    NightTheme("nightTheme", R.drawable.ic_brightness, R.string.dark_theme),
    Catalog("catalog", R.drawable.ic_toc, R.string.chapter_list),
    ReadAloud("readAloud", R.drawable.ic_read_aloud, R.string.read_aloud),
    Font("font", R.drawable.ic_interface_setting, R.string.interface_setting),
    Setting("setting", R.drawable.ic_settings, R.string.setting),
    Memo("memo", R.drawable.ic_edit, R.string.book_memo);

    companion object {
        val byKey: Map<String, ReaderBarItem> = entries.associateBy { it.key }
        val ALL_KEYS: List<String> = entries.map { it.key }
        val DEFAULT_TOP = listOf("search", "autoPage", "replaceRule", "nightTheme")
        val DEFAULT_BOTTOM = listOf("catalog", "readAloud", "font", "setting")
        val DEFAULT_HIDDEN = listOf("memo")
    }
}
