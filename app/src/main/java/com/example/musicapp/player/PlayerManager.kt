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
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

data class WrappedSummary(
    val periodLabel: String,
    val totalPlays: Int,
    val totalMinutes: Long,
    val topGenre: String,
    val genreBreakdown: List<Pair<String, Int>>,
    val topSongs: List<Pair<Song, Int>>,
    val topArtists: List<Pair<String, Int>>
)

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
    private var recordedCurrentSongPlay: Boolean = false
    private var crossfadeTriggered: Boolean = false

    val currentSong = MutableLiveData<Song?>(null)
    val isPlaying = MutableLiveData(false)
    val isLoadingStream = MutableLiveData(false)
    val lastErrorMessage = MutableLiveData<String?>(null)
    val positionMs = MutableLiveData(0L)
    val durationMs = MutableLiveData(0L)
    val currentLyrics = MutableLiveData<List<Pair<Long, String>>>(emptyList())
    val lyricsOffsetMs = MutableLiveData(0L)
    val sleepTimerMinutes = MutableLiveData(0)
    val libraryUpdated = MutableLiveData(0L)
    val queueSnapshot = MutableLiveData<List<Song>>(emptyList())
    val recentHistory = MutableLiveData<List<Song>>(emptyList())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resolveJob: Job? = null
    private var lyricsJob: Job? = null
    private var positionTicker: Job? = null
    private var sleepTimerJob: Job? = null

    fun isCrossfadeEnabled(): Boolean =
        appContext?.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            ?.getBoolean("crossfade_enabled", true) ?: true

    fun setCrossfadeEnabled(enabled: Boolean) {
        appContext?.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            ?.edit()?.putBoolean("crossfade_enabled", enabled)?.apply()
        if (!enabled && ::player.isInitialized) player.volume = 1f
    }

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

        recentHistory.value = getSavedSongs("recent_history")

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying.value = playing
                if (playing) {
                    recordPlayIfEligible()
                    startPositionTicker()
                } else {
                    stopPositionTicker()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    isLoadingStream.value = false
                    lastErrorMessage.value = null
                    advancingTrack = false
                    crossfadeTriggered = false
                    if (isCrossfadeEnabled()) player.volume = 1f
                    if (player.duration > 0) durationMs.value = player.duration
                    if (player.isPlaying) recordPlayIfEligible()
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
                        } else {
                            lastErrorMessage.value = "Koneksi terganggu atau stream gagal dimuat."
                            if (queue.size > 1) next()
                        }
                    }
                    return
                }
                isLoadingStream.value = false
                lastErrorMessage.value = "Koneksi bermasalah saat memuat audio."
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
        player.volume = 1f
        if (player.repeatMode == Player.REPEAT_MODE_ONE) {
            player.seekTo(0L)
            recordedCurrentSongPlay = false
            crossfadeTriggered = false
            player.play()
            advancingTrack = false
        } else {
            next()
        }
    }

    fun mediaSession(): MediaSession? = mediaSession

    private fun offlineDir(): File? = appContext?.let { ctx ->
        File(ctx.filesDir, "offline_audio").apply { if (!exists()) mkdirs() }
    }

    private fun offlineFileFor(song: Song): File? {
        val dir = offlineDir() ?: return null
        val safe = song.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(dir, "$safe.bin")
    }

    fun isOfflineCached(song: Song): Boolean {
        val f = offlineFileFor(song) ?: return false
        return f.exists() && f.length() > 100_000L
    }

    fun saveOfflineSong(song: Song, onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val target = offlineFileFor(song) ?: return@runCatching false
                    val url = if (YoutubeMusicSource.needsResolution(song)) {
                        YoutubeMusicSource.resolveSongAudioUrl(song)
                    } else song.audioUrl
                    if (url.isNullOrBlank()) return@runCatching false
                    val req = Request.Builder().url(url)
                        .header("User-Agent", YoutubeMusicSource.lastResolvedUserAgent).build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching false
                        val body = resp.body ?: return@runCatching false
                        target.outputStream().use { out -> body.byteStream().copyTo(out) }
                        target.length() > 100_000L
                    }
                }.getOrDefault(false)
            }
            if (ok) {
                val list = getSavedSongs("offline_songs").toMutableList()
                if (list.none { it.id == song.id }) {
                    list.add(0, song)
                    saveSongs("offline_songs", list)
                }
            }
            onDone(ok)
        }
    }

    fun removeOfflineSong(song: Song) {
        runCatching { offlineFileFor(song)?.delete() }
        val updated = getSavedSongs("offline_songs").filterNot { it.id == song.id }
        saveSongs("offline_songs", updated)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun startPlaybackWithUrl(song: Song, streamUrl: String) {
        val ctx = appContext ?: return
        lastErrorMessage.value = null
        crossfadeTriggered = false
        player.volume = if (isCrossfadeEnabled()) 0.35f else 1.0f

        val offlineFile = offlineFileFor(song)
        val playableUri = if (offlineFile != null && offlineFile.exists() && offlineFile.length() > 100_000L) {
            Uri.fromFile(offlineFile).toString()
        } else streamUrl

        val baseHttp = DefaultHttpDataSource.Factory()
            .setUserAgent(YoutubeMusicSource.lastResolvedUserAgent)
            .setAllowCrossProtocolRedirects(true)

        val chunkedFactory = ResolvingDataSource.Factory(baseHttp) { spec: DataSpec ->
            val uri = spec.uri
            if (uri.scheme == "file") spec
            else if (uri.host.orEmpty().contains("googlevideo.com") && !uri.path.orEmpty().endsWith(".m3u8")) {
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

        val item = MediaItem.Builder().setMediaId(song.id).setUri(playableUri).setMediaMetadata(meta).build()
        val source = DefaultMediaSourceFactory(ctx).setDataSourceFactory(chunkedFactory).createMediaSource(item)

        player.setMediaSource(source)
        player.prepare()
        player.play()
    }
    private fun publishQueueState() {
        queueSnapshot.postValue(queue.toList())
    }

    fun play(songs: List<Song>, index: Int = 0) {
        if (songs.isEmpty()) return
        queue = songs.toMutableList()
        publishQueueState()
        playAtIndex(index.coerceIn(0, queue.lastIndex))
    }

    fun playFromQueueAt(index: Int) {
        if (index in queue.indices) playAtIndex(index)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in queue.indices || toIndex !in queue.indices || fromIndex == toIndex) return
        val item = queue.removeAt(fromIndex)
        queue.add(toIndex, item)
        if (currentIndex == fromIndex) currentIndex = toIndex
        else if (fromIndex < currentIndex && toIndex >= currentIndex) currentIndex--
        else if (fromIndex > currentIndex && toIndex <= currentIndex) currentIndex++
        publishQueueState()
    }

    fun removeQueueItem(index: Int) {
        if (index !in queue.indices || queue.size <= 1) return
        queue.removeAt(index)
        if (index < currentIndex) currentIndex--
        else if (index == currentIndex) {
            currentIndex = currentIndex.coerceIn(0, queue.lastIndex)
            playAtIndex(currentIndex)
        }
        publishQueueState()
    }

    fun retryCurrentPlayback() {
        val song = currentSong.value ?: return
        lastErrorMessage.value = null
        loadLyricsFor(song)
        playAtIndex(currentIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0)))
    }

    private fun playAtIndex(index: Int) {
        if (index !in queue.indices) return
        currentIndex = index
        triedSoundCloudFallback = false
        advancingTrack = false
        recordedCurrentSongPlay = false
        crossfadeTriggered = false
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
        pushRecentHistory(song)
        loadLyricsFor(song)

        val offlineFile = offlineFileFor(song)
        if (offlineFile != null && offlineFile.exists() && offlineFile.length() > 100_000L) {
            isLoadingStream.value = false
            runCatching { startPlaybackWithUrl(song, Uri.fromFile(offlineFile).toString()) }
            return
        }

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
                lastErrorMessage.value = "Gagal memuat stream. Ketuk coba ulang."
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

    private fun pushRecentHistory(song: Song) {
        val list = getSavedSongs("recent_history").filterNot { it.id == song.id }.toMutableList()
        list.add(0, song)
        val capped = list.take(15)
        saveSongs("recent_history", capped, syncCloud = false)
        recentHistory.postValue(capped)
    }

    private fun recordPlayIfEligible() {
        if (recordedCurrentSongPlay) return
        val song = currentSong.value ?: return
        recordedCurrentSongPlay = true
        val now = System.currentTimeMillis()
        val monthKey = SimpleDateFormat("yyyy-MM", Locale.US).format(Date(now))
        val yearKey = SimpleDateFormat("yyyy", Locale.US).format(Date(now))
        val durMs = (if (player.duration > 0) player.duration else song.durationMs.toLong()).coerceIn(30_000L, 900_000L)
        val genre = detectSongGenre(song)

        val entry = JSONObject().apply {
            put("id", song.id); put("title", song.title); put("artist", song.artist)
            put("audioUrl", if (song.id.startsWith("yt:")) song.id else song.audioUrl)
            put("coverUrl", song.coverUrl ?: ""); put("durationMs", song.durationMs)
            put("playedDurMs", durMs); put("genre", genre)
            put("month", monthKey); put("year", yearKey); put("ts", now)
        }

        val prefs = accountPrefs() ?: return
        val existing = runCatching { JSONArray(prefs.getString("wrapped_history", "[]")) }.getOrDefault(JSONArray())
        val updated = JSONArray().apply {
            put(entry)
            for (i in 0 until existing.length().coerceAtMost(799)) put(existing.getJSONObject(i))
        }
        prefs.edit().putString("wrapped_history", updated.toString()).commit()
        pushLibraryToCloud()
        libraryUpdated.postValue(now)
    }

    fun detectSongGenre(song: Song): String {
        val text = "${song.title} ${song.artist}".lowercase(Locale.ROOT)
        return when {
            listOf("lofi", "lo-fi", "chill", "ambient", "synth", "edm", "electronic", "house", "techno", "remix", "nightcore").any { text.contains(it) } -> "Electronic / Lo-Fi"
            listOf("hip hop", "hip-hop", "rap", "trap", "drill", "beats", "freestyle").any { text.contains(it) } -> "Hip-Hop / Rap"
            listOf("rock", "metal", "punk", "grunge", "guitar", "band", "revenge", "alternative", "indie rock").any { text.contains(it) } -> "Rock / Alternative"
            listOf("r&b", "rnb", "soul", "groove", "funk", "slow jam").any { text.contains(it) } -> "R&B / Soul"
            listOf("jazz", "acoustic", "piano", "instrumental", "classical", "ballad", "folk").any { text.contains(it) } -> "Acoustic / Jazz"
            listOf("dangdut", "koplo", "campursari", "ambyar", "dj ").any { text.contains(it) } -> "Dangdut / Koplo"
            else -> "Pop / Indie"
        }
    }

    fun detectVibeOrGenre(song: Song?): String {
        if (song == null) return "Pop / Indie"
        val text = "${song.title} ${song.artist}".lowercase(Locale.ROOT)
        val galauKeywords = listOf(
            "galau", "sad", "sedih", "nangis", "luka", "kecewa", "pergi",
            "sendiri", "sepi", "hujan", "malam", "kenangan", "rindu", "sakit",
            "broken", "heartbreak", "tears", "cry", "alone", "miss you", "sorry"
        )
        return when {
            galauKeywords.any { text.contains(it) } -> "Galau / Ballad"
            listOf("rock", "metal", "punk", "grunge", "guitar", "band", "revenge", "alternative", "indie rock").any { text.contains(it) } -> "Rock / Alternative"
            listOf("lofi", "lo-fi", "chill", "ambient", "synth", "edm", "electronic", "house", "techno", "remix", "nightcore").any { text.contains(it) } -> "Electronic / Lo-Fi"
            listOf("hip hop", "hip-hop", "rap", "trap", "drill", "beats", "freestyle").any { text.contains(it) } -> "Hip-Hop / Rap"
            listOf("r&b", "rnb", "soul", "groove", "funk", "slow jam").any { text.contains(it) } -> "R&B / Soul"
            listOf("jazz", "acoustic", "piano", "instrumental", "classical", "ballad", "folk").any { text.contains(it) } -> "Acoustic / Jazz"
            listOf("dangdut", "koplo", "campursari", "ambyar", "dj ").any { text.contains(it) } -> "Dangdut / Koplo"
            else -> "Pop / Indie"
        }
    }

    fun getRecommendationQueryForCurrentSong(): Pair<String, String> {
        val anchor = currentSong.value ?: recentHistory.value?.firstOrNull()
        val vibe = detectVibeOrGenre(anchor)
        val query = when (vibe) {
            "Galau / Ballad" -> "Lagu Galau Sedih Ballad official audio"
            "Rock / Alternative" -> "Rock Alternative songs official audio"
            "Electronic / Lo-Fi" -> "Lo-Fi Chill Electronic songs official audio"
            "Hip-Hop / Rap" -> "Hip-Hop Rap songs official audio"
            "R&B / Soul" -> "R&B Soul songs official audio"
            "Acoustic / Jazz" -> "Acoustic Jazz Ballad songs official audio"
            "Dangdut / Koplo" -> "Lagu Dangdut Koplo official audio"
            else -> "Pop Indie songs official audio"
        }
        return vibe to query
    }
    fun getAvailableMonths(): List<String> {
        val currentMonth = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
        val set = linkedSetOf(currentMonth)
        val arr = runCatching { JSONArray(accountPrefs()?.getString("wrapped_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i)?.optString("month").orEmpty()
            if (m.isNotBlank()) set.add(m)
        }
        return set.toList()
    }

    fun getAvailableYears(): List<String> {
        val currentYear = SimpleDateFormat("yyyy", Locale.US).format(Date())
        val set = linkedSetOf(currentYear)
        val arr = runCatching { JSONArray(accountPrefs()?.getString("wrapped_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val y = arr.optJSONObject(i)?.optString("year").orEmpty()
            if (y.isNotBlank()) set.add(y)
        }
        return set.toList()
    }

    fun buildWrappedSummary(isYearly: Boolean, periodKey: String): WrappedSummary {
        val arr = runCatching { JSONArray(accountPrefs()?.getString("wrapped_history", "[]") ?: "[]") }.getOrDefault(JSONArray())
        val songCounts = LinkedHashMap<String, Pair<Song, Int>>()
        val artistCounts = LinkedHashMap<String, Int>()
        val genreCounts = LinkedHashMap<String, Int>()
        var totalPlays = 0
        var totalMs = 0L

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val match = if (isYearly) o.optString("year") == periodKey else o.optString("month") == periodKey
            if (!match) continue
            totalPlays++
            totalMs += o.optLong("playedDurMs", 180_000L)
            val id = o.optString("id")
            val artist = o.optString("artist").ifBlank { "Unknown Artist" }
            val song = Song(
                id = id, title = o.optString("title"), artist = artist,
                audioUrl = if (id.startsWith("yt:")) id else o.optString("audioUrl"),
                coverUrl = o.optString("coverUrl").takeIf { it.isNotBlank() },
                durationMs = o.optInt("durationMs"), source = Song.Source.YOUTUBE
            )
            songCounts[id] = song to ((songCounts[id]?.second ?: 0) + 1)
            artistCounts[artist] = (artistCounts[artist] ?: 0) + 1
            val genre = o.optString("genre").ifBlank { detectSongGenre(song) }
            genreCounts[genre] = (genreCounts[genre] ?: 0) + 1
        }

        val topSongs = songCounts.values.sortedByDescending { it.second }.take(5)
        val topArtists = artistCounts.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value }
        val sortedGenres = genreCounts.entries.sortedByDescending { it.value }
        val totalGenreHits = sortedGenres.sumOf { it.value }.coerceAtLeast(1)
        val genreBreakdown = sortedGenres.take(4).map { entry ->
            entry.key to ((entry.value * 100) / totalGenreHits).coerceAtLeast(1)
        }
        val topGenre = genreBreakdown.firstOrNull()?.first ?: "Pop / Indie"
        return WrappedSummary(
            periodLabel = if (isYearly) "WRAPPED TAHUN $periodKey" else "WRAPPED BULAN $periodKey",
            totalPlays = totalPlays, totalMinutes = (totalMs / 60_000L),
            topGenre = topGenre, genreBreakdown = genreBreakdown,
            topSongs = topSongs, topArtists = topArtists
        )
    }

    fun adjustLyricsOffset(deltaMs: Long) { lyricsOffsetMs.value = (lyricsOffsetMs.value ?: 0L) + deltaMs }

    private fun loadLyricsFor(song: Song) {
        lyricsJob?.cancel()
        currentLyrics.value = listOf(0L to "Mencari lirik sinkron...")
        lyricsJob = scope.launch {
            val lines = withContext(Dispatchers.IO) { fetchLrclib(song) }
            currentLyrics.value = if (lines.isNotEmpty()) lines else listOf(
                0L to song.title, 3000L to "Oleh ${song.artist}", 6000L to "Lirik sinkron belum tersedia."
            )
        }
    }

    private fun fetchLrclib(song: Song): List<Pair<Long, String>> = runCatching {
        val cleanTitle = song.title
            .replace(Regex("\\(.*?\\)|\\[.*?\\]|Official|Music|Video|Lyrics|Audio|MV|HD|4K|Visualizer", RegexOption.IGNORE_CASE), "")
            .replace("-", " ").trim()
        val q = URLEncoder.encode("$cleanTitle ${song.artist}", "UTF-8")
        val req = Request.Builder().url("https://lrclib.net/api/search?q=$q").header("User-Agent", "AetherListening/2.3").build()
        http.newCall(req).execute().use { resp ->
            val arr = JSONArray(resp.body?.string().orEmpty())
            if (arr.length() == 0) return emptyList()
            val targetSec = (song.durationMs / 1000).coerceAtLeast(180)
            var bestObj: JSONObject? = null
            var bestDiff = Int.MAX_VALUE
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("syncedLyrics", "").isNotBlank()) {
                    val diff = abs(obj.optDouble("duration", targetSec.toDouble()).toInt() - targetSec)
                    if (diff < bestDiff) { bestDiff = diff; bestObj = obj }
                }
            }
            val chosen = bestObj ?: arr.getJSONObject(0)
            val lrcDurMs = (chosen.optDouble("duration", targetSec.toDouble()) * 1000.0).toLong()
            val songDurMs = song.durationMs.toLong()
            val autoIntroDelay = if (songDurMs > lrcDurMs + 4000L && lrcDurMs > 0L) (songDurMs - lrcDurMs).coerceAtMost(25_000L) else 1400L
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
    private fun currentAccountKey(): String {
        val ctx = appContext ?: return "guest"
        val fbUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val email = fbUser?.email?.takeIf { it.isNotBlank() }
            ?: ctx.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE).getString("email", null)
            ?: ctx.getSharedPreferences("session_prefs", Context.MODE_PRIVATE).getString("email", null)
        val rawId = fbUser?.uid?.takeIf { it.isNotBlank() } ?: email?.lowercase()?.trim() ?: "guest_default"
        return rawId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun accountPrefs(): android.content.SharedPreferences? {
        val ctx = appContext ?: return null
        val prefs = ctx.getSharedPreferences("aether_lib_${currentAccountKey()}", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("_migrated_v1", false)) {
            val legacy = ctx.getSharedPreferences("aether_library", Context.MODE_PRIVATE)
            if (legacy.all.isNotEmpty() && prefs.all.isEmpty()) {
                val ed = prefs.edit()
                for ((k, v) in legacy.all) if (v is String) ed.putString(k, v)
                ed.putBoolean("_migrated_v1", true).apply()
            } else prefs.edit().putBoolean("_migrated_v1", true).apply()
        }
        return prefs
    }

    fun saveAccountProfileName(newName: String) {
        val ctx = appContext ?: return
        val clean = newName.trim()
        if (clean.isBlank()) return
        val accKey = currentAccountKey()
        accountPrefs()?.edit()?.putString("profile_display_name", clean)?.commit()
        ctx.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .edit().putString("display_name_$accKey", clean).putString("display_name", clean).apply()
        pushLibraryToCloud()
    }

    fun getAccountProfileName(defaultName: String): String {
        val ctx = appContext ?: return defaultName
        val accKey = currentAccountKey()
        return accountPrefs()?.getString("profile_display_name", null)?.takeIf { it.isNotBlank() }
            ?: ctx.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
                .getString("display_name_$accKey", null)?.takeIf { it.isNotBlank() }
            ?: defaultName
    }

    fun syncUserLibrary(onSynced: (() -> Unit)? = null) {
        val accKey = currentAccountKey()
        val prefs = accountPrefs() ?: return
        recentHistory.postValue(getSavedSongs("recent_history"))
        runCatching {
            FirebaseFirestore.getInstance().collection("aether_user_libraries").document(accKey).get()
                .addOnSuccessListener { doc ->
                    if (doc != null && doc.exists()) {
                        val ed = prefs.edit()
                        for ((k, v) in doc.data.orEmpty()) {
                            if (v is String && (k == "custom_playlist_names" || k == "liked_songs" || k == "best_song_playlist" || k == "wrapped_history" || k == "profile_display_name" || k.startsWith("playlist_"))) {
                                val localVal = prefs.getString(k, null)
                                if (k == "profile_display_name") {
                                    if (!v.isNullOrBlank()) ed.putString(k, v)
                                } else if (localVal.isNullOrBlank() || localVal == "[]") {
                                    ed.putString(k, v)
                                }
                            }
                        }
                        ed.apply()
                        val restoredName = prefs.getString("profile_display_name", null)
                        if (!restoredName.isNullOrBlank()) {
                            appContext?.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
                                ?.edit()?.putString("display_name_$accKey", restoredName)
                                ?.putString("display_name", restoredName)?.apply()
                        }
                        libraryUpdated.postValue(System.currentTimeMillis())
                        onSynced?.invoke()
                    } else pushLibraryToCloud()
                }
        }
    }

    fun pushLibraryToCloud() {
        val accKey = currentAccountKey()
        val prefs = accountPrefs() ?: return
        runCatching {
            val payload = mutableMapOf<String, Any>()
            for ((k, v) in prefs.all) if (v is String) payload[k] = v
            if (payload.isNotEmpty()) {
                FirebaseFirestore.getInstance().collection("aether_user_libraries")
                    .document(accKey).set(payload, SetOptions.merge())
            }
        }
    }

    fun getPlaylistNames(): List<String> {
        val raw = accountPrefs()?.getString("custom_playlist_names", null)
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
        libraryUpdated.postValue(System.currentTimeMillis())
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

    fun renameCustomPlaylist(oldName: String, newName: String): Boolean {
        val cleanNew = newName.trim()
        if (cleanNew.isBlank() || oldName.equals(cleanNew, ignoreCase = true)) return false
        val songs = getSongsInPlaylist(oldName)
        val names = getPlaylistNames().map { if (it.equals(oldName, ignoreCase = true)) cleanNew else it }
        saveSongs("playlist_${cleanNew.lowercase()}", songs)
        accountPrefs()?.edit()?.remove("playlist_${oldName.lowercase()}")?.commit()
        savePlaylistNames(names)
        return true
    }

    fun removeSongFromNamedPlaylist(playlistName: String, songId: String) {
        val key = "playlist_${playlistName.trim().lowercase()}"
        val updated = getSavedSongs(key).filterNot { it.id == songId }
        saveSongs(key, updated)
        if (playlistName.equals("Best Song", ignoreCase = true)) {
            saveSongs("best_song_playlist", getSavedSongs("best_song_playlist").filterNot { it.id == songId })
        }
    }

    fun mergePlaylists(sourceName: String, targetName: String) {
        val targetList = getSongsInPlaylist(targetName).toMutableList()
        for (s in getSongsInPlaylist(sourceName)) {
            if (targetList.none { it.id == s.id }) targetList.add(s)
        }
        saveSongs("playlist_${targetName.trim().lowercase()}", targetList)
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

    private fun saveSongs(key: String, songs: List<Song>, syncCloud: Boolean = true) {
        val arr = JSONArray()
        songs.forEach { s ->
            val permanentAudio = if (s.id.startsWith("yt:")) s.id else s.audioUrl
            arr.put(JSONObject().apply {
                put("id", s.id); put("title", s.title); put("artist", s.artist)
                put("audioUrl", permanentAudio); put("coverUrl", s.coverUrl); put("durationMs", s.durationMs)
            })
        }
        accountPrefs()?.edit()?.putString(key, arr.toString())?.commit()
        if (syncCloud) pushLibraryToCloud()
        libraryUpdated.postValue(System.currentTimeMillis())
    }

    fun addToQueue(songs: List<Song>) {
        if (queue.isEmpty()) play(songs, 0) else { queue.addAll(songs); publishQueueState() }
    }

    fun playNext(songs: List<Song>) {
        if (queue.isEmpty()) play(songs, 0)
        else { queue.addAll((currentIndex + 1).coerceAtMost(queue.size), songs); publishQueueState() }
    }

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
        if (player.currentPosition > 3500L) { player.seekTo(0L); return }
        playAtIndex(if (currentIndex - 1 >= 0) currentIndex - 1 else queue.lastIndex)
    }

    fun seekTo(pos: Long) { runCatching { player.seekTo(pos); positionMs.value = pos } }
    fun stop() { resolveJob?.cancel(); runCatching { player.stop(); player.clearMediaItems() }; queue.clear(); publishQueueState(); currentSong.value = null }
    fun queue(): List<Song> = queue.toList()

    private fun startPositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = durationMs.value ?: 0L
                positionMs.value = pos

                if (isCrossfadeEnabled() && player.isPlaying) {
                    val fadeInSpan = 2200L
                    val fadeOutSpan = 2500L
                    if (pos < fadeInSpan) {
                        player.volume = (0.35f + 0.65f * (pos.toFloat() / fadeInSpan)).coerceIn(0.35f, 1.0f)
                    } else if (dur > 12_000L && dur - pos <= fadeOutSpan) {
                        player.volume = ((dur - pos).toFloat() / fadeOutSpan).coerceIn(0.15f, 1.0f)
                        if (dur - pos <= 900L && !crossfadeTriggered) {
                            crossfadeTriggered = true
                        }
                    } else if (!crossfadeTriggered) {
                        player.volume = 1.0f
                    }
                }

                if (dur > 10_000L && pos >= dur - 600L && player.isPlaying && !advancingTrack) {
                    handleTrackCompleted()
                }
                delay(250)
            }
        }
    }

    private fun stopPositionTicker() { positionTicker?.cancel(); positionTicker = null }
}
