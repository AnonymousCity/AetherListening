package com.example.musicapp.player

import android.content.ComponentName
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
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.example.musicapp.data.Song
import com.example.musicapp.spotify.repository.SpotifyRepository
import com.example.musicapp.youtube.YoutubeMusicSource
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.random.Random

object PlayerManager {

    lateinit var player: ExoPlayer
        private set

    private var mediaSession: MediaSession? = null
    private var appContext: Context? = null
    private val http = OkHttpClient()

    private var queue: MutableList<Song> = mutableListOf()
    private var currentIndex: Int = 0
    private var triedSoundCloudFallback: Boolean = false
    private var advancingTrack: Boolean = false

    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)
    val isLoadingStream = MutableLiveData(false)
    val positionMs = MutableLiveData(0L)
    val durationMs = MutableLiveData(0L)
    val currentLyrics = MutableLiveData<List<Pair<Long, String>>>(emptyList())
    val lyricsOffsetMs = MutableLiveData(0L)
    val sleepTimerMinutes = MutableLiveData(0)
    val libraryUpdated = MutableLiveData(0L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var positionTicker: Job? = null
    private var sleepTimerJob: Job? = null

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
                    advancingTrack = false
                    if (player.duration > 0) durationMs.value = player.duration
                } else if (state == Player.STATE_ENDED) {
                    handleTrackCompleted()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val dur = durationMs.value ?: 0L
                val pos = positionMs.value ?: 0L
                if (dur > 15_000L && pos >= dur - 4500L) {
                    handleTrackCompleted()
                    return
                }

                val song = currentSong.value
                if (song != null && !triedSoundCloudFallback) {
                    triedSoundCloudFallback = true
                    isLoadingStream.value = true
                    resolveJob?.cancel()
                    resolveJob = scope.launch {
                        val scUrl = YoutubeMusicSource.resolveViaSoundCloud("${song.title} ${song.artist}")
                        isLoadingStream.value = false
                        if (!scUrl.isNullOrBlank()) {
                            startPlaybackWithUrl(song, scUrl)
                        } else if (queue.size > 1) {
                            next()
                        }
                    }
                    return
                }
                isLoadingStream.value = false
                if (queue.size > 1) next()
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

            val token = SessionToken(
                context.applicationContext,
                ComponentName(context.applicationContext, PlaybackService::class.java)
            )
            MediaController.Builder(context.applicationContext, token).buildAsync()
        }
    }

    private fun handleTrackCompleted() {
        if (advancingTrack) return
        advancingTrack = true
        if (player.repeatMode == Player.REPEAT_MODE_ONE) {
            player.seekTo(0L)
            player.play()
            advancingTrack = false
        } else {
            next()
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
            .setDisplayTitle(song.title)
            .setSubtitle(song.artist)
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
        advancingTrack = false
        val rawSong = queue[index]

        val song = if (rawSong.id.startsWith("yt:") && !rawSong.audioUrl.startsWith("yt:")) {
            rawSong.copy(audioUrl = rawSong.id)
        } else rawSong

        resolveJob?.cancel()
        runCatching { player.stop(); player.clearMediaItems() }

        currentSong.value = song
        durationMs.value = song.durationMs.toLong().coerceAtLeast(0L)
        positionMs.value = 0L
        lyricsOffsetMs.value = 0L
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
                if (queue.size > 1 && index + 1 < queue.size) {
                    next()
                } else {
                    appContext?.let { Toast.makeText(it, "Gagal memuat stream", Toast.LENGTH_SHORT).show() }
                }
                return@launch
            }
            val updated = song.copy(audioUrl = resolved)
            currentSong.value = updated
            runCatching { startPlaybackWithUrl(updated, resolved) }
        }
    }

    fun adjustLyricsOffset(deltaMs: Long) {
        lyricsOffsetMs.value = (lyricsOffsetMs.value ?: 0L) + deltaMs
    }

    private fun loadLyricsFor(song: Song) {
        lyricsJob?.cancel()
        currentLyrics.value = listOf(0L to "Mencari lirik sinkron...")
        lyricsJob = scope.launch {
            val lines = withContext(Dispatchers.IO) { fetchLrclib(song) }
            currentLyrics.value = if (lines.isNotEmpty()) lines else listOf(
                0L to song.title,
                3000L to "Oleh ${song.artist}",
                6000L to "Lirik sinkron belum tersedia untuk lagu ini."
            )
        }
    }

    private fun fetchLrclib(song: Song): List<Pair<Long, String>> = runCatching {
        val cleanTitle = song.title
            .replace(Regex("\\(.*?\\)|\\[.*?\\]|Official|Music|Video|Lyrics|Audio|MV|HD|4K|Visualizer", RegexOption.IGNORE_CASE), "")
            .replace("-", " ")
            .trim()
        val q = URLEncoder.encode("$cleanTitle ${song.artist}", "UTF-8")
        val req = Request.Builder().url("https://lrclib.net/api/search?q=$q").header("User-Agent", "AetherListening/2.2").build()
        http.newCall(req).execute().use { resp ->
            val arr = JSONArray(resp.body?.string().orEmpty())
            if (arr.length() == 0) return emptyList()

            val targetSec = (song.durationMs / 1000).coerceAtLeast(180)
            var bestObj: JSONObject? = null
            var bestDiff = Int.MAX_VALUE

            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("syncedLyrics", "").isNotBlank()) {
                    val dur = obj.optDouble("duration", targetSec.toDouble()).toInt()
                    val diff = abs(dur - targetSec)
                    if (diff < bestDiff) { bestDiff = diff; bestObj = obj }
                }
            }
            val chosen = bestObj ?: arr.getJSONObject(0)
            val lrcDurMs = (chosen.optDouble("duration", targetSec.toDouble()) * 1000.0).toLong()
            val songDurMs = song.durationMs.toLong()
            val autoIntroDelay = if (songDurMs > lrcDurMs + 4000L && lrcDurMs > 0L) {
                (songDurMs - lrcDurMs).coerceAtMost(25_000L)
            } else 1400L

            val synced = chosen.optString("syncedLyrics", "")
            if (synced.isNotBlank()) {
                val regex = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\](.*)")
                val parsed = mutableListOf(0L to "◈ Intro Instrumental...")
                for (line in synced.lines()) {
                    val m = regex.find(line) ?: continue
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = (m.groupValues[2].toDoubleOrNull() ?: 0.0) * 1000.0
                    val text = m.groupValues[3].trim()
                    if (text.isNotBlank()) parsed.add(((min * 60_000L + sec.toLong()) + autoIntroDelay) to text)
                }
                if (parsed.size > 1) return parsed
            }

            val plainLines = chosen.optString("plainLyrics", "").lines().map { it.trim() }.filter { it.isNotBlank() }
            if (plainLines.isEmpty()) return emptyList()
            val totalMs = song.durationMs.toLong().coerceAtLeast(180_000L)
            val stepMs = ((totalMs - 15_000L) / plainLines.size.coerceAtLeast(1)).coerceIn(4200L, 7500L)
            plainLines.mapIndexed { idx, s -> (8000L + idx * stepMs) to s }
        }
    }.getOrDefault(emptyList())

    fun setSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerMinutes.value = minutes
        if (minutes <= 0) return
        sleepTimerJob = scope.launch {
            var remaining = minutes
            while (remaining > 0) {
                delay(60_000L)
                remaining--
                sleepTimerMinutes.value = remaining
            }
            if (player.isPlaying) player.pause()
            appContext?.let { Toast.makeText(it, "Sleep Timer selesai, musik dihentikan", Toast.LENGTH_LONG).show() }
        }
    }

    // ── Sistem Penyimpanan Playlist Per-Akun (Local Per-Account + Cloud Firestore Sync) ──
    private fun currentAccountKey(): String {
        val ctx = appContext ?: return "guest"
        val fbUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val email = fbUser?.email?.takeIf { it.isNotBlank() }
            ?: ctx.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE).getString("email", null)
            ?: ctx.getSharedPreferences("session_prefs", Context.MODE_PRIVATE).getString("email", null)
        val rawId = fbUser?.uid?.takeIf { it.isNotBlank() }
            ?: email?.lowercase()?.trim()
            ?: "guest_default"
        return rawId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun accountPrefs(): android.content.SharedPreferences? {
        val ctx = appContext ?: return null
        val accKey = currentAccountKey()
        val prefs = ctx.getSharedPreferences("aether_lib_$accKey", Context.MODE_PRIVATE)
        // Migrasi otomatis playlist lama (sebelum sistem multi-akun) agar tidak hilang
        if (!prefs.getBoolean("_migrated_v1", false)) {
            val legacy = ctx.getSharedPreferences("aether_library", Context.MODE_PRIVATE)
            if (legacy.all.isNotEmpty() && prefs.all.isEmpty()) {
                val ed = prefs.edit()
                for ((k, v) in legacy.all) {
                    if (v is String) ed.putString(k, v)
                }
                ed.putBoolean("_migrated_v1", true).apply()
            } else {
                prefs.edit().putBoolean("_migrated_v1", true).apply()
            }
        }
        return prefs
    }

    /**
     * Memulihkan playlist dari Cloud Firestore saat pengguna login atau ganti akun,
     * dan mencadangkan playlist lokal ke akun tersebut.
     */
    fun syncUserLibrary(onSynced: (() -> Unit)? = null) {
        val accKey = currentAccountKey()
        val prefs = accountPrefs() ?: return
        runCatching {
            FirebaseFirestore.getInstance()
                .collection("aether_user_libraries")
                .document(accKey)
                .get()
                .addOnSuccessListener { doc ->
                    if (doc != null && doc.exists()) {
                        val data = doc.data.orEmpty()
                        val ed = prefs.edit()
                        for ((k, v) in data) {
                            if (v is String && (k == "custom_playlist_names" || k == "liked_songs" || k == "best_song_playlist" || k.startsWith("playlist_"))) {
                                val localVal = prefs.getString(k, null)
                                // Jika lokal masih kosong atau cloud lebih lengkap, pulihkan dari cloud
                                if (localVal.isNullOrBlank() || localVal == "[]") {
                                    ed.putString(k, v)
                                }
                            }
                        }
                        ed.apply()
                        libraryUpdated.postValue(System.currentTimeMillis())
                        onSynced?.invoke()
                    } else {
                        pushLibraryToCloud()
                    }
                }
        }
    }

    fun pushLibraryToCloud() {
        val accKey = currentAccountKey()
        val prefs = accountPrefs() ?: return
        runCatching {
            val payload = mutableMapOf<String, Any>()
            for ((k, v) in prefs.all) {
                if (v is String) payload[k] = v
            }
            if (payload.isNotEmpty()) {
                FirebaseFirestore.getInstance()
                    .collection("aether_user_libraries")
                    .document(accKey)
                    .set(payload, SetOptions.merge())
            }
        }
    }

    fun getPlaylistNames(): List<String> {
        val prefs = accountPrefs()
        val raw = prefs?.getString("custom_playlist_names", null)
        if (raw.isNullOrBlank()) {
            val defaults = listOf("Best Song", "Chill Vibes")
            savePlaylistNames(defaults)
            return defaults
        }
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }.getOrDefault(listOf("Best Song"))
    }

    private fun savePlaylistNames(names: List<String>) {
        val arr = JSONArray()
        names.distinct().forEach { arr.put(it) }
        accountPrefs()?.edit()?.putString("custom_playlist_names", arr.toString())?.commit()
        pushLibraryToCloud()
    }

    fun createCustomPlaylist(name: String): Boolean {
        val clean = name.trim()
        if (clean.isBlank()) return false
        val current = getPlaylistNames().toMutableList()
        if (current.none { it.equals(clean, ignoreCase = true) }) {
            current.add(0, clean)
            savePlaylistNames(current)
            return true
        }
        return false
    }

    fun addSongToNamedPlaylist(playlistName: String, song: Song) {
        createCustomPlaylist(playlistName)
        val key = "playlist_${playlistName.trim().lowercase()}"
        val list = getSavedSongs(key).toMutableList()
        if (list.none { it.id == song.id }) {
            list.add(0, song)
            saveSongs(key, list)
        }
        if (playlistName.equals("Best Song", ignoreCase = true)) addToPlaylist(song)
    }

    fun getSongsInPlaylist(playlistName: String): List<Song> {
        val key = "playlist_${playlistName.trim().lowercase()}"
        val items = getSavedSongs(key)
        if (items.isNotEmpty()) return items
        return if (playlistName.equals("Best Song", ignoreCase = true)) getSavedSongs("best_song_playlist") else emptyList()
    }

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
        val raw = accountPrefs()?.getString(key, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val savedAudio = o.optString("audioUrl")
                val permanentUrl = if (id.startsWith("yt:")) id else savedAudio
                Song(id, o.optString("title"), o.optString("artist"), permanentUrl, o.optString("coverUrl"), o.optInt("durationMs"), Song.Source.YOUTUBE)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveSongs(key: String, songs: List<Song>) {
        val arr = JSONArray()
        songs.forEach { s ->
            val permanentAudio = if (s.id.startsWith("yt:")) s.id else s.audioUrl
            arr.put(JSONObject().apply {
                put("id", s.id); put("title", s.title); put("artist", s.artist)
                put("audioUrl", permanentAudio); put("coverUrl", s.coverUrl); put("durationMs", s.durationMs)
            })
        }
        // Gunakan commit() (sinkron) agar saat user langsung keluar akun, data sudah 100% tertulis di disk & Cloud
        accountPrefs()?.edit()?.putString(key, arr.toString())?.commit()
        pushLibraryToCloud()
    }

    fun addToQueue(songs: List<Song>) { if (queue.isEmpty()) play(songs, 0) else queue.addAll(songs) }
    fun playNext(songs: List<Song>) { if (queue.isEmpty()) play(songs, 0) else queue.addAll((currentIndex + 1).coerceAtMost(queue.size), songs) }
    fun toggle() { if (player.isPlaying) player.pause() else if (player.mediaItemCount == 0) playAtIndex(currentIndex) else player.play() }

    fun next() {
        if (queue.isEmpty()) return
        val nextIdx = if (player.shuffleModeEnabled && queue.size > 1) {
            var r = Random.nextInt(queue.size)
            if (r == currentIndex) r = (currentIndex + 1) % queue.size
            r
        } else {
            if (currentIndex + 1 < queue.size) currentIndex + 1 else 0
        }
        playAtIndex(nextIdx)
    }

    fun previous() {
        if (queue.isEmpty()) return
        if (player.currentPosition > 3500L) {
            player.seekTo(0L)
            return
        }
        val prevIdx = if (currentIndex - 1 >= 0) currentIndex - 1 else queue.lastIndex
        playAtIndex(prevIdx)
    }

    fun seekTo(pos: Long) { runCatching { player.seekTo(pos); positionMs.value = pos } }
    fun stop() { resolveJob?.cancel(); runCatching { player.stop(); player.clearMediaItems() }; queue.clear(); currentSong.value = null }
    fun queue(): List<Song> = queue.toList()

    private fun startPositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = durationMs.value ?: 0L
                positionMs.value = pos
                if (dur > 10_000L && pos >= dur - 600L && player.isPlaying && !advancingTrack) {
                    handleTrackCompleted()
                }
                delay(250)
            }
        }
    }

    private fun stopPositionTicker() { positionTicker?.cancel(); positionTicker = null }
}
