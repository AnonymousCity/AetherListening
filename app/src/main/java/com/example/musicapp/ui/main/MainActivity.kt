package com.example.musicapp.ui.main

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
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
import com.example.musicapp.data.SessionManager
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.ui.login.LoginActivity
import com.example.musicapp.ui.player.PlayerActivity
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var session: SessionManager
    private lateinit var adapter: SongAdapter

    private val colorLime = Color.parseColor("#D8F54A")
    private val colorSurface = Color.parseColor("#1C1826")
    private val colorMuted = Color.parseColor("#9A93A8")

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

        session = SessionManager.get(this)
        bindUserInfo()

        adapter = SongAdapter { song, _ ->
            val idx = viewModel.currentResults.indexOf(song).coerceAtLeast(0)
            PlayerManager.play(viewModel.currentResults, idx)
        }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        // Search input listener
        binding.etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                viewModel.search(v.text.toString())
                true
            } else false
        }

        // Top bar buttons
        binding.btnTopSearch.setOnClickListener { selectTab(1) }
        binding.btnTopLiked.setOnClickListener { selectTab(2) }
        binding.btnSpotifyConnect.setOnClickListener { selectTab(1) }

        // Category Chips on Home
        binding.chipAll.setOnClickListener {
            highlightChip(0)
            viewModel.search("Top Hits Music Audio")
        }
        binding.chipNew.setOnClickListener {
            highlightChip(1)
            viewModel.search("New Release Music Official Audio")
        }
        binding.chipTrending.setOnClickListener {
            highlightChip(2)
            viewModel.search("Trending Music Indonesia Global")
        }
        binding.chipTop.setOnClickListener {
            highlightChip(3)
            viewModel.search("Global Top 50 Songs Audio")
        }

        // Discover weekly card play button
        val playBanner = View.OnClickListener {
            if (viewModel.currentResults.isNotEmpty()) {
                PlayerManager.play(viewModel.currentResults, 0)
            } else {
                viewModel.search("Discover Weekly Chill Electronic")
            }
        }
        binding.cardDiscover.setOnClickListener(playBanner)
        binding.btnBannerPlay.setOnClickListener(playBanner)

        // Bottom Navigation 4 Tabs
        binding.navHomeCard.setOnClickListener { selectTab(0) }
        binding.navSearchCard.setOnClickListener { selectTab(1) }
        binding.navLibraryCard.setOnClickListener { selectTab(2) }
        binding.navProfileCard.setOnClickListener { selectTab(3) }

        // Logout button on Profile Tab
        binding.btnLogout.setOnClickListener {
            PlayerManager.stop()
            runCatching { FirebaseAuth.getInstance().signOut() }
            session.clear()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        // Observe search results
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.results.collect { songs ->
                    adapter.submit(songs)
                    songs.firstOrNull()?.coverUrl?.let { url ->
                        Glide.with(this@MainActivity).load(url).into(binding.ivBannerCover)
                    }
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

        // Mini-player controls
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

        // Muat daftar lagu awal untuk Home ("Top daily playlists") jika belum ada
        if (viewModel.currentResults.isEmpty()) {
            viewModel.search("Chill Lofi Electronic Beats")
        }
    }

    private fun bindUserInfo() {
        val user = session.getGoogleUser()
        val firebaseUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()

        val name = user?.displayName ?: firebaseUser?.displayName ?: "Rakhan Alfiansyah"
        val email = user?.email ?: firebaseUser?.email ?: "listener@musicapp.com"
        val photo = user?.photoUrl ?: firebaseUser?.photoUrl?.toString()

        binding.tvHeaderName.text = name
        binding.tvProfileName.text = name
        binding.tvProfileEmail.text = email

        if (!photo.isNullOrBlank()) {
            Glide.with(this).load(photo).into(binding.ivHeaderAvatar)
            Glide.with(this).load(photo).into(binding.ivProfileAvatar)
        }
    }

    private fun highlightChip(selectedIndex: Int) {
        val cards = listOf(binding.chipAll, binding.chipNew, binding.chipTrending, binding.chipTop)
        val texts = listOf(binding.tvChipAll, binding.tvChipNew, binding.tvChipTrending, binding.tvChipTop)
        cards.forEachIndexed { i, card ->
            val active = i == selectedIndex
            card.setCardBackgroundColor(if (active) colorLime else colorSurface)
            texts[i].setTextColor(if (active) Color.BLACK else Color.WHITE)
        }
    }

    private fun selectTab(index: Int) {
        val navCards = listOf(
            binding.navHomeCard,
            binding.navSearchCard,
            binding.navLibraryCard,
            binding.navProfileCard
        )
        val navIcons = listOf(
            binding.ivNavHome,
            binding.ivNavSearch,
            binding.ivNavLibrary,
            binding.ivNavProfile
        )

        navCards.forEachIndexed { i, card ->
            val active = i == index
            card.setCardBackgroundColor(if (active) colorLime else Color.TRANSPARENT)
            navIcons[i].imageTintList = ColorStateList.valueOf(if (active) Color.BLACK else colorMuted)
        }

        when (index) {
            0 -> { // Home
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.searchBoxCard.visibility = View.GONE
                binding.tvSectionTitle.text = "Top daily playlists"
            }
            1 -> { // Search
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.GONE
                binding.searchBoxCard.visibility = View.VISIBLE
                binding.etSearch.requestFocus()
            }
            2 -> { // Library / Queue
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.GONE
                binding.searchBoxCard.visibility = View.GONE
                val q = PlayerManager.queue()
                if (q.isNotEmpty()) adapter.submit(q)
            }
            3 -> { // Profile
                binding.contentMain.visibility = View.GONE
                binding.profileContainer.visibility = View.VISIBLE
            }
        }
    }
}
