package com.example.musicapp.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ItemSongBinding
import com.example.musicapp.formatTime

class SongAdapter(private val onClick: (List<Song>, Int) -> Unit) :
    RecyclerView.Adapter<SongAdapter.VH>() {

    private var items: List<Song> = emptyList()

    fun submit(list: List<Song>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(val b: ItemSongBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val s = items[position]
        h.b.title.text = s.title
        h.b.artist.text = "By ${s.artist} · ${formatTime(s.duration * 1000L)}"
        Glide.with(h.b.cover).load(s.imageUrl).placeholder(R.drawable.bg_placeholder).into(h.b.cover)
        val click = { _: android.view.View -> onClick(items, h.bindingAdapterPosition) }
        h.b.root.setOnClickListener(click)
        h.b.play.setOnClickListener(click)
    }
}
