package com.example.musicapp.youtube

import android.net.Uri
import android.util.Log
import com.example.musicapp.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit

object YoutubeMusicSource {

    private const val TAG = "YoutubeMusicSource"
    private const val PREFIX = "yt:"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class YTClient(
        val name: String,
        val version: String,
        val id: String,
        val ua: String,
        val osName: String,
        val osVer: String,
        val make: String,
        val model: String,
        val sdk: Int? = null
    )

    // Konfigurasi STREAM_FALLBACK_CLIENTS dari YTPlayerUtils.kt (ArchiveTune / BitChord)
    private val ARCHIVETUNE_CLIENTS = listOf(
        YTClient(
            name = "VISIONOS",
            version = "0.1",
            id = "101",
            ua = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
            osName = "visionOS",
            osVer = "1.3.21O771",
            make = "Apple",
            model = "RealityDevice14,1"
        ),
        YTClient(
            name = "ANDROID_VR",
            version = "1.61.48",
            id = "28",
            ua = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3) gzip",
            osName = "Android",
            osVer = "12",
            make = "Oculus",
            model = "Quest 3",
            sdk = 32
        ),
        YTClient(
            name = "IOS",
            version = "20.03.02",
            id = "5",
            ua = "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)",
            osName = "iPhone",
            osVer = "18.2.1.22C161",
            make = "Apple",
            model = "iPhone16,2"
        )
    )

    @Volatile
    private var visitorData: String? = null

    @Volatile
    var lastResolvedUserAgent: String = ARCHIVETUNE_CLIENTS.first().ua
        private set

    fun needsResolution(song: Song): Boolean = song.audioUrl.startsWith(PREFIX)

    suspend fun findFirstWatchUrl(query: String): String? = withContext(Dispatchers.IO) {
        searchSongs("$query topic", 1).firstOrNull()?.audioUrl?.removePrefix(PREFIX)
    }

    suspend fun searchSongs(query: String, limit: Int = 20): List<Song> = withContext(Dispatchers.IO) {
        runCatching {
            val search = ServiceList.YouTube.getSearchExtractor(query.trim())
            search.fetchPage()
            search.initialPage.items
                .filterIsInstance<StreamInfoItem>()
                .filter { it.url.isNotBlank() && it.duration > 0 }
                .take(limit)
                .map { item ->
                    val thumb = item.thumbnails.maxByOrNull { it.height * it.width }?.url
                    Song(
                        id = "$PREFIX${item.url}",
                        title = item.name,
                        artist = item.uploaderName?.removeSuffix(" - Topic")?.trim() ?: "YouTube Music",
                        audioUrl = "$PREFIX${item.url}",
                        coverUrl = thumb,
                        durationMs = (item.duration * 1000L).toInt(),
                        source = Song.Source.YOUTUBE,
                    )
                }
        }.getOrElse { emptyList() }
    }

    suspend fun resolveSongAudioUrl(song: Song): String? = withContext(Dispatchers.IO) {
        if (!needsResolution(song)) return@withContext song.audioUrl
        val watchUrl = song.audioUrl.removePrefix(PREFIX)

        resolveStreamUrl(watchUrl)?.let { return@withContext it }

        // Cadangan otomatis ke SoundCloud jika video spesifik dikunci regional
        resolveViaSoundCloud("${song.title} ${song.artist}")
    }

    suspend fun resolveStreamUrl(watchUrl: String): String? = withContext(Dispatchers.IO) {
        val videoId = extractId(watchUrl) ?: return@withContext null
        val vData = visitorData ?: fetchVisitorData().also { visitorData = it }

        // 1. Jalankan YTPlayerUtils loop seperti ArchiveTune & BitChord (VISIONOS -> ANDROID_VR -> IOS)
        for (client in ARCHIVETUNE_CLIENTS) {
            val url = fetchPlayerStream(videoId, client, vData)
            if (!url.isNullOrBlank()) {
                lastResolvedUserAgent = client.ua
                return@withContext url
            }
        }

        // 2. Fallback ke NewPipeExtractor v0.24.6
        runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate + if (it.format?.suffix.equals("m4a", true)) 500_000 else 0 }
                ?.content
                ?.also { lastResolvedUserAgent = ARCHIVETUNE_CLIENTS[2].ua }
        }.getOrNull()
    }

    suspend fun resolveViaSoundCloud(query: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val sc = ServiceList.SoundCloud
            val search = sc.getSearchExtractor(query.trim())
            search.fetchPage()
            val track = search.initialPage.items.filterIsInstance<StreamInfoItem>()
                .firstOrNull { it.url.isNotBlank() } ?: return@runCatching null
            val info = StreamInfo.getInfo(sc, track.url)
            info.audioStreams.firstOrNull { !it.content.isNullOrBlank() && !it.content.contains(".m3u8") }?.content
                ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }?.content
        }.getOrNull()
    }

    private fun fetchVisitorData(): String? = runCatching {
        val req = Request.Builder().url("https://www.youtube.com/sw.js_data")
            .header("User-Agent", ARCHIVETUNE_CLIENTS.first().ua).build()
        http.newCall(req).execute().use { resp ->
            val clean = resp.body?.string().orEmpty().removePrefix(")]}'\n").removePrefix(")]}'")
            JSONArray(clean).optJSONArray(0)?.optJSONArray(2)?.optJSONArray(0)?.optJSONArray(0)?.optString(13)
        }
    }.getOrNull()

    private fun fetchPlayerStream(videoId: String, c: YTClient, vData: String?): String? = runCatching {
        val clientJson = JSONObject().apply {
            put("clientName", c.name)
            put("clientVersion", c.version)
            put("osName", c.osName)
            put("osVersion", c.osVer)
            put("deviceMake", c.make)
            put("deviceModel", c.model)
            put("hl", "en")
            put("gl", "US")
            if (c.sdk != null) put("androidSdkVersion", c.sdk)
            if (!vData.isNullOrBlank()) put("visitorData", vData)
        }
        val body = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().put("client", clientJson))
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body)
            .header("User-Agent", c.ua)
            .header("X-YouTube-Client-Name", c.id)
            .header("X-YouTube-Client-Version", c.version)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .apply { if (!vData.isNullOrBlank()) header("X-Goog-Visitor-Id", vData) }
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = JSONObject(resp.body?.string().orEmpty())
            if (root.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
            val sd = root.optJSONObject("streamingData") ?: return null
            val arr = sd.optJSONArray("adaptiveFormats")
            var bestUrl: String? = null
            var bestScore = -1
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    val u = f.optString("url")
                    val mime = f.optString("mimeType")
                    if (u.isNotBlank() && mime.startsWith("audio/")) {
                        val score = f.optInt("bitrate", 0) + if (mime.contains("mp4")) 500_000 else 0
                        if (score > bestScore) {
                            bestScore = score
                            bestUrl = u
                        }
                    }
                }
            }
            bestUrl ?: sd.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun extractId(url: String): String? = runCatching {
        val clean = url.removePrefix(PREFIX).trim()
        if (clean.length == 11 && !clean.contains("/")) return clean
        val uri = Uri.parse(clean)
        uri.getQueryParameter("v") ?: uri.lastPathSegment?.takeIf { it.length == 11 }
    }.getOrNull()
}
