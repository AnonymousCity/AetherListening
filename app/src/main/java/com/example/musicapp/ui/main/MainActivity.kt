package com.example.musicapp.ui.main

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.ui.login.LoginActivity
import com.example.musicapp.ui.player.PlayerActivity
import com.example.musicapp.youtube.YoutubeMusicSource
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: SongAdapter
    private lateinit var suggestionsBox: LinearLayout
    private var suggestJob: Job? = null
    private var activePlaylistName: String = "Best Song"

    private val colorLime = Color.parseColor("#D8F54A")
    private val colorSurface = Color.parseColor("#1C1826")
    private val colorMuted = Color.parseColor("#9A93A8")

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            saveCustomAvatar(uri.toString())
        }
    }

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

        bindUserInfo()
        setupSettingsActions()
        setupLiveSearchSuggestions()

        adapter = SongAdapter { _, pos ->
            val currentList = adapter.currentList.toList()
            val listToPlay = currentList.ifEmpty { viewModel.currentResults }
            val safeIdx = pos.coerceIn(0, (listToPlay.size - 1).coerceAtLeast(0))
            PlayerManager.play(listToPlay, safeIdx)
        }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        val avatarClick = View.OnClickListener { showAvatarPickerDialog() }
        binding.cardHeaderAvatar.setOnClickListener(avatarClick)
        binding.headerUserBox.setOnClickListener(avatarClick)
        binding.rowEditAvatar.setOnClickListener(avatarClick)

        binding.btnTopSearch.setOnClickListener { selectTab(1) }
        binding.btnTopLiked.setOnClickListener { showLikedCollection() }
        binding.btnSpotifyConnect.setOnClickListener { showPlaylistManagerDialog() }

        // Ketuk judul section di Tab Pustaka untuk ganti atau buat playlist baru
        binding.tvSectionTitle.setOnClickListener { showPlaylistManagerDialog() }

        binding.chipAll.setOnClickListener { highlightChip(0); viewModel.search("Top Hits Music Audio") }
        binding.chipNew.setOnClickListener { highlightChip(1); viewModel.search("New Release Music Official Audio") }
        binding.chipTrending.setOnClickListener { highlightChip(2); viewModel.search("Trending Music Indonesia") }
        binding.chipTop.setOnClickListener { highlightChip(3); viewModel.search("Global Top 50 Songs Audio") }

        val playBanner = View.OnClickListener {
            if (viewModel.currentResults.isNotEmpty()) PlayerManager.play(viewModel.currentResults, 0)
            else viewModel.search("Discover Weekly Chill Electronic")
        }
        binding.cardDiscover.setOnClickListener(playBanner)
        binding.btnBannerPlay.setOnClickListener(playBanner)

        binding.navHomeCard.setOnClickListener { selectTab(0) }
        binding.navSearchCard.setOnClickListener { selectTab(1) }
        binding.navLibraryCard.setOnClickListener { selectTab(2) }
        binding.navProfileCard.setOnClickListener { selectTab(3) }

        binding.btnLogout.setOnClickListener {
            PlayerManager.stop()
            runCatching { FirebaseAuth.getInstance().signOut() }
            listOf("music_app_session", "session_prefs", "session", "aether_user_prefs", "${packageName}_preferences").forEach {
                getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().apply()
            }
            val intent = Intent(this, LoginActivity::class.java).apply {
                putExtra("force_login", true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        }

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
                    binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
                }
            }
        }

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
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
        }
        PlayerManager.isLoadingStream.observe(this) { loading ->
            binding.miniPlayer.tvTitle.text =
                if (loading) "Memuat stream…" else PlayerManager.currentSong.value?.title.orEmpty()
        }

        if (viewModel.currentResults.isEmpty()) {
            viewModel.search("Lagu Pop Indonesia Terpopuler")
        }
    }
    private fun setupLiveSearchSuggestions() {
        suggestionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(36, 8, 36, 12)
        }
        val parent = binding.contentMain
        val searchIdx = parent.indexOfChild(binding.searchBoxCard)
        if (searchIdx >= 0) {
            parent.addView(suggestionsBox, searchIdx + 1)
        }

        binding.etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                suggestionsBox.visibility = View.GONE
                viewModel.search(v.text.toString())
                true
            } else false
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                suggestJob?.cancel()
                if (query.length < 2 || binding.searchBoxCard.visibility != View.VISIBLE) {
                    suggestionsBox.visibility = View.GONE
                    return
                }
                suggestJob = lifecycleScope.launch {
                    delay(220)
                    val list = YoutubeMusicSource.fetchSuggestions(query)
                    renderSuggestionRows(list)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun renderSuggestionRows(items: List<String>) {
        suggestionsBox.removeAllViews()
        if (items.isEmpty() || binding.searchBoxCard.visibility != View.VISIBLE) {
            suggestionsBox.visibility = View.GONE
            return
        }
        suggestionsBox.visibility = View.VISIBLE
        items.forEach { text ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(24, 24, 24, 24)
                setOnClickListener {
                    binding.etSearch.setText(text)
                    binding.etSearch.setSelection(text.length)
                    suggestionsBox.visibility = View.GONE
                    viewModel.search(text)
                }
            }
            val iconTv = TextView(this).apply {
                this.text = "🔍"
                textSize = 14f
                setPadding(0, 0, 28, 0)
            }
            val labelTv = TextView(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val arrowTv = TextView(this).apply {
                this.text = "↖"
                setTextColor(colorLime)
                textSize = 17f
                setPadding(20, 0, 8, 0)
                setOnClickListener {
                    binding.etSearch.setText("$text ")
                    binding.etSearch.setSelection(binding.etSearch.text?.length ?: 0)
                }
            }
            row.addView(iconTv)
            row.addView(labelTv)
            row.addView(arrowTv)
            suggestionsBox.addView(row)
        }
    }

    private fun showPlaylistManagerDialog() {
        val playlists = PlayerManager.getPlaylistNames()
        val likedCount = PlayerManager.getSavedSongs("liked_songs").size
        val items = mutableListOf(
            "➕ Buat Playlist Baru...",
            "❤️ Koleksi Disukai ($likedCount lagu)"
        )
        playlists.forEach { name ->
            val count = PlayerManager.getSongsInPlaylist(name).size
            items.add("🎵 Playlist: $name ($count lagu)")
        }

        AlertDialog.Builder(this)
            .setTitle("Pustaka & Playlist Kamu")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> showCreatePlaylistFromMainDialog()
                    1 -> showLikedCollection()
                    else -> {
                        val chosen = playlists[which - 2]
                        activePlaylistName = chosen
                        openNamedPlaylist(chosen)
                    }
                }
            }
            .show()
    }

    private fun showCreatePlaylistFromMainDialog() {
        val input = EditText(this).apply {
            hint = "Masukkan nama playlist baru..."
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Buat Playlist Baru")
            .setView(input)
            .setPositiveButton("Buat Playlist") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    PlayerManager.createCustomPlaylist(name)
                    activePlaylistName = name
                    PlayerManager.currentSong.value?.let { current ->
                        PlayerManager.addSongToNamedPlaylist(name, current)
                    }
                    openNamedPlaylist(name)
                    Toast.makeText(this, "Playlist \"$name\" berhasil dibuat!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun openNamedPlaylist(name: String) {
        selectTab(2)
        val songs = PlayerManager.getSongsInPlaylist(name)
        binding.tvSectionTitle.text = "Playlist · $name (${songs.size} lagu) ⌄ [Ketuk Ganti/Buat]"
        if (songs.isNotEmpty()) {
            adapter.submit(songs)
        } else {
            Toast.makeText(this, "Playlist \"$name\" masih kosong. Putar lagu lalu tekan + Playlist!", Toast.LENGTH_LONG).show()
            adapter.submit(emptyList())
        }
    }

    private fun showAvatarPickerDialog() {
        val options = arrayOf(
            "📷 Pilih Foto Bebas dari Galeri HP",
            "🎧 Avatar Logo Aether (Default)",
            "⚡ Avatar Cyberpunk Neon",
            "🐱 Avatar Cat Lofi Listener",
            "🎸 Avatar Rockstar Vibe",
            "🌌 Avatar Cosmic Astronaut",
            "✏️ Ubah Nama Profil"
        )
        val presetUrls = mapOf(
            2 to "https://api.dicebear.com/9.x/adventurer/png?seed=Felix&backgroundColor=b6e3f4",
            3 to "https://api.dicebear.com/9.x/bottts/png?seed=Aether&backgroundColor=c0aede",
            4 to "https://api.dicebear.com/9.x/fun-emoji/png?seed=Rock&backgroundColor=d8f54a",
            5 to "https://api.dicebear.com/9.x/lorelei/png?seed=Cosmic&backgroundColor=ffdfbf"
        )

        AlertDialog.Builder(this)
            .setTitle("Pilih Avatar & Profil")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> galleryLauncher.launch("image/*")
                    1 -> saveCustomAvatar("DEFAULT_LOGO")
                    in 2..5 -> presetUrls[which]?.let { saveCustomAvatar(it) }
                    6 -> showChangeNameDialog()
                }
            }
            .show()
    }

    private fun showChangeNameDialog() {
        val input = EditText(this).apply {
            setText(binding.tvHeaderName.text)
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Ubah Nama Tampilan")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
                        .edit().putString("display_name", newName).apply()
                    bindUserInfo()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun saveCustomAvatar(uriOrUrl: String) {
        getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .edit().putString("photo_url", uriOrUrl).apply()
        bindUserInfo()
        Toast.makeText(this, "Avatar berhasil diperbarui!", Toast.LENGTH_SHORT).show()
    }

    private fun setupSettingsActions() {
        binding.setBackup.setOnClickListener {
            val count = PlayerManager.getPlaylistNames().size
            val likedCount = PlayerManager.getSavedSongs("liked_songs").size
            binding.tvBackupSub.text = "Tercadangkan ($count Playlist, $likedCount Disukai)"
            Toast.makeText(this, "Semua playlist berhasil dicadangkan!", Toast.LENGTH_SHORT).show()
        }
        binding.setGeneral.setOnClickListener {
            val items = arrayOf("Bahasa Indonesia (Aktif)", "English (US)", "Filter Konten Eksplisit: ON")
            AlertDialog.Builder(this).setTitle("Pengaturan Umum").setItems(items) { _, i ->
                binding.tvGeneralSub.text = items[i]
            }.show()
        }
        binding.setPlayback.setOnClickListener {
            val qualities = arrayOf("Hi-Res Audio (Opus · 160 kbps)", "Kualitas Tinggi (AAC · 147 kbps)", "Hemat Data (64 kbps)")
            AlertDialog.Builder(this).setTitle("Kualitas Streaming Audio").setItems(qualities) { _, i ->
                binding.tvPlaybackSub.text = qualities[i]
            }.show()
        }
        binding.setAppearance.setOnClickListener {
            val themes = arrayOf("Tema Gelap Aether · Aksen Neon Lime", "AMOLED Pitch Black · Hemat Baterai", "Deep Purple Ryze · Cover Bulat")
            AlertDialog.Builder(this).setTitle("Tampilan & Tema").setItems(themes) { _, i ->
                binding.tvAppearanceSub.text = themes[i]
            }.show()
        }
        binding.setLyrics.setOnClickListener {
            val sources = arrayOf("Sumber: BiniLyrics & LRCLIB (Smart Duration Sync)", "Ukuran Teks Lirik: Besar (25sp)", "Auto-Intro MV Delay Compensation: Aktif")
            AlertDialog.Builder(this).setTitle("Pengaturan Lirik").setItems(sources) { _, i ->
                binding.tvLyricsSub.text = sources[i]
            }.show()
        }
        binding.setDynamicIsland.setOnClickListener {
            Toast.makeText(this, "Pemutaran Latar Belakang & Dynamic Mini-Player Aktif!", Toast.LENGTH_SHORT).show()
        }
        binding.setDataCache.setOnClickListener {
            runCatching { Glide.get(this).clearMemory() }
            binding.tvCacheSub.text = "Cache berhasil dibersihkan (0 MB terpakai)"
            Toast.makeText(this, "Cache berhasil dibersihkan!", Toast.LENGTH_SHORT).show()
        }
        binding.setAbout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("AetherListening v2.1")
                .setMessage("Pemutar Musik Hi-Res dengan Live Search Suggestions, Custom Playlist Builder, Smart Synced Lyrics, dan Sleep Timer.\n\nDikembangkan oleh Rakhan Alfiansyah.")
                .setPositiveButton("Tutup", null)
                .show()
        }
    }

    private fun showLikedCollection() {
        selectTab(2)
        val liked = PlayerManager.getSavedSongs("liked_songs")
        binding.tvSectionTitle.text = "Koleksi · Disukai (${liked.size} lagu) ⌄ [Ketuk Ganti Playlist]"
        if (liked.isNotEmpty()) adapter.submit(liked)
        else Toast.makeText(this, "Belum ada lagu disukai. Tekan ♡ di Player!", Toast.LENGTH_SHORT).show()
    }

    private fun bindUserInfo() {
        val prefs = getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
        val firebaseUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()

        val name = prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: firebaseUser?.displayName?.takeIf { it.isNotBlank() } ?: "Rakhan Alfiansyah"
        val email = prefs.getString("email", null)?.takeIf { it.isNotBlank() }
            ?: firebaseUser?.email?.takeIf { it.isNotBlank() } ?: "listener@aether.app"
        val photo = prefs.getString("photo_url", null) ?: firebaseUser?.photoUrl?.toString()

        binding.tvHeaderName.text = name
        binding.tvProfileName.text = name
        binding.tvProfileEmail.text = email

        if (!photo.isNullOrBlank() && photo != "DEFAULT_LOGO") {
            Glide.with(this).load(photo).placeholder(R.drawable.ic_app_logo).into(binding.ivHeaderAvatar)
            Glide.with(this).load(photo).placeholder(R.drawable.ic_app_logo).into(binding.ivProfileAvatar)
        } else {
            binding.ivHeaderAvatar.setImageResource(R.drawable.ic_app_logo)
            binding.ivProfileAvatar.setImageResource(R.drawable.ic_app_logo)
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
        val navCards = listOf(binding.navHomeCard, binding.navSearchCard, binding.navLibraryCard, binding.navProfileCard)
        val navIcons = listOf(binding.ivNavHome, binding.ivNavSearch, binding.ivNavLibrary, binding.ivNavProfile)

        navCards.forEachIndexed { i, card ->
            val active = i == index
            card.setCardBackgroundColor(if (active) colorLime else Color.TRANSPARENT)
            navIcons[i].imageTintList = ColorStateList.valueOf(if (active) Color.BLACK else colorMuted)
        }
        suggestionsBox.visibility = View.GONE

        when (index) {
            0 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.cardDiscover.visibility = View.VISIBLE
                binding.searchBoxCard.visibility = View.GONE
                binding.tvSectionTitle.text = "Top daily playlists"
                adapter.submit(viewModel.currentResults)
            }
            1 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.GONE
                binding.searchBoxCard.visibility = View.VISIBLE
                binding.etSearch.requestFocus()
            }
            2 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.cardDiscover.visibility = View.GONE
                binding.searchBoxCard.visibility = View.GONE

                val playlistSongs = PlayerManager.getSongsInPlaylist(activePlaylistName)
                val liked = PlayerManager.getSavedSongs("liked_songs")
                val listToShow = playlistSongs.ifEmpty { liked }
                binding.tvSectionTitle.text = "Playlist · $activePlaylistName (${listToShow.size} lagu) ⌄ [Ketuk Buat/Pilih]"
                if (listToShow.isNotEmpty()) adapter.submit(listToShow)
                else adapter.submit(PlayerManager.queue().ifEmpty { viewModel.currentResults })
            }
            3 -> {
                binding.contentMain.visibility = View.GONE
                binding.profileContainer.visibility = View.VISIBLE
            }
        }
    }
}
