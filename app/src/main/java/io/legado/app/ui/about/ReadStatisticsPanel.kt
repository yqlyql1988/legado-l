package io.legado.app.ui.about

import android.app.DatePickerDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.ReadRecordShow
import io.legado.app.databinding.DialogReadStatisticsPeriodBinding
import io.legado.app.databinding.DialogReadStatisticsRankingBinding
import io.legado.app.databinding.ItemReadStatisticsBinding
import io.legado.app.databinding.ViewReadStatisticsHeaderBinding
import io.legado.app.help.book.ReadHourlySummary
import io.legado.app.help.book.ReadRecordCoverCache
import io.legado.app.help.book.ReadStatisticsPeriod
import io.legado.app.help.book.ReadStatisticsSnapshot
import io.legado.app.help.book.ReadStatisticsSummary
import io.legado.app.help.book.readWordsSpeed
import io.legado.app.help.book.visibleReadStatisticsBooks
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.getCompatDrawable
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Callable

/**
 * 阅读统计的可复用面板：周期页签、摘要、日历／趋势／时段图表与各项选中详情。
 * 阅读统计页和阅读记录页共用同一套渲染与交互，页面只负责自己的书籍列表。
 */
internal class ReadStatisticsPanel(
    private val activity: BaseActivity<*>,
    private val header: ViewReadStatisticsHeaderBinding,
    private val showRankSection: Boolean,
    private val host: Host,
) {

    interface Host {
        /** 统计刷新完成后回调，宿主据此更新当前周期的书籍列表。 */
        fun onStatisticsRendered(summary: ReadStatisticsSummary)

        fun scrollToTop()
    }

    var snapshot: ReadStatisticsSnapshot = ReadStatisticsSnapshot(emptyList(), emptyList(), 0)
        private set
    var bookshelf: Map<Pair<String, String>, Book> = emptyMap()
        private set
    /** 当前周期的全部书籍（不受达标门槛过滤），按周期阅读时长降序。 */
    val currentAllBooks: List<ReadRecordShow>
        get() = allSummary?.books.orEmpty()

    private var singleBookName: String? = null
    private var singleBookAuthor = ""
    private val isSingleBook get() = singleBookName != null

    private var period = ReadStatisticsPeriod.DAY
    private var year = LocalDate.now().year
    private var month = LocalDate.now().monthValue
    private var day = LocalDate.now().dayOfMonth
    private var showHours = false
    private var hourBooksExpanded = true
    private var dayBooksExpanded = true
    private var trendBooksExpanded = true
    private var selectedHour = -1
    private var selectedDay: String? = null
    private var selectedTrend = -1
    private var hourly = ReadHourlySummary(emptyList(), 0, 0)
    private var bookSpeeds: Map<Pair<String, String>, Long> = emptyMap()
    private var lastSummary: ReadStatisticsSummary? = null
    private var allSummary: ReadStatisticsSummary? = null
    private var trendBarCount = 0
    private var chartUsesHours = true
    private var dataJob: Job? = null

    private val contentPrimary get() = activity.getCompatColor(R.color.primaryText)
    private val contentSecondary get() = activity.getCompatColor(R.color.secondaryText)

    init {
        bindActions()
        applySurfaces()
    }

    fun setSingleBook(name: String?, author: String) {
        singleBookName = name?.takeIf { it.isNotBlank() }
        singleBookAuthor = author
        if (isSingleBook) {
            period = ReadStatisticsPeriod.MONTH
            showHours = false
        }
    }

    private fun bindActions() {
        header.tabAll.setOnClickListener { selectPeriod(ReadStatisticsPeriod.ALL) }
        header.tabYear.setOnClickListener { selectPeriod(ReadStatisticsPeriod.YEAR) }
        header.tabMonth.setOnClickListener { selectPeriod(ReadStatisticsPeriod.MONTH) }
        header.tabDay.setOnClickListener { selectPeriod(ReadStatisticsPeriod.DAY) }
        header.graphTrend.setOnClickListener {
            if (period == ReadStatisticsPeriod.DAY) {
                showHours = true
                render()
                return@setOnClickListener
            }
            showHours = false
            render()
        }
        header.graphHours.setOnClickListener {
            showHours = true
            render()
        }
        header.hourInterval.setOnClickListener { showIntervalPicker() }
        header.previousHour.setOnClickListener { selectHour(-1) }
        header.nextHour.setOnClickListener { selectHour(1) }
        header.toggleHourBooks.setOnClickListener {
            hourBooksExpanded = !hourBooksExpanded
            renderHourly()
        }
        header.toggleDayBooks.setOnClickListener {
            dayBooksExpanded = !dayBooksExpanded
            lastSummary?.let { renderCalendar(it) }
        }
        header.toggleTrendBooks.setOnClickListener {
            trendBooksExpanded = !trendBooksExpanded
            lastSummary?.let { renderChart(it) }
        }
        header.previousTrend.setOnClickListener { selectTrend(-1) }
        header.nextTrend.setOnClickListener { selectTrend(1) }
        header.previousDay.setOnClickListener { selectDay(-1) }
        header.nextDay.setOnClickListener { selectDay(1) }
        header.previousPeriod.setOnClickListener { movePeriod(-1) }
        header.nextPeriod.setOnClickListener { movePeriod(1) }
        header.tvPeriod.setOnClickListener { showPeriodPicker() }
        header.scopeAll.setOnClickListener { selectScope(false) }
        header.scopeQualified.setOnClickListener { selectScope(true) }
    }

    /** 卡片表面与强调色全部由主题背景色混合得到，切换主题、背景图和日夜时自动跟随。 */
    private fun applySurfaces() {
        val cardSurface = ColorUtils.blendColors(activity.backgroundColor, contentPrimary, .045f)
        header.summaryCard.setCardBackgroundColor(cardSurface)
        header.trendCard.setCardBackgroundColor(cardSurface)
        val groupSurface = ColorUtils.blendColors(activity.backgroundColor, contentPrimary, .035f)
        header.summaryGroupPrimary.background = rounded(groupSurface, radius = 14)
        header.summaryGroupSecondary.background = rounded(groupSurface, radius = 14)
        val controlSurface = ColorUtils.blendColors(activity.backgroundColor, contentPrimary, .05f)
        header.periodTabs.background = rounded(controlSurface, radius = 13)
        header.dateNav.background = rounded(controlSurface, radius = 13)
        header.selectedHourPanel.background = rounded(groupSurface, radius = 10)
        header.selectedTrendPanel.background = rounded(groupSurface, radius = 10)
        header.selectedDayPanel.background = rounded(groupSurface, radius = 10)
    }

    fun reload() {
        dataJob?.cancel()
        val targetName = singleBookName
        val targetAuthor = singleBookAuthor
        dataJob = activity.lifecycleScope.launch {
            val loaded = withContext(IO) {
                val stats = appDb.runInTransaction(Callable {
                    val dao = appDb.readRecordDao
                    val snapshot = ReadStatisticsSnapshot(
                        dao.allShow, dao.dailyShow(),
                        dao.statisticsStates().map { it.startedAt }.filter { it > 0 }.minOrNull() ?: 0,
                        dao.hourlyShow(),
                    )
                    if (targetName == null) snapshot else snapshot.forBook(targetName, targetAuthor)
                })
                stats to appDb.bookDao.all.sortedBy { it.durChapterTime }
                    .associateBy { it.name to it.author }
            }
            snapshot = loaded.first
            bookshelf = loaded.second
            clampPeriod()
            render()
        }
    }

    fun refresh() = render()

    fun saveState(outState: Bundle) {
        outState.putInt("period", period.ordinal)
        outState.putInt("year", year)
        outState.putInt("month", month)
        outState.putInt("dateDay", day)
        outState.putBoolean("showHours", showHours)
        outState.putBoolean("hourBooksExpanded", hourBooksExpanded)
        outState.putBoolean("dayBooksExpanded", dayBooksExpanded)
        outState.putBoolean("trendBooksExpanded", trendBooksExpanded)
        outState.putInt("selectedHour", selectedHour)
        outState.putString("day", selectedDay)
        outState.putInt("selectedTrend", selectedTrend)
    }

    fun restoreState(state: Bundle) {
        period = ReadStatisticsPeriod.entries.getOrElse(state.getInt("period")) { ReadStatisticsPeriod.DAY }
        year = state.getInt("year", year)
        month = state.getInt("month", month).coerceIn(1, 12)
        day = state.getInt("dateDay", day)
        showHours = state.getBoolean("showHours", false)
        hourBooksExpanded = state.getBoolean("hourBooksExpanded", true)
        dayBooksExpanded = state.getBoolean("dayBooksExpanded", true)
        trendBooksExpanded = state.getBoolean("trendBooksExpanded", true)
        selectedHour = state.getInt("selectedHour", -1)
        if (state.containsKey("day")) selectedDay = state.getString("day")
        selectedTrend = state.getInt("selectedTrend", -1)
    }

    private fun earliestDate(): LocalDate {
        val start = snapshot.startedAt.takeIf { it > 0 }?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()
        } ?: LocalDate.now()
        val firstDetail = snapshot.daily.minOfOrNull { it.date }?.let { LocalDate.parse(it) }
        return minOf(start, firstDetail ?: start, LocalDate.now())
    }

    private fun clampPeriod() {
        val today = LocalDate.now()
        year = year.coerceIn(earliestDate().year, today.year)
        if (period == ReadStatisticsPeriod.MONTH) {
            val selected = YearMonth.of(year, month)
                .coerceIn(YearMonth.from(earliestDate()), YearMonth.from(today))
            year = selected.year
            month = selected.monthValue
        }
        if (period == ReadStatisticsPeriod.DAY) {
            val date = LocalDate.of(year, month, day.coerceIn(1, YearMonth.of(year, month).lengthOfMonth()))
                .coerceIn(earliestDate(), today)
            year = date.year
            month = date.monthValue
            day = date.dayOfMonth
        }
    }

    private fun selectPeriod(value: ReadStatisticsPeriod) {
        val changed = period != value
        period = value
        clampPeriod()
        if (changed) {
            // 日度始终显示时段分布；其他周期进入页面时显示趋势或月历。
            showHours = value == ReadStatisticsPeriod.DAY
            resetSelection()
        }
        render()
        host.scrollToTop()
    }

    private fun movePeriod(offset: Long) {
        if (period == ReadStatisticsPeriod.DAY) {
            val selected = LocalDate.of(year, month, day).plusDays(offset)
            year = selected.year
            month = selected.monthValue
            day = selected.dayOfMonth
        } else if (period == ReadStatisticsPeriod.MONTH) {
            val selected = YearMonth.of(year, month).plusMonths(offset)
            year = selected.year
            month = selected.monthValue
        } else year += offset.toInt()
        clampPeriod()
        resetSelection()
        render()
    }

    private fun resetSelection() {
        selectedHour = -1
        selectedDay = null
        selectedTrend = -1
        hourBooksExpanded = true
        dayBooksExpanded = true
        trendBooksExpanded = true
    }

    private fun jumpToPeriod(value: YearMonth, clearSelection: Boolean = false) {
        val changed = year != value.year || month != value.monthValue
        year = value.year
        month = value.monthValue
        clampPeriod()
        if (changed || clearSelection) resetSelection()
        render()
        host.scrollToTop()
    }

    private fun showYearPicker(selected: Int, returnToCurrent: Boolean = false, onSelect: (Int) -> Unit) {
        val years = (LocalDate.now().year downTo earliestDate().year).toList()
        val checked = years.indexOf(selected).coerceAtLeast(0)
        val dialog = activity.alert(R.string.read_statistics_choose_year) {
            singleChoiceItems(years.map { activity.getString(R.string.read_statistics_year_period, it) }.toTypedArray(), checked) { dialog, index ->
                onSelect(years[index])
                dialog.dismiss()
            }
            cancelButton()
            if (returnToCurrent) neutralButton(R.string.read_statistics_current_year) {
                onSelect(LocalDate.now().year)
            }
        }
        dialog.listView.setSelection(checked)
    }

    private fun showPeriodPicker() {
        when (period) {
            ReadStatisticsPeriod.ALL -> return
            ReadStatisticsPeriod.DAY -> {
                val picker = DatePickerDialog(activity, { _, y, m, d ->
                    year = y
                    month = m + 1
                    day = d
                    clampPeriod()
                    resetSelection()
                    render()
                }, year, month - 1, day)
                picker.datePicker.minDate =
                    earliestDate().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                picker.datePicker.maxDate = System.currentTimeMillis()
                picker.setButton(DatePickerDialog.BUTTON_NEUTRAL, activity.getString(R.string.read_statistics_current_day)) { _, _ ->
                    val today = LocalDate.now()
                    year = today.year
                    month = today.monthValue
                    day = today.dayOfMonth
                    resetSelection()
                    render()
                }
                picker.show()
            }

            ReadStatisticsPeriod.YEAR -> showYearPicker(year, returnToCurrent = true) {
                jumpToPeriod(YearMonth.of(it, month))
            }

            ReadStatisticsPeriod.MONTH -> {
                val picker = DialogReadStatisticsPeriodBinding.inflate(activity.layoutInflater)
                val first = YearMonth.from(earliestDate())
                val current = YearMonth.now()
                var candidate = YearMonth.of(year, month).coerceIn(first, current)
                val months = (1..12).map { value ->
                    AppCompatButton(activity).apply {
                        text = activity.getString(R.string.read_statistics_month_number, value)
                        textSize = 15f
                        minWidth = 0
                        minimumWidth = 0
                        minHeight = 48.dpToPx()
                        minimumHeight = 48.dpToPx()
                        setPadding(4.dpToPx(), 8.dpToPx(), 4.dpToPx(), 8.dpToPx())
                        backgroundTintList = null
                        picker.periodMonths.addView(this, GridLayout.LayoutParams().apply {
                            width = 0
                            height = ViewGroup.LayoutParams.WRAP_CONTENT
                            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                            setMargins(4.dpToPx(), 4.dpToPx(), 4.dpToPx(), 4.dpToPx())
                        })
                    }
                }
                fun updatePicker() {
                    picker.periodYear.text =
                        activity.getString(R.string.read_statistics_year_period, candidate.year)
                    picker.periodYear.contentDescription =
                        activity.getString(R.string.read_statistics_select_year, candidate.year)
                    months.forEachIndexed { index, button ->
                        val value = YearMonth.of(candidate.year, index + 1)
                        button.isEnabled = value in first..current
                        button.isSelected = value == candidate
                        button.contentDescription =
                            activity.getString(R.string.read_statistics_month_period, value.year, value.monthValue)
                        button.alpha = if (button.isEnabled) 1f else .35f
                        button.setTextColor(if (button.isSelected) activity.accentColor else contentPrimary)
                        button.background = rounded(
                            ColorUtils.blendColors(
                                activity.backgroundColor, activity.accentColor,
                                if (button.isSelected) .20f else .04f,
                            ),
                            button.isSelected,
                        )
                        button.setOnClickListener {
                            candidate = value
                            updatePicker()
                        }
                    }
                }
                picker.periodYear.setTextColor(contentPrimary)
                picker.periodYear.setCompoundDrawablesRelative(null, null, periodDropdown(), null)
                picker.periodYear.setOnClickListener {
                    showYearPicker(candidate.year) {
                        candidate = YearMonth.of(it, candidate.monthValue).coerceIn(first, current)
                        updatePicker()
                    }
                }
                updatePicker()
                activity.alert(R.string.read_statistics_choose_month) {
                    customView { picker.root }
                    okButton { jumpToPeriod(candidate) }
                    cancelButton()
                    neutralButton(R.string.read_statistics_current_month) {
                        jumpToPeriod(YearMonth.now(), clearSelection = true)
                    }
                }
            }
        }
    }

    private fun periodDropdown() = activity.getCompatDrawable(R.drawable.ic_arrow_drop_down)?.mutate()?.apply {
        setTint(contentPrimary)
        setBounds(0, 0, 18.dpToPx(), 18.dpToPx())
    }

    private fun duration(value: Long) = formatDuring(
        value, AppConfig.readRecordUseDays, AppConfig.readRecordShowSeconds,
    )

    private fun wordCount(value: Long): String = when {
        value <= 0L -> activity.getString(R.string.read_statistics_no_value)
        value >= 10_000L -> String.format(Locale.getDefault(), "%.1f万字", value / 10_000.0)
        else -> activity.getString(R.string.read_statistics_word_value, value)
    }

    private fun speed(value: Long): String = if (value > 0L) {
        activity.getString(R.string.read_statistics_speed_value, wordCount(value))
    } else {
        activity.getString(R.string.read_statistics_no_value)
    }

    private fun summaryValue(value: String, numberScale: Float, unitScale: Float = 1f) =
        SpannableStringBuilder(value).apply {
            Regex("\\d+(?:[.,]\\d+)?|\\D+").findAll(value).forEach { match ->
                val number = match.value.first().isDigit()
                val start = match.range.first
                val end = match.range.last + 1
                setSpan(RelativeSizeSpan(if (number) numberScale else unitScale),
                    start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(if (number) contentPrimary else contentSecondary),
                    start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (number) setSpan(TypefaceSpan("sans-serif-medium"),
                    start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

    /** 有数字时按“数值大、单位小”排版，无数据占位符保持普通主色文字。 */
    private fun TextView.setStatisticText(value: String, numberScale: Float, unitScale: Float = 1f) {
        text = if (value.any { it.isDigit() }) summaryValue(value, numberScale, unitScale) else value
    }

    private fun qualifiedOnly() = !isSingleBook && AppConfig.readStatisticsQualifiedOnly

    private fun scopeCount(count: Int) = activity.getString(
        R.string.read_statistics_rank_scope,
        activity.getString(if (qualifiedOnly()) R.string.read_statistics_scope_qualified
            else R.string.read_statistics_scope_all), count,
    )

    private fun selectScope(qualifiedOnly: Boolean) {
        if (AppConfig.readStatisticsQualifiedOnly == qualifiedOnly) return
        AppConfig.readStatisticsQualifiedOnly = qualifiedOnly
        render()
    }

    private fun statisticsMinimum() = when (period) {
        ReadStatisticsPeriod.ALL -> AppConfig.readStatisticsAllMinimum
        ReadStatisticsPeriod.YEAR -> AppConfig.readStatisticsYearMinimum
        ReadStatisticsPeriod.MONTH -> AppConfig.readStatisticsMonthMinimum
        ReadStatisticsPeriod.DAY -> AppConfig.readStatisticsDayMinimum
    }

    private fun render() {
        // Drop the previous chart callback before rebuilding the chart. A tap
        // arriving during a period switch must never use the old trend handler
        // on the daily hourly chart.
        header.chart.onBarSelected = null
        val minimum = statisticsMinimum()
        val all = snapshot.summary(period, year, month, day = day)
        val qualifiedOnly = qualifiedOnly()
        val summary = if (qualifiedOnly) snapshot.summary(period, year, month, minimum, day) else all
        lastSummary = summary
        allSummary = all
        bookSpeeds = summary.bookSpeeds
        val visibleBooks = summary.books
        header.statisticsScope.background = rounded(
            ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, .04f),
        ).apply { cornerRadius = 10.dpToPx().toFloat() }
        listOf(header.scopeAll, header.scopeQualified).forEachIndexed { index, button ->
            val selected = (index == 1) == qualifiedOnly
            button.isSelected = selected
            button.backgroundTintList = null
            button.background = rounded(
                if (selected) ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, .20f)
                else Color.TRANSPARENT,
                radius = 8,
            )
            button.setTextColor(if (selected) activity.accentColor else contentSecondary)
        }
        listOf(header.tabAll, header.tabYear, header.tabMonth, header.tabDay)
            .forEachIndexed { index, button ->
                val selected = index == period.ordinal
                button.isSelected = selected
                button.backgroundTintList = null
                button.background = rounded(
                    if (selected) ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, .22f)
                    else Color.TRANSPARENT,
                    radius = 11,
                )
                button.setTextColor(if (selected) activity.accentColor else contentSecondary)
            }
        val today = LocalDate.now()
        val first = earliestDate()
        with(header) {
            statisticsScope.isVisible = !isSingleBook
            tvPeriod.text = when (period) {
                ReadStatisticsPeriod.ALL -> activity.getString(R.string.read_statistics_all_period)
                ReadStatisticsPeriod.YEAR -> activity.getString(R.string.read_statistics_year_period, year)
                ReadStatisticsPeriod.MONTH -> activity.getString(R.string.read_statistics_month_period, year, month)
                ReadStatisticsPeriod.DAY -> activity.getString(R.string.read_statistics_day_period, year, month, day)
            }
            val canSelect = period != ReadStatisticsPeriod.ALL
            tvPeriod.minHeight = if (canSelect) 48.dpToPx() else 0
            tvPeriod.minimumHeight = if (canSelect) 48.dpToPx() else 0
            tvPeriod.isClickable = canSelect
            tvPeriod.isFocusable = canSelect
            tvPeriod.contentDescription = if (canSelect)
                activity.getString(R.string.read_statistics_select_period, tvPeriod.text) else null
            tvPeriod.setCompoundDrawablesRelative(null, null, if (canSelect) periodDropdown() else null, null)
            previousPeriod.isVisible = period != ReadStatisticsPeriod.ALL
            nextPeriod.isVisible = period != ReadStatisticsPeriod.ALL
            previousPeriod.isEnabled = when (period) {
                ReadStatisticsPeriod.DAY -> LocalDate.of(year, month, day) > first
                ReadStatisticsPeriod.MONTH -> YearMonth.of(year, month) > YearMonth.from(first)
                else -> year > first.year
            }
            nextPeriod.isEnabled = when (period) {
                ReadStatisticsPeriod.DAY -> LocalDate.of(year, month, day) < today
                ReadStatisticsPeriod.MONTH -> YearMonth.of(year, month) < YearMonth.from(today)
                else -> year < today.year
            }
            previousPeriod.contentDescription = activity.getString(when (period) {
                ReadStatisticsPeriod.DAY -> R.string.read_statistics_previous_day
                ReadStatisticsPeriod.MONTH -> R.string.read_statistics_previous_month
                else -> R.string.read_statistics_previous_year
            })
            nextPeriod.contentDescription = activity.getString(when (period) {
                ReadStatisticsPeriod.DAY -> R.string.read_statistics_next_day
                ReadStatisticsPeriod.MONTH -> R.string.read_statistics_next_month
                else -> R.string.read_statistics_next_year
            })
            tvDuration.text = summaryValue(duration(summary.duration), 1f, .4375f)
            listOf(
                Triple(tvDays, tvDaysLabel, activity.getString(R.string.read_statistics_day_count, summary.days.size)),
                Triple(tvBooks, tvBooksLabel, activity.getString(R.string.read_statistics_book_count, summary.books.size)),
                Triple(tvAverage, tvAverageLabel, duration(summary.average)),
            ).forEach { (value, label, text) ->
                value.setStatisticText(text, 1f, .66f)
                value.contentDescription = "$text\n${label.text}"
            }
            tvDurationHint.isVisible = summary.duration <= 0L
            if (summary.duration <= 0L) {
                tvDurationHint.setText(when (period) {
                    ReadStatisticsPeriod.DAY -> R.string.read_statistics_empty_today
                    ReadStatisticsPeriod.MONTH -> R.string.read_statistics_empty_month
                    ReadStatisticsPeriod.YEAR -> R.string.read_statistics_empty_year
                    ReadStatisticsPeriod.ALL -> R.string.read_statistics_empty_all
                })
            }
            tvWords.setStatisticText(wordCount(summary.words), 1f, .9f)
            tvWords.contentDescription = "${wordCount(summary.words)}\n${tvWordsLabel.text}"
            tvSpeed.setStatisticText(speed(summary.speed), 1f, .9f)
            tvSpeed.contentDescription = "${speed(summary.speed)}\n${tvSpeedLabel.text}"
            tvHistory.isVisible = period == ReadStatisticsPeriod.ALL && summary.historyDuration > 0
            tvHistory.text = activity.getString(R.string.read_statistics_history, duration(summary.historyDuration))
            val rankTitle = when (period) {
                ReadStatisticsPeriod.ALL -> if (isSingleBook) R.string.read_statistics_book_days
                    else R.string.read_statistics_all_books
                ReadStatisticsPeriod.YEAR -> if (isSingleBook) R.string.read_statistics_book_days
                    else R.string.read_statistics_year_books
                ReadStatisticsPeriod.MONTH -> if (isSingleBook) R.string.read_statistics_book_days
                    else R.string.read_statistics_month_books
                ReadStatisticsPeriod.DAY -> if (isSingleBook) R.string.read_statistics_book_days
                    else R.string.read_statistics_day_books
            }
            tvRankTitle.setText(rankTitle)
            tvRankScope.text = scopeCount(visibleBooks.size)
            val hours = showHours || period == ReadStatisticsPeriod.DAY
            chartUsesHours = hours
            graphTabs.isVisible = period != ReadStatisticsPeriod.DAY
            graphTrend.setText(if (period == ReadStatisticsPeriod.MONTH) R.string.read_statistics_calendar
                else R.string.read_statistics_trend)
            listOf(graphTrend, graphHours).forEachIndexed { index, button ->
                val selected = (index == 1) == hours
                button.isSelected = selected
                button.backgroundTintList = null
                button.background = rounded(
                    if (selected) ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, .18f) else Color.TRANSPARENT,
                    radius = 8,
                )
                button.setTextColor(if (selected) activity.accentColor else contentSecondary)
            }
            hourInterval.isVisible = hours
            calendarPanel.isVisible = !hours && period == ReadStatisticsPeriod.MONTH
            chart.isVisible = hours || period != ReadStatisticsPeriod.MONTH
            tvPeak.isVisible = chart.isVisible
            tvEmpty.isVisible = visibleBooks.isEmpty()
            allSummary = all
        }
        header.rankSection.isVisible = showRankSection
        if (showRankSection) renderRankSection(summary, all)
        // 每次切换图表先隐藏详情面板与把手，由当前图表按需显示，
        // 避免日度时段视图残留趋势／日历把手，点击后切回月度或趋势视图
        header.selectedTrendPanel.isVisible = false
        header.selectedDayPanel.isVisible = false
        header.hourDetails.isVisible = false
        header.trendBooks.isVisible = false
        header.toggleTrendBooks.isVisible = false
        header.toggleDayBooks.isVisible = false
        if (showHours || period == ReadStatisticsPeriod.DAY) {
            hourly = snapshot.hourlySummary(period, year, month, if (qualifiedOnly) minimum else 0, day,
                AppConfig.readStatisticsIntervalHours)
            renderHourly()
        } else if (period == ReadStatisticsPeriod.MONTH) {
            renderCalendar(summary)
        } else renderChart(summary)
        val emptyChart = header.chart.isVisible && header.chart.bars.all { it.duration <= 0L }
        header.chartEmpty.isVisible = emptyChart
        if (emptyChart) {
            val hourlyChart = showHours || period == ReadStatisticsPeriod.DAY
            header.tvChartEmpty.setText(
                if (hourlyChart) R.string.read_statistics_hour_chart_empty
                else R.string.read_statistics_chart_empty
            )
            header.tvChartEmptyHint.setText(
                if (hourlyChart) R.string.read_statistics_hour_chart_empty_hint
                else R.string.read_statistics_chart_empty_hint
            )
        }
        header.tvPeak.isVisible = header.chart.isVisible && !emptyChart
        host.onStatisticsRendered(summary)
    }

    private fun renderRankSection(summary: ReadStatisticsSummary, all: ReadStatisticsSummary) {
        with(header) {
            rankSection.isVisible = true
            tvRankHint.isVisible = true
            tvEmpty.isVisible = summary.books.isEmpty()
            tvEmpty.setText(if (all.books.isEmpty()) R.string.read_statistics_empty
                else R.string.read_statistics_filtered_empty)
        }
    }

    /** 选中详情统一为两行：期间／时段 · 时长，次行用小字显示字数与速度。 */
    private fun detailText(label: String, duration: Long, words: Long, wordDuration: Long): CharSequence {
        val text = SpannableStringBuilder(
            activity.getString(R.string.read_statistics_hour_detail, label, duration(duration))
        )
        text.append("\n")
        val start = text.length
        text.append(
            activity.getString(
                R.string.read_statistics_hour_detail,
                wordCount(words), speed(readWordsSpeed(words, wordDuration)),
            )
        )
        text.setSpan(RelativeSizeSpan(.86f), start, text.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(ForegroundColorSpan(contentSecondary), start, text.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    private fun renderChart(summary: ReadStatisticsSummary) {
        val bars = if (period == ReadStatisticsPeriod.ALL) {
            header.tvTrendTitle.setText(R.string.read_statistics_years_chart)
            (earliestDate().year..LocalDate.now().year).map { value ->
                ReadStatisticsBar(value.toString(), summary.days.filterKeys { it.startsWith("$value-") }.values.sum())
            }
        } else {
            header.tvTrendTitle.setText(R.string.read_statistics_months_chart)
            (1..12).map { value ->
                val prefix = YearMonth.of(year, value).toString()
                ReadStatisticsBar(value.toString(), summary.days.filterKeys { it.startsWith(prefix) }.values.sum())
            }
        }
        trendBarCount = bars.size
        header.chart.bars = bars
        val trendPeriod = period
        header.chart.onBarSelected = { index ->
            if (chartUsesHours || period == ReadStatisticsPeriod.DAY) {
                showHours = true
                render()
            } else if (period == trendPeriod && !showHours) {
                if (selectedTrend == index) {
                    selectedTrend = -1
                } else {
                    selectedTrend = index
                    trendBooksExpanded = true
                }
                renderChart(summary)
            }
        }
        header.chart.selectedIndex = selectedTrend
        with(header) {
            val selected = selectedTrend.takeIf { it in bars.indices }
            selectedTrendPanel.isVisible = selected != null
            toggleTrendBooks.isVisible = selected != null
            // 选中趋势柱后默认展开该期间书籍列表，点把手可收起
            trendBooks.isVisible = selected != null && trendBooksExpanded
            if (selected != null) {
                val bar = bars[selected]
                val prefix = if (period == ReadStatisticsPeriod.ALL) "${bar.label}-"
                    else YearMonth.of(year, bar.label.toInt()).toString() + "-"
                val words = summary.dayWords.filterKeys { it.startsWith(prefix) }.values.sum()
                val wordDuration = summary.dayWordDurations.filterKeys { it.startsWith(prefix) }.values.sum()
                val label = if (period == ReadStatisticsPeriod.ALL)
                    activity.getString(R.string.read_statistics_year_period, bar.label.toInt())
                else activity.getString(R.string.read_statistics_month_period, year, bar.label.toInt())
                tvSelectedTrend.text = detailText(label, bar.duration, words, wordDuration)
                previousTrend.isEnabled = selected > 0
                nextTrend.isEnabled = selected < bars.lastIndex
                toggleTrendBooks.contentDescription = activity.getString(
                    if (trendBooksExpanded) R.string.read_statistics_collapse_trend_books
                    else R.string.read_statistics_expand_trend_books
                )
                if (trendBooksExpanded) renderTrendBooks(prefix) else trendBooks.removeAllViews()
            } else {
                trendBooks.removeAllViews()
            }
            val peak = bars.maxByOrNull { it.duration }
            tvPeak.text = peak?.takeIf { it.duration > 0 }?.let {
                val label = if (period == ReadStatisticsPeriod.ALL)
                    activity.getString(R.string.read_statistics_year_period, it.label.toInt())
                else activity.getString(R.string.read_statistics_month_period, year, it.label.toInt())
                activity.getString(R.string.read_statistics_peak, label, duration(it.duration))
            }.orEmpty()
        }
    }

    /** 趋势选中后直接列出该年或该月有阅读时长的书籍。 */
    private fun renderTrendBooks(prefix: String) {
        header.trendBooks.removeAllViews()
        val books = snapshot.booksForDatePrefix(prefix)
        header.trendBooks.isVisible = books.isNotEmpty()
        if (books.isEmpty()) return
        books.forEachIndexed { index, record ->
            val row = ItemReadStatisticsBinding.inflate(activity.layoutInflater, header.trendBooks, false)
            bindBook(row, record, index, books.first().readTime,
                readWordsSpeed(record.readWords, record.readTime))
            bindBookActions(row, record)
            header.trendBooks.addView(row.root)
        }
    }

    private fun selectTrend(offset: Int) {
        val summary = lastSummary ?: return
        if (trendBarCount <= 0) return
        selectedTrend = (selectedTrend.coerceAtLeast(0) + offset).coerceIn(0, trendBarCount - 1)
        trendBooksExpanded = true
        renderChart(summary)
    }

    private fun selectDay(offset: Int) {
        lastSummary ?: return
        val current = selectedDay?.let { LocalDate.parse(it) } ?: LocalDate.of(year, month, day)
        val target = current.plusDays(offset.toLong())
        if (target.isBefore(earliestDate()) || target.isAfter(LocalDate.now())) return
        year = target.year
        month = target.monthValue
        day = target.dayOfMonth
        selectedDay = target.toString()
        dayBooksExpanded = true
        render()
    }

    private fun hourLabel(start: Int, end: Int) =
        activity.getString(R.string.read_statistics_hour_range, start, end)

    private fun renderHourly() {
        val interval = AppConfig.readStatisticsIntervalHours
        val buckets = hourly.buckets
        // Replace the previous trend callback before handling an empty day. This
        // prevents the first tap after switching to daily mode from invoking a
        // stale monthly or yearly trend renderer.
        header.chart.onBarSelected = null
        if (buckets.isEmpty()) {
            header.chart.bars = emptyList()
            header.chart.selectedIndex = -1
            header.hourDetails.isVisible = false
            return
        }
        val peak = buckets.maxBy { it.duration }
        val selected = buckets.getOrNull(selectedHour / interval)
            ?.takeIf { selectedHour in 0..23 }
        if (selected == null) selectedHour = -1
        with(header) {
            tvTrendTitle.setText(R.string.read_statistics_hourly)
            hourInterval.text = activity.getString(R.string.read_statistics_interval, interval)
            chart.bars = buckets.map { ReadStatisticsBar(it.startHour.toString().padStart(2, '0'), it.duration) }
            chart.onBarSelected = { value ->
                // 日度柱图只允许留在时段分布，避免首次点击沿用趋势图状态。
                if (!chartUsesHours) {
                    showHours = true
                    render()
                } else {
                    showHours = true
                    val hour = buckets[value].startHour
                    if (selectedHour == hour) {
                        selectedHour = -1
                    } else {
                        selectedHour = hour
                        hourBooksExpanded = true
                    }
                    renderHourly()
                }
            }
            chart.selectedIndex = if (selected == null) -1 else (selectedHour / interval)
            tvPeak.text = if (peak.duration > 0) activity.getString(
                R.string.read_statistics_peak,
                hourLabel(peak.startHour, peak.endHour), duration(peak.duration),
            ) else activity.getString(R.string.read_statistics_hour_empty)
            previousHour.isVisible = selected != null
            nextHour.isVisible = selected != null
            hourDivider.isVisible = selected != null
            hourDetails.isVisible = selected != null
            toggleHourBooks.isVisible = selected != null
            // 选中后默认展开该时段的书籍列表，点把手可收起
            hourBooks.isVisible = selected != null && hourBooksExpanded
            if (selected == null) {
                tvSelectedHour.text = ""
                hourBooks.removeAllViews()
                return@with
            }
            val selectedWordDuration = selected.books.filter { it.readWords > 0 }.sumOf { it.readTime }
            val hourRange = hourLabel(selected.startHour, selected.endHour)
            val hourDetails = activity.getString(
                R.string.read_statistics_hour_detail,
                wordCount(selected.words),
                speed(readWordsSpeed(selected.words, selectedWordDuration)),
            )
            tvSelectedHour.text = SpannableStringBuilder(
                activity.getString(R.string.read_statistics_hour_detail, hourRange, duration(selected.duration))
            ).apply {
                append("\n")
                val detailsStart = length
                append(hourDetails)
                setSpan(RelativeSizeSpan(.86f), detailsStart, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(contentSecondary), detailsStart, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            previousHour.isEnabled = (selectedHour / interval) > 0
            nextHour.isEnabled = (selectedHour / interval) < buckets.lastIndex
            toggleHourBooks.contentDescription = activity.getString(
                if (hourBooksExpanded) R.string.read_statistics_collapse_hour_books
                else R.string.read_statistics_expand_hour_books
            )
            hourBooks.removeAllViews()
            if (!hourBooksExpanded) return@with
            if (selected.books.isEmpty()) {
                hourBooks.addView(TextView(activity).apply {
                    setText(R.string.read_statistics_hour_empty)
                    setTextColor(contentSecondary)
                    setPadding(0, 8.dpToPx(), 0, 8.dpToPx())
                })
            } else selected.books.forEachIndexed { rank, record ->
                val row = ItemReadStatisticsBinding.inflate(activity.layoutInflater, hourBooks, false)
                bindBook(row, record, rank, selected.books.first().readTime,
                    readWordsSpeed(record.readWords, record.readTime))
                bindBookActions(row, record)
                hourBooks.addView(row.root)
            }
        }
    }

    private fun selectHour(offset: Int) {
        if (hourly.buckets.isEmpty()) return
        val interval = AppConfig.readStatisticsIntervalHours
        selectedHour = ((selectedHour / interval + offset).coerceIn(hourly.buckets.indices)) * interval
        hourBooksExpanded = true
        renderHourly()
    }

    private fun showIntervalPicker() {
        val intervals = listOf(1, 2, 3, 4, 6, 8, 12, 24)
        val labels = intervals.map { activity.getString(R.string.read_statistics_interval, it) } +
            activity.getString(R.string.read_statistics_interval_custom)
        activity.alert(R.string.read_statistics_interval_title) {
            singleChoiceItems(labels.toTypedArray(), intervals.indexOf(AppConfig.readStatisticsIntervalHours)) { dialog, index ->
                dialog.dismiss()
                if (index < intervals.size) {
                    AppConfig.readStatisticsIntervalHours = intervals[index]
                    resetSelection()
                    render()
                } else showCustomInterval()
            }
            cancelButton()
        }
    }

    private fun showCustomInterval() {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(AppConfig.readStatisticsIntervalHours.toString())
            contentDescription = activity.getString(R.string.read_statistics_interval_invalid)
            setPadding(20.dpToPx(), 12.dpToPx(), 20.dpToPx(), 12.dpToPx())
        }
        val dialog = activity.alert(R.string.read_statistics_interval_title) {
            customView { input }
            okButton()
            cancelButton()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().toIntOrNull()
            if (value == null || value !in 1..24) {
                input.error = activity.getString(R.string.read_statistics_interval_invalid)
            } else {
                AppConfig.readStatisticsIntervalHours = value
                dialog.dismiss()
                resetSelection()
                render()
            }
        }
    }

    private fun renderCalendar(summary: ReadStatisticsSummary) {
        val grid = header.calendarGrid
        grid.removeAllViews()
        val selectedMonth = YearMonth.of(year, month)
        if (selectedDay?.startsWith("$selectedMonth-") == false) selectedDay = null
        fun addCell(view: View, height: Int) {
            grid.addView(view, GridLayout.LayoutParams().apply {
                width = 0
                this.height = height.dpToPx()
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            })
        }
        activity.resources.getStringArray(R.array.read_statistics_weekdays).forEach { day ->
            addCell(TextView(activity).apply {
                text = day
                gravity = Gravity.CENTER
                setTextColor(contentSecondary)
                textSize = 12f
            }, 32)
        }
        repeat(selectedMonth.atDay(1).dayOfWeek.value - 1) { addCell(View(activity), 44) }
        val max = summary.days.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        for (day in 1..selectedMonth.lengthOfMonth()) {
            val date = selectedMonth.atDay(day)
            val key = date.toString()
            val elapsed = summary.days[key] ?: 0L
            addCell(AppCompatButton(activity).apply {
                text = day.toString()
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                isEnabled = date <= LocalDate.now()
                isSelected = key == selectedDay
                setTextColor(if (isEnabled) contentPrimary else contentSecondary)
                alpha = if (isEnabled) 1f else .35f
                val strength = if (elapsed <= 0) .03f else .15f + .50f * elapsed.toFloat() / max
                background = rounded(ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, strength), key == selectedDay)
                contentDescription = activity.getString(R.string.read_statistics_day_accessibility, key, duration(elapsed))
                setOnClickListener {
                    if (selectedDay == key) {
                        selectedDay = null
                    } else {
                        selectedDay = key
                        dayBooksExpanded = true
                    }
                    renderCalendar(summary)
                }
            }, 44)
        }
        val peakDay = summary.days.maxByOrNull { it.value }?.takeIf { it.value > 0 }
        header.tvCalendarPeak.text = peakDay?.let { (date, value) ->
            val parsed = LocalDate.parse(date)
            activity.getString(
                R.string.read_statistics_peak,
                activity.getString(R.string.read_statistics_month_day, parsed.monthValue, parsed.dayOfMonth),
                duration(value),
            )
        }.orEmpty()
        header.dayBooks.removeAllViews()
        val day = selectedDay
        header.selectedDayPanel.isVisible = day != null
        // 日历详情只展示日期、时长、字数和速度，不再显示书籍数量
        header.dayRankHeader.isVisible = false
        header.toggleDayBooks.isVisible = day != null
        // 选中日期后默认展开当天书籍列表，点把手可收起
        header.dayBooks.isVisible = day != null && dayBooksExpanded
        if (day == null) {
            header.tvSelectedDay.text = ""
            return
        }
        val dayBooks = snapshot.booksForDay(day)
        val books = if (qualifiedOnly())
            dayBooks.visibleReadStatisticsBooks(AppConfig.readStatisticsDayMinimum) else dayBooks
        val parsed = LocalDate.parse(day)
        header.tvSelectedDay.text = detailText(
            activity.getString(R.string.read_statistics_month_day, parsed.monthValue, parsed.dayOfMonth),
            summary.days[day] ?: books.sumOf { it.readTime },
            summary.dayWords[day] ?: 0L,
            summary.dayWordDurations[day] ?: 0L,
        )
        header.previousDay.isEnabled = parsed > earliestDate()
        header.nextDay.isEnabled = parsed < LocalDate.now()
        header.toggleDayBooks.contentDescription = activity.getString(
            if (dayBooksExpanded) R.string.read_statistics_collapse_day_books
            else R.string.read_statistics_expand_day_books
        )
        if (!dayBooksExpanded) return
        if (books.isEmpty()) {
            header.dayBooks.addView(TextView(activity).apply {
                setText(if (dayBooks.isEmpty()) R.string.read_statistics_day_empty
                    else R.string.read_statistics_filtered_empty)
                setTextColor(contentSecondary)
                setPadding(0, 16.dpToPx(), 0, 8.dpToPx())
            })
        } else books.forEachIndexed { index, record ->
            val row = ItemReadStatisticsBinding.inflate(activity.layoutInflater, header.dayBooks, false)
            bindBook(row, record, index, books.first().readTime,
                readWordsSpeed(record.readWords, record.readTime))
            bindBookActions(row, record)
            header.dayBooks.addView(row.root)
        }
    }

    private fun rounded(color: Int, selected: Boolean = false, radius: Int = 12) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.dpToPx().toFloat()
        if (selected) setStroke(2.dpToPx(), activity.accentColor) else setStroke(2.dpToPx(), Color.TRANSPARENT)
    }

    internal fun bindBook(
        row: ItemReadStatisticsBinding,
        item: ReadRecordShow,
        index: Int,
        maximum: Long,
        bookSpeed: Long = 0L,
    ) {
        row.tvRank.text = (index + 1).toString()
        row.divider.isVisible = index > 0
        row.tvBookName.text = item.bookName
        row.tvAuthor.text = item.displayAuthor.ifBlank { activity.getString(R.string.read_record_no_author) }
        // 排行指标保持一行小字，放不下时可左右滑动查看；复用列表项时回到起始位置
        row.readingTimeScroll.scrollTo(0, 0)
        row.tvReadingTime.text = if (bookSpeed > 0L) {
            activity.getString(R.string.read_statistics_book_metrics_speed,
                duration(item.readTime), wordCount(item.readWords), speed(bookSpeed))
        } else {
            activity.getString(R.string.read_statistics_book_metrics,
                duration(item.readTime), wordCount(item.readWords))
        }
        row.progress.progress = (1000.0 * item.readTime / maximum.coerceAtLeast(1)).toInt()
        row.progress.progressTintList = ColorStateList.valueOf(activity.accentColor)
        activity.loadReadRecordCover(row.ivCover, item, bookshelf[item.bookName to item.author])
    }

    /** 只在封面上响应：点击继续阅读，长按删除这本书的阅读记录。 */
    fun bindBookActions(row: ItemReadStatisticsBinding, item: ReadRecordShow) {
        row.ivCover.contentDescription = item.bookName
        row.ivCover.setOnClickListener { activity.openRecordedBook(item) }
        row.ivCover.setOnLongClickListener {
            deleteRecordDialog(item)
            true
        }
    }

    fun deleteRecordDialog(item: ReadRecordShow) {
        activity.alert(R.string.delete) {
            val author = item.displayAuthor.ifBlank { activity.getString(R.string.read_record_no_author) }
            setMessage(activity.getString(R.string.sure_del_any, "${item.bookName} · $author"))
            yesButton {
                activity.lifecycleScope.launch {
                    withContext(IO) {
                        appDb.readRecordDao.deleteByBook(item.bookName, item.author)
                        ReadRecordCoverCache.prune()
                    }
                    reload()
                }
            }
            noButton()
        }
    }

    internal fun bookSpeed(item: ReadRecordShow): Long = bookSpeeds[item.bookName to item.author] ?: 0L

    fun showRankingSettings() {
        val settings = DialogReadStatisticsRankingBinding.inflate(activity.layoutInflater)
        val rows = listOf(settings.dayMinimum, settings.monthMinimum, settings.yearMinimum, settings.allMinimum)
        val labels = listOf(R.string.read_statistics_day_minimum, R.string.read_statistics_month_minimum,
            R.string.read_statistics_year_minimum, R.string.read_statistics_all_minimum)
        val keys = listOf("readStatisticsDayMinimum", "readStatisticsMonthMinimum",
            "readStatisticsYearMinimum", "readStatisticsAllMinimum")
        val values = listOf(AppConfig.readStatisticsDayMinimum, AppConfig.readStatisticsMonthMinimum,
            AppConfig.readStatisticsYearMinimum, AppConfig.readStatisticsAllMinimum)
        val units = listOf(R.string.read_statistics_hour_unit, R.string.read_statistics_minute_unit,
            R.string.read_statistics_second_unit)
        rows.forEachIndexed { index, row ->
            row.label.setText(labels[index])
            ViewCompat.setAccessibilityHeading(row.label, true)
            val parts = listOf(values[index] / 3_600_000, values[index] / 60_000 % 60, values[index] / 1_000 % 60)
            listOf(row.hours, row.minutes, row.seconds).forEachIndexed { part, field ->
                field.setText(parts[part].toString())
                field.contentDescription = activity.getString(R.string.read_statistics_minimum_accessibility,
                    activity.getString(labels[index]), activity.getString(units[part]))
                field.backgroundTintList = null
                field.background = InsetDrawable(StateListDrawable().apply {
                    fun box(focused: Boolean) = GradientDrawable().apply {
                        cornerRadius = 8.dpToPx().toFloat()
                        setColor(ColorUtils.blendColors(activity.backgroundColor, activity.accentColor, .03f))
                        setStroke(1.dpToPx(), if (focused) activity.accentColor
                        else ColorUtils.blendColors(activity.backgroundColor, contentSecondary, .35f))
                    }
                    addState(intArrayOf(android.R.attr.state_focused), box(true))
                    addState(intArrayOf(), box(false))
                }, 0, 4.dpToPx(), 0, 4.dpToPx())
                field.doAfterTextChanged { row.error.isVisible = false }
            }
        }
        val dialog = activity.alert(R.string.read_statistics_ranking_settings) {
            customView { settings.root }
            okButton()
            cancelButton()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val durations = rows.mapIndexed { index, row ->
                readStatisticsMinimumMillis(row.hours.text.toString(), row.minutes.text.toString(),
                    row.seconds.text.toString()).also { value ->
                    row.error.isVisible = value == null
                    row.error.setText(R.string.read_statistics_minimum_invalid)
                }?.let { value ->
                    // Preserve any subsecond remainder in an existing preference left unchanged.
                    if (value == values[index] / 1_000 * 1_000) values[index] else value
                }
            }
            val invalid = durations.indexOfFirst { it == null }
            if (invalid >= 0) {
                rows[invalid].error.post {
                    val error = rows[invalid].error
                    error.requestRectangleOnScreen(Rect(0, 0, error.width, error.height))
                }
                return@setOnClickListener
            }
            activity.defaultSharedPreferences.edit().apply {
                keys.forEachIndexed { index, key -> putLong(key, checkNotNull(durations[index])) }
            }.apply()
            dialog.dismiss()
            render()
        }
    }

    fun showHelp() {
        val qualifiedOnly = qualifiedOnly()
        val coverage = snapshot.hourlySummary(period, year, month,
            if (qualifiedOnly) statisticsMinimum() else 0, day)
        val scope = activity.getString(if (qualifiedOnly)
            R.string.read_statistics_scope_qualified else R.string.read_statistics_scope_all)
        activity.alert(R.string.read_statistics_help) {
            setMessage(activity.getString(R.string.read_statistics_coverage, earliestDate().toString()) +
                "\n\n" + activity.getString(R.string.read_statistics_scope_explanation) +
                "\n\n" + activity.getString(R.string.read_statistics_hour_coverage_title, header.tvPeriod.text, scope) +
                "\n" + activity.getString(R.string.read_statistics_hour_coverage,
                    duration(coverage.duration), duration(coverage.unassignedDuration)) +
                "\n\n" + activity.getString(R.string.read_statistics_hour_help))
            okButton()
        }
    }
}

