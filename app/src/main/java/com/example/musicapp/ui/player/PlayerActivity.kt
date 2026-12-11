package com.example.musicapp.ui.player

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ActivityPlayerBinding
import com.example.musicapp.features.OfficialMusicFilter
import com.example.musicapp.lyrics.LyricLineItem
import com.example.musicapp.lyrics.VocalSyncLyricsHelper
import com.example.musicapp.player.PlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(6))
        .build()

    private var isSeeking = false
    private var lyricsVisible = true
    private var activeSongId: String? = null
    private var currentLyricLines: List<LyricLineItem> = emptyList()
    private var currentLyricIndex: Int = -1
    private var lyricOffsetMs: Long = 0L
    private var lyricsJob: Job? = null
    private var vocalSyncJob: Job? = null
    private var sleepTimerRunnable: Runnable? = null

    private var colorBg = Color.parseColor("#0E0B16")
    private var colorAccent = Color.parseColor("#D8F54A")
    private var colorSurface = Color.parseColor("#1A1528")
    private var colorStroke = Color.parseColor("#38D8F54A")
    private val colorMuted = Color.parseColor("#9A93A8")

    private var tvElapsedView: TextView? = null
    private var tvDurationView: TextView? = null
    private var btnQueueView: View? = null
    private var btnLyricsView: TextView? = null
    private var btnLikeView: TextView? = null
    private var btnAddPlaylistView: View? = null
    private var btnTimerView: View? = null
    private var btnShareView: TextView? = null

    private lateinit var lyricsCard: LinearLayout
    private lateinit var lyricsScrollView: ScrollView
    private lateinit var lyricsContainer: LinearLayout
    private lateinit var lyricsStatusTv: TextView
    private lateinit var lyricOffsetTv: TextView

    private fun extractExoPlayer(): Any? {
        val candidates = listOf("exoPlayer", "player", "mediaPlayer", "simpleExoPlayer")
        for (name in candidates) {
            val obj = runCatching {
                val f = PlayerManager::class.java.getDeclaredField(name)
                f.isAccessible = true
                f.get(PlayerManager)
            }.getOrNull()
            if (obj != null) return obj
        }
        return null
    }

    private fun currentPosMs(): Long {
        val player = extractExoPlayer()
        if (player != null) {
            val pos = runCatching {
                (player.javaClass.methods.firstOrNull {
                    (it.name == "currentPosition" || it.name == "getCurrentPosition") && it.parameterCount == 0
                }?.invoke(player) as? Long)
            }.getOrNull()
            if (pos != null && pos >= 0L) return pos
        }

        val liveNames = listOf("positionMs", "currentPositionMs", "playbackPositionMs")
        for (name in liveNames) {
            val v = runCatching {
                val f = PlayerManager::class.java.getDeclaredField(name)
                f.isAccessible = true
                (f.get(PlayerManager) as? LiveData<*>)?.value as? Long
            }.getOrNull()
            if (v != null && v >= 0L) return v
        }

        return binding.seekBar.progress.toLong()
    }

    private fun currentDurMs(): Long {
        val fromLive = PlayerManager.durationMs.value ?: 0L
        if (fromLive > 0L) return fromLive

        val player = extractExoPlayer()
        if (player != null) {
            val dur = runCatching {
                (player.javaClass.methods.firstOrNull {
                    (it.name == "duration" || it.name == "getDuration") && it.parameterCount == 0
                }?.invoke(player) as? Long)
            }.getOrNull()
            if (dur != null && dur > 0L) return dur
        }
        return binding.seekBar.max.toLong().coerceAtLeast(0L)
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            val dur = currentDurMs()
            val pos = currentPosMs()
            if (!isSeeking) {
                if (dur > 0L) {
                    binding.seekBar.max = dur.toInt().coerceAtLeast(1)
                }
                binding.seekBar.progress = pos.toInt().coerceIn(0, binding.seekBar.max.coerceAtLeast(1))
            }
            tvElapsedView?.text = formatTime(pos)
            if (dur > 0L) {
                tvDurationView?.text = formatTime(dur)
            }
            handler.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        bindOptionalViews()
        PlayerManager.init(this)
        setupLyricsPanel()
        applyPlayerTheme()
        bindControls()
        observePlayerState()
        hideLegacyTopLyricsPlaceholder()
        binding.root.post {
            attachLyricsCardToTopSlot(lyricsCard)
            hideLegacyTopLyricsPlaceholder()
        }
    }

    private fun bindOptionalViews() {
        val allTextViews = mutableListOf<TextView>()
        val allClickable = mutableListOf<View>()

        fun scan(v: View) {
            if (v is TextView) allTextViews.add(v)
            if (v.isClickable || v is Button || v is ImageButton || v.id != View.NO_ID) {
                allClickable.add(v)
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) scan(v.getChildAt(i))
            }
        }
        scan(binding.root)

        fun byId(vararg names: String): View? {
            for (n in names) {
                val id = resources.getIdentifier(n, "id", packageName)
                if (id != 0) return findViewById(id)
            }
            return null
        }

        btnQueueView = byId("btn_queue", "btnQueue")
        btnLyricsView = byId("btn_lyrics", "btnLyrics") as? TextView
        btnLikeView = byId("btn_like", "btnLike") as? TextView
        btnAddPlaylistView = byId("btn_add_playlist", "btnAddPlaylist", "btnPlaylist")
        btnTimerView = byId("btn_timer", "btnTimer", "btnSleepTimer")
        btnShareView = byId("btn_vinyl", "btnVinyl", "btnShare", "btn_share") as? TextView

        tvElapsedView = (byId("tv_elapsed", "tvElapsed", "tvCurrentTime", "tv_current_time") as? TextView)
            ?: allTextViews.firstOrNull { it.text?.toString()?.trim()?.matches(Regex("\\d+:\\d{2}")) == true }

        tvDurationView = (byId("tv_duration", "tvDuration", "tvTotalTime", "tv_total_time") as? TextView)
            ?: allTextViews.lastOrNull { it !== tvElapsedView && it.text?.toString()?.trim()?.matches(Regex("\\d+:\\d{2}")) == true }

        if (btnLyricsView == null) {
            btnLyricsView = allTextViews.firstOrNull {
                it.text?.toString()?.contains("LYRICS", ignoreCase = true) == true
            }
        }
        if (btnAddPlaylistView == null) {
            btnAddPlaylistView = allClickable.firstOrNull {
                it is TextView && it.text?.toString()?.contains("PLAYLIST", ignoreCase = true) == true
            }
        }
        if (btnTimerView == null) {
            btnTimerView = allClickable.firstOrNull {
                it is TextView && it.text?.toString()?.contains("TIMER", ignoreCase = true) == true
            }
        }
        if (btnShareView == null) {
            btnShareView = allTextViews.firstOrNull {
                it.text?.toString()?.contains("VINYL", ignoreCase = true) == true ||
                    it.text?.toString()?.contains("SHARE", ignoreCase = true) == true
            }
        }

        btnShareView?.text = "⤴ SHARE"
    }

    private fun hideLegacyTopLyricsPlaceholder() {
        val coverTop = binding.ivCover.top
        fun hideAboveCover(v: View) {
            if (v === binding.root || v === binding.btnBack || v === lyricsCard) return
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    hideAboveCover(v.getChildAt(i))
                }
            }
            if (v is TextView) {
                val txt = v.text?.toString().orEmpty().trim()
                val isTopLyricsPlaceholder = txt.contains("Memuat lirik sinkron", ignoreCase = true) ||
                    txt.contains("SYNCED LYRICS", ignoreCase = true) ||
                    txt == "..." ||
                    (v !== binding.tvTitle && v !== binding.tvArtist && coverTop > 0 && v.top in 1 until coverTop)
                if (isTopLyricsPlaceholder) {
                    v.visibility = View.GONE
                }
            }
        }
        hideAboveCover(binding.root)
    }

    private fun attachLyricsCardToTopSlot(card: View) {
        val coverTop = binding.ivCover.top
        var targetParent: ViewGroup? = null
        var insertIndex = 0

        fun findTopSlot(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child === card) continue
                if (child is TextView) {
                    val txt = child.text?.toString().orEmpty().trim()
                    if (txt.contains("Memuat lirik sinkron", ignoreCase = true) ||
                        txt.contains("SYNCED LYRICS", ignoreCase = true) ||
                        (coverTop > 0 && child.top in 1 until coverTop && child !== binding.btnBack)
                    ) {
                        targetParent = group
                        insertIndex = i
                        return
                    }
                }
                if (child is ViewGroup) {
                    findTopSlot(child)
                    if (targetParent != null) return
                }
            }
        }

        findTopSlot(binding.root as ViewGroup)
        if (targetParent != null) {
            (card.parent as? ViewGroup)?.removeView(card)
            targetParent!!.addView(card, insertIndex.coerceAtMost(targetParent!!.childCount))
        } else {
            val rootGroup = binding.root as? ViewGroup ?: return
            (card.parent as? ViewGroup)?.removeView(card)
            rootGroup.addView(card, 1.coerceAtMost(rootGroup.childCount))
        }
    }
    private fun applyPlayerTheme() {
        val themeIndex = getSharedPreferences("aether_user_prefs", MODE_PRIVATE)
            .getInt("theme_index", 0)
        when (themeIndex) {
            1 -> {
                colorBg = Color.parseColor("#05070B")
                colorAccent = Color.parseColor("#00F0FF")
                colorSurface = Color.parseColor("#0E1520")
                colorStroke = Color.parseColor("#4500F0FF")
            }
            2 -> {
                colorBg = Color.parseColor("#14091D")
                colorAccent = Color.parseColor("#FF4D94")
                colorSurface = Color.parseColor("#241233")
                colorStroke = Color.parseColor("#45FF4D94")
            }
            else -> {
                colorBg = Color.parseColor("#0E0B16")
                colorAccent = Color.parseColor("#D8F54A")
                colorSurface = Color.parseColor("#1B152A")
                colorStroke = Color.parseColor("#40D8F54A")
            }
        }

        binding.root.setBackgroundColor(colorBg)
        (binding.btnBack as? ImageButton)?.imageTintList = ColorStateList.valueOf(colorAccent)
        (btnQueueView as? ImageButton)?.imageTintList = ColorStateList.valueOf(colorAccent)
        binding.btnPlayPause.backgroundTintList = ColorStateList.valueOf(colorAccent)
        binding.btnPlayPause.imageTintList = ColorStateList.valueOf(Color.BLACK)
        binding.btnPrev.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.btnNext.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.seekBar.progressTintList = ColorStateList.valueOf(colorAccent)
        binding.seekBar.thumbTintList = ColorStateList.valueOf(colorAccent)

        if (::lyricsCard.isInitialized) {
            lyricsCard.background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(colorSurface)
                setStroke(2, colorStroke)
            }
            lyricsStatusTv.setTextColor(colorAccent)
            lyricOffsetTv.setTextColor(colorMuted)
            renderLyricLines(currentLyricIndex)
        }
    }

    private fun bindControls() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnPlayPause.setOnClickListener { PlayerManager.toggle() }
        binding.btnPrev.setOnClickListener { PlayerManager.previous() }
        binding.btnNext.setOnClickListener { PlayerManager.next() }

        btnQueueView?.setOnClickListener { showQueueDialog() }

        btnLikeView?.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            val nowLiked = PlayerManager.toggleLike(song)
            updateLikeIcon(nowLiked)
            Toast.makeText(
                this,
                if (nowLiked) "Ditambahkan ke Disukai" else "Dihapus dari Disukai",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnAddPlaylistView?.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            showAddToPlaylistDialog(song)
        }

        btnLyricsView?.setOnClickListener {
            lyricsVisible = !lyricsVisible
            lyricsCard.visibility = if (lyricsVisible) View.VISIBLE else View.GONE
            if (lyricsVisible && currentLyricLines.isEmpty()) {
                PlayerManager.currentSong.value?.let { loadVocalLyricsForSong(it) }
            }
        }

        btnTimerView?.setOnClickListener { showSleepTimerDialog() }

        btnShareView?.setOnClickListener { shareCurrentSong() }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    tvElapsedView?.text = formatTime(progress.toLong())
                    val newIdx = VocalSyncLyricsHelper.findActiveIndex(
                        lines = currentLyricLines,
                        positionMs = progress.toLong(),
                        userOffsetMs = lyricOffsetMs
                    )
                    renderLyricLines(newIdx)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val targetMs = (seekBar?.progress ?: 0).toLong()
                PlayerManager.seekTo(targetMs)
                isSeeking = false
            }
        })
    }

    private fun shareCurrentSong() {
        val song = PlayerManager.currentSong.value
        if (song == null) {
            Toast.makeText(this, "Tidak ada lagu yang sedang diputar", Toast.LENGTH_SHORT).show()
            return
        }
        val shareText = buildString {
            append("Lagi dengerin \"${song.title}\" — ${song.artist} di AetherListening.")
            append("\nhttps://anonymouscity.cv")
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "${song.title} — ${song.artist}")
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        runCatching {
            startActivity(Intent.createChooser(intent, "Bagikan Lagu"))
        }.onFailure {
            Toast.makeText(this, "Gagal membuka menu bagikan", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSleepTimerDialog() {
        val labels = arrayOf("10 Menit", "15 Menit", "30 Menit", "60 Menit", "Matikan Timer")
        val minutes = listOf(10, 15, 30, 60, 0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Sleep Timer")
            .setItems(labels) { _, which ->
                val min = minutes[which]
                sleepTimerRunnable?.let { handler.removeCallbacks(it) }
                if (min <= 0) {
                    Toast.makeText(this, "Sleep timer dimatikan", Toast.LENGTH_SHORT).show()
                } else {
                    val delayMs = min * 60_000L
                    val r = Runnable {
                        if (PlayerManager.isPlaying.value == true) {
                            PlayerManager.toggle()
                        }
                        Toast.makeText(this, "Sleep timer selesai — pemutaran dijeda", Toast.LENGTH_SHORT).show()
                    }
                    sleepTimerRunnable = r
                    handler.postDelayed(r, delayMs)
                    Toast.makeText(this, "Pemutaran akan dijeda dalam $min menit", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = 48f
                setColor(colorSurface)
                setStroke(2, colorAccent)
            })
        }
        dialog.show()
    }

    private fun showQueueDialog() {
        val queue = PlayerManager.queue()
        if (queue.isEmpty()) {
            Toast.makeText(this, "Antrean kosong", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = queue.mapIndexed { idx, s -> "${idx + 1}. ${s.title} — ${s.artist}" }.toTypedArray()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Antrean Putar (${queue.size} lagu)")
            .setItems(labels) { _, which ->
                PlayerManager.play(queue, which)
            }
            .setNegativeButton("Tutup", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = 48f
                setColor(colorSurface)
                setStroke(2, colorAccent)
            })
        }
        dialog.show()
    }

    private fun showAddToPlaylistDialog(song: Song) {
        val names = PlayerManager.getPlaylistNames()
        val options = mutableListOf("＋ Buat Playlist Baru...")
        names.forEach { options.add("◈ $it") }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Simpan ke Playlist")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
                        hint = "Nama playlist baru..."
                        setTextColor(Color.WHITE)
                        setHintTextColor(colorMuted)
                        setPadding(48, 32, 48, 32)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Buat Playlist Baru")
                        .setView(input)
                        .setPositiveButton("Simpan") { _, _ ->
                            val newName = input.text.toString().trim()
                            if (newName.isNotEmpty()) {
                                PlayerManager.createCustomPlaylist(newName)
                                PlayerManager.addSongToNamedPlaylist(newName, song)
                                Toast.makeText(this, "Ditambahkan ke \"$newName\"", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                } else {
                    val target = names[which - 1]
                    PlayerManager.addSongToNamedPlaylist(target, song)
                    Toast.makeText(this, "Ditambahkan ke \"$target\"", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = 48f
                setColor(colorSurface)
                setStroke(2, colorAccent)
            })
        }
        dialog.show()
    }
    private fun observePlayerState() {
        PlayerManager.currentSong.observe(this) { song ->
            if (song == null) return@observe
            binding.tvTitle.text = song.title
            binding.tvArtist.text = song.artist
            if (!song.coverUrl.isNullOrBlank()) {
                Glide.with(this).load(song.coverUrl).into(binding.ivCover)
            }
            updateLikeIcon(PlayerManager.isLiked(song))

            if (activeSongId != song.id) {
                activeSongId = song.id
                lyricOffsetMs = 0L
                lyricOffsetTv.text = "0.0s"
                currentLyricIndex = -1
                loadVocalLyricsForSong(song)
            }
        }

        PlayerManager.durationMs.observe(this) { dur ->
            if (dur > 0L) {
                binding.seekBar.max = dur.toInt().coerceAtLeast(1)
                tvDurationView?.text = formatTime(dur)
            }
        }

        PlayerManager.isPlaying.observe(this) { playing ->
            binding.btnPlayPause.setImageResource(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
            if (playing && currentLyricLines.isNotEmpty()) {
                ensureVocalSyncLoopStarted()
            }
        }

        PlayerManager.isLoadingStream.observe(this) { loading ->
            if (loading) {
                binding.tvTitle.text = "Memuat stream…"
            } else {
                PlayerManager.currentSong.value?.let { binding.tvTitle.text = it.title }
            }
        }

        PlayerManager.libraryUpdated.observe(this) {
            PlayerManager.currentSong.value?.let { updateLikeIcon(PlayerManager.isLiked(it)) }
        }
    }

    private fun updateLikeIcon(liked: Boolean) {
        btnLikeView?.apply {
            text = if (liked) "♥" else "♡"
            setTextColor(if (liked) Color.parseColor("#FF5C8A") else Color.WHITE)
        }
    }

    private fun setupLyricsPanel() {
        lyricsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.VISIBLE
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(colorSurface)
                setStroke(2, colorStroke)
            }
            setPadding(28, 18, 28, 18)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.23f).toInt()
            ).apply {
                topMargin = 8
                bottomMargin = 10
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 6 }
        }

        lyricsStatusTv = TextView(this).apply {
            text = "◈ VOCAL SYNC LYRICS"
            setTextColor(colorAccent)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        lyricOffsetTv = TextView(this).apply {
            text = "0.0s"
            setTextColor(colorMuted)
            textSize = 11.5f
            setPadding(10, 4, 10, 4)
        }

        fun makeOffsetBtn(label: String, deltaMs: Long): Button {
            return Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 11.5f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(14, 4, 14, 4)
                setOnClickListener {
                    lyricOffsetMs += deltaMs
                    lyricOffsetTv.text = String.format(Locale.US, "%+.1fs", lyricOffsetMs / 1000.0)
                    val idx = VocalSyncLyricsHelper.findActiveIndex(
                        lines = currentLyricLines,
                        positionMs = currentPosMs(),
                        userOffsetMs = lyricOffsetMs
                    )
                    renderLyricLines(idx)
                }
            }
        }

        headerRow.addView(lyricsStatusTv)
        headerRow.addView(makeOffsetBtn("-0.3s", -300L))
        headerRow.addView(lyricOffsetTv)
        headerRow.addView(makeOffsetBtn("+0.3s", +300L))
        lyricsCard.addView(headerRow)

        lyricsScrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        lyricsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        lyricsScrollView.addView(lyricsContainer)
        lyricsCard.addView(lyricsScrollView)
        attachLyricsCardToTopSlot(lyricsCard)
    }

    private fun loadVocalLyricsForSong(song: Song) {
        lyricsJob?.cancel()
        currentLyricLines = emptyList()
        currentLyricIndex = -1
        lyricsContainer.removeAllViews()
        lyricsStatusTv.text = "◈ MENCARI LIRIK SINKRON..."
        hideLegacyTopLyricsPlaceholder()

        lyricsJob = lifecycleScope.launch {
            val cleanTitle = song.title
                .replace(Regex("\\(.*?\\)|\\[.*?\\]|official.*|music video|audio|lyrics?", RegexOption.IGNORE_CASE), "")
                .trim()
            val cleanArtist = OfficialMusicFilter.enhanceQuery(song.artist)
                .removeSuffix(" official audio")
                .replace(Regex("topic|vevo|official", RegexOption.IGNORE_CASE), "")
                .trim()

            val rawLyrics = withTimeoutOrNull(7_000L) {
                fetchLyricsFromLrclib(cleanTitle, cleanArtist)
            }.orEmpty()

            val duration = currentDurMs().coerceAtLeast(180_000L)
            val parsed = VocalSyncLyricsHelper.parseLrcOrPlainText(rawLyrics, duration)

            if (parsed.isNotEmpty()) {
                currentLyricLines = parsed
                lyricsStatusTv.text = "◈ VOCAL SYNC ACTIVE"
                val initialIdx = VocalSyncLyricsHelper.findActiveIndex(
                    lines = currentLyricLines,
                    positionMs = currentPosMs(),
                    userOffsetMs = lyricOffsetMs
                )
                renderLyricLines(initialIdx)
                ensureVocalSyncLoopStarted()
            } else {
                lyricsStatusTv.text = "◈ LIRIK BELUM TERSEDIA"
                lyricsContainer.addView(TextView(this@PlayerActivity).apply {
                    text = "Lirik sinkron untuk lagu ini tidak ditemukan."
                    setTextColor(colorMuted)
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    setPadding(16, 20, 16, 20)
                })
            }
        }
    }

    private suspend fun fetchLyricsFromLrclib(title: String, artist: String): String? {
        return withContext(Dispatchers.IO) {
            runCatching {
                val encTitle = URLEncoder.encode(title, "UTF-8")
                val encArtist = URLEncoder.encode(artist, "UTF-8")
                val url = "https://lrclib.net/api/get?track_name=$encTitle&artist_name=$encArtist"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AetherListening/2.3")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val obj = JSONObject(body)
                    val synced = obj.optString("syncedLyrics", "").trim()
                    if (synced.isNotEmpty()) return@use synced
                    val plain = obj.optString("plainLyrics", "").trim()
                    if (plain.isNotEmpty()) return@use plain
                    null
                }
            }.getOrNull() ?: runCatching {
                val q = URLEncoder.encode("$title $artist", "UTF-8")
                val url = "https://lrclib.net/api/search?q=$q"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AetherListening/2.3")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    if (arr.length() == 0) return@use null
                    val first = arr.getJSONObject(0)
                    val synced = first.optString("syncedLyrics", "").trim()
                    if (synced.isNotEmpty()) return@use synced
                    val plain = first.optString("plainLyrics", "").trim()
                    if (plain.isNotEmpty()) return@use plain
                    null
                }
            }.getOrNull()
        }
    }

    private fun ensureVocalSyncLoopStarted() {
        vocalSyncJob?.cancel()
        vocalSyncJob = VocalSyncLyricsHelper.startVocalSyncLoop(
            scope = lifecycleScope,
            linesProvider = { currentLyricLines },
            positionMsProvider = { currentPosMs() },
            isPlayingProvider = { PlayerManager.isPlaying.value == true },
            offsetMsProvider = { lyricOffsetMs },
            onActiveLineChanged = { idx ->
                renderLyricLines(idx)
            }
        )
    }

    private fun renderLyricLines(activeIdx: Int) {
        if (!::lyricsContainer.isInitialized || currentLyricLines.isEmpty()) return
        val safeIdx = activeIdx.coerceIn(0, currentLyricLines.lastIndex)
        currentLyricIndex = safeIdx

        if (lyricsContainer.childCount != currentLyricLines.size) {
            lyricsContainer.removeAllViews()
            currentLyricLines.forEachIndexed { index, item ->
                val tv = TextView(this).apply {
                    tag = index
                    text = item.text
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(10, 10, 10, 10)
                    setOnClickListener {
                        PlayerManager.seekTo((item.timeMs - 200L).coerceAtLeast(0L))
                        renderLyricLines(index)
                    }
                }
                lyricsContainer.addView(tv)
            }
        }

        for (i in 0 until lyricsContainer.childCount) {
            val tv = lyricsContainer.getChildAt(i) as? TextView ?: continue
            val isCurrent = i == safeIdx
            tv.setTextColor(if (isCurrent) colorAccent else colorMuted)
            tv.textSize = if (isCurrent) 17f else 14f
            tv.setTypeface(tv.typeface, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            tv.alpha = if (isCurrent) 1f else 0.7f
        }

        val targetChild = lyricsContainer.getChildAt(safeIdx) ?: return
        val scrollTarget = (targetChild.top - (lyricsScrollView.height / 2) + (targetChild.height / 2))
            .coerceAtLeast(0)
        lyricsScrollView.smoothScrollTo(0, scrollTarget)
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(progressRunnable)
        handler.post(progressRunnable)
        if (currentLyricLines.isNotEmpty() && PlayerManager.isPlaying.value == true) {
            ensureVocalSyncLoopStarted()
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(progressRunnable)
        vocalSyncJob?.cancel()
    }

    override fun onDestroy() {
        lyricsJob?.cancel()
        vocalSyncJob?.cancel()
        sleepTimerRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(progressRunnable)
        super.onDestroy()
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }
}
