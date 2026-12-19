package com.auralis.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** One line in the list: a song, or an album / artist / folder group. */
data class Row(
    val title: String,
    val sub: String,
    val artTrack: Track?,
    val onClick: () -> Unit
)

class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {

    private var items: List<Row> = emptyList()

    fun submit(list: List<Row>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val art: ImageView = v.findViewById(R.id.rowArt)
        val title: TextView = v.findViewById(R.id.rowTitle)
        val sub: TextView = v.findViewById(R.id.rowSub)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = items[position]
        holder.title.text = r.title
        holder.sub.text = r.sub
        ArtLoader.load(holder.itemView.context, r.artTrack, holder.art, 160)
        holder.itemView.setOnClickListener { r.onClick() }
    }

    override fun getItemCount() = items.size

    companion object {
        fun format(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
