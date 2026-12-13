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
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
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
import com.example.musicapp.R
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.ActivityPlayerBinding
import com.example.musicapp.features.OfficialMusicFilter
import com.example.musicapp.lyrics.LyricLineItem
import com.example.musicapp.lyrics.VocalSyncLyricsHelper
import com.example.musicapp.player.PlayerManager
import com.google.android.material.card.MaterialCardView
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
import java.time.Duration
import java.util.Locale

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .callTimeout(Duration.ofSeconds(6))
        .build()

    private var isSeeking = false
    private var coverModeActive = false
    private var activeSongId: String? = null
    private var currentLyricLines: List<LyricLineItem> = emptyList()
    private var currentLyricIndex: Int = -1
    private var lyricOffsetMs: Long = 0L
    private var lyricsJob: Job? = null
    private var vocalSyncJob: Job? = null
    private var sleepTimerRunnable: Runnable? = null

    private var colorBg = Color.parseColor("#F4F6FA")
    private var colorAccent = Color.parseColor("#2B4C7E")
    private var colorSurface = Color.parseColor("#FFFFFF")
    private var colorStroke = Color.parseColor("#282B4C7E")
    private val colorDarkText = Color.parseColor("#1A202C")
    private val colorMuted = Color.parseColor("#64748B")

    private var topCoverWrapper: LinearLayout? = null
    private var topCoverCard: MaterialCardView? = null
    private var topCoverImage: ImageView? = null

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
            binding.tvCurrent.text = formatTime(pos)
            if (dur > 0L) {
                binding.tvTotal.text = formatTime(dur)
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
            v.setPadding(bars.left + 24, bars.top + 16, bars.right + 24, bars.bottom + 16)
            insets
        }

        PlayerManager.init(this)
        ensureTopCoverSlot()
        setupLyricsPanel()
        purgeLegacyLyricsViews()
        applyPlayerTheme()
        bindControls()
        observePlayerState()

        val initialSong = PlayerManager.currentSong.value
        updateCoverArt(initialSong)
        if (initialSong != null) {
            activeSongId = initialSong.id
            loadVocalLyricsForSong(initialSong)
        }
    }

    private fun resolveCoverUrl(song: Song?): String? {
        if (song == null) return null
        val direct = song.coverUrl?.takeIf { it.isNotBlank() }
        if (direct != null) return direct

        val fields = listOf("artworkUrl", "albumArtUrl", "thumbnailUrl", "imageUrl", "cover")
        for (name in fields) {
            val valStr = runCatching {
                val f = song.javaClass.getDeclaredField(name)
                f.isAccessible = true
                f.get(song)?.toString()
            }.getOrNull()
            if (!valStr.isNullOrBlank()) return valStr
        }
        return null
    }

    private fun ensureTopCoverSlot() {
        if (topCoverImage != null) return
        val rootGroup = binding.root as? ViewGroup ?: return

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = 8
                bottomMargin = 12
            }
        }

        val listeningTitle = TextView(this).apply {
            text = "Listening to"
            setTextColor(colorDarkText)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 20)
        }

        val sizePx = (resources.displayMetrics.widthPixels * 0.58f).toInt().coerceAtLeast(320)
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            radius = 60f
            cardElevation = 12f
            setCardBackgroundColor(colorSurface)
            strokeWidth = 2
            strokeColor = colorStroke
            visibility = View.VISIBLE
        }

        val img = ImageView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_app_logo)
        }

        card.addView(img)
        wrapper.addView(listeningTitle)
        wrapper.addView(card)

        val insertIndex = if (rootGroup.childCount > 1) 1 else rootGroup.childCount
        rootGroup.addView(wrapper, insertIndex)

        topCoverWrapper = wrapper
        topCoverCard = card
        topCoverImage = img
    }

    private fun updateCoverArt(song: Song?) {
        ensureTopCoverSlot()
        val url = resolveCoverUrl(song)

        topCoverCard?.visibility = View.VISIBLE
        topCoverImage?.let { target ->
            target.visibility = View.VISIBLE
            if (url != null) {
                Glide.with(this)
                    .load(url)
                    .placeholder(R.drawable.ic_app_logo)
                    .error(R.drawable.ic_app_logo)
                    .into(target)
            } else {
                target.setImageResource(R.drawable.ic_app_logo)
            }
        }

        runCatching {
            if (url != null) {
                Glide.with(this)
                    .load(url)
                    .placeholder(R.drawable.ic_app_logo)
                    .error(R.drawable.ic_app_logo)
                    .into(binding.ivCover)
                Glide.with(this)
                    .load(url)
                    .placeholder(R.drawable.ic_app_logo)
                    .error(R.drawable.ic_app_logo)
                    .into(binding.ivMiniThumb)
            } else {
                binding.ivCover.setImageResource(R.drawable.ic_app_logo)
                binding.ivMiniThumb.setImageResource(R.drawable.ic_app_logo)
            }
        }
    }

    private fun purgeLegacyLyricsViews() {
        runCatching { binding.lyricsScroll.visibility = View.GONE }
        runCatching { binding.coverCircleCard.visibility = View.GONE }
        runCatching { binding.tvLyricActive.visibility = View.GONE }
        runCatching { binding.tvLyricUpcoming.visibility = View.GONE }
    }

    private fun applyPlayerTheme() {
        val themeIndex = getSharedPreferences("aether_user_prefs", MODE_PRIVATE)
            .getInt("theme_index", 0)
        when (themeIndex) {
            1 -> {
                colorBg = Color.parseColor("#EEF2F7")
                colorAccent = Color.parseColor("#1E3A8A")
                colorSurface = Color.parseColor("#FFFFFF")
                colorStroke = Color.parseColor("#261E3A8A")
            }
            2 -> {
                colorBg = Color.parseColor("#F5F6F8")
                colorAccent = Color.parseColor("#2563EB")
                colorSurface = Color.parseColor("#FFFFFF")
                colorStroke = Color.parseColor("#262563EB")
            }
            else -> {
                colorBg = Color.parseColor("#F4F6FA")
                colorAccent = Color.parseColor("#2B4C7E")
                colorSurface = Color.parseColor("#FFFFFF")
                colorStroke = Color.parseColor("#282B4C7E")
            }
        }

        binding.playerRoot.setBackgroundColor(colorBg)
        binding.tvHeaderMode.setTextColor(colorMuted)
        binding.tvTitle.setTextColor(colorDarkText)
        binding.tvArtist.setTextColor(colorMuted)
        binding.tvCurrent.setTextColor(colorMuted)
        binding.tvTotal.setTextColor(colorMuted)
        binding.btnBack.imageTintList = ColorStateList.valueOf(colorDarkText)
        binding.btnLikeCard.setCardBackgroundColor(colorSurface)
        binding.btnLikeCard.strokeColor = colorStroke
        updateLikeIcon(PlayerManager.currentSong.value?.let { PlayerManager.isLiked(it) } == true)

        binding.cardPlayPause.setCardBackgroundColor(colorAccent)
        binding.btnPlayPause.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.btnPrev.imageTintList = ColorStateList.valueOf(colorDarkText)
        binding.btnNext.imageTintList = ColorStateList.valueOf(colorDarkText)
        binding.btnShuffle.setTextColor(colorDarkText)
        binding.btnRepeat.setTextColor(colorDarkText)

        binding.seekBar.progressTintList = ColorStateList.valueOf(colorAccent)
        binding.seekBar.thumbTintList = ColorStateList.valueOf(colorAccent)
        binding.seekBar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))

        binding.btnSaveBest.setTextColor(colorAccent)
        binding.btnSleepTimer.setTextColor(colorDarkText)
        binding.btnSwitchCover.setTextColor(colorMuted)

        topCoverCard?.apply {
            setCardBackgroundColor(colorSurface)
            strokeColor = colorStroke
        }

        if (::lyricsStatusTv.isInitialized) {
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

        binding.btnLikeCard.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            val nowLiked = PlayerManager.toggleLike(song)
            updateLikeIcon(nowLiked)
            Toast.makeText(
                this,
                if (nowLiked) "Ditambahkan ke Disukai" else "Dihapus dari Disukai",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnAddPlaylist.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            showAddToPlaylistDialog(song)
        }

        binding.btnSaveBest.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            showAddToPlaylistDialog(song)
        }

        binding.btnToggleLyrics.setOnClickListener {
            showLyricsPopupDialog()
        }

        binding.btnSleepTimer.setOnClickListener { showSleepTimerDialog() }

        binding.btnSwitchCover.setOnClickListener {
            coverModeActive = !coverModeActive
            topCoverCard?.let { card ->
                val size = if (coverModeActive) {
                    (resources.displayMetrics.widthPixels * 0.66f).toInt().coerceAtLeast(360)
                } else {
                    (resources.displayMetrics.widthPixels * 0.58f).toInt().coerceAtLeast(320)
                }
                card.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            }
            Toast.makeText(
                this,
                if (coverModeActive) "Mode Cover Besar aktif" else "Mode Cover Standar aktif",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.tvCurrent.text = formatTime(progress.toLong())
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

    private fun createDarkTextAdapter(items: Array<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.apply {
                    setTextColor(colorDarkText)
                    textSize = 14.5f
                }
                return view
            }
        }
    }

    private fun styleLightDialog(dialog: AlertDialog) {
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = 48f
                setColor(colorSurface)
                setStroke(2, colorAccent)
            })
            val titleId = resources.getIdentifier("alertTitle", "id", "android")
            dialog.findViewById<TextView>(titleId)?.setTextColor(colorDarkText)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(colorAccent)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(colorMuted)
        }
    }

    private fun showSleepTimerDialog() {
        val labels = arrayOf("10 Menit", "15 Menit", "30 Menit", "60 Menit", "Matikan Timer")
        val minutes = listOf(10, 15, 30, 60, 0)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Sleep Timer")
            .setAdapter(createDarkTextAdapter(labels)) { _, which ->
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
        styleLightDialog(dialog)
        dialog.show()
    }

    private fun showAddToPlaylistDialog(song: Song) {
        val names = PlayerManager.getPlaylistNames()
        val options = mutableListOf("＋ Buat Playlist Baru...")
        names.forEach { options.add("◈ $it") }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Simpan ke Playlist")
            .setAdapter(createDarkTextAdapter(options.toTypedArray())) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
                        hint = "Nama playlist baru..."
                        setTextColor(colorDarkText)
                        setHintTextColor(colorMuted)
                        setPadding(48, 32, 48, 32)
                    }
                    val createDlg = AlertDialog.Builder(this)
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
                        .create()
                    styleLightDialog(createDlg)
                    createDlg.show()
                } else {
                    val target = names[which - 1]
                    PlayerManager.addSongToNamedPlaylist(target, song)
                    Toast.makeText(this, "Ditambahkan ke \"$target\"", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        styleLightDialog(dialog)
        dialog.show()
    }

    private fun observePlayerState() {
        PlayerManager.currentSong.observe(this) { song ->
            if (song == null) return@observe
            binding.tvTitle.text = song.title
            binding.tvArtist.text = song.artist
            updateCoverArt(song)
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
                binding.tvTotal.text = formatTime(dur)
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
            binding.tvLoading.visibility = if (loading) View.VISIBLE else View.GONE
        }

        PlayerManager.libraryUpdated.observe(this) {
            PlayerManager.currentSong.value?.let { updateLikeIcon(PlayerManager.isLiked(it)) }
        }
    }

    private fun updateLikeIcon(liked: Boolean) {
        binding.tvHeart.text = if (liked) "♥" else "♡"
        binding.tvHeart.setTextColor(if (liked) Color.parseColor("#E11D48") else colorDarkText)
    }
    private fun setupLyricsPanel() {
        lyricsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = 36f
                setColor(colorSurface)
                setStroke(2, colorStroke)
            }
            setPadding(24, 18, 24, 18)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
        }

        lyricsStatusTv = TextView(this).apply {
            text = "◈ VOCAL SYNC"
            setTextColor(colorAccent)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        lyricOffsetTv = TextView(this).apply {
            text = "0.0s"
            setTextColor(colorMuted)
            textSize = 12f
            setPadding(10, 2, 10, 2)
        }

        fun makeOffsetBtn(label: String, deltaMs: Long): Button {
            return Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = label
                setTextColor(colorDarkText)
                textSize = 12f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(12, 2, 12, 2)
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
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.36f).toInt().coerceAtLeast(240)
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
    }

    private fun showLyricsPopupDialog() {
        if (currentLyricLines.isEmpty()) {
            PlayerManager.currentSong.value?.let { loadVocalLyricsForSong(it) }
        }
        (lyricsCard.parent as? ViewGroup)?.removeView(lyricsCard)
        lyricsCard.visibility = View.VISIBLE

        val dialog = AlertDialog.Builder(this)
            .setView(lyricsCard)
            .setPositiveButton("Tutup", null)
            .create()
        styleLightDialog(dialog)
        dialog.setOnDismissListener {
            (lyricsCard.parent as? ViewGroup)?.removeView(lyricsCard)
            lyricsCard.visibility = View.GONE
        }
        dialog.show()
        renderLyricLines(currentLyricIndex)
    }

    private fun loadVocalLyricsForSong(song: Song) {
        lyricsJob?.cancel()
        currentLyricLines = emptyList()
        currentLyricIndex = -1
        lyricsContainer.removeAllViews()
        lyricsStatusTv.text = "◈ VOCAL SYNC"
        purgeLegacyLyricsViews()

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
                lyricsStatusTv.text = "◈ LIRIK KOSONG"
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
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setLineSpacing(5f, 1.15f)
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
            tv.textSize = if (isCurrent) 20.5f else 16.5f
            tv.setTypeface(tv.typeface, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            tv.alpha = if (isCurrent) 1f else 0.85f
        }

        val targetChild = lyricsContainer.getChildAt(safeIdx) ?: return
        val scrollTarget = (targetChild.top - (lyricsScrollView.height / 2) + (targetChild.height / 2))
            .coerceAtLeast(0)
        lyricsScrollView.smoothScrollTo(0, scrollTarget)
    }

    override fun onStart() {
        super.onStart()
        purgeLegacyLyricsViews()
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
