package com.example.musicapp.ui

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.media3.common.Player
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.data.LikesStore
import com.example.musicapp.data.Song
import com.example.musicapp.databinding.FragmentPlayerBinding
import com.example.musicapp.formatTime
import com.example.musicapp.player.PlayerManager

class PlayerFragment : Fragment() {
    private var _b: FragmentPlayerBinding? = null
    private val b get() = _b!!
    private val handler = Handler(Looper.getMainLooper())
    private var dragging = false
    private val lime = Color.parseColor("#D8F54A")

    private val ticker = object : Runnable {
        override fun run() {
            val p = PlayerManager.player
            val dur = if (p.duration > 0) p.duration
            else (PlayerManager.currentSong.value?.duration ?: 0) * 1000L
            if (!dragging) {
                b.seek.max = dur.toInt()
                b.seek.progress = p.currentPosition.toInt()
                b.tvPos.text = formatTime(p.currentPosition)
            }
            b.tvDur.text = formatTime(dur)
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentPlayerBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val p = PlayerManager.player

        b.btnClose.setOnClickListener { parentFragmentManager.popBackStack() }
        b.btnPlay.setOnClickListener { PlayerManager.toggle() }
        b.btnNext.setOnClickListener { p.seekToNext() }
        b.btnPrev.setOnClickListener { p.seekToPrevious() }

        b.btnShuffle.setOnClickListener {
            p.shuffleModeEnabled = !p.shuffleModeEnabled
            tintModes()
        }
        b.btnRepeat.setOnClickListener {
            p.repeatMode = when (p.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            if (p.repeatMode == Player.REPEAT_MODE_ONE)
                Toast.makeText(requireContext(), "Ulangi satu lagu", Toast.LENGTH_SHORT).show()
            tintModes()
        }
        b.btnLike.setOnClickListener {
            PlayerManager.currentSong.value?.let { LikesStore.toggle(it) }
        }

        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) b.tvPos.text = formatTime(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                dragging = false
                p.seekTo(b.seek.progress.toLong())
            }
        })

        PlayerManager.currentSong.observe(viewLifecycleOwner) { it?.let(::bind) }
        PlayerManager.isPlaying.observe(viewLifecycleOwner) {
            b.btnPlay.setImageResource(if (it) R.drawable.ic_pause else R.drawable.ic_play)
        }
        LikesStore.liked.observe(viewLifecycleOwner) { updateHeart() }
        tintModes()
    }

    private fun bind(s: Song) {
        b.tvTitle.text = s.title
        b.tvArtist.text = s.artist
        Glide.with(this).load(s.imageUrl).placeholder(R.drawable.bg_placeholder).into(b.cover)
        updateHeart()
    }

    private fun updateHeart() {
        val s = PlayerManager.currentSong.value
        val liked = s != null && LikesStore.isLiked(s.id)
        b.btnLike.setImageResource(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart)
        b.btnLike.setColorFilter(if (liked) lime else Color.WHITE)
    }

    private fun tintModes() {
        val p = PlayerManager.player
        b.btnShuffle.setColorFilter(if (p.shuffleModeEnabled) lime else Color.WHITE)
        b.btnRepeat.setColorFilter(if (p.repeatMode != Player.REPEAT_MODE_OFF) lime else Color.WHITE)
    }

    override fun onStart() { super.onStart(); handler.post(ticker) }
    override fun onStop() { super.onStop(); handler.removeCallbacks(ticker) }
    override fun onDestroyView() { super.onDestroyView(); handler.removeCallbacks(ticker); _b = null }
}
