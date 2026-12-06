package com.example.musicapp.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.data.LikesStore
import com.example.musicapp.data.Repository
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.FragmentHomeBinding
import com.example.musicapp.player.PlayerManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {
    private var _b: FragmentHomeBinding? = null
    private val b get() = _b!!
    private var songs: List<Song> = emptyList()

    private val adapter = SongAdapter { list, i ->
        PlayerManager.play(list, i)
        (activity as MainActivity).openPlayer()
    }

    private val orders = mapOf(
        R.id.chipAll to "popularity_week",
        R.id.chipNew to "releasedate_desc",
        R.id.chipTrending to "buzzrate",
        R.id.chipTop to "popularity_total"
    )

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentHomeBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val user = FirebaseAuth.getInstance().currentUser
        b.tvName.text = "Hi, ${user?.displayName?.substringBefore(' ') ?: "there"}"
        Glide.with(this).load(user?.photoUrl).placeholder(R.drawable.bg_placeholder).into(b.avatar)

        b.rv.adapter = adapter
        val main = activity as MainActivity

        b.btnSearch.setOnClickListener { main.select(1) }
        b.btnHeart.setOnClickListener { main.select(2) }
        b.tvSeeAll.setOnClickListener { main.select(2) }
        b.btnYt.setOnClickListener { showYoutubeDialog() }

        b.btnPlayAll.setOnClickListener {
            if (songs.isEmpty()) return@setOnClickListener
            PlayerManager.play(songs, 0)
            main.openPlayer()
        }
        b.btnLikeFeatured.setOnClickListener { songs.firstOrNull()?.let { LikesStore.toggle(it) } }
        b.btnAddQueue.setOnClickListener {
            PlayerManager.addToQueue(songs)
            Toast.makeText(requireContext(), "Ditambahkan ke antrean", Toast.LENGTH_SHORT).show()
        }
        LikesStore.liked.observe(viewLifecycleOwner) { updateHeart() }

        b.chipGroup.setOnCheckedStateChangeListener { _, ids ->
            load(orders[ids.firstOrNull()] ?: "popularity_week")
        }
        load("popularity_week")
    }

    private fun updateHeart() {
        val first = songs.firstOrNull()
        val liked = first != null && LikesStore.isLiked(first.id)
        b.btnLikeFeatured.setImageResource(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart)
    }

    private fun load(order: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                songs = Repository.tracks(order)
                adapter.submit(songs)
                Glide.with(this@HomeFragment).load(songs.firstOrNull()?.imageUrl).into(b.ivFeatured)
                updateHeart()
                if (songs.isEmpty()) Toast.makeText(requireContext(),
                    "Tidak ada lagu. Cek JAMENDO_CLIENT_ID", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Gagal memuat lagu: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Link YouTube dibuka di aplikasi YouTube (bukan diambil audionya)
    private fun showYoutubeDialog() {
        val input = EditText(requireContext()).apply { hint = "Tempel link YouTube" }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Buka YouTube")
            .setView(input)
            .setPositiveButton("Buka") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http")) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
