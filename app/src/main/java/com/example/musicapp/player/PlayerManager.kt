package com.example.musicapp.player

import android.content.Context
import android.content.Intent
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.musicapp.data.Song
import com.example.musicapp.spotify.repository.SpotifyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Process-wide singleton that owns the [ExoPlayer] and the queue.
 *
 * The queue holds [Song]s from any source. When a Song's [Song.audioUrl]
 * starts with the "spotify:" placeholder prefix, the URL is resolved lazily
 * to a YouTube Music stream URL via [SpotifyRepository.resolveAudioUrl]
 * before playback.
 *
 * Also owns a [MediaSession] so the playback integrates with system media
 * controls, lock-screen widgets, Android Auto, and the Assistant. The
 * session is bound to [PlaybackService] (a [MediaSessionService]).
 */
object PlayerManager {

    lateinit var player: ExoPlayer
        private set

    private var mediaSession: MediaSession? = null
    private var appContext: Context? = null

    private var queue: List<Song> = emptyList()
    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)
    val isLoadingStream = MutableLiveData(false)

    /** Emits the current playback position in ms (throttled by ExoPlayer). */
    val positionMs = MutableLiveData(0L)

    /** Emits the total duration in ms for the current track. */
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
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = player.currentMediaItemIndex
                currentSong.value = queue.getOrNull(idx)
                durationMs.value = if (player.duration <= 0) 0L else player.duration
                // Pre-resolve the next Spotify-placeholder item so playback does not stall.
                currentSong.value?.let(::ensureResolved)
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
                if (playing) startPositionTicker() else stopPositionTicker()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    durationMs.value = if (player.duration <= 0) 0L else player.duration
                }
            }
        })

        // Build a MediaSession tied to this player. The service exposes it to
        // the system; activities use it via MediaController (not in this MVP).
        val sessionActivityIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val builder = MediaSession.Builder(context, player)
        if (sessionActivityIntent != null) {
            builder.setSessionActivity(
                android.app.PendingIntent.getActivity(
                    context,
                    0,
                    sessionActivityIntent,
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
        }
        mediaSession = builder.build()
    }

    /** Called by [PlaybackService] when the system binds to it. */
    fun mediaSession(): MediaSession? = mediaSession

    // ── Queue / playback control ────────────────────────────────────────

    private fun mediaItem(song: Song): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .apply {
                song.coverUrl?.let { setArtworkUri(android.net.Uri.parse(it)) }
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(song.audioUrl)
            .setMediaMetadata(metadata)
            .build()
    }

    fun play(songs: List<Song>, index: Int = 0) {
        if (songs.isEmpty()) return
        queue = songs
        player.setMediaItems(songs.map(::mediaItem), index, 0L)
        player.prepare()
        player.play()
        currentSong.value = songs[index]
        ensureResolved(songs[index])

        // Kick off the foreground service so playback survives backgrounding.
        val appCtx = appContext ?: return
        try {
            androidx.core.content.ContextCompat.startForegroundService(
                appCtx,
                Intent(appCtx, PlaybackService::class.java),
            )
        } catch (_: Exception) {
            // Starting the service is best-effort; playback still works
            // while the app is foregrounded.
        }
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.isEmpty()) {
            play(songs, 0)
            return
        }
        queue = queue + songs
        player.addMediaItems(songs.map(::mediaItem))
    }

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.isEmpty()) {
            play(songs, 0)
            return
        }
        val insertAt = player.currentMediaItemIndex + 1
        queue = queue.subList(0, insertAt) + songs + queue.subList(insertAt, queue.size)
        player.addMediaItems(insertAt, songs.map(::mediaItem))
    }

    fun toggle() {
        if (player.isPlaying) player.pause() else player.play()
    }

    fun next() { player.seekToNext() }

    fun previous() { player.seekToPrevious() }

    fun seekTo(position: Long) { player.seekTo(position) }

    fun stop() {
        player.stop()
        queue = emptyList()
        currentSong.value = null
    }

    /** Snapshot of the current queue (immutable). */
    fun queue(): List<Song> = queue.toList()

    // ── Spotify → YouTube lazy resolution ───────────────────────────────

    private fun ensureResolved(song: Song) {
        if (!SpotifyRepository.needsResolution(song)) return
        resolveJob?.cancel()
        isLoadingStream.value = true
        resolveJob = scope.launch {
            val resolved = SpotifyRepository.resolveAudioUrl(song)
            isLoadingStream.value = false
            if (resolved == null) {
                // Could not resolve — skip to next if any.
                if (player.hasNextMediaItem()) player.seekToNext()
                else player.stop()
                return@launch
            }
            val idx = player.currentMediaItemIndex
            val existing = player.getMediaItemAt(idx)
            val newItem = existing.buildUpon().setUri(resolved).build()
            player.replaceMediaItem(idx, newItem)
            // If the player was stuck on the placeholder URI, kick it.
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                player.prepare()
                player.play()
            }
        }
    }

    // ── Position ticker ─────────────────────────────────────────────────

    private fun startPositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                positionMs.value = player.currentPosition.coerceAtLeast(0)
                kotlinx.coroutines.delay(500)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTicker?.cancel()
        positionTicker = null
    }
}
