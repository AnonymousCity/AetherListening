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
            binding.tvArtist.text = song.artist
            val sourceTag = when (song.source) {
                Song.Source.SPOTIFY -> "Spotify"
                Song.Source.JAMENDO -> "Indie"
                Song.Source.YOUTUBE -> "YouTube"
                Song.Source.UNKNOWN -> ""
            }
            binding.tvSource.text = sourceTag
            binding.tvSource.visibility =
                if (sourceTag.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE

            Glide.with(binding.ivCover.context)
                .load(song.coverUrl)
                .placeholder(android.R.drawable.ic_menu_gallery)
                .into(binding.ivCover)

            binding.root.setOnClickListener { onClick(song, bindingAdapterPosition) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Song>() {
            override fun areItemsTheSame(a: Song, b: Song) = a.id == b.id
            override fun areContentsTheSame(a: Song, b: Song) = a == b
        }
    }
}
