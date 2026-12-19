package com.auralis.player

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** One entry in the list: a song, or an album / artist / folder group. */
data class Row(
    val title: String,
    val sub: String,
    val artTrack: Track?,
    val trackId: Long?,
    val onClick: () -> Unit
)

class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {

    private var items: List<Row> = emptyList()
    private var playingId: Long? = null
    private var isPlaying = false

    /** true = big square cards (albums / artists / folders), false = compact list rows. */
    var grid = false

    fun submit(list: List<Row>) {
        items = list
        notifyDataSetChanged()
    }

    fun setPlaying(id: Long?, playing: Boolean) {
        if (id == playingId && playing == isPlaying) return
        playingId = id
        isPlaying = playing
        if (items.isNotEmpty()) notifyItemRangeChanged(0, items.size, "eq")
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val art: ImageView = v.findViewById(R.id.rowArt)
        val title: TextView = v.findViewById(R.id.rowTitle)
        val sub: TextView = v.findViewById(R.id.rowSub)
        val eq: VisualizerView? = v.findViewById(R.id.rowEq)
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
        bindPlaying(holder, r)
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindPlaying(holder, items[position])
        }
    }

    private fun bindPlaying(holder: VH, r: Row) {
        val current = r.trackId != null && r.trackId == playingId
        holder.title.setTextColor(if (current) Color.parseColor("#FF3D8B") else Color.WHITE)
        holder.eq?.let {
            it.barCount = 4
            it.visibility = if (current) View.VISIBLE else View.GONE
            it.active = current && isPlaying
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
