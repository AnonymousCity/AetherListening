package com.example.musicapp.ui.main

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ItemSongBinding

class SongAdapter(
    private val onClick: (Song, Int) -> Unit,
) : ListAdapter<Song, SongAdapter.VH>(DIFF) {

    fun submit(list: List<Song>) = submitList(list)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSongBinding.inflate(
            LayoutInflater.from(parent.context), parent, false,
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) =
        holder.bind(getItem(position), onClick)

    class VH(val binding: ItemSongBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(song: Song, onClick: (Song, Int) -> Unit) {
            binding.tvTitle.text = song.title
            val durText = formatDuration(song.durationMs)
            binding.tvArtist.text = if (durText.isNotEmpty()) {
                "By ${song.artist} · $durText"
            } else {
                "By ${song.artist}"
            }

            Glide.with(binding.ivCover.context)
                .load(song.coverUrl)
                .placeholder(android.R.drawable.ic_menu_gallery)
                .into(binding.ivCover)

            val clickListener = { _: android.view.View ->
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onClick(song, pos)
                }
            }
            binding.root.setOnClickListener(clickListener)
            binding.btnRowPlay.setOnClickListener(clickListener)
        }

        private fun formatDuration(durationMs: Int): String {
            if (durationMs <= 0) return ""
            val totalSec = durationMs / 1000
            val m = totalSec / 60
            val s = totalSec % 60
            return "%d:%02d".format(m, s)
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Song>() {
            override fun areItemsTheSame(a: Song, b: Song) = a.id == b.id
            override fun areContentsTheSame(a: Song, b: Song) = a == b
        }
    }
}
