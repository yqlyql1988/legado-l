package io.legado.tracker

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.database.sqlite.SQLiteConstraintException
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val stamp = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)
private fun dateText(time: Long) = if (time <= 0) "" else
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(stamp)

private fun duration(ms: Long): String = buildString {
    if (ms >= 3600000) append("${ms / 3600000}小时")
    if (ms >= 60000) append("${ms / 60000 % 60}分")
    append("${ms / 1000 % 60}秒")
}

internal class MainActivity : Activity() {
    private var records = emptyList<Record>()
    private lateinit var header: LinearLayout
    private lateinit var list: ListView
    private val service get() = ReaderService.running
    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun LinearLayout.line(value: String, size: Int = 14, secondary: Boolean = false) =
        TextView(context).also {
            it.text = value
            it.textSize = size.toFloat()
            it.setPadding(16.dp, 4.dp, 16.dp, 4.dp)
            it.setTextColor(getColor(if (secondary) R.color.secondary else R.color.primary))
            addView(it)
        }

    private fun LinearLayout.action(label: String, click: () -> Unit) {
        val button = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            isAllCaps = false
            minimumWidth = 0
            minWidth = 0
            minHeight = 48.dp
            setPadding(6.dp, 4.dp, 6.dp, 4.dp)
            setTextColor(getColor(R.color.action))
            setOnClickListener { click() }
        }
        addView(button, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun LinearLayout.actions(block: LinearLayout.() -> Unit) {
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            block()
        })
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = column()
        val title = root.line(getString(R.string.app_name), 20)
        title.setBackgroundColor(getColor(R.color.toolbar))
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER_VERTICAL
        title.minHeight = 56.dp
        header = column().apply { setPadding(0, 10.dp, 0, 0) }
        list = ListView(this).apply {
            addHeaderView(header, null, false)
            adapter = object : BaseAdapter() {
                override fun getCount() = records.size
                override fun getItem(index: Int) = records[index]
                override fun getItemId(index: Int) = records[index].id
                override fun getView(index: Int, recycled: View?, parent: ViewGroup): View {
                    val row = recycled as? LinearLayout ?: column().apply {
                        setPadding(0, 9.dp, 0, 9.dp)
                        line("", 17)
                        line("", secondary = true)
                        line("")
                        line("", 13, true)
                    }
                    val r = records[index]
                    val fields = listOf(
                        r.book.title, listOf(r.book.author, r.book.chapter).filter(String::isNotBlank).joinToString(" · "),
                        if (r.total == 0L) "待补时长" else "阅读时长    ${duration(r.total)}",
                        dateText(r.lastRead)
                    )
                    fields.forEachIndexed { i, text ->
                        (row.getChildAt(i) as TextView).apply {
                            this.text = text
                            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
                        }
                    }
                    return row
                }
            }
            setOnItemClickListener { _, _, position, _ -> records.getOrNull(position - 1)?.let(::options) }
        }
        root.addView(list)
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        service?.pause()
        refresh()
    }

    private fun refresh(message: String = "", change: () -> Unit = {}) {
        worker.execute {
            val result = runCatching { change(); store.all() }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.onSuccess {
                    records = it
                    render()
                    if (message.isNotEmpty()) toast(message)
                }.onFailure {
                    toast(if (it is SQLiteConstraintException) "已有同名同作者记录，请直接编辑原记录"
                        else "操作失败，请检查文件权限和剩余空间")
                }
            }
        }
    }

    private fun render() {
        val running = service
        val today = LocalDate.now().toString()
        val todayTime = records.sumOf { r -> r.hours.filterKeys { it.date == today }.values.sum() }
        header.apply {
            removeAllViews()
            line("今日   ${duration(todayTime)}", 20)
            line("累计   ${duration(records.sumOf { it.total })}    ·    ${records.size} 本", 15, true)
            actions {
                action("阅读统计") { statistics(records) }
                action("补录") { edit(null) }
                action("导出 ZIP") { export() }
            }
            line(if (running == null) "自动记录未开启" else "番茄小说 · 自动记录已开启", 16)
            line(when {
                running == null -> "开启无障碍服务后，在番茄小说正文页自动计时。历史记录也可手动补录。"
                running.collecting -> "请翻看「书架 → 历史 → 阅读」，返回后核对。已识别 ${running.pending.size} 本。"
                running.notice.isNotEmpty() -> running.notice
                else -> "从书架点开小说，进入正文开始计时。"
            }, 14, true)
            actions {
                action(if (running == null) "开启自动记录" else "服务设置") { settings() }
                action(if (running?.collecting == true) "核对历史" else "导入历史") { collect() }
                action("打开番茄") { launchFanqie() }
            }
            if (records.isEmpty()) {
                line("暂无阅读记录", 16).apply {
                    gravity = Gravity.CENTER
                    setPadding(16.dp, 40.dp, 16.dp, 10.dp)
                }
            }
        }
        ((list.adapter as HeaderViewListAdapter).wrappedAdapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun settings() {
        AlertDialog.Builder(this).setTitle("番茄小说自动记录")
            .setMessage(getString(R.string.service_description) +
                "\n\n在系统无障碍设置中选择「阅读记录L」即可开启或关闭。已适配番茄小说 7.4.9.32，其他版本的界面可能无法识别。")
            .setPositiveButton("打开设置") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("取消", null).show()
    }

    private fun launchFanqie() {
        val intent = packageManager.getLaunchIntentForPackage(FANQIE)
        if (intent == null) toast("请先安装番茄免费小说") else startActivity(intent)
    }

    private fun collect() {
        val running = service ?: return settings()
        if (!running.collecting) {
            AlertDialog.Builder(this).setTitle("识别番茄历史")
                .setMessage("开始后，打开番茄的「书架 → 历史 → 阅读」，慢慢翻看要导入的书，再返回这里核对。\n\n仅识别可见的书名和章节。没有时长的记录可以先保存，补录或实际阅读后再导出。")
                .setPositiveButton("开始识别") { _, _ ->
                    running.collecting = true
                    render()
                    launchFanqie()
                }.setNegativeButton("取消", null).show()
            return
        }
        val books = running.pending.values.toList()
        val selected = BooleanArray(books.size) { true }
        fun finishScan() {
            running.collecting = false
            running.pending.clear()
            render()
        }
        val dialog = AlertDialog.Builder(this).setTitle("核对历史 · ${books.size} 本")
            .setNegativeButton("继续识别", null)
            .setNeutralButton("放弃") { _, _ -> finishScan() }
        if (books.isEmpty()) dialog.setMessage("还没识别到书籍，请打开番茄的历史列表后滚动，或使用补录。")
        else dialog.setMultiChoiceItems(books.map {
            listOf(it.title, it.chapter).filter(String::isNotBlank).joinToString("\n")
        }.toTypedArray(), selected) { _, i, checked -> selected[i] = checked }
            .setPositiveButton("导入所选") { _, _ ->
                finishScan()
                refresh("已合并所选书籍，点记录可补录时长") {
                    store.capture(books.filterIndexed { i, _ -> selected[i] })
                }
            }
        dialog.show()
    }

    private fun options(r: Record) {
        val items = arrayOf("修改与补录", "阅读统计", "指定为下次阅读书籍", "删除本机记录")
        AlertDialog.Builder(this).setTitle(r.book.title).setItems(items) { _, index ->
            when (index) {
                0 -> edit(r)
                1 -> statistics(listOf(r))
                2 -> {
                    val active = service ?: return@setItems settings()
                    active.identity.assign(r.book)
                    toast("下次无法识别书名时使用「${r.book.title}」")
                    launchFanqie()
                }
                3 -> AlertDialog.Builder(this).setTitle("删除「${r.book.title}」？")
                    .setMessage("本机时长和历史将一起删除，已导入阅读L的记录会保留。")
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                        refresh { store.remove(r) }
                    }.show()
            }
        }.show()
    }

    private fun edit(r: Record?) {
        val body = column().apply { setPadding(16.dp, 8.dp, 16.dp, 0) }
        fun field(label: String, value: String = "", numeric: Boolean = false): EditText =
            EditText(this).apply {
                hint = label
                contentDescription = label
                setSingleLine()
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(if (numeric) 7 else 160))
                setText(value)
                body.addView(this)
            }
        val title = field("书名", r?.book?.title.orEmpty())
        val author = field("作者（建议填写）", r?.book?.author.orEmpty())
        val chapter = field("上次章节（可选）", r?.book?.chapter.orEmpty())
        if (r?.exported == true) {
            title.isEnabled = false
            author.isEnabled = false
            body.line("已导出，固定书名和作者可避免重复计时。", 13, true)
        }
        val tracked = r?.tracked ?: 0L
        body.line("历史时长（分钟）", 15)
        val original = r?.history ?: 0L
        val minutes = field("例如 90 表示 1小时30分", if (original == 0L) "" else (original / 60000).toString(), true)
        val cumulative = CheckBox(this).apply {
            text = "已包含自动计时的 ${duration(tracked)}"
            visibility = if (tracked > 0) View.VISIBLE else View.GONE
            body.addView(this)
        }
        body.line("上次阅读时间（可选）", 15)
        val last = field("年-月-日 时:分", dateText(r?.lastRead ?: 0L))
        last.isEnabled = tracked == 0L
        body.line("历史时长只计入累计。自动计时会按实际日期和小时统计。", 13, true)
        val dialog = AlertDialog.Builder(this).setTitle(if (r == null) "补录历史" else "修改记录")
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val book = Book(title.text.toString().trim(), author.text.toString().trim(), chapter.text.toString().trim())
            if (book.title.isEmpty()) {
                title.error = "请填写书名"
                return@setOnClickListener
            }
            if (records.any { it.id != r?.id && it.book.title == book.title && it.book.author == book.author }) {
                title.error = "该书已存在，请修改原记录"
                return@setOnClickListener
            }
            val date = last.text.toString().trim()
            val time = if (date.isBlank()) 0L else runCatching {
                LocalDateTime.parse(date, stamp).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrDefault(-1L)
            if (time !in 0..System.currentTimeMillis()) {
                last.error = "请填写过去的时间，例如 2026-01-05 12:30"
                return@setOnClickListener
            }
            val value = minutes.text.toString().toLongOrNull() ?: 0L
            val history = if (!cumulative.isChecked && value == original / 60000) original
                else historyPart(value * 60000, tracked, cumulative.isChecked)
            if (r?.exported == true && history < original) {
                minutes.error = "阅读L合并保留较大值，无法调低已导出的时长"
                return@setOnClickListener
            }
            refresh { store.save(r, book, history, time) }
            dialog.dismiss()
        }
    }

    private fun statistics(items: List<Record>, level: Int = 0, prefix: String = "") {
        val periods = listOf("年度", "月份", "日期", "小时")
        val groups = sortedMapOf<String, Long>(reverseOrder())
        for (r in items) for ((hour, time) in r.hours) {
            if (!hour.date.startsWith(prefix)) continue
            val key = if (level < 3) hour.date.take(listOf(4, 7, 10)[level])
                else "${hour.hour.toString().padStart(2, '0')}:00"
            groups[key] = (groups[key] ?: 0L) + time
        }
        val rows = groups.map { "${it.key}    ${duration(it.value)}" }.toMutableList()
        if (level == 0) rows.add("未分日期    ${duration(items.sumOf { it.history })}")
        AlertDialog.Builder(this).setTitle("$prefix ${periods[level]}统计".trim())
            .setItems(rows.toTypedArray()) { _, i ->
                if (level < 3 && i < groups.size) statistics(items, level + 1, groups.keys.elementAt(i))
            }.setPositiveButton("关闭", null).show()
    }

    private fun export() {
        val count = records.count { it.total > 0 }
        if (count == 0) return toast("还没有时长，请先阅读或补录")
        AlertDialog.Builder(this).setTitle("导出 $count 本书的阅读记录")
            .setMessage("仅包含有时长的记录，导出后固定书名和作者，请先核对。文件含个人阅读历史，请妥善保存。\n\n在阅读L的「备份与恢复」中长按「恢复」，选择此 ZIP。")
            .setNegativeButton("取消", null).setPositiveButton("选择位置") { _, _ ->
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, "阅读记录L-${LocalDate.now()}.zip")
                }, 1)
            }.show()
    }

    @Deprecated("System document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode == 1 && resultCode == RESULT_OK) {
            refresh("已导出。请在阅读L「备份与恢复」中长按「恢复」选择 ZIP") {
                val snapshot = store.all()
                checkNotNull(contentResolver.openOutputStream(uri, "wt")).use {
                    writeBackup(it, store.device, snapshot)
                }
                store.exported(snapshot)
            }
        }
    }
}
