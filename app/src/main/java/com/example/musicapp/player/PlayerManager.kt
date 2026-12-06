package com.example.musicapp.player

import android.content.Context
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.musicapp.data.Song

object PlayerManager {
    lateinit var player: ExoPlayer
        private set

    private var queue: List<Song> = emptyList()
    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)

    fun init(context: Context) {
        if (::player.isInitialized) return
        val attrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()
        player = ExoPlayer.Builder(context.applicationContext)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentSong.value = queue.getOrNull(player.currentMediaItemIndex)
            }
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
            }
        })
    }

    private fun item(s: Song) = MediaItem.Builder().setMediaId(s.id).setUri(s.audioUrl).build()

    fun play(songs: List<Song>, index: Int) {
        if (songs.isEmpty()) return
        queue = songs
        player.setMediaItems(songs.map { item(it) }, index, 0L)
        player.prepare()
        player.play()
        currentSong.value = songs[index]
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.isEmpty()) { play(songs, 0); return }
        queue = queue + songs
        player.addMediaItems(songs.map { item(it) })
    }

    fun toggle() {
        if (player.isPlaying) player.pause() else player.play()
    }
}
