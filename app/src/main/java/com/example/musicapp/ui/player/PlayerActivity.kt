package com.example.musicapp.ui.player

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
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
    private val colorLime = Color.parseColor("#D8F54A")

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

        binding.btnPlayPause.setOnClickListener { PlayerManager.toggle() }
        binding.btnNext.setOnClickListener { PlayerManager.next() }
        binding.btnPrev.setOnClickListener { PlayerManager.previous() }
        binding.btnBack.setOnClickListener { finish() }

        // Tombol Like (Simpan ke Koleksi Disukai)
        binding.btnLikeCard.setOnClickListener {
            val song = PlayerManager.currentSong.value ?: return@setOnClickListener
            val liked = PlayerManager.toggleLike(song)
            updateLikeIcon(liked)
            Toast.makeText(
                this,
                if (liked) "Ditambahkan ke Koleksi Disukai" else "Dihapus dari Disukai",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Tombol Tambah ke Playlist "Best Song"
        val addBestListener = View.OnClickListener {
            val song = PlayerManager.currentSong.value ?: return@OnClickListener
            PlayerManager.addToPlaylist(song)
            Toast.makeText(this, "Ditambahkan ke playlist Best Song!", Toast.LENGTH_SHORT).show()
        }
        binding.btnAddPlaylist.setOnClickListener(addBestListener)
        binding.btnSaveBest.setOnClickListener(addBestListener)

        // Tombol Toggle antara Lirik Besar & Cover Bulat
        val toggleViewMode = View.OnClickListener {
            showingLyrics = !showingLyrics
            binding.lyricsScroll.visibility = if (showingLyrics) View.VISIBLE else View.GONE
            binding.coverCircleCard.visibility = if (showingLyrics) View.GONE else View.VISIBLE
            binding.tvHeaderMode.text = if (showingLyrics) "Lirik dari BiniLyrics ⌄" else "Now Playing"
        }
        binding.btnToggleLyrics.setOnClickListener(toggleViewMode)
        binding.btnSwitchCover.setOnClickListener(toggleViewMode)

        binding.btnShuffle.setOnClickListener {
            val p = PlayerManager.player
            p.shuffleModeEnabled = !p.shuffleModeEnabled
            binding.btnShuffle.alpha = if (p.shuffleModeEnabled) 1.0f else 0.5f
        }

        binding.btnRepeat.setOnClickListener {
            val p = PlayerManager.player
            p.repeatMode = if (p.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            binding.btnRepeat.alpha = if (p.repeatMode != Player.REPEAT_MODE_OFF) 1.0f else 0.5f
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
            binding.tvArtist.text = song.artist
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
            binding.tvLoading.visibility = if (loading) View.VISIBLE else View.GONE
        }

        PlayerManager.durationMs.observe(this) { dur ->
            binding.seekBar.max = dur.toInt()
            binding.tvTotal.text = formatMs(dur)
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

    private fun updateLikeIcon(liked: Boolean) {
        binding.tvHeart.text = if (liked) "♥" else "♡"
        binding.tvHeart.setTextColor(if (liked) colorLime else Color.WHITE)
    }

    private fun updateLyricsDisplay(positionMs: Long) {
        val lines = PlayerManager.currentLyrics.value.orEmpty()
        if (lines.isEmpty()) return

        var activeIdx = 0
        for (i in lines.indices) {
            if (positionMs >= lines[i].first) activeIdx = i else break
        }

        binding.tvLyricActive.text = lines[activeIdx].second
        val upcoming = lines.drop(activeIdx + 1).take(6).joinToString("\n\n") { it.second }
        binding.tvLyricUpcoming.text = upcoming.ifBlank { "♪ • • •" }
    }

    private fun formatMs(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }
}
