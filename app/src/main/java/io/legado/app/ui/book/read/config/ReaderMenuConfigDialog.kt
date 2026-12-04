package io.legado.app.ui.book.read.config

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.databinding.DialogRecyclerViewBinding
import io.legado.app.databinding.ItemTextSelectMenuConfigBinding
import io.legado.app.help.ReaderMenuConfig
import io.legado.app.lib.theme.primaryColor
import io.legado.app.ui.book.read.ReaderBarItem
import io.legado.app.ui.book.read.ReaderMenuItem
import io.legado.app.ui.book.read.loadReaderMenuConfig
import io.legado.app.ui.book.read.saveReaderMenuConfig
import io.legado.app.ui.widget.recycler.ItemTouchCallback
import io.legado.app.ui.widget.recycler.VerticalDivider
import io.legado.app.ui.widget.popupActionMenu
import io.legado.app.utils.applyTint
import io.legado.app.utils.gone
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible

/** Configure overflow actions and both reader action bars in one place. */
class ReaderMenuConfigDialog : BaseDialogFragment(R.layout.dialog_recycler_view),
    Toolbar.OnMenuItemClickListener {

    private val binding by viewBinding(DialogRecyclerViewBinding::bind)
    private val adapter by lazy { MenuAdapter(requireContext()) }
    private lateinit var itemTouchHelper: ItemTouchHelper

    override fun onStart() {
        super.onStart()
        setLayout(0.9f, 0.9f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.toolBar.setBackgroundColor(primaryColor)
        binding.toolBar.setTitle(R.string.reader_menu_config)
        binding.toolBar.setOnMenuItemClickListener(this)
        binding.toolBar.inflateMenu(R.menu.reader_menu_config)
        binding.toolBar.menu.applyTint(requireContext())
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.addItemDecoration(VerticalDivider(requireContext()))
        binding.recyclerView.adapter = adapter
        itemTouchHelper = ItemTouchHelper(ItemTouchCallback(adapter).apply { isCanDrag = false })
        itemTouchHelper.attachToRecyclerView(binding.recyclerView)
        initData()
    }

    private fun initData() {
        val config = loadReaderMenuConfig(requireContext()).normalized()
        adapter.setItems(rowsOf(config))
    }

    override fun onMenuItemClick(item: MenuItem?): Boolean {
        when (item?.itemId) {
            R.id.menu_reader_select_all -> adapter.moveOverflowItemsTo(ZONE_OVERFLOW_PRIMARY)
            R.id.menu_reader_select_none -> adapter.moveOverflowItemsTo(ZONE_OVERFLOW_MORE)
            R.id.menu_reader_reset -> {
                adapter.setItems(rowsOf(ReaderMenuConfig.default()))
                adapter.persist()
            }
        }
        return true
    }

    private fun rowsOf(config: ReaderMenuConfig): List<Row> = buildList {
        addZone(ZONE_OVERFLOW_PRIMARY, config.primary.mapNotNull { key ->
            ReaderMenuItem.byKey[key]?.let { Entry(it.key, it.titleRes, ZONE_OVERFLOW_PRIMARY) }
        })
        addZone(ZONE_OVERFLOW_MORE, config.more.mapNotNull { key ->
            ReaderMenuItem.byKey[key]?.let { Entry(it.key, it.titleRes, ZONE_OVERFLOW_MORE) }
        })
        addZone(ZONE_TOP, config.top.mapNotNull { key ->
            ReaderBarItem.byKey[key]?.let { Entry(it.key, it.titleRes, ZONE_TOP) }
        })
        addZone(ZONE_BOTTOM, config.bottom.mapNotNull { key ->
            ReaderBarItem.byKey[key]?.let { Entry(it.key, it.titleRes, ZONE_BOTTOM) }
        })
        addZone(ZONE_HIDDEN, config.hidden.mapNotNull { key ->
            ReaderBarItem.byKey[key]?.let { Entry(it.key, it.titleRes, ZONE_HIDDEN) }
        })
    }

    private fun MutableList<Row>.addZone(zone: Int, entries: List<Entry>) {
        add(Divider(zone))
        addAll(entries)
    }

    private fun splitZones(): Array<MutableList<Entry>> {
        val zones = Array(5) { mutableListOf<Entry>() }
        adapter.getItems().forEach { row ->
            if (row is Entry) zones[row.zone].add(row)
        }
        return zones
    }

    private fun moveAcrossDivider(position: Int) {
        val entry = adapter.getItem(position) as? Entry ?: return
        val zones = splitZones()
        val target = when (entry.zone) {
            ZONE_OVERFLOW_PRIMARY -> ZONE_OVERFLOW_MORE
            ZONE_OVERFLOW_MORE -> ZONE_OVERFLOW_PRIMARY
            ZONE_TOP -> ZONE_BOTTOM
            ZONE_BOTTOM -> ZONE_HIDDEN
            else -> ZONE_TOP
        }
        zones[entry.zone].removeAll { it.key == entry.key }
        zones[target].add(entry.copy(zone = target))
        val config = configFromZones(zones)
        adapter.setItems(rowsOf(config))
        adapter.persist()
    }

    private fun moveBarEntry(position: Int, target: Int) {
        val entry = adapter.getItem(position) as? Entry ?: return
        if (entry.zone !in ZONE_TOP..ZONE_HIDDEN || entry.zone == target) return
        val zones = splitZones()
        zones[entry.zone].removeAll { it.key == entry.key }
        zones[target].add(entry.copy(zone = target))
        adapter.setItems(rowsOf(configFromZones(zones)))
        adapter.persist()
    }

    private fun configFromZones(zones: Array<MutableList<Entry>>): ReaderMenuConfig {
        val current = loadReaderMenuConfig(requireContext())
        return current.copy(
            primary = zones[ZONE_OVERFLOW_PRIMARY].map { it.key },
            more = zones[ZONE_OVERFLOW_MORE].map { it.key },
            top = zones[ZONE_TOP].map { it.key },
            bottom = zones[ZONE_BOTTOM].map { it.key },
            hidden = zones[ZONE_HIDDEN].map { it.key }
        )
    }

    private fun persist() {
        saveReaderMenuConfig(requireContext(), configFromZones(splitZones()))
        (activity as? io.legado.app.ui.book.read.ReadBookActivity)?.refreshReaderMenu()
    }

    private sealed interface Row
    private data class Entry(val key: String, val titleRes: Int, val zone: Int) : Row
    private data class Divider(val zone: Int) : Row

    @SuppressLint("ClickableViewAccessibility")
    private inner class MenuAdapter(context: Context) :
        RecyclerAdapter<Row, ItemTextSelectMenuConfigBinding>(context),
        ItemTouchCallback.Callback {

        override fun getViewBinding(parent: ViewGroup): ItemTextSelectMenuConfigBinding =
            ItemTextSelectMenuConfigBinding.inflate(inflater, parent, false)

        override fun convert(
            holder: ItemViewHolder,
            binding: ItemTextSelectMenuConfigBinding,
            item: Row,
            payloads: MutableList<Any>
        ) {
            when (item) {
                is Divider -> {
                    binding.llEntry.gone()
                    binding.tvSection.visible()
                    binding.tvSection.setText(
                        when (item.zone) {
                            ZONE_OVERFLOW_PRIMARY -> R.string.reader_menu_zone_primary
                            ZONE_OVERFLOW_MORE -> R.string.reader_menu_zone_more
                            ZONE_TOP -> R.string.reader_bar_zone_top
                            ZONE_BOTTOM -> R.string.reader_bar_zone_bottom
                            else -> R.string.reader_bar_zone_hidden
                        }
                    )
                }
                is Entry -> {
                    binding.tvSection.gone()
                    binding.llEntry.visible()
                    binding.tvTitle.setText(item.titleRes)
                    val targetRes = when (item.zone) {
                        ZONE_OVERFLOW_PRIMARY -> R.string.reader_menu_move_more
                        ZONE_OVERFLOW_MORE -> R.string.reader_menu_move_primary
                        else -> R.string.reader_bar_choose_zone
                    }
                    binding.ivMove.contentDescription = context.getString(targetRes)
                    binding.ivMove.setImageResource(
                        if (item.zone == ZONE_OVERFLOW_MORE || item.zone >= ZONE_BOTTOM) {
                            R.drawable.ic_arrow_drop_up
                        } else R.drawable.ic_arrow_drop_down
                    )
                }
            }
        }

        override fun registerListener(holder: ItemViewHolder, binding: ItemTextSelectMenuConfigBinding) {
            binding.ivMove.setOnClickListener {
                val position = holder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val entry = getItem(position) as? Entry ?: return@setOnClickListener
                if (entry.zone < ZONE_TOP) {
                    moveAcrossDivider(position)
                } else {
                    popupActionMenu(context) {
                        item(context.getString(R.string.reader_bar_zone_top), "top",
                            entry.zone != ZONE_TOP)
                        item(context.getString(R.string.reader_bar_zone_bottom), "bottom",
                            entry.zone != ZONE_BOTTOM)
                        item(context.getString(R.string.reader_bar_zone_hidden), "hidden",
                            entry.zone != ZONE_HIDDEN)
                    }.show(binding.ivMove) { target ->
                        moveBarEntry(
                            position,
                            when (target) {
                                "top" -> ZONE_TOP
                                "bottom" -> ZONE_BOTTOM
                                else -> ZONE_HIDDEN
                            }
                        )
                    }
                }
            }
            binding.ivDrag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) itemTouchHelper.startDrag(holder)
                false
            }
        }

        override fun swap(srcPosition: Int, targetPosition: Int): Boolean {
            val source = getItem(srcPosition) as? Entry ?: return false
            val target = getItem(targetPosition) as? Entry ?: return false
            if (source.zone != target.zone) return false
            swapItem(srcPosition, targetPosition)
            return true
        }

        override fun onClearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.onClearView(recyclerView, viewHolder)
            persist()
        }

        fun persist() = this@ReaderMenuConfigDialog.persist()

        fun moveOverflowItemsTo(target: Int) {
            val zones = splitZones()
            val merged = (zones[ZONE_OVERFLOW_PRIMARY] + zones[ZONE_OVERFLOW_MORE])
                .map { it.copy(zone = target) }
            zones[ZONE_OVERFLOW_PRIMARY].clear()
            zones[ZONE_OVERFLOW_MORE].clear()
            zones[target].addAll(merged)
            setItems(rowsOf(configFromZones(zones)))
            persist()
        }
    }

    companion object {
        private const val ZONE_OVERFLOW_PRIMARY = 0
        private const val ZONE_OVERFLOW_MORE = 1
        private const val ZONE_TOP = 2
        private const val ZONE_BOTTOM = 3
        private const val ZONE_HIDDEN = 4
    }
}
