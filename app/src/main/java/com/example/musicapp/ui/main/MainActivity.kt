package com.example.musicapp.ui.main

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.example.musicapp.BuildConfig
import com.example.musicapp.R
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.features.ExtraFeaturesManager
import com.example.musicapp.features.OfficialMusicFilter
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.ui.login.LoginActivity
import com.example.musicapp.ui.player.PlayerActivity
import com.example.musicapp.youtube.YoutubeMusicSource
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Duration
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private data class ReleaseUpdateInfo(
        val versionTag: String,
        val title: String,
        val notes: String,
        val downloadUrl: String
    )

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var adapter: SongAdapter
    private lateinit var suggestionsBox: LinearLayout
    private var suggestJob: Job? = null
    private var activePlaylistName: String = "Best Song"
    private var currentTabIndex: Int = 0
    private var currentChipIndex: Int = 0

    private var realtimeDiscoverWeekly: List<Song> = emptyList()
    private var realtimeTopDaily: List<Song> = emptyList()
    private var searchResultsCache: List<Song> = emptyList()

    private var colorBg = Color.parseColor("#0E0B16")
    private var colorAccent = Color.parseColor("#D8F54A")
    private var colorSurface = Color.parseColor("#1A1528")
    private var colorBanner = Color.parseColor("#C3A6FF")
    private var colorStroke = Color.parseColor("#38D8F54A")
    private val colorMuted = Color.parseColor("#9A93A8")

    private val updateHttpClient = OkHttpClient.Builder()
        .callTimeout(Duration.ofSeconds(6))
        .build()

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

        PlayerManager.init(this)
        bindUserInfo()
        PlayerManager.syncUserLibrary {
            runOnUiThread {
                bindUserInfo()
                loadGenreRecommendations()
                if (currentTabIndex == 2) selectTab(2)
            }
        }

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

        val savedTheme = getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .getInt("theme_index", 0)
        applyAppTheme(savedTheme)

        requestNotificationPermissionIfNeeded()
        checkAppUpdateOnLaunch()
        loadGenreRecommendations()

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

        binding.chipAll.setOnClickListener {
            highlightChip(0)
            loadGenreRecommendations()
        }
        binding.chipNew.setOnClickListener {
            highlightChip(1)
            loadRealtimeDailyCategory("New Release Music official audio 2025 2026", "Rekomendasi · Rilis Terbaru")
        }
        binding.chipTrending.setOnClickListener {
            highlightChip(2)
            loadRealtimeDailyCategory("Trending Songs official audio", "Rekomendasi · Sedang Naik")
        }
        binding.chipTop.setOnClickListener {
            highlightChip(3)
            loadRealtimeDailyCategory("Billboard Hot 100 official audio", "Rekomendasi · Populer")
        }

        val playQuickRewindAndMix = View.OnClickListener {
            val anchor = PlayerManager.currentSong.value ?: PlayerManager.recentHistory.value?.firstOrNull()
            if (realtimeDiscoverWeekly.isNotEmpty()) {
                val combined = if (anchor != null && realtimeDiscoverWeekly.none { it.id == anchor.id }) {
                    listOf(anchor) + realtimeDiscoverWeekly
                } else {
                    realtimeDiscoverWeekly
                }
                PlayerManager.play(combined, 0)
                val (vibe, _) = PlayerManager.getRecommendationQueryForCurrentSong()
                Toast.makeText(this, "Lanjutkan & Mix · $vibe", Toast.LENGTH_SHORT).show()
            } else {
                loadGenreRecommendations()
            }
        }
        binding.cardDiscover.setOnClickListener(playQuickRewindAndMix)
        binding.btnBannerPlay.setOnClickListener(playQuickRewindAndMix)

        binding.navHomeCard.setOnClickListener { selectTab(0) }
        binding.navSearchCard.setOnClickListener { selectTab(1) }
        binding.navLibraryCard.setOnClickListener { selectTab(2) }
        binding.navProfileCard.setOnClickListener { selectTab(3) }

        binding.btnLogout.setOnClickListener {
            PlayerManager.pushLibraryToCloud()
            PlayerManager.stop()
            runCatching { FirebaseAuth.getInstance().signOut() }
            listOf("music_app_session", "session_prefs", "session").forEach {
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
                    val officialSongs = OfficialMusicFilter.filterOfficialSongs(songs)
                    searchResultsCache = officialSongs
                    if (currentTabIndex == 1) {
                        adapter.submit(officialSongs)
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

        PlayerManager.libraryUpdated.observe(this) {
            if (currentTabIndex == 2) selectTab(2)
        }
        PlayerManager.recentHistory.observe(this) { history ->
            val officialHistory = OfficialMusicFilter.filterOfficialSongs(history)
            if (currentTabIndex == 0 && currentChipIndex == 0 && realtimeTopDaily.isEmpty() && officialHistory.isNotEmpty()) {
                adapter.submit(officialHistory)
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
            if (!song.coverUrl.isNullOrBlank()) {
                Glide.with(this).load(song.coverUrl).into(binding.ivBannerCover)
                Glide.with(this).load(song.coverUrl).into(binding.miniPlayer.ivCover)
            }
            if (currentTabIndex == 0 && currentChipIndex == 0) {
                loadGenreRecommendations()
            }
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

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }

    private fun checkAppUpdateOnLaunch() {
        lifecycleScope.launch {
            val info = fetchLatestReleaseInfo() ?: return@launch
            val prefs = getSharedPreferences("aether_update_prefs", Context.MODE_PRIVATE)
            val notifiedKey = "notified_${info.versionTag}"
            val dialogKey = "dialog_${info.versionTag}"

            if (!prefs.getBoolean(notifiedKey, false)) {
                sendUpdateNotification(info)
                prefs.edit().putBoolean(notifiedKey, true).apply()
            }
            if (!prefs.getBoolean(dialogKey, false)) {
                showUpdateAvailableDialog(info) {
                    prefs.edit().putBoolean(dialogKey, true).apply()
                }
            }
        }
    }

    private suspend fun fetchLatestReleaseInfo(): ReleaseUpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/AnonymousCity/AetherListening/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AetherListening-App")
                .build()
            updateHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                val tag = json.optString("tag_name", "").trim()
                val remoteClean = normalizeVersionCode(tag)
                val localClean = normalizeVersionCode(BuildConfig.VERSION_NAME)
                if (remoteClean.isBlank() || !isRemoteVersionNewer(remoteClean, localClean)) {
                    return@use null
                }
                ReleaseUpdateInfo(
                    versionTag = tag,
                    title = json.optString("name", "").trim().ifBlank { "AetherListening $tag" },
                    notes = json.optString("body", "").trim()
                        .ifBlank { "Pembaruan terbaru tersedia di website resmi." },
                    downloadUrl = json.optString("html_url", "").trim()
                        .ifBlank { "https://anonymouscity.cv" }
                )
            }
        }.getOrNull()
    }

    private fun sendUpdateNotification(info: ReleaseUpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "aether_updates",
                "Pembaruan Aplikasi",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifikasi saat versi baru AetherListening dirilis"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            5050,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif = NotificationCompat.Builder(this, "aether_updates")
            .setSmallIcon(R.drawable.ic_app_logo)
            .setContentTitle("Update Tersedia: ${info.versionTag}")
            .setContentText("Versi baru AetherListening sudah rilis. Ketuk untuk membuka.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(info.notes))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        runCatching {
            NotificationManagerCompat.from(this).notify(5050, notif)
        }
    }

    private fun showUpdateAvailableDialog(info: ReleaseUpdateInfo, onClosed: () -> Unit) {
        if (isFinishing || isDestroyed) return
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 36, 44, 24)
        }
        container.addView(TextView(this).apply {
            text = "◈ PEMBARUAN TERSEDIA (${info.versionTag})"
            setTextColor(colorAccent)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 10)
        })
        container.addView(TextView(this).apply {
            text = info.title
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 12)
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.25f).toInt()
            )
        }
        scroll.addView(TextView(this).apply {
            text = info.notes
            setTextColor(Color.parseColor("#ECE9F2"))
            textSize = 13.5f
        })
        container.addView(scroll)

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton("Unduh / Buka Web") { _, _ ->
                onClosed()
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)))
                }
            }
            .setNegativeButton("Nanti") { _, _ ->
                onClosed()
            }
            .setCancelable(true)
            .create()
        styleDialogWindow(dialog)
        dialog.show()
    }

    private fun normalizeVersionCode(v: String): String =
        v.lowercase(Locale.ROOT).removePrefix("v").trim()

    private fun isRemoteVersionNewer(remote: String, local: String): Boolean {
        val rParts = remote.split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val lParts = local.split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }
    private fun loadGenreRecommendations() {
        val (vibeLabel, rawQuery) = PlayerManager.getRecommendationQueryForCurrentSong()
        val query = OfficialMusicFilter.enhanceQuery(rawQuery)
        val anchorSong = PlayerManager.currentSong.value ?: PlayerManager.recentHistory.value?.firstOrNull()

        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val rawSongs = YoutubeMusicSource.searchSongs(query, limit = 28)
            val filtered = OfficialMusicFilter.filterOfficialSongs(rawSongs)
                .filterNot { it.id == anchorSong?.id }
                .take(20)
            val finalList = filtered.ifEmpty { OfficialMusicFilter.filterOfficialSongs(rawSongs) }

            binding.progressBar.visibility = View.GONE
            realtimeDiscoverWeekly = finalList
            realtimeTopDaily = finalList

            val art = anchorSong?.coverUrl?.takeIf { it.isNotBlank() }
                ?: finalList.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
            if (!art.isNullOrBlank()) {
                Glide.with(this@MainActivity).load(art).into(binding.ivBannerCover)
            }

            if (currentTabIndex == 0 && currentChipIndex == 0) {
                binding.tvSectionTitle.text = "Rekomendasi · $vibeLabel"
                adapter.submit(finalList)
            }
        }
    }

    private fun loadRealtimeDailyCategory(query: String, titleLabel: String) {
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val songs = YoutubeMusicSource.searchSongs(
                OfficialMusicFilter.enhanceQuery(query),
                limit = 28
            )
            val officialOnly = OfficialMusicFilter.filterOfficialSongs(songs).take(20)
            binding.progressBar.visibility = View.GONE
            if (officialOnly.isNotEmpty()) {
                realtimeTopDaily = officialOnly
                if (currentTabIndex == 0) {
                    binding.tvSectionTitle.text = titleLabel
                    adapter.submit(officialOnly)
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
                    binding.tvSectionTitle.text = "Official Music · \"$q\""
                    viewModel.search(OfficialMusicFilter.enhanceQuery(q))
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
        val blockedSuggestions = listOf(
            "album", "albums", "full", "ranked", "completos",
            "chronological", "hours", "dj", "playlist", "mix",
            "cover", "remix", "sped up", "slowed", "live", "karaoke"
        )
        val filtered = items.filterNot { s ->
            val lower = s.lowercase()
            blockedSuggestions.any { lower.contains(it) } ||
                Regex("[\u4e00-\u9fff]").containsMatchIn(lower)
        }

        suggestionsBox.removeAllViews()
        if (filtered.isEmpty() || binding.searchBoxCard.visibility != View.VISIBLE) {
            suggestionsBox.visibility = View.GONE
            return
        }
        suggestionsBox.visibility = View.VISIBLE
        filtered.forEach { text ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 22, 20, 22)
                setOnClickListener {
                    binding.etSearch.setText(text)
                    binding.etSearch.setSelection(text.length)
                    suggestionsBox.visibility = View.GONE
                    binding.tvSectionTitle.text = "Official Music · \"$text\""
                    viewModel.search(OfficialMusicFilter.enhanceQuery(text))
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
            "✎  Kelola Playlist & Riwayat Putar",
            "♥  Koleksi Disukai ($likedCount lagu)"
        )
        playlists.forEach { name ->
            val count = PlayerManager.getSongsInPlaylist(name).size
            items.add("◈  Playlist: $name ($count lagu)")
        }

        showModernDialog("Pustaka & Playlist Kamu", items.toTypedArray()) { which ->
            when (which) {
                0 -> showCreatePlaylistFromMainDialog()
                1 -> showManagePlaylistsActions()
                2 -> showLikedCollection()
                else -> {
                    val chosen = playlists[which - 3]
                    activePlaylistName = chosen
                    openNamedPlaylist(chosen)
                }
            }
        }
    }

    private fun showManagePlaylistsActions() {
        val names = PlayerManager.getPlaylistNames()
        val actions = arrayOf(
            "✎  Ganti Nama Playlist \"$activePlaylistName\"",
            "◈  Gabungkan Playlist Lain ke \"$activePlaylistName\"",
            "✕  Hapus Lagu Terakhir di \"$activePlaylistName\"",
            "↻  Lihat Riwayat Putar Terakhir"
        )
        showModernDialog("Kelola Playlist & Riwayat", actions) { which ->
            when (which) {
                0 -> {
                    val input = EditText(this).apply {
                        setText(activePlaylistName)
                        setTextColor(Color.WHITE)
                        setPadding(48, 36, 48, 36)
                    }
                    val dlg = AlertDialog.Builder(this)
                        .setTitle("Ganti Nama Playlist")
                        .setView(input)
                        .setPositiveButton("Simpan") { _, _ ->
                            val newName = input.text.toString().trim()
                            if (PlayerManager.renameCustomPlaylist(activePlaylistName, newName)) {
                                activePlaylistName = newName
                                openNamedPlaylist(newName)
                                Toast.makeText(this, "Nama playlist diperbarui", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Batal", null)
                        .create()
                    styleDialogWindow(dlg)
                    dlg.show()
                }
                1 -> {
                    val others = names.filterNot { it.equals(activePlaylistName, ignoreCase = true) }
                    if (others.isEmpty()) {
                        Toast.makeText(this, "Buat playlist lain dulu untuk digabung", Toast.LENGTH_SHORT).show()
                    } else {
                        showModernDialog("Gabungkan ke \"$activePlaylistName\"", others.toTypedArray()) { idx ->
                            PlayerManager.mergePlaylists(others[idx], activePlaylistName)
                            openNamedPlaylist(activePlaylistName)
                            Toast.makeText(this, "Playlist digabungkan!", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                2 -> {
                    val list = PlayerManager.getSongsInPlaylist(activePlaylistName)
                    if (list.isNotEmpty()) {
                        PlayerManager.removeSongFromNamedPlaylist(activePlaylistName, list.first().id)
                        openNamedPlaylist(activePlaylistName)
                        Toast.makeText(this, "Lagu dihapus dari $activePlaylistName", Toast.LENGTH_SHORT).show()
                    }
                }
                3 -> {
                    selectTab(0)
                    val recent = OfficialMusicFilter.filterOfficialSongs(
PlayerManager.recentHistory.value.orEmpty()
                    )
                    binding.tvSectionTitle.text = "↻ Riwayat Putar Terakhir (${recent.size} lagu)"
                    adapter.submit(recent)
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
                    PlayerManager.saveAccountProfileName(newName)
                    bindUserInfo()
                    Toast.makeText(this, "Nama profil disimpan untuk akun ini!", Toast.LENGTH_SHORT).show()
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
            val items = arrayOf(
                "◈  Cadangkan Playlist & Favorit ke Cloud",
                "♫  Import Lagu dari Spotify",
                "⟐  Download Paket XAPK (Khusus PC)"
            )
            showModernDialog("Cadangkan, Spotify & XAPK PC", items) { i ->
                when (i) {
                    0 -> {
                        val count = PlayerManager.getPlaylistNames().size
                        val likedCount = PlayerManager.getSavedSongs("liked_songs").size
                        PlayerManager.pushLibraryToCloud()
                        binding.tvBackupSub.text = "Tercadangkan ($count Playlist, $likedCount Disukai)"
                        Toast.makeText(this, "Semua playlist berhasil dicadangkan!", Toast.LENGTH_SHORT).show()
                    }
                    1 -> ExtraFeaturesManager.showSpotifyImportDialog(
                        activity = this,
                        bgColor = colorBg,
                        surfaceColor = colorSurface,
                        accentColor = colorAccent,
                        mutedColor = colorMuted
                    ) { importedSongs, plName ->
                        activePlaylistName = plName
                        selectTab(2)
                        adapter.submit(importedSongs)
                    }
                    2 -> ExtraFeaturesManager.showPcXapkDialog(
                        activity = this,
                        surfaceColor = colorSurface,
                        accentColor = colorAccent,
                        mutedColor = colorMuted
                    )
                }
            }
        }
        binding.setGeneral.setOnClickListener {
            val items = arrayOf(
                "◈  Bahasa Indonesia (Aktif)",
                "◈  English (US)",
                "♫  Import Lagu dari Spotify",
                "⟐  Download Paket XAPK (Khusus PC)"
            )
            showModernDialog("Pengaturan Umum", items) { i ->
                when (i) {
                    0, 1 -> binding.tvGeneralSub.text = items[i].removePrefix("◈  ")
                    2 -> ExtraFeaturesManager.showSpotifyImportDialog(
                        activity = this,
                        bgColor = colorBg,
                        surfaceColor = colorSurface,
                        accentColor = colorAccent,
                        mutedColor = colorMuted
                    ) { importedSongs, plName ->
                        activePlaylistName = plName
                        selectTab(2)
                        adapter.submit(importedSongs)
                    }
                    3 -> ExtraFeaturesManager.showPcXapkDialog(
                        activity = this,
                        surfaceColor = colorSurface,
                        accentColor = colorAccent,
                        mutedColor = colorMuted
                    )
                }
            }
        }
        binding.setPlayback.setOnClickListener {
            val cfLabel = if (PlayerManager.isCrossfadeEnabled()) "ON" else "OFF"
            val qualities = arrayOf(
                "◉  Official Music Only (Aktif Otomatis)",
                "◈  Toggle Crossfade Halus (Saat ini: $cfLabel)",
                "↻  Riwayat Putar Terakhir & Kelola Playlist"
            )
            showModernDialog("Pemutaran & Kualitas Audio", qualities) { i ->
                when (i) {
                    0 -> binding.tvPlaybackSub.text = "Official Music Only · Smart Equalizer"
                    1 -> {
                        val nextState = !PlayerManager.isCrossfadeEnabled()
                        PlayerManager.setCrossfadeEnabled(nextState)
                        Toast.makeText(this, "Crossfade ${if (nextState) "diaktifkan" else "dimatikan"}", Toast.LENGTH_SHORT).show()
                    }
                    2 -> showManagePlaylistsActions()
                }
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
            val sources = arrayOf("≡  Vocal Sync Real-Time (100ms + Look-Ahead)", "≡  Ukuran Teks Lirik: Besar (25sp)", "≡  Auto-Intro MV Delay Compensation: Aktif")
            showModernDialog("Pengaturan Lirik", sources) { i ->
                binding.tvLyricsSub.text = sources[i].removePrefix("≡  ")
            }
        }
        binding.setDynamicIsland.setOnClickListener {
            showModernWrappedSheet()
        }
        binding.setDataCache.setOnClickListener {
            runCatching { Glide.get(this).clearMemory() }
            binding.tvCacheSub.text = "Cache berhasil dibersihkan (0 MB terpakai)"
            Toast.makeText(this, "Cache berhasil dibersihkan!", Toast.LENGTH_SHORT).show()
        }
        binding.setAbout.setOnClickListener {
            val dialog = AlertDialog.Builder(this)
                .setTitle("AetherListening v2.3")
                .setMessage("Pemutar musik Official Music dengan Rekomendasi Genre, Vocal Sync Lyrics, Import Spotify, XAPK PC, dan Info Update Rilis.\n\nDikembangkan oleh Rakhan Alfiansyah.")
                .setPositiveButton("Tutup", null)
                .create()
            styleDialogWindow(dialog)
            dialog.show()
        }
    }

    private fun showModernWrappedSheet() {
        var yearlyMode = false
        val months = PlayerManager.getAvailableMonths()
        val years = PlayerManager.getAvailableYears()
        var selectedMonth = months.first()
        var selectedYear = years.first()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        container.addView(TextView(this).apply {
            text = "◈ AETHER WRAPPED · PERSONAL RECAP"
            setTextColor(colorAccent)
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
        })

        container.addView(TextView(this).apply {
            text = "Suara & Vibe Kamu"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 6, 0, 16)
        })

        val switcherRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 20)
        }
        val btnMonthly = TextView(this).apply {
            text = "◈ PERBULAN"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(32, 18, 32, 18)
        }
        val btnYearly = TextView(this).apply {
            text = "✦ PERTAHUN"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(32, 18, 32, 18)
        }
        val periodSelectorTv = TextView(this).apply {
            textSize = 12f
            setTextColor(colorAccent)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        switcherRow.addView(btnMonthly)
        switcherRow.addView(btnYearly)
        switcherRow.addView(periodSelectorTv)
        container.addView(switcherRow)

        val bodyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(bodyBox)

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton("Tutup", null)
            .create()

        fun refreshWrappedView() {
            val key = if (yearlyMode) selectedYear else selectedMonth
            val summary = PlayerManager.buildWrappedSummary(yearlyMode, key)
            periodSelectorTv.text = "PERIODE: $key ⌄"

            val activeBg = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(colorAccent)
            }
            val inactiveBg = GradientDrawable().apply {
                cornerRadius = 32f
                setColor(colorBg)
                setStroke(2, colorStroke)
            }
            btnMonthly.background = if (!yearlyMode) activeBg else inactiveBg
            btnMonthly.setTextColor(if (!yearlyMode) Color.BLACK else Color.WHITE)
            btnYearly.background = if (yearlyMode) activeBg else inactiveBg
            btnYearly.setTextColor(if (yearlyMode) Color.BLACK else Color.WHITE)

            bodyBox.removeAllViews()

            val statCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = 36f
                    setColor(colorBg)
                    setStroke(2, colorAccent)
                }
                setPadding(32, 28, 32, 28)
            }
            statCard.addView(TextView(this).apply {
                text = "TOP GENRE: ${summary.topGenre.uppercase(Locale.ROOT)}"
                setTextColor(colorAccent)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            })
            statCard.addView(TextView(this).apply {
                text = "${summary.totalMinutes} Menit Didengar  ·  ${summary.totalPlays}x Pemutaran"
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(0, 8, 0, 0)
            })
            bodyBox.addView(statCard)

            bodyBox.addView(TextView(this).apply {
                text = "◈ GENRE YANG SERING KAMU DENGARKAN"
                setTextColor(colorAccent)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(4, 24, 0, 10)
            })

            if (summary.genreBreakdown.isEmpty()) {
                bodyBox.addView(TextView(this).apply {
                    text = "Putar beberapa lagu dulu untuk melihat analisis genre kamu."
                    setTextColor(colorMuted)
                    textSize = 13f
                })
            } else {
                summary.genreBreakdown.forEach { (genreName, pct) ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(4, 8, 4, 8)
                    }
                    row.addView(TextView(this).apply {
                        text = "▪  $genreName"
                        setTextColor(Color.WHITE)
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(TextView(this).apply {
                        text = "$pct%"
                        setTextColor(colorAccent)
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    bodyBox.addView(row)
                }
            }

            bodyBox.addView(TextView(this).apply {
                text = "✦ LAGU PALING SERING DIPUTAR"
                setTextColor(colorAccent)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(4, 22, 0, 10)
            })

            if (summary.topSongs.isEmpty()) {
                bodyBox.addView(TextView(this).apply {
                    text = "Belum ada riwayat lagu untuk periode $key."
                    setTextColor(colorMuted)
                    textSize = 13f
                })
            } else {
                summary.topSongs.forEachIndexed { idx, (song, plays) ->
                    bodyBox.addView(TextView(this).apply {
                        text = "#${idx + 1}  ${song.title} — ${song.artist} (${plays}x)"
                        setTextColor(Color.WHITE)
                        textSize = 13f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(8, 12, 8, 12)
                        setOnClickListener {
                            dialog.dismiss()
                            PlayerManager.play(summary.topSongs.map { it.first }, idx)
                        }
                    })
                }
            }
        }

        btnMonthly.setOnClickListener { yearlyMode = false; refreshWrappedView() }
        btnYearly.setOnClickListener { yearlyMode = true; refreshWrappedView() }
        periodSelectorTv.setOnClickListener {
            val pool = if (yearlyMode) years else months
            showModernDialog("Pilih Periode Wrapped", pool.toTypedArray()) { i ->
                if (yearlyMode) selectedYear = pool[i] else selectedMonth = pool[i]
                refreshWrappedView()
            }
        }

        refreshWrappedView()
        styleDialogWindow(dialog)
        dialog.show()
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

        val baseName = firebaseUser?.displayName?.takeIf { it.isNotBlank() }
            ?: prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: "Rakhan Alfiansyah"
        val name = PlayerManager.getAccountProfileName(baseName)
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
                val (vibe, _) = PlayerManager.getRecommendationQueryForCurrentSong()
                if (currentChipIndex == 0) {
                    binding.tvSectionTitle.text = "Rekomendasi · $vibe"
                }
                adapter.submit(realtimeTopDaily)
            }
            1 -> {
                binding.contentMain.visibility = View.VISIBLE
                binding.profileContainer.visibility = View.GONE
                binding.homeHeaderGroup.visibility = View.VISIBLE
                binding.cardDiscover.visibility = View.GONE
                binding.searchBoxCard.visibility = View.VISIBLE
                binding.tvSectionTitle.text = "Cari Official Music"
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
