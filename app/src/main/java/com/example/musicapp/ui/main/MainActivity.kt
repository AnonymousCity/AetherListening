package com.example.musicapp.ui.main

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.ui.player.PlayerActivity
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: SongAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        adapter = SongAdapter { song, _ ->
            PlayerManager.play(viewModel.currentResults, viewModel.currentResults.indexOf(song))
        }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        binding.etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                viewModel.search(v.text.toString())
                true
            } else false
        }

        // Status YouTube Music aktif tanpa perlu login
        binding.btnSpotifyConnect.text = "YouTube Music ✓"
        binding.btnSpotifyConnect.isEnabled = false

        // Observe search results.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.results.collect { songs ->
                    adapter.submit(songs)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.loading.collect { loading ->
                    binding.progressBar.visibility =
                        if (loading) View.VISIBLE else View.GONE
                }
            }
        }

        // Observe the mini-player.
        binding.miniPlayer.root.setOnClickListener {
            startActivity(Intent(this, PlayerActivity::class.java))
        }
        binding.miniPlayer.btnPlayPause.setOnClickListener { PlayerManager.toggle() }
        binding.miniPlayer.btnNext.setOnClickListener { PlayerManager.next() }

        PlayerManager.currentSong.observe(this) { song ->
            if (song == null) {
                binding.miniPlayer.root.visibility = View.GONE
                return@observe
            }
            binding.miniPlayer.root.visibility = View.VISIBLE
            binding.miniPlayer.tvTitle.text = song.title
            binding.miniPlayer.tvArtist.text = song.artist
            Glide.with(this).load(song.coverUrl).into(binding.miniPlayer.ivCover)
        }
        PlayerManager.isPlaying.observe(this) { playing ->
            binding.miniPlayer.btnPlayPause.setImageResource(
                if (playing) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play
            )
        }
        PlayerManager.isLoadingStream.observe(this) { loading ->
            binding.miniPlayer.tvTitle.text =
                if (loading) "Memuat stream…" else PlayerManager.currentSong.value?.title.orEmpty()
        }
    }
}
