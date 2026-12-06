package com.example.musicapp.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.musicapp.R
import com.example.musicapp.data.LikesStore
import com.example.musicapp.data.Repository
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.FragmentLibraryBinding
import com.example.musicapp.player.PlayerManager
import kotlinx.coroutines.launch

class LibraryFragment : Fragment() {
    private var _b: FragmentLibraryBinding? = null
    private val b get() = _b!!
    private var showLiked = true
    private var popular: List<Song> = emptyList()
    private val adapter = SongAdapter { list, i ->
        PlayerManager.play(list, i)
        (activity as MainActivity).openPlayer()
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentLibraryBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.rv.adapter = adapter
        b.chipGroup.setOnCheckedStateChangeListener { _, ids ->
            showLiked = ids.firstOrNull() != R.id.chipPopular
            refresh()
        }
        LikesStore.liked.observe(viewLifecycleOwner) { refresh() }
        viewLifecycleOwner.lifecycleScope.launch {
            try { popular = Repository.tracks("popularity_total"); refresh() } catch (_: Exception) {}
        }
    }

    private fun refresh() {
        if (_b == null) return
        val list = if (showLiked) LikesStore.liked.value.orEmpty() else popular
        adapter.submit(list)
        b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        b.tvEmpty.text = if (showLiked) "Belum ada lagu favorit.\nTekan ♥ di layar pemutar." else "Memuat..."
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
