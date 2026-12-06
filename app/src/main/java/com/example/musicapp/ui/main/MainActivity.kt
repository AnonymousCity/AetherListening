package com.example.musicapp.ui.main

import android.content.Intent
import android.os.Bundle
import android.util.Log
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
import com.example.musicapp.data.SessionManager
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.spotify.auth.SpotifyAuthenticator
import com.example.musicapp.ui.player.PlayerActivity
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private val session = SessionManager.get(this)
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
            // Tap a row → play the whole result list starting from this song.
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

        binding.btnSpotifyConnect.setOnClickListener {
            // Defer Spotify WebView login to a future screen. For now, if a
            // sp_dc cookie is already cached, restore it.
            val spDc = session.spDc
            if (spDc.isNullOrBlank()) {
                binding.btnSpotifyConnect.text = "Belum login Spotify"
                return@setOnClickListener
            }
            lifecycleScope.launch {
                val ok = SpotifyAuthenticator.tryRestore(spDc)
                viewModel.setSpotifyEnabled(ok)
                updateSpotifyBadge()
            }
        }
        updateSpotifyBadge()

        // Try restoring Spotify on launch if we have a cached cookie.
        session.spDc?.let { spDc ->
            lifecycleScope.launch {
                val ok = SpotifyAuthenticator.tryRestore(spDc)
                viewModel.setSpotifyEnabled(ok)
                updateSpotifyBadge()
            }
        }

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
                        if (loading) android.view.View.VISIBLE else android.view.View.GONE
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
                binding.miniPlayer.root.visibility = android.view.View.GONE
                return@observe
            }
            binding.miniPlayer.root.visibility = android.view.View.VISIBLE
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

    private fun updateSpotifyBadge() {
        binding.btnSpotifyConnect.text =
            if (SpotifyAuthenticator.isAuthenticated()) "Spotify ✓" else "Connect Spotify"
    }

    companion object { private const val TAG = "MainActivity" }
}
