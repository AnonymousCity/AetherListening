package com.example.musicapp.player

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import com.example.musicapp.data.Song
import com.example.musicapp.spotify.repository.SpotifyRepository
import com.example.musicapp.youtube.YoutubeMusicSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object PlayerManager {

    lateinit var player: ExoPlayer
        private set

    private var mediaSession: MediaSession? = null
    private var appContext: Context? = null

    private var queue: MutableList<Song> = mutableListOf()
    private var currentIndex: Int = 0
    private var triedSoundCloudFallback: Boolean = false

    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)
    val isLoadingStream = MutableLiveData(false)

    val positionMs = MutableLiveData(0L)
    val durationMs = MutableLiveData(0L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resolveJob: Job? = null
    private var positionTicker: Job? = null

    fun init(context: Context) {
        if (::player.isInitialized) return
        appContext = context.applicationContext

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
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
                if (playing) startPositionTicker() else stopPositionTicker()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    isLoadingStream.value = false
                    val dur = player.duration
                    if (dur > 0) durationMs.value = dur
                } else if (state == Player.STATE_ENDED) {
                    next()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val song = currentSong.value
                // Jika stream YouTube terkena HTTP 403 di ExoPlayer, otomatis alihkan ke stream SoundCloud
                if (song != null && !triedSoundCloudFallback) {
                    triedSoundCloudFallback = true
                    isLoadingStream.value = true
                    resolveJob?.cancel()
                    resolveJob = scope.launch {
                        val scUrl = YoutubeMusicSource.resolveViaSoundCloud("${song.title} ${song.artist}")
                        isLoadingStream.value = false
                        if (!scUrl.isNullOrBlank()) {
                            startPlaybackWithUrl(song, scUrl)
                        } else {
                            appContext?.let {
                                Toast.makeText(it, "Gagal memutar (${error.errorCodeName})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    return
                }

                isLoadingStream.value = false
                appContext?.let {
                    Toast.makeText(it, "Gagal memutar (${error.errorCodeName})", Toast.LENGTH_SHORT).show()
                }
            }
        })

        runCatching {
            val sessionActivityIntent =
                context.packageManager.getLaunchIntentForPackage(context.packageName)
            val builder = MediaSession.Builder(context.applicationContext, player)
            if (sessionActivityIntent != null) {
                builder.setSessionActivity(
                    android.app.PendingIntent.getActivity(
                        context.applicationContext,
                        0,
                        sessionActivityIntent,
                        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                )
            }
            mediaSession = builder.build()
        }
    }

    fun mediaSession(): MediaSession? = mediaSession

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun startPlaybackWithUrl(song: Song, streamUrl: String) {
        val ctx = appContext ?: return
        val ua = YoutubeMusicSource.lastResolvedUserAgent

        val baseHttpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)

        // Teknik InnerTune / Metrolist GitHub: Potong request googlevideo.com menjadi chunk 512KB
        // agar server YouTube tidak membalas HTTP 403 Forbidden (ERROR_CODE_IO_BAD_HTTP_STATUS)
        val chunkedFactory = ResolvingDataSource.Factory(baseHttpFactory) { dataSpec: DataSpec ->
            val uri = dataSpec.uri
            val host = uri.host.orEmpty()
            if (host.contains("googlevideo.com") && !uri.path.orEmpty().endsWith(".m3u8")) {
                val start = dataSpec.position
                val length = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    dataSpec.length.coerceAtMost(512 * 1024L)
                } else {
                    512 * 1024L
                }
                val end = start + length - 1
                val rangedUri = uri.buildUpon()
                    .appendQueryParameter("range", "$start-$end")
                    .build()
                dataSpec.buildUpon()
                    .setUri(rangedUri)
                    .setPosition(0)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .build()
            } else {
                dataSpec
            }
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .apply {
                song.coverUrl?.let {
                    runCatching { setArtworkUri(Uri.parse(it)) }
                }
            }
            .build()

        val mediaItem = MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(streamUrl)
            .setMediaMetadata(metadata)
            .build()

        val mediaSource = DefaultMediaSourceFactory(ctx)
            .setDataSourceFactory(chunkedFactory)
            .createMediaSource(mediaItem)

        player.setMediaSource(mediaSource)
        player.prepare()
        player.play()
    }

    fun play(songs: List<Song>, index: Int = 0) {
        if (songs.isEmpty()) return
        queue = songs.toMutableList()
        val safeIndex = index.coerceIn(0, queue.lastIndex)
        playAtIndex(safeIndex)
    }

    private fun playAtIndex(index: Int) {
        if (index !in queue.indices) return
        currentIndex = index
        triedSoundCloudFallback = false
        val song = queue[index]

        resolveJob?.cancel()
        runCatching {
            player.stop()
            player.clearMediaItems()
        }

        currentSong.value = song
        durationMs.value = song.durationMs.toLong().coerceAtLeast(0L)
        positionMs.value = 0L

        val needsYt = YoutubeMusicSource.needsResolution(song)
        val needsSpotify = SpotifyRepository.needsResolution(song)

        if (!needsYt && !needsSpotify) {
            isLoadingStream.value = false
            runCatching { startPlaybackWithUrl(song, song.audioUrl) }
            return
        }

        isLoadingStream.value = true
        resolveJob = scope.launch {
            val resolved = runCatching {
                if (needsYt) {
                    YoutubeMusicSource.resolveSongAudioUrl(song)
                } else {
                    SpotifyRepository.resolveAudioUrl(song)
                }
            }.getOrNull()

            if (resolved.isNullOrBlank()) {
                isLoadingStream.value = false
                appContext?.let {
                    Toast.makeText(
                        it,
                        "Gagal memuat stream lagu ini, coba lagu lain",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@launch
            }

            val updatedSong = song.copy(audioUrl = resolved)
            if (index in queue.indices) {
                queue[index] = updatedSong
            }
            currentSong.value = updatedSong

            runCatching {
                startPlaybackWithUrl(updatedSong, resolved)
            }.onFailure {
                isLoadingStream.value = false
            }
        }
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.isEmpty()) {
            play(songs, 0)
            return
        }
        queue.addAll(songs)
    }

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.isEmpty()) {
            play(songs, 0)
            return
        }
        val insertAt = (currentIndex + 1).coerceAtMost(queue.size)
        queue.addAll(insertAt, songs)
    }

    fun toggle() {
        if (isLoadingStream.value == true) return
        if (player.isPlaying) {
            player.pause()
        } else {
            val song = currentSong.value
            if (player.mediaItemCount == 0 ||
                player.playbackState == Player.STATE_IDLE ||
                (song != null && YoutubeMusicSource.needsResolution(song))
            ) {
                playAtIndex(currentIndex)
            } else {
                player.play()
            }
        }
    }

    fun next() {
        if (queue.isEmpty()) return
        val nextIndex = if (currentIndex + 1 < queue.size) currentIndex + 1 else 0
        playAtIndex(nextIndex)
    }

    fun previous() {
        if (queue.isEmpty()) return
        if (player.currentPosition > 3000L) {
            player.seekTo(0L)
            return
        }
        val prevIndex = if (currentIndex - 1 >= 0) currentIndex - 1 else queue.lastIndex
        playAtIndex(prevIndex)
    }

    fun seekTo(position: Long) {
        runCatching { player.seekTo(position) }
    }

    fun stop() {
        resolveJob?.cancel()
        isLoadingStream.value = false
        runCatching {
            player.stop()
            player.clearMediaItems()
        }
        queue.clear()
        currentSong.value = null
    }

    fun queue(): List<Song> = queue.toList()

    private fun startPositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                positionMs.value = player.currentPosition.coerceAtLeast(0L)
                kotlinx.coroutines.delay(500)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTicker?.cancel()
        positionTicker = null
    }
}
