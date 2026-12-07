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
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

object PlayerManager {

    lateinit var player: ExoPlayer
        private set

    private var mediaSession: MediaSession? = null
    private var appContext: Context? = null
    private val http = OkHttpClient()

    private var queue: MutableList<Song> = mutableListOf()
    private var currentIndex: Int = 0
    private var triedSoundCloudFallback: Boolean = false

    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)
    val isLoadingStream = MutableLiveData(false)
    val positionMs = MutableLiveData(0L)
    val durationMs = MutableLiveData(0L)
    val currentLyrics = MutableLiveData<List<Pair<Long, String>>>(emptyList())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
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
                    if (player.duration > 0) durationMs.value = player.duration
                } else if (state == Player.STATE_ENDED) {
                    next()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val song = currentSong.value
                if (song != null && !triedSoundCloudFallback) {
                    triedSoundCloudFallback = true
                    isLoadingStream.value = true
                    resolveJob?.cancel()
                    resolveJob = scope.launch {
                        val scUrl = YoutubeMusicSource.resolveViaSoundCloud("${song.title} ${song.artist}")
                        isLoadingStream.value = false
                        if (!scUrl.isNullOrBlank()) startPlaybackWithUrl(song, scUrl)
                    }
                    return
                }
                isLoadingStream.value = false
            }
        })

        runCatching {
            val sessionIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val builder = MediaSession.Builder(context.applicationContext, player)
            if (sessionIntent != null) {
                builder.setSessionActivity(
                    android.app.PendingIntent.getActivity(
                        context.applicationContext, 0, sessionIntent,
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
        val baseHttp = DefaultHttpDataSource.Factory()
            .setUserAgent(YoutubeMusicSource.lastResolvedUserAgent)
            .setAllowCrossProtocolRedirects(true)

        val chunkedFactory = ResolvingDataSource.Factory(baseHttp) { spec: DataSpec ->
            val uri = spec.uri
            if (uri.host.orEmpty().contains("googlevideo.com") && !uri.path.orEmpty().endsWith(".m3u8")) {
                val start = spec.position
                val len = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length.coerceAtMost(512 * 1024L) else 512 * 1024L
                val ranged = uri.buildUpon().appendQueryParameter("range", "$start-${start + len - 1}").build()
                spec.buildUpon().setUri(ranged).setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build()
            } else spec
        }

        val meta = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .apply { song.coverUrl?.let { runCatching { setArtworkUri(Uri.parse(it)) } } }
            .build()

        val item = MediaItem.Builder().setMediaId(song.id).setUri(streamUrl).setMediaMetadata(meta).build()
        val source = DefaultMediaSourceFactory(ctx).setDataSourceFactory(chunkedFactory).createMediaSource(item)

        player.setMediaSource(source)
        player.prepare()
        player.play()
    }

    fun play(songs: List<Song>, index: Int = 0) {
        if (songs.isEmpty()) return
        queue = songs.toMutableList()
        playAtIndex(index.coerceIn(0, queue.lastIndex))
    }

    private fun playAtIndex(index: Int) {
        if (index !in queue.indices) return
        currentIndex = index
        triedSoundCloudFallback = false
        val song = queue[index]

        resolveJob?.cancel()
        runCatching { player.stop(); player.clearMediaItems() }

        currentSong.value = song
        durationMs.value = song.durationMs.toLong().coerceAtLeast(0L)
        positionMs.value = 0L
        loadLyricsFor(song)

        val needsYt = YoutubeMusicSource.needsResolution(song)
        val needsSp = SpotifyRepository.needsResolution(song)

        if (!needsYt && !needsSp) {
            isLoadingStream.value = false
            runCatching { startPlaybackWithUrl(song, song.audioUrl) }
            return
        }

        isLoadingStream.value = true
        resolveJob = scope.launch {
            val resolved = runCatching {
                if (needsYt) YoutubeMusicSource.resolveSongAudioUrl(song)
                else SpotifyRepository.resolveAudioUrl(song)
            }.getOrNull()

            if (resolved.isNullOrBlank()) {
                isLoadingStream.value = false
                appContext?.let { Toast.makeText(it, "Gagal memuat stream", Toast.LENGTH_SHORT).show() }
                return@launch
            }
            val updated = song.copy(audioUrl = resolved)
            if (index in queue.indices) queue[index] = updated
            currentSong.value = updated
            runCatching { startPlaybackWithUrl(updated, resolved) }
        }
    }

    private fun loadLyricsFor(song: Song) {
        lyricsJob?.cancel()
        currentLyrics.value = listOf(0L to "Mencari lirik lagu...")
        lyricsJob = scope.launch {
            val lines = withContext(Dispatchers.IO) { fetchLrclib(song.title, song.artist) }
            currentLyrics.value = if (lines.isNotEmpty()) lines else listOf(
                0L to song.title,
                3000L to "Oleh ${song.artist}",
                6000L to "Lirik sinkron belum tersedia untuk lagu ini."
            )
        }
    }

    private fun fetchLrclib(title: String, artist: String): List<Pair<Long, String>> = runCatching {
        val cleanTitle = title
            .replace(Regex("\\(.*?\\)|\\[.*?\\]|Official|Music|Video|Lyrics|Audio|MV|HD|4K", RegexOption.IGNORE_CASE), "")
            .replace("-", " ")
            .trim()
        val q = URLEncoder.encode(cleanTitle, "UTF-8")
        val req = Request.Builder().url("https://lrclib.net/api/search?q=$q").header("User-Agent", "AetherListening/1.0").build()
        http.newCall(req).execute().use { resp ->
            val arr = JSONArray(resp.body?.string().orEmpty())
            if (arr.length() == 0) return emptyList()

            // Pilih hasil yang memiliki syncedLyrics terlebih dahulu
            var chosen = arr.getJSONObject(0)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("syncedLyrics").isNotBlank()) {
                    chosen = obj
                    break
                }
            }

            val synced = chosen.optString("syncedLyrics", "")
            if (synced.isNotBlank()) {
                val regex = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\](.*)")
                val parsed = mutableListOf<Pair<Long, String>>()
                parsed.add(0L to "♪ Intro Instrumental...")
                for (line in synced.lines()) {
                    val m = regex.find(line) ?: continue
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = (m.groupValues[2].toDoubleOrNull() ?: 0.0) * 1000.0
                    val text = m.groupValues[3].trim()
                    if (text.isNotBlank()) {
                        parsed.add((min * 60_000L + sec.toLong()) to text)
                    }
                }
                if (parsed.size > 1) return parsed
            }
            val plain = chosen.optString("plainLyrics", "")
            plain.lines().filter { it.isNotBlank() }.mapIndexed { idx, s -> (idx * 3500L) to s }
        }
    }.getOrDefault(emptyList())

    fun toggleLike(song: Song): Boolean {
        val list = getSavedSongs("liked_songs").toMutableList()
        val exists = list.any { it.id == song.id }
        if (exists) list.removeAll { it.id == song.id } else list.add(0, song)
        saveSongs("liked_songs", list)
        return !exists
    }

    fun isLiked(song: Song): Boolean = getSavedSongs("liked_songs").any { it.id == song.id }

    fun addToPlaylist(song: Song) {
        val list = getSavedSongs("best_song_playlist").toMutableList()
        if (list.none { it.id == song.id }) {
            list.add(0, song)
            saveSongs("best_song_playlist", list)
        }
    }

    fun getSavedSongs(key: String): List<Song> {
        val raw = appContext?.getSharedPreferences("aether_library", Context.MODE_PRIVATE)?.getString(key, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Song(o.optString("id"), o.optString("title"), o.optString("artist"), o.optString("audioUrl"), o.optString("coverUrl"), o.optInt("durationMs"), Song.Source.YOUTUBE)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveSongs(key: String, songs: List<Song>) {
        val arr = JSONArray()
        songs.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("title", s.title); put("artist", s.artist)
                put("audioUrl", s.audioUrl); put("coverUrl", s.coverUrl); put("durationMs", s.durationMs)
            })
        }
        appContext?.getSharedPreferences("aether_library", Context.MODE_PRIVATE)?.edit()?.putString(key, arr.toString())?.apply()
    }

    fun addToQueue(songs: List<Song>) { if (queue.isEmpty()) play(songs, 0) else queue.addAll(songs) }
    fun playNext(songs: List<Song>) { if (queue.isEmpty()) play(songs, 0) else queue.addAll((currentIndex + 1).coerceAtMost(queue.size), songs) }
    fun toggle() { if (player.isPlaying) player.pause() else if (player.mediaItemCount == 0) playAtIndex(currentIndex) else player.play() }
    fun next() { if (queue.isNotEmpty()) playAtIndex(if (currentIndex + 1 < queue.size) currentIndex + 1 else 0) }
    fun previous() { if (queue.isNotEmpty()) playAtIndex(if (currentIndex - 1 >= 0) currentIndex - 1 else queue.lastIndex) }
    fun seekTo(pos: Long) { runCatching { player.seekTo(pos); positionMs.value = pos } }
    fun stop() { resolveJob?.cancel(); runCatching { player.stop(); player.clearMediaItems() }; queue.clear(); currentSong.value = null }
    fun queue(): List<Song> = queue.toList()

    private fun startPositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                positionMs.value = player.currentPosition.coerceAtLeast(0L)
                kotlinx.coroutines.delay(300)
            }
        }
    }

    private fun stopPositionTicker() { positionTicker?.cancel(); positionTicker = null }
}
