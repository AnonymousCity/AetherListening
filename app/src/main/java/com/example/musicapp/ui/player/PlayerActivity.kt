package com.example.musicapp.ui.player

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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient()

    private var isSeeking = false
    private var lyricsVisible = false
    private var activeSongId: String? = null
    private var currentLyricLines: List<LyricLineItem> = emptyList()
    private var currentLyricIndex: Int = -1
    private var lyricOffsetMs: Long = 0L
    private var lyricsJob: Job? = null
    private var vocalSyncJob: Job? = null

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

    private lateinit var lyricsCard: LinearLayout
    private lateinit var lyricsScrollView: ScrollView
    private lateinit var lyricsContainer: LinearLayout
    private lateinit var lyricsStatusTv: TextView
    private lateinit var lyricOffsetTv: TextView

    private fun currentPosMs(): Long {
        val fromLiveData = runCatching {
            val field = PlayerManager::class.java.getDeclaredField("positionMs")
            field.isAccessible = true
            (field.get(PlayerManager) as? androidx.lifecycle.LiveData<*>)?.value as? Long
        }.getOrNull()
        if (fromLiveData != null && fromLiveData > 0L) return fromLiveData

        val fromExo = runCatching {
            val field = PlayerManager::class.java.getDeclaredField("exoPlayer")
            field.isAccessible = true
            val player = field.get(PlayerManager)
            player?.javaClass?.getMethod("currentPosition")?.invoke(player) as? Long
                ?: player?.javaClass?.getMethod("getCurrentPosition")?.invoke(player) as? Long
        }.getOrNull()
        return fromExo ?: (binding.seekBar.progress.toLong())
    }

    private fun currentDurMs(): Long {
        val fromLive = PlayerManager.durationMs.value ?: 0L
        if (fromLive > 0L) return fromLive

        val fromExo = runCatching {
            val field = PlayerManager::class.java.getDeclaredField("exoPlayer")
            field.isAccessible = true
            val player = field.get(PlayerManager)
            val d = player?.javaClass?.getMethod("duration")?.invoke(player) as? Long
                ?: player?.javaClass?.getMethod("getDuration")?.invoke(player) as? Long
                ?: 0L
            if (d > 0L) d else 0L
        }.getOrNull() ?: 0L
        return fromExo
    }
    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!isSeeking) {
                val dur = currentDurMs()
                val pos = currentPosMs()
                if (dur > 0L) {
                    binding.seekBar.max = dur.toInt().coerceAtLeast(1)
                    binding.seekBar.progress = pos.toInt().coerceIn(0, binding.seekBar.max)
                    tvElapsedView?.text = formatTime(pos)
                    tvDurationView?.text = formatTime(dur)
                }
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
    }

    private fun bindOptionalViews() {
        fun findTvByIdName(name: String): TextView? {
            val id = resources.getIdentifier(name, "id", packageName)
            return if (id != 0) findViewById<TextView>(id) else null
        }
        fun findViewByIdName(name: String): View? {
            val id = resources.getIdentifier(name, "id", packageName)
            return if (id != 0) findViewById<View>(id) else null
        }

        tvElapsedView = findTvByIdName("tv_elapsed") ?: findTvByIdName("tvElapsed")
        tvDurationView = findTvByIdName("tv_duration") ?: findTvByIdName("tvDuration")
        btnQueueView = findViewByIdName("btn_queue") ?: findViewByIdName("btnQueue")
        btnLyricsView = findTvByIdName("btn_lyrics") ?: findTvByIdName("btnLyrics")
        btnLikeView = findTvByIdName("btn_like") ?: findTvByIdName("btnLike")
        btnAddPlaylistView = findViewByIdName("btn_add_playlist") ?: findViewByIdName("btnAddPlaylist")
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
            btnLyricsView?.alpha = if (lyricsVisible) 1f else 0.85f
            if (lyricsVisible && currentLyricLines.isEmpty()) {
                PlayerManager.currentSong.value?.let { loadVocalLyricsForSong(it) }
            }
        }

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
                currentLyricIndex = -1
                loadVocalLyricsForSong(song)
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
        btnLikeView?.text = if (liked) "♥" else "♡"
        btnLikeView?.setTextColor(if (liked) Color.parseColor("#FF5C8A") else Color.WHITE)
    }

    private fun setupLyricsPanel() {
        lyricsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(colorSurface)
                setStroke(2, colorStroke)
            }
            setPadding(28, 22, 28, 22)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.28f).toInt()
            ).apply {
                topMargin = 16
                bottomMargin = 12
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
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
            setPadding(12, 4, 12, 4)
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
                setPadding(16, 4, 16, 4)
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

        val rootGroup = binding.root as? ViewGroup
        if (rootGroup != null) {
            val anchorIndex = btnLyricsView?.let { rootGroup.indexOfChild(it) } ?: -1
            val idx = if (anchorIndex >= 0) anchorIndex + 1 else rootGroup.childCount
            rootGroup.addView(lyricsCard, idx.coerceAtMost(rootGroup.childCount))
        }
    }
    private fun loadVocalLyricsForSong(song: Song) {
        lyricsJob?.cancel()
        currentLyricLines = emptyList()
        currentLyricIndex = -1
        lyricsContainer.removeAllViews()
        lyricsStatusTv.text = "◈ MENCARI LIRIK SINKRON..."

        lyricsJob = lifecycleScope.launch {
            val cleanTitle = song.title
                .replace(Regex("\\(.*?\\)|\\[.*?\\]|official.*|music video|audio|lyrics?", RegexOption.IGNORE_CASE), "")
                .trim()
            val cleanArtist = OfficialMusicFilter.enhanceQuery(song.artist)
                .removeSuffix(" official audio")
                .replace(Regex("topic|vevo|official", RegexOption.IGNORE_CASE), "")
                .trim()

            val rawLyrics = fetchLyricsFromLrclib(cleanTitle, cleanArtist).orEmpty()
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
                    text = "Lirik sinkron untuk lagu ini belum tersedia."
                    setTextColor(colorMuted)
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    setPadding(16, 28, 16, 28)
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
                    textSize = 15.5f
                    gravity = Gravity.CENTER
                    setPadding(12, 12, 12, 12)
                    setOnClickListener {
                        PlayerManager.seekTo((item.timeMs - 180L).coerceAtLeast(0L))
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
            tv.textSize = if (isCurrent) 17.5f else 14.5f
            tv.setTypeface(tv.typeface, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            tv.alpha = if (isCurrent) 1f else 0.72f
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
