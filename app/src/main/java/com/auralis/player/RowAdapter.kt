package com.auralis.player

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** One entry in the list: a song, or an album / artist / folder / playlist card. */
data class Row(
    val title: String,
    val sub: String,
    val artTrack: Track?,
    val trackId: Long?,
    val onClick: () -> Unit,
    val onLongClick: (() -> Unit)? = null
)

class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {

    private var items: List<Row> = emptyList()
    private var playingId: Long? = null
    private var isPlaying = false
    private var selectionMode = false
    private var selected: Set<Long> = emptySet()

    /** true = big square cards (albums / artists / folders / playlists), false = compact rows. */
    var grid = false

    fun submit(list: List<Row>) {
        items = list
        notifyDataSetChanged()
    }

    fun setPlaying(id: Long?, playing: Boolean) {
        if (id == playingId && playing == isPlaying) return
        playingId = id
        isPlaying = playing
        if (items.isNotEmpty()) notifyItemRangeChanged(0, items.size, "state")
    }

    fun setSelection(mode: Boolean, ids: Set<Long>) {
        selectionMode = mode
        selected = ids
        if (items.isNotEmpty()) notifyItemRangeChanged(0, items.size, "state")
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val art: ImageView = v.findViewById(R.id.rowArt)
        val title: TextView = v.findViewById(R.id.rowTitle)
        val sub: TextView = v.findViewById(R.id.rowSub)
        val eq: VisualizerView? = v.findViewById(R.id.rowEq)
        val check: TextView? = v.findViewById(R.id.rowCheck)
    }

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (viewType == 1) R.layout.item_card else R.layout.item_row
        return VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = items[position]
        holder.title.text = r.title
        holder.sub.text = r.sub
        ArtLoader.load(holder.itemView.context, r.artTrack, holder.art, 160)
        holder.itemView.setOnClickListener { r.onClick() }
        val long = r.onLongClick
        if (long != null) {
            holder.itemView.setOnLongClickListener { long(); true }
        } else {
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.isLongClickable = false
        }
        bindState(holder, r)
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindState(holder, items[position])
        }
    }

    private fun bindState(holder: VH, r: Row) {
        val id = r.trackId
        val current = id != null && id == playingId
        val isSelected = id != null && selected.contains(id)
        holder.title.setTextColor(if (current) Color.parseColor("#FF3D8B") else Color.WHITE)
        if (holder.check != null) {
            holder.itemView.setBackgroundColor(
                if (isSelected) Color.parseColor("#33FF3D8B") else Color.TRANSPARENT
            )
        }
        holder.eq?.let {
            it.barCount = 4
            it.visibility = if (current && !selectionMode) View.VISIBLE else View.GONE
            it.active = current && isPlaying
        }
        holder.check?.let {
            if (selectionMode && id != null) {
                it.visibility = View.VISIBLE
                it.setBackgroundResource(if (isSelected) R.drawable.bg_check_on else R.drawable.bg_check_off)
                it.text = if (isSelected) "✓" else ""
            } else {
                it.visibility = View.GONE
            }
        }
    }

    override fun getItemCount() = items.size

    companion object {
        fun format(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
