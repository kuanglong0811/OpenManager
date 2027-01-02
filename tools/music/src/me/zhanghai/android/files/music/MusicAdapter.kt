/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import kotlin.math.abs

internal class Button(val icon: MusicIcon?, val label: String, val onClick: () -> Unit)

/** What the list shows. [look] is all that is seen of it: with the same one, nothing is drawn again. */
internal sealed class Row(val look: Any) {
    /** [start] is an arrow before the text. */
    class Title(val text: String, val button: Button?, val start: Button? = null) : Row(listOf(text, button?.label, start?.label))
    class Header(val text: String, val button: Button?) : Row(listOf(text, button?.label))
    class Top(val title: String, val subtitle: String, val coverUrl: String?) : Row(listOf(title, subtitle, coverUrl))
    class Buttons(val buttons: List<Button>) : Row(buttons.map { it.label })
    class Entry(val item: Item, val among: List<Item>, val isStored: Boolean) : Row(listOf(item.kind, item.id, item.title, item.subtitle, item.coverUrl, isStored))
    class Cards(val items: List<Item>) : Row(items)

    /** Songs in columns of a few, side by side. */
    class Columns(val entries: List<Entry>) : Row(entries.map { it.look }) {
        companion object {
            const val HEIGHT = 4

            /** One under the other when they fit in a column. */
            fun of(entries: List<Entry>): List<Row> = if (entries.size > HEIGHT) listOf(Columns(entries)) else entries
        }
    }
    class Link(val icon: MusicIcon, val title: String, val detail: String, val onClick: () -> Unit) : Row(listOf(icon, title, detail))
    class Check(val title: String, val detail: String, val isOn: Boolean, val onChanged: (Boolean) -> Unit) : Row(listOf(title, detail, isOn))
    class Choices(val labels: List<String>, val selected: Int, val onChosen: (Int) -> Unit) : Row(listOf(labels, selected))
    class Message(val text: String, val button: Button?, val other: Button? = null) : Row(listOf(text, button?.label, other?.label))
    object Loading : Row("loading")
}

/** Draws each [Row]. The clicks ask for the row of that moment, so that old views can stay. */
internal class MusicAdapter(private val views: MusicViews, private val listener: Listener) : RecyclerView.Adapter<MusicAdapter.Holder>() {
    interface Listener {
        fun onItem(item: Item, among: List<Item>)
        fun onMenu(item: Item)

        /** The last rows are seen. More than once: also while more are being asked for. */
        fun onEnd()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view)

    private var rows: List<Row> = emptyList()
    private var list: RecyclerView? = null
    private val cardPool = RecyclerView.RecycledViewPool()
    private val columnPool = RecyclerView.RecycledViewPool()

    /** How far each of the [Row.Columns] was moved, by its first song. */
    private val columnsAt = HashMap<String, Parcelable>()

    var playingId: String? = null
        set(value) {
            if (field == value) return
            val old = field
            field = value
            rows.forEachIndexed { i, row ->
                if (row is Row.Columns || row is Row.Entry && (row.item.id == old || row.item.id == value)) notifyItemChanged(i, PLAYING)
            }
        }

    /** Only what changed is drawn: more songs at the end leave those above as they are. */
    fun submit(new: List<Row>) {
        val old = rows
        val shorter = minOf(old.size, new.size)
        var start = 0
        while (start < shorter && isSame(old[start], new[start])) start++
        var end = 0
        while (end < shorter - start && isSame(old[old.size - 1 - end], new[new.size - 1 - end])) end++
        rows = new
        val removed = old.size - start - end
        val added = new.size - start - end
        val changed = minOf(removed, added)
        if (changed > 0) notifyItemRangeChanged(start, changed)
        if (removed > changed) notifyItemRangeRemoved(start + changed, removed - changed)
        if (added > changed) notifyItemRangeInserted(start + changed, added - changed)
        list?.post(::checkEnd)
    }

    private fun isSame(a: Row, b: Row) = a === b || a.javaClass == b.javaClass && a.look == b.look

    override fun onAttachedToRecyclerView(view: RecyclerView) {
        list = view
        view.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0) checkEnd()
            }
        })
    }

    override fun onDetachedFromRecyclerView(view: RecyclerView) {
        list = null
    }

    private fun checkEnd() {
        val last = (list?.layoutManager as? LinearLayoutManager)?.findLastVisibleItemPosition() ?: return
        if (last >= rows.size - 8) list?.post { listener.onEnd() }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (val row = rows[position]) {
        is Row.Title -> 0
        is Row.Header -> 1
        is Row.Top -> 2
        // The number of them does not change in a view.
        is Row.Buttons -> 100 + row.buttons.size
        is Row.Entry -> 3
        is Row.Cards -> 4
        is Row.Link -> 5
        is Row.Check -> 6
        is Row.Choices -> 7
        is Row.Message -> 8
        is Row.Loading -> 9
        is Row.Columns -> 10
    }

    private inline fun <reified T : Row> Holder.row(): T? = rows.getOrNull(bindingAdapterPosition) as? T

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
        val view = when (type) {
            0 -> heading(22f, views.palette.textPrimary, 14).apply {
                addView(views.iconButton(MusicIcon.OUT, "") {}, 0, LinearLayout.LayoutParams(views.dp(40), views.dp(40)))
            }
            1 -> heading(16f, views.palette.accentColor, 18)
            2 -> top()
            3 -> entry(56, 48)
            10 -> columns()
            4 -> RecyclerView(views.activity).apply {
                layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false).apply { recycleChildrenOnDetach = true }
                setRecycledViewPool(cardPool)
                setPadding(views.dp(8), 0, views.dp(8), 0)
                clipToPadding = false
                adapter = CardAdapter()
            }
            5 -> entry(56, 24)
            6 -> check()
            7 -> HorizontalScrollView(views.activity).apply {
                isHorizontalScrollBarEnabled = false
                addView(LinearLayout(context).apply { setPadding(views.dp(8), views.dp(4), views.dp(8), views.dp(6)) })
            }
            8 -> message()
            9 -> FrameLayout(views.activity).apply {
                addView(ProgressBar(context), FrameLayout.LayoutParams(views.dp(36), views.dp(36), Gravity.CENTER))
                setPadding(0, views.dp(18), 0, views.dp(18))
            }
            else -> LinearLayout(views.activity).apply {
                setPadding(views.dp(12), views.dp(6), views.dp(12), views.dp(8))
                for (i in 0 until type - 100) addView(
                    views.pill(Button(null, "") {}, i == 0),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, views.dp(40)).apply { marginEnd = views.dp(8) }
                )
            }
        }
        view.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val holder = Holder(view)
        when (type) {
            3 -> listen(view) { holder.row<Row.Entry>() }
            5 -> view.setOnClickListener { holder.row<Row.Link>()?.onClick?.invoke() }
            6 -> view.setOnClickListener {
                val mark = (view as ViewGroup).getChildAt(1) as SwitchCompat
                mark.isChecked = !mark.isChecked
                holder.row<Row.Check>()?.onChanged?.invoke(mark.isChecked)
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: List<Any>) {
        val row = rows[position]
        when {
            payloads.isEmpty() -> onBindViewHolder(holder, position)
            row is Row.Entry -> mark(holder.itemView as ViewGroup, row.item)
            row is Row.Columns -> ((holder.itemView as RecyclerView).adapter as ColumnAdapter).markAll()
            else -> onBindViewHolder(holder, position)
        }
    }

    override fun onViewRecycled(holder: Holder) {
        ((holder.itemView as? RecyclerView)?.adapter as? ColumnAdapter)?.keep()
    }

    /** The clicks of a song: [row] is the one that the view shows at that moment. */
    private fun listen(view: View, row: () -> Row.Entry?) {
        view.setOnClickListener { row()?.let { listener.onItem(it.item, it.among) } }
        view.setOnLongClickListener { row()?.let { listener.onMenu(it.item) } != null }
        (view as ViewGroup).getChildAt(2).setOnClickListener { row()?.let { listener.onMenu(it.item) } }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val view = holder.itemView as ViewGroup
        when (val row = rows[position]) {
            is Row.Title -> {
                heading(holder, row.text, row.button) { (it as? Row.Title)?.button }
                start(holder, view, row.start)
            }
            is Row.Header -> heading(holder, row.text, row.button) { (it as? Row.Header)?.button }
            is Row.Top -> {
                show(view.getChildAt(0) as ImageView, row.coverUrl, 112, false)
                val texts = view.getChildAt(1) as ViewGroup
                (texts.getChildAt(0) as TextView).text = row.title
                (texts.getChildAt(1) as TextView).text = row.subtitle
            }
            is Row.Buttons -> row.buttons.forEachIndexed { i, button ->
                val pill = view.getChildAt(i) as TextView
                views.paint(pill, button, i == 0)
                pill.setOnClickListener { holder.row<Row.Buttons>()?.buttons?.getOrNull(i)?.onClick?.invoke() }
            }
            is Row.Entry -> bind(view, row)
            is Row.Columns -> ((view as RecyclerView).adapter as ColumnAdapter).submit(row.entries)
            is Row.Cards -> {
                val cards = view as RecyclerView
                (cards.adapter as CardAdapter).submit(row.items)
                cards.scrollToPosition(0)
            }
            is Row.Link -> {
                (view.getChildAt(0) as ImageView).setImageDrawable(views.icon(row.icon, views.palette.accentColor))
                texts(view, row.title, row.detail)
                view.getChildAt(2).visibility = View.GONE
            }
            is Row.Check -> {
                val texts = view.getChildAt(0) as ViewGroup
                (texts.getChildAt(0) as TextView).text = row.title
                (texts.getChildAt(1) as TextView).apply {
                    text = row.detail
                    visibility = if (row.detail.isEmpty()) View.GONE else View.VISIBLE
                }
                (view.getChildAt(1) as SwitchCompat).isChecked = row.isOn
            }
            is Row.Choices -> {
                val line = view.getChildAt(0) as LinearLayout
                line.removeAllViews()
                row.labels.forEachIndexed { i, label ->
                    line.addView(
                        views.pill(Button(null, label) { holder.row<Row.Choices>()?.onChosen?.invoke(i) }, i == row.selected).apply {
                            isSelected = i == row.selected
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, views.dp(40)).apply { marginStart = views.dp(4); marginEnd = views.dp(4) }
                    )
                }
            }
            is Row.Message -> {
                (view.getChildAt(0) as TextView).text = row.text
                val pills = view.getChildAt(1) as ViewGroup
                val pill = pills.getChildAt(0) as TextView
                pill.visibility = if (row.button == null) View.GONE else View.VISIBLE
                if (row.button != null) views.paint(pill, row.button, true)
                pill.setOnClickListener { holder.row<Row.Message>()?.button?.onClick?.invoke() }
                val other = pills.getChildAt(1) as TextView
                other.visibility = if (row.other == null) View.GONE else View.VISIBLE
                if (row.other != null) views.paint(other, row.other, false)
                other.setOnClickListener { holder.row<Row.Message>()?.other?.onClick?.invoke() }
            }
            is Row.Loading -> {}
        }
    }

    private fun bind(view: ViewGroup, row: Row.Entry) {
        show(view.getChildAt(0) as ImageView, row.item.coverUrl, 48, row.item.kind == Item.Kind.ARTIST)
        texts(view, row.item.title, listOf(row.item.subtitle, time(row.item.durationS)).filter { it.isNotEmpty() }.joinToString(" · "))
        view.getChildAt(2).visibility = if (row.item.kind == Item.Kind.SONG) View.VISIBLE else View.GONE
        stored(view, row.isStored)
        mark(view, row.item)
    }

    private fun heading(holder: Holder, text: String, button: Button?, buttonOf: (Row?) -> Button?) {
        val view = holder.itemView as ViewGroup
        // The title has the place of its arrow before them.
        (view.getChildAt(view.childCount - 2) as TextView).text = text
        val end = view.getChildAt(view.childCount - 1) as TextView
        end.visibility = if (button == null) View.GONE else View.VISIBLE
        if (button == null) return
        views.paint(end, button, false)
        end.setOnClickListener { buttonOf(rows.getOrNull(holder.bindingAdapterPosition))?.onClick?.invoke() }
    }

    private fun start(holder: Holder, view: ViewGroup, button: Button?) {
        val arrow = view.getChildAt(0)
        arrow.visibility = if (button == null) View.GONE else View.VISIBLE
        view.setPadding(views.dp(if (button == null) 16 else 4), view.paddingTop, view.paddingRight, view.paddingBottom)
        arrow.contentDescription = button?.label
        arrow.setOnClickListener { holder.row<Row.Title>()?.start?.onClick?.invoke() }
    }

    private fun texts(view: ViewGroup, title: String, detail: String) {
        val texts = view.getChildAt(1) as ViewGroup
        (texts.getChildAt(0) as TextView).text = title
        (texts.getChildAt(1) as TextView).apply {
            text = detail
            visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** With a mark, the ones that can be heard without a connection. */
    private fun stored(view: ViewGroup, isStored: Boolean) {
        val detail = (view.getChildAt(1) as ViewGroup).getChildAt(1) as TextView
        detail.setCompoundDrawablesRelativeWithIntrinsicBounds(if (isStored) views.icon(MusicIcon.STORED, views.palette.accentColor, 14) else null, null, null, null)
        detail.compoundDrawablePadding = if (isStored) views.dp(4) else 0
    }

    /** The one that is playing, in the color of the app. */
    private fun mark(view: ViewGroup, item: Item) {
        val isPlaying = item.kind == Item.Kind.SONG && item.id == playingId
        view.isSelected = isPlaying
        ((view.getChildAt(1) as ViewGroup).getChildAt(0) as TextView).setTextColor(if (isPlaying) views.palette.accentColor else views.palette.textPrimary)
    }

    /** The server makes the cover in the size it is drawn, and no more than that is downloaded. */
    private fun show(view: ImageView, url: String?, sizeDp: Int, isRound: Boolean) {
        if (view.isActivated != isRound) {
            view.isActivated = isRound
            view.invalidateOutline()
        }
        val sized = url?.let { YouTubeParser.sized(it, views.dp(sizeDp)) }
        if (view.tag == sized && sized != null && view.drawable != null) return
        view.tag = sized
        view.dispose()
        view.setImageDrawable(null)
        if (sized != null) view.load(sized)
    }

    private fun heading(size: Float, color: Int, topDp: Int) = LinearLayout(views.activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(views.dp(16), views.dp(topDp), views.dp(8), views.dp(6))
        addView(views.text(size, color, true, 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(views.pill(Button(null, "") {}, false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, views.dp(40)).apply { marginStart = views.dp(8) })
    }

    private fun column(titleSize: Float, titleLines: Int, detailLines: Int) = LinearLayout(views.activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(views.text(titleSize, views.palette.textPrimary, false, titleLines))
        addView(views.text(12.5f, lines = detailLines))
    }

    private fun top() = LinearLayout(views.activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(views.dp(16), views.dp(16), views.dp(16), views.dp(8))
        addView(views.cover(112))
        addView(column(20f, 3, 3), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = views.dp(14) })
    }

    private fun entry(heightDp: Int, coverDp: Int) = LinearLayout(views.activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = views.dp(heightDp)
        background = views.ripple()
        setPadding(views.dp(if (coverDp < 48) 20 else 16), views.dp(4), views.dp(4), views.dp(4))
        addView(if (coverDp < 48) ImageView(context).apply { layoutParams = LinearLayout.LayoutParams(views.dp(coverDp), views.dp(coverDp)) } else views.cover(coverDp))
        addView(column(15f, 1, 1), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = views.dp(if (coverDp < 48) 18 else 12)
            marginEnd = views.dp(4)
        })
        addView(views.iconButton(MusicIcon.MORE, MusicTexts.OPTIONS.get(), views.palette.textSecondary) {}, LinearLayout.LayoutParams(views.dp(44), views.dp(48)))
    }

    private fun check() = LinearLayout(views.activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = views.dp(56)
        background = views.ripple()
        setPadding(views.dp(16), views.dp(4), views.dp(16), views.dp(4))
        addView(column(15f, 2, 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // The whole row is touched.
        addView(SwitchCompat(context).apply {
            isClickable = false
            isFocusable = false
        })
    }

    private fun message() = LinearLayout(views.activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(views.dp(24), views.dp(18), views.dp(24), views.dp(18))
        addView(views.text(13.5f, lines = 6).apply { gravity = Gravity.CENTER })
        addView(LinearLayout(context).apply {
            for (isMain in listOf(true, false)) addView(
                views.pill(Button(null, "") {}, isMain),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, views.dp(40)).apply {
                    topMargin = views.dp(12)
                    marginStart = views.dp(4)
                    marginEnd = views.dp(4)
                }
            )
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** It stops with a column at the start, and the edge of the next one says that there are more. */
    private fun columns() = RecyclerView(views.activity).apply {
        layoutManager = GridLayoutManager(context, Row.Columns.HEIGHT, RecyclerView.HORIZONTAL, false).apply { recycleChildrenOnDetach = true }
        setRecycledViewPool(columnPool)
        itemAnimator = null
        adapter = ColumnAdapter()
        StartSnap().attachToRecyclerView(this)
    }

    private class StartSnap : LinearSnapHelper() {
        override fun calculateDistanceToFinalSnap(manager: RecyclerView.LayoutManager, target: View): IntArray =
            intArrayOf(distance(manager, target), 0)

        override fun findSnapView(manager: RecyclerView.LayoutManager): View? {
            // At the end the last column is whole, and the one before is cut.
            val last = (manager as? LinearLayoutManager)?.findLastCompletelyVisibleItemPosition()
            if (last != null && last == manager.itemCount - 1) return null
            return (0 until manager.childCount).mapNotNull { manager.getChildAt(it) }.minByOrNull { abs(distance(manager, it)) }
        }

        private fun distance(manager: RecyclerView.LayoutManager, view: View): Int =
            if (manager.layoutDirection == View.LAYOUT_DIRECTION_RTL) manager.getDecoratedRight(view) - manager.width else manager.getDecoratedLeft(view)
    }

    private inner class ColumnAdapter : RecyclerView.Adapter<Holder>() {
        private var entries: List<Row.Entry> = emptyList()
        private var view: RecyclerView? = null

        @Suppress("NotifyDataSetChanged")
        fun submit(new: List<Row.Entry>) {
            val isSame = entries.map { it.item.id } == new.map { it.item.id }
            if (!isSame) keep()
            entries = new
            // The same songs, and one of them is now on the phone.
            if (isSame) return notifyItemRangeChanged(0, new.size)
            notifyDataSetChanged()
            val at = columnsAt[new.first().item.id]
            if (at != null) view?.layoutManager?.onRestoreInstanceState(at) else view?.scrollToPosition(0)
        }

        /** The person finds it where they left it when it is seen again. */
        fun keep() {
            val at = view?.layoutManager?.onSaveInstanceState() ?: return
            columnsAt[entries.firstOrNull()?.item?.id ?: return] = at
        }

        fun markAll() = notifyItemRangeChanged(0, entries.size, PLAYING)

        override fun onAttachedToRecyclerView(view: RecyclerView) {
            this.view = view
        }

        override fun getItemCount(): Int = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val holder = Holder(entry(56, 48))
            // A pool gives it to any of the rows: it is asked whose it is now.
            listen(holder.itemView) { (holder.bindingAdapter as? ColumnAdapter)?.entries?.getOrNull(holder.bindingAdapterPosition) }
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: List<Any>) {
            if (payloads.isEmpty()) onBindViewHolder(holder, position) else mark(holder.itemView as ViewGroup, entries[position].item)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val screen = list?.width?.takeIf { it > 0 } ?: views.activity.resources.displayMetrics.widthPixels
            val width = minOf(screen - views.dp(40), views.dp(380))
            holder.itemView.layoutParams = RecyclerView.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            bind(holder.itemView as ViewGroup, entries[position])
        }
    }

    /** Albums, artists and lists side by side. */
    private inner class CardAdapter : RecyclerView.Adapter<Holder>() {
        private var items: List<Item> = emptyList()

        @Suppress("NotifyDataSetChanged")
        fun submit(new: List<Item>) {
            if (new === items) return
            items = new
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val view = LinearLayout(views.activity).apply {
                orientation = LinearLayout.VERTICAL
                background = views.ripple()
                setPadding(views.dp(8), views.dp(6), views.dp(8), views.dp(6))
                addView(views.cover(CARD))
                addView(column(13.5f, 2, 1), LinearLayout.LayoutParams(views.dp(CARD), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = views.dp(6) })
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            // The pool gives a card to any of the rows: it is asked whose it is now.
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val view = holder.itemView as ViewGroup
            view.setOnClickListener { listener.onItem(item, items) }
            view.setOnLongClickListener { listener.onMenu(item); true }
            show(view.getChildAt(0) as ImageView, item.coverUrl, CARD, item.kind == Item.Kind.ARTIST)
            texts(view, item.title, item.subtitle)
        }
    }

    companion object {
        private const val PLAYING = "playing"
        private const val CARD = 132

        fun time(seconds: Int): String = when {
            seconds <= 0 -> ""
            seconds < 3600 -> "%d:%02d".format(seconds / 60, seconds % 60)
            else -> "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
}
