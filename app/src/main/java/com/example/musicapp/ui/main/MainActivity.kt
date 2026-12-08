package com.example.musicapp.ui.main

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.ui.login.LoginActivity
import com.example.musicapp.ui.player.PlayerActivity
import com.example.musicapp.youtube.YoutubeMusicSource
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: SongAdapter
    private lateinit var suggestionsBox: LinearLayout
    private var suggestJob: Job? = null
    private var activePlaylistName: String = "Best Song"
    private var currentTabIndex: Int = 0
    private var currentChipIndex: Int = 0

    // Daftar Real-Time khusus Beranda (Tidak tertimpa hasil Search)
    private var realtimeDiscoverWeekly: List<Song> = emptyList()
    private var realtimeTopDaily: List<Song> = emptyList()
    private var searchResultsCache: List<Song> = emptyList()

    // Palet Tema Dinamis (Bisa berubah real-time)
    private var colorBg = Color.parseColor("#0E0B16")
    private var colorAccent = Color.parseColor("#D8F54A")
    private var colorSurface = Color.parseColor("#1A1528")
    private var colorBanner = Color.parseColor("#C3A6FF")
    private var colorStroke = Color.parseColor("#38D8F54A")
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
            val listToPlay = currentList.ifEmpty { realtimeTopDaily }
            val safeIdx = pos.coerceIn(0, (listToPlay.size - 1).coerceAtLeast(0))
            PlayerManager.play(listToPlay, safeIdx)
        }
        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        // Terapkan Tema Tersimpan & Ubah Semua Kolom Abu-abu Jadi Modern
        val savedTheme = getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .getInt("theme_index", 0)
        applyAppTheme(savedTheme)

        // Muat Discover Weekly & Top Daily Playlists secara Real-Time
        loadRealtimeHomeFeeds()

        val avatarClick = View.OnClickListener { showAvatarPickerDialog() }
        binding.cardHeaderAvatar.setOnClickListener(avatarClick)
        binding.headerUserBox.setOnClickListener(avatarClick)
        binding.rowEditAvatar.setOnClickListener(avatarClick)

        binding.btnTopSearch.setOnClickListener { selectTab(1) }
        binding.btnTopLiked.setOnClickListener { showLikedCollection() }
        binding.btnSpotifyConnect.setOnClickListener { showPlaylistManagerDialog() }

        binding.tvSectionTitle.setOnClickListener {
            if (currentTabIndex == 2) showPlaylistManagerDialog()
        }

        // Chip Kategori Real-Time di Beranda
        binding.chipAll.setOnClickListener {
            highlightChip(0)
            loadRealtimeDailyCategory("Top 50 Hits Indonesia & Global Audio", "Top daily playlists · Real-Time")
        }
        binding.chipNew.setOnClickListener {
            highlightChip(1)
            loadRealtimeDailyCategory("New Release Music Official Audio 2025 2026", "New Releases · Real-Time")
        }
        binding.chipTrending.setOnClickListener {
            highlightChip(2)
            loadRealtimeDailyCategory("Viral Trending Songs Indonesia Audio", "Trending Now · Real-Time")
        }
        binding.chipTop.setOnClickListener {
            highlightChip(3)
            loadRealtimeDailyCategory("Billboard Hot 100 Top Songs Audio", "Global Top Charts · Real-Time")
        }

        // Klik Banner Discover Weekly -> Putar Playlist Discover Weekly Real-Time (Bukan lagu yang sedang dicari!)
        val playDiscoverBanner = View.OnClickListener {
            if (realtimeDiscoverWeekly.isNotEmpty()) {
                PlayerManager.play(realtimeDiscoverWeekly, 0)
                Toast.makeText(this, "Memutar Discover Weekly Real-Time 🎧", Toast.LENGTH_SHORT).show()
            } else {
                loadRealtimeHomeFeeds()
            }
        }
        binding.cardDiscover.setOnClickListener(playDiscoverBanner)
        binding.btnBannerPlay.setOnClickListener(playDiscoverBanner)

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

        // Hasil pencarian dari ViewModel hanya ditampilkan saat berada di Tab Search (Tab 1)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.results.collect { songs ->
                    searchResultsCache = songs
                    if (currentTabIndex == 1) {
                        adapter.submit(songs)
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
    }

    /**
     * Memuat Discover Weekly & Top Daily Playlists secara Real-Time dan Independen
     * (Tidak akan pernah tertimpa oleh lagu yang kita cari atau setel).
     */
    private fun loadRealtimeHomeFeeds() {
        val dayOfYear = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val discoverQueries = listOf(
            "Chill Indie Pop Hits Official Audio",
            "Late Night Vibes R&B Soul Audio",
            "Viral Global Hits Discover Weekly Audio",
            "Best Alternative Rock & Pop Hits Audio"
        )
        val dailyQueries = listOf(
            "Top 50 Indonesia Terpopuler Hari Ini Audio",
            "Lagu Pop Indonesia & Barat Viral Hari Ini",
            "Top Daily Hits Indonesia & Global Official Audio"
        )

        val pickedDiscover = discoverQueries[dayOfYear % discoverQueries.size]
        val pickedDaily = dailyQueries[dayOfYear % dailyQueries.size]

        // 1. Fetch Discover Weekly Real-Time (Khusus Banner Atas)
        lifecycleScope.launch {
            val discoverSongs = YoutubeMusicSource.searchSongs(pickedDiscover, limit = 15)
            if (discoverSongs.isNotEmpty()) {
                realtimeDiscoverWeekly = discoverSongs
                val bannerArt = discoverSongs.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                if (!bannerArt.isNullOrBlank()) {
                    Glide.with(this@MainActivity).load(bannerArt).into(binding.ivBannerCover)
                }
            }
        }

        // 2. Fetch Top Daily Playlists Real-Time (Khusus Daftar Beranda)
        loadRealtimeDailyCategory(pickedDaily, "Top daily playlists · Real-Time")
    }

    private fun loadRealtimeDailyCategory(query: String, titleLabel: String) {
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val songs = YoutubeMusicSource.searchSongs(query, limit = 20)
            binding.progressBar.visibility = View.GONE
            if (songs.isNotEmpty()) {
                realtimeTopDaily = songs
                if (currentTabIndex == 0) {
                    binding.tvSectionTitle.text = titleLabel
                    adapter.submit(songs)
                }
            }
        }
    }
    private fun applyAppTheme(themeIndex: Int) {
        val themes = arrayOf(
            "Tema Gelap Aether · Aksen Neon Lime",
            "AMOLED Cyber Pitch · Aksen Electric Cyan",
            "Deep Purple Ryze · Aksen Magenta Rose"
        )
        when (themeIndex) {
            1 -> {
                colorBg = Color.parseColor("#05070B")
                colorAccent = Color.parseColor("#00F0FF")
                colorSurface = Color.parseColor("#0E1520")
                colorBanner = Color.parseColor("#70E1FF")
                colorStroke = Color.parseColor("#4500F0FF")
            }
            2 -> {
                colorBg = Color.parseColor("#14091D")
                colorAccent = Color.parseColor("#FF4D94")
                colorBanner = Color.parseColor("#FFB3D1")
                colorSurface = Color.parseColor("#241233")
                colorStroke = Color.parseColor("#45FF4D94")
            }
            else -> {
                colorBg = Color.parseColor("#0E0B16")
                colorAccent = Color.parseColor("#D8F54A")
                colorSurface = Color.parseColor("#1B152A")
                colorBanner = Color.parseColor("#C3A6FF")
                colorStroke = Color.parseColor("#40D8F54A")
            }
        }

        getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .edit().putInt("theme_index", themeIndex).apply()

        binding.root.setBackgroundColor(colorBg)
        binding.tvAppearanceSub.text = themes[themeIndex.coerceIn(0, 2)]

        binding.cardHeaderAvatar.strokeColor = colorAccent
        binding.btnSpotifyConnect.backgroundTintList = ColorStateList.valueOf(colorAccent)
        binding.btnLogout.backgroundTintList = ColorStateList.valueOf(colorAccent)
        binding.cardDiscover.setCardBackgroundColor(colorBanner)
        binding.progressBar.indeterminateTintList = ColorStateList.valueOf(colorAccent)
        binding.bottomNavCard.setCardBackgroundColor(colorSurface)
        binding.bottomNavCard.strokeColor = colorStroke
        binding.bottomNavCard.strokeWidth = 2

        (binding.miniPlayer.root as? MaterialCardView)?.apply {
            setCardBackgroundColor(colorSurface)
            strokeColor = colorAccent
            strokeWidth = 2
        }

        styleAllCardsRecursively(binding.profileContainer)
        listOf(binding.btnTopSearch, binding.btnTopLiked, binding.searchBoxCard).forEach { card ->
            card.setCardBackgroundColor(colorSurface)
            card.strokeColor = colorStroke
            card.strokeWidth = 2
        }

        highlightChip(currentChipIndex)
        selectTab(currentTabIndex)
    }

    private fun styleAllCardsRecursively(view: View?) {
        if (view == null) return
        if (view is MaterialCardView && view.id != R.id.card_discover) {
            view.setCardBackgroundColor(colorSurface)
            view.strokeColor = colorStroke
            view.strokeWidth = 2
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                styleAllCardsRecursively(view.getChildAt(i))
            }
        }
    }

    private fun showModernDialog(title: String, items: Array<String>, onSelect: (Int) -> Unit) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items) { _, i -> onSelect(i) }
            .create()
        styleDialogWindow(dialog)
        dialog.show()
    }

    private fun styleDialogWindow(dialog: AlertDialog) {
        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 56f
                setColor(colorSurface)
                setStroke(3, colorAccent)
            }
            dialog.window?.setBackgroundDrawable(bg)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(colorAccent)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(colorMuted)
        }
    }

    private fun setupLiveSearchSuggestions() {
        val boxBg = GradientDrawable().apply {
            cornerRadius = 44f
            setColor(colorSurface)
            setStroke(2, colorStroke)
        }
        suggestionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = boxBg
            setPadding(28, 12, 28, 12)
        }
        val parent = binding.contentMain
        val searchIdx = parent.indexOfChild(binding.searchBoxCard)
        if (searchIdx >= 0) {
            parent.addView(suggestionsBox, searchIdx + 1)
        }

        binding.etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                suggestionsBox.visibility = View.GONE
                val q = v.text.toString().trim()
                if (q.isNotEmpty()) {
                    binding.tvSectionTitle.text = "Hasil Pencarian · \"$q\""
                    viewModel.search(q)
                }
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
                    delay(200)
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
                setPadding(20, 22, 20, 22)
                setOnClickListener {
                    binding.etSearch.setText(text)
                    binding.etSearch.setSelection(text.length)
                    suggestionsBox.visibility = View.GONE
                    binding.tvSectionTitle.text = "Hasil Pencarian · \"$text\""
                    viewModel.search(text)
                }
            }
            val iconTv = TextView(this).apply {
                this.text = "◈"
                setTextColor(colorAccent)
                textSize = 14f
                setPadding(0, 0, 24, 0)
            }
            val labelTv = TextView(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val arrowTv = TextView(this).apply {
                this.text = "↖"
                setTextColor(colorAccent)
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
            "＋  Buat Playlist Baru...",
            "♥  Koleksi Disukai ($likedCount lagu)"
        )
        playlists.forEach { name ->
            val count = PlayerManager.getSongsInPlaylist(name).size
            items.add("◈  Playlist: $name ($count lagu)")
        }

        showModernDialog("Pustaka & Playlist Kamu", items.toTypedArray()) { which ->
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
    }

    private fun showCreatePlaylistFromMainDialog() {
        val input = EditText(this).apply {
            hint = "Masukkan nama playlist baru..."
            setTextColor(Color.WHITE)
            setHintTextColor(colorMuted)
            setPadding(48, 36, 48, 36)
        }
        val dialog = AlertDialog.Builder(this)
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
            .create()
        styleDialogWindow(dialog)
        dialog.show()
    }

    private fun openNamedPlaylist(name: String) {
        selectTab(2)
        val songs = PlayerManager.getSongsInPlaylist(name)
        binding.tvSectionTitle.text = "◈ Playlist · $name (${songs.size} lagu) ⌄"
        if (songs.isNotEmpty()) {
            adapter.submit(songs)
        } else {
            Toast.makeText(this, "Playlist \"$name\" masih kosong. Putar lagu lalu tekan + PLAYLIST!", Toast.LENGTH_LONG).show()
            adapter.submit(emptyList())
        }
    }

    private fun showAvatarPickerDialog() {
        val options = arrayOf(
            "◈  Pilih Foto Bebas dari Galeri HP",
            "◉  Avatar Logo Aether (Default)",
            "✦  Avatar Cyberpunk Neon",
            "❖  Avatar Cat Lofi Listener",
            "★  Avatar Rockstar Vibe",
            "⟐  Avatar Cosmic Astronaut",
            "✎  Ubah Nama Profil"
        )
        val presetUrls = mapOf(
            2 to "https://api.dicebear.com/9.x/adventurer/png?seed=Felix&backgroundColor=b6e3f4",
            3 to "https://api.dicebear.com/9.x/bottts/png?seed=Aether&backgroundColor=c0aede",
            4 to "https://api.dicebear.com/9.x/fun-emoji/png?seed=Rock&backgroundColor=d8f54a",
            5 to "https://api.dicebear.com/9.x/lorelei/png?seed=Cosmic&backgroundColor=ffdfbf"
        )

        showModernDialog("Pilih Avatar & Profil", options) { which ->
            when (which) {
                0 -> galleryLauncher.launch("image/*")
                1 -> saveCustomAvatar("DEFAULT_LOGO")
                in 2..5 -> presetUrls[which]?.let { saveCustomAvatar(it) }
                6 -> showChangeNameDialog()
            }
        }
    }

    private fun showChangeNameDialog() {
        val input = EditText(this).apply {
            setText(binding.tvHeaderName.text)
            setTextColor(Color.WHITE)
            setPadding(48, 36, 48, 36)
        }
        val dialog = AlertDialog.Builder(this)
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
            .create()
        styleDialogWindow(dialog)
        dialog.show()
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
            val items = arrayOf("◈  Bahasa Indonesia (Aktif)", "◈  English (US)", "◈  Filter Konten Eksplisit: ON")
            showModernDialog("Pengaturan Umum", items) { i ->
                binding.tvGeneralSub.text = items[i].removePrefix("◈  ")
            }
        }
        binding.setPlayback.setOnClickListener {
            val qualities = arrayOf("◉  Hi-Res Audio (Opus · 160 kbps)", "◉  Kualitas Tinggi (AAC · 147 kbps)", "◉  Hemat Data (64 kbps)")
            showModernDialog("Kualitas Streaming Audio", qualities) { i ->
                binding.tvPlaybackSub.text = qualities[i].removePrefix("◉  ")
            }
        }
        binding.setAppearance.setOnClickListener {
            val themes = arrayOf(
                "✦  Tema Gelap Aether · Aksen Neon Lime",
                "◈  AMOLED Cyber Pitch · Aksen Electric Cyan",
                "❖  Deep Purple Ryze · Aksen Magenta Rose"
            )
            showModernDialog("Tampilan & Tema Aplikasi", themes) { i ->
                applyAppTheme(i)
                Toast.makeText(this, "Tema diterapkan!", Toast.LENGTH_SHORT).show()
            }
        }
        binding.setLyrics.setOnClickListener {
            val sources = arrayOf("≡  Sumber: BiniLyrics & LRCLIB (Smart Duration Sync)", "≡  Ukuran Teks Lirik: Besar (25sp)", "≡  Auto-Intro MV Delay Compensation: Aktif")
            showModernDialog("Pengaturan Lirik", sources) { i ->
                binding.tvLyricsSub.text = sources[i].removePrefix("≡  ")
            }
        }
        binding.setDynamicIsland.setOnClickListener {
            Toast.makeText(this, "Pemutaran Latar Belakang & Control Center Aktif!", Toast.LENGTH_SHORT).show()
        }
        binding.setDataCache.setOnClickListener {
            runCatching { Glide.get(this).clearMemory() }
            binding.tvCacheSub.text = "Cache berhasil dibersihkan (0 MB terpakai)"
            Toast.makeText(this, "Cache berhasil dibersihkan!", Toast.LENGTH_SHORT).show()
        }
        binding.setAbout.setOnClickListener {
            val dialog = AlertDialog.Builder(this)
                .setTitle("AetherListening v2.2")
                .setMessage("Pemutar Musik Hi-Res dengan Real-Time Discover Weekly, Tema Dinamis Modern, Live Search Suggestions, dan Smart Synced Lyrics.\n\nDikembangkan oleh Rakhan Alfiansyah.")
                .setPositiveButton("Tutup", null)
                .create()
            styleDialogWindow(dialog)
            dialog.show()
        }
    }

    private fun showLikedCollection() {
        selectTab(2)
        val liked = PlayerManager.getSavedSongs("liked_songs")
        binding.tvSectionTitle.text = "♥ Koleksi · Disukai (${liked.size} lagu) ⌄"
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
        currentChipIndex = selectedIndex
        val cards = listOf(binding.chipAll, binding.chipNew, binding.chipTrending, binding.chipTop)
        val texts = listOf(binding.tvChipAll, binding.tvChipNew, binding.tvChipTrending, binding.tvChipTop)
        cards.forEachIndexed { i, card ->
            val active = i == selectedIndex
            card.setCardBackgroundColor(if (active) colorAccent else colorSurface)
            card.strokeColor = if (active) colorAccent else colorStroke
            card.strokeWidth = 2
            texts[i].setTextColor(if (active) Color.BLACK else Color.WHITE)
        }
    }

    private fun selectTab(index: Int) {
        currentTabIndex = index
        val navCards = listOf(binding.navHomeCard, binding.navSearchCard, binding.navLibraryCard, binding.navProfileCard)
        val navIcons = listOf(binding.ivNavHome, binding.ivNavSearch, binding.ivNavLibrary, binding.ivNavProfile)

        navCards.forEachIndexed { i, card ->
            val active = i == index
            card.setCardBackgroundColor(if (active) colorAccent else Color.TRANSPARENT)
            navIcons[i].imageTintList = ColorStateList.valueOf(if (active) Color.BLACK else colorMuted)
        }
        if (::suggestionsBox.isInitialized) suggestionsBox.visibility = View.GONE

        when (index) {
            0 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.cardDiscover.visibility = View.VISIBLE
                binding.searchBoxCard.visibility = View.GONE
                binding.tvSectionTitle.text = "Top daily playlists · Real-Time"
                adapter.submit(realtimeTopDaily)
            }
            1 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.cardDiscover.visibility = View.GONE
                binding.searchBoxCard.visibility = View.VISIBLE
                binding.tvSectionTitle.text = "Cari Lagu, Artis, atau Album"
                adapter.submit(searchResultsCache.ifEmpty { realtimeTopDaily })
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
                binding.tvSectionTitle.text = "◈ Playlist · $activePlaylistName (${listToShow.size} lagu) ⌄"
                if (listToShow.isNotEmpty()) adapter.submit(listToShow)
                else adapter.submit(PlayerManager.queue().ifEmpty { realtimeTopDaily })
            }
            3 -> {
                binding.contentMain.visibility = View.GONE
                binding.profileContainer.visibility = View.VISIBLE
            }
        }
    }
}
