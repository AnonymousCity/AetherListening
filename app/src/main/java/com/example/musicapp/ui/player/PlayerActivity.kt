package com.example.musicapp.ui.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.EditText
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
import androidx.media3.common.Player
import com.bumptech.glide.Glide
import com.example.musicapp.databinding.ActivityPlayerBinding
import com.example.musicapp.player.PlayerManager

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var userSeeking = false
    private var showingLyrics = true

    private var colorBg = Color.parseColor("#161124")
    private var colorAccent = Color.parseColor("#D8F54A")
    private var colorSurface = Color.parseColor("#241D35")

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

        applySavedThemeToPlayer()

        binding.btnPlayPause.setOnClickListener { PlayerManager.toggle() }
        binding.btnNext.setOnClickListener { PlayerManager.next() }
        binding.btnPrev.setOnClickListener { PlayerManager.previous() }
        binding.btnBack.setOnClickListener { finish() }

        binding.btnLikeCard.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            val liked = PlayerManager.toggleLike(song)
            updateLikeIcon(liked)
            Toast.makeText(this, if (liked) "Disimpan ke Koleksi Disukai" else "Dihapus dari Disukai", Toast.LENGTH_SHORT).show()
        }

        val openPlaylistPicker = View.OnClickListener { showAddToPlaylistDialog() }
        binding.btnAddPlaylist.setOnClickListener(openPlaylistPicker)
        binding.btnAddPlaylistCard.setOnClickListener(openPlaylistPicker)

        // Tombol ◈ PLAYLIST membuka menu Queue Sheet, Kelola Playlist & Simpan Offline
        binding.btnSaveBest.setOnClickListener { showQueueAndLibrarySheet() }
        binding.btnSleepTimer.setOnClickListener { showSleepTimerDialog() }
        binding.tvHeaderMode.setOnClickListener { showLyricsSyncAdjustDialog() }

        val toggleViewMode = View.OnClickListener {
            showingLyrics = !showingLyrics
            binding.lyricsScroll.visibility = if (showingLyrics) View.VISIBLE else View.GONE
            binding.coverCircleCard.visibility = if (showingLyrics) View.GONE else View.VISIBLE
            binding.tvHeaderMode.text = if (showingLyrics) "◈ SYNCED LYRICS · TAP TO CALIBRATE ⌄" else "◉ NOW PLAYING · VINYL MODE"
        }
        binding.btnToggleLyrics.setOnClickListener(toggleViewMode)
        binding.btnSwitchCover.setOnClickListener(toggleViewMode)

        binding.btnShuffle.setOnClickListener {
            val p = PlayerManager.player
            p.shuffleModeEnabled = !p.shuffleModeEnabled
            binding.btnShuffle.setTextColor(if (p.shuffleModeEnabled) colorAccent else Color.WHITE)
        }

        binding.btnRepeat.setOnClickListener {
            val p = PlayerManager.player
            p.repeatMode = if (p.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            binding.btnRepeat.setTextColor(if (p.repeatMode != Player.REPEAT_MODE_OFF) colorAccent else Color.WHITE)
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.tvCurrent.text = formatMs(progress.toLong())
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                userSeeking = false
                PlayerManager.seekTo(seekBar?.progress?.toLong() ?: 0L)
            }
        })

        PlayerManager.currentSong.observe(this) { song ->
            if (song == null) { finish(); return@observe }
            binding.tvTitle.text = song.title
            binding.tvArtist.text = if (PlayerManager.isOfflineCached(song)) "${song.artist} · OFFLINE" else song.artist
            updateLikeIcon(PlayerManager.isLiked(song))
            Glide.with(this).load(song.coverUrl).into(binding.ivCover)
            Glide.with(this).load(song.coverUrl).into(binding.ivMiniThumb)
        }

        PlayerManager.isPlaying.observe(this) { playing ->
            binding.btnPlayPause.setImageResource(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
        }

        PlayerManager.isLoadingStream.observe(this) { loading ->
            if (loading) {
                binding.tvLoading.visibility = View.VISIBLE
                binding.tvLoading.text = "◈ Memuat stream audio..."
                binding.tvLoading.setTextColor(colorAccent)
            } else if (PlayerManager.lastErrorMessage.value == null) {
                binding.tvLoading.visibility = View.GONE
            }
        }

        PlayerManager.lastErrorMessage.observe(this) { err ->
            if (!err.isNullOrBlank()) {
                binding.tvLoading.visibility = View.VISIBLE
                binding.tvLoading.text = "◈ $err · KETUK COBA ULANG"
                binding.tvLoading.setTextColor(Color.parseColor("#FF6B8B"))
                binding.tvLoading.setOnClickListener { PlayerManager.retryCurrentPlayback() }
            } else {
                binding.tvLoading.setOnClickListener(null)
            }
        }

        PlayerManager.durationMs.observe(this) { dur ->
            binding.seekBar.max = dur.toInt()
            binding.tvTotal.text = formatMs(dur)
        }

        PlayerManager.sleepTimerMinutes.observe(this) { mins ->
            binding.btnSleepTimer.text = if (mins > 0) "⧗ ${mins}M" else "⧗ TIMER"
            binding.btnSleepTimer.setTextColor(if (mins > 0) colorAccent else Color.WHITE)
        }

        PlayerManager.currentLyrics.observe(this) {
            updateLyricsDisplay(PlayerManager.positionMs.value ?: 0L)
        }

        PlayerManager.positionMs.observe(this) { pos ->
            if (!userSeeking) {
                binding.seekBar.progress = pos.toInt()
                binding.tvCurrent.text = formatMs(pos)
            }
            updateLyricsDisplay(pos)
        }
    }

    private fun showQueueAndLibrarySheet() {
        val song = PlayerManager.currentSong.value ?: return
        val cached = PlayerManager.isOfflineCached(song)
        val queue = PlayerManager.queue()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 32, 36, 24)
        }

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 20)
        }
        val btnOffline = TextView(this).apply {
            text = if (cached) "◈ Tersimpan Offline" else "＋ Simpan Offline"
            setTextColor(colorAccent)
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(colorBg)
                setStroke(2, colorAccent)
            }
            setOnClickListener {
                if (!cached) {
                    Toast.makeText(this@PlayerActivity, "Mengunduh ke cache offline...", Toast.LENGTH_SHORT).show()
                    PlayerManager.saveOfflineSong(song) { ok ->
                        Toast.makeText(
                            this@PlayerActivity,
                            if (ok) "Lagu siap diputar offline!" else "Gagal mengunduh offline",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    PlayerManager.removeOfflineSong(song)
                    Toast.makeText(this@PlayerActivity, "Cache offline dihapus", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnRetry = TextView(this).apply {
            text = "↻ Coba Ulang"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(24, 14, 24, 14)
            setOnClickListener { PlayerManager.retryCurrentPlayback() }
        }
        actionRow.addView(btnOffline)
        actionRow.addView(btnRetry)
        root.addView(actionRow)

        root.addView(TextView(this).apply {
            text = "◈ ANTREAN AKTIF (${queue.size} LAGU)"
            setTextColor(colorAccent)
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(4, 4, 0, 10)
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 520)
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Antrean & Kontrol Lagu")
            .setView(root)
            .setPositiveButton("Tutup", null)
            .create()

        queue.forEachIndexed { idx, qSong ->
            val isNow = qSong.id == song.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(8, 14, 8, 14)
            }
            val titleTv = TextView(this).apply {
                text = "${if (isNow) "▶ " else "${idx + 1}. "}${qSong.title} — ${qSong.artist}"
                setTextColor(if (isNow) colorAccent else Color.WHITE)
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    dialog.dismiss()
                    PlayerManager.playFromQueueAt(idx)
                }
            }
            val upBtn = TextView(this).apply {
                text = "↑"
                setTextColor(colorAccent)
                textSize = 15f
                setPadding(18, 0, 12, 0)
                setOnClickListener {
                    if (idx > 0) {
                        PlayerManager.moveQueueItem(idx, idx - 1)
                        dialog.dismiss()
                        showQueueAndLibrarySheet()
                    }
                }
            }
            val delBtn = TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor("#FF6B8B"))
                textSize = 14f
                setPadding(12, 0, 4, 0)
                setOnClickListener {
                    PlayerManager.removeQueueItem(idx)
                    dialog.dismiss()
                    showQueueAndLibrarySheet()
                }
            }
            row.addView(titleTv)
            if (idx > 0) row.addView(upBtn)
            if (queue.size > 1) row.addView(delBtn)
            listBox.addView(row)
        }

        scroll.addView(listBox)
        root.addView(scroll)
        styleDialog(dialog)
        dialog.show()
    }

    private fun applySavedThemeToPlayer() {
        val idx = getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE).getInt("theme_index", 0)
        when (idx) {
            1 -> {
                colorBg = Color.parseColor("#05070B")
                colorAccent = Color.parseColor("#00F0FF")
                colorSurface = Color.parseColor("#0E1520")
            }
            2 -> {
                colorBg = Color.parseColor("#14091D")
                colorAccent = Color.parseColor("#FF4D94")
                colorSurface = Color.parseColor("#241233")
            }
            else -> {
                colorBg = Color.parseColor("#161124")
                colorAccent = Color.parseColor("#D8F54A")
                colorSurface = Color.parseColor("#241D35")
            }
        }
        binding.playerRoot.setBackgroundColor(colorBg)
        binding.tvLyricActive.setTextColor(colorAccent)
        binding.cardPlayPause.setCardBackgroundColor(colorAccent)
        binding.btnAddPlaylistCard.strokeColor = colorAccent
        binding.btnAddPlaylist.setTextColor(colorAccent)
        binding.btnSaveBest.setTextColor(colorAccent)
        binding.btnToggleLyrics.strokeColor = colorAccent
        binding.seekBar.progressTintList = ColorStateList.valueOf(colorAccent)
        binding.seekBar.thumbTintList = ColorStateList.valueOf(colorAccent)
    }

    private fun styleDialog(dialog: AlertDialog) {
        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                cornerRadius = 56f
                setColor(colorSurface)
                setStroke(3, colorAccent)
            }
            dialog.window?.setBackgroundDrawable(bg)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(colorAccent)
        }
    }

    private fun showAddToPlaylistDialog() {
        val song = PlayerManager.currentSong.value ?: return
        val existing = PlayerManager.getPlaylistNames()
        val options = (listOf("＋  Buat Playlist Baru...") + existing.map { "◈  Simpan ke: $it" }).toTypedArray()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Simpan \"${song.title}\" ke Playlist")
            .setItems(options) { _, which ->
                if (which == 0) {
                    showCreateNewPlaylistDialog(song)
                } else {
                    val chosenName = existing[which - 1]
                    PlayerManager.addSongToNamedPlaylist(chosenName, song)
                    Toast.makeText(this, "Ditambahkan ke playlist \"$chosenName\"", Toast.LENGTH_SHORT).show()
                }
            }
            .create()
        styleDialog(dialog)
        dialog.show()
    }

    private fun showCreateNewPlaylistDialog(songToAdd: com.example.musicapp.data.Song) {
        val input = EditText(this).apply {
            hint = "Nama playlist baru (misal: Night Drive)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(48, 36, 48, 36)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Buat Playlist Baru")
            .setView(input)
            .setPositiveButton("Buat & Simpan") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    PlayerManager.addSongToNamedPlaylist(name, songToAdd)
                    Toast.makeText(this, "Playlist \"$name\" dibuat & lagu disimpan!", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        styleDialog(dialog)
        dialog.show()
    }

    private fun showSleepTimerDialog() {
        val items = arrayOf(
            "✕  Matikan Sleep Timer",
            "⧗  10 Menit",
            "⧗  15 Menit",
            "⧗  30 Menit",
            "⧗  45 Menit",
            "⧗  60 Menit (1 Jam)"
        )
        val mins = intArrayOf(0, 10, 15, 30, 45, 60)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Sleep Timer Otomatis")
            .setItems(items) { _, i ->
                PlayerManager.setSleepTimer(mins[i])
                val msg = if (mins[i] == 0) "Sleep Timer dimatikan" else "Musik berhenti dalam ${mins[i]} menit"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
            .create()
        styleDialog(dialog)
        dialog.show()
    }

    private fun showLyricsSyncAdjustDialog() {
        val options = arrayOf(
            "«  Lambatkan Lirik 2.0 Detik (Jika lirik terlalu cepat)",
            "‹  Lambatkan Lirik 0.8 Detik",
            "◈  Reset ke Waktu Default (0.0s)",
            "›  Cepatkan Lirik 0.8 Detik",
            "»  Cepatkan Lirik 2.0 Detik (Jika lirik terlambat)"
        )
        val deltas = longArrayOf(-2000L, -800L, 0L, 800L, 2000L)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Kalibrasi Ketukan Lirik & Vokal")
            .setItems(options) { _, i ->
                if (i == 2) PlayerManager.lyricsOffsetMs.value = 0L
                else PlayerManager.adjustLyricsOffset(deltas[i])
                updateLyricsDisplay(PlayerManager.positionMs.value ?: 0L)
                Toast.makeText(this, "Timing lirik dikalibrasi", Toast.LENGTH_SHORT).show()
            }
            .create()
        styleDialog(dialog)
        dialog.show()
    }

    private fun updateLikeIcon(liked: Boolean) {
        binding.tvHeart.text = if (liked) "♥" else "♡"
        binding.tvHeart.setTextColor(if (liked) colorAccent else Color.WHITE)
    }

    private fun updateLyricsDisplay(positionMs: Long) {
        val lines = PlayerManager.currentLyrics.value.orEmpty()
        if (lines.isEmpty()) return

        val effectivePos = (positionMs + (PlayerManager.lyricsOffsetMs.value ?: 0L)).coerceAtLeast(0L)
        var activeIdx = 0
        for (i in lines.indices) {
            if (effectivePos >= lines[i].first) activeIdx = i else break
        }

        binding.tvLyricActive.text = lines[activeIdx].second
        val upcoming = lines.drop(activeIdx + 1).take(6).joinToString("\n\n") { it.second }
        binding.tvLyricUpcoming.text = upcoming.ifBlank { "◈  ◈  ◈" }
    }

    private fun formatMs(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }
}
