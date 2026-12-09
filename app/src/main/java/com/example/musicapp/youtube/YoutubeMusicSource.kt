package com.example.musicapp.youtube

import android.net.Uri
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
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object YoutubeMusicSource {

    private const val PREFIX = "yt:"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class YTClient(
        val name: String, val version: String, val id: String, val ua: String,
        val osName: String, val osVer: String, val make: String, val model: String, val sdk: Int? = null
    )

    private val ARCHIVETUNE_CLIENTS = listOf(
        YTClient("VISIONOS", "0.1", "101", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15", "visionOS", "1.3.21O771", "Apple", "RealityDevice14,1"),
        YTClient("ANDROID_VR", "1.61.48", "28", "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3) gzip", "Android", "12", "Oculus", "Quest 3", 32),
        YTClient("IOS", "20.03.02", "5", "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)", "iPhone", "18.2.1.22C161", "Apple", "iPhone16,2")
    )

    @Volatile
    private var visitorData: String? = null

    @Volatile
    var lastResolvedUserAgent: String = ARCHIVETUNE_CLIENTS.first().ua
        private set

    fun needsResolution(song: Song): Boolean = song.audioUrl.startsWith(PREFIX)

    /**
     * Mengambil saran kata kunci pencarian secara real-time saat pengguna mengetik.
     */
    suspend fun fetchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://suggestqueries-clients6.youtube.com/complete/search?client=youtube&ds=yt&q=$encoded"
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val start = raw.indexOf('(')
                val end = raw.lastIndexOf(')')
                val jsonText = if (start >= 0 && end > start) raw.substring(start + 1, end) else raw
                val arr = JSONArray(jsonText).optJSONArray(1) ?: return@use emptyList()
                val out = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val text = arr.optJSONArray(i)?.optString(0).orEmpty()
                    if (text.isNotBlank()) out.add(text)
                }
                out.take(6)
            }
        }.getOrElse {
            runCatching {
                ServiceList.YouTube.suggestionExtractor.suggestionList(query.trim()).take(6)
            }.getOrDefault(emptyList())
        }
    }

    suspend fun findFirstWatchUrl(query: String): String? = withContext(Dispatchers.IO) {
        searchSongs("$query topic", 1).firstOrNull()?.audioUrl?.removePrefix(PREFIX)
    }

        suspend fun searchSongs(query: String, limit: Int = 20): List<Song> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanQuery = query.trim()
            val search = ServiceList.YouTube.getSearchExtractor(
                "$cleanQuery official audio",
                listOf("Music"),
                ""
            )
            search.fetchPage()

            val blockedWords = listOf(
                "live", "replay", "stream", "podcast",
                "full album", "compilation", "kumpulan", "medley",
                "mix 1 hour", "1 hour", "2 hours", "nonstop", "dj mix",
                "tiktok", "spotify", "terbaru viral", "lagu santai viral"
            )

            search.initialPage.items
                .filterIsInstance<StreamInfoItem>()
                .filter { item ->
                    val titleLower = item.name.lowercase()
                    val uploaderLower = item.uploaderName.orEmpty().lowercase()
                    val isBlocked = blockedWords.any { titleLower.contains(it) || uploaderLower.contains(it) }
                    val isSingleSongDuration = item.duration in 45..480
                    item.url.isNotBlank() && isSingleSongDuration && !isBlocked
                }
                .take(limit)
                .map { item ->
                    val thumb = item.thumbnails.maxByOrNull { it.height * it.width }?.url
                    Song(
                        id = "$PREFIX${item.url}",
                        title = item.name,
                        artist = item.uploaderName?.removeSuffix(" - Topic")?.trim() ?: "Unknown Artist",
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
        resolveStreamUrl(watchUrl) ?: resolveViaSoundCloud("${song.title} ${song.artist}")
    }

    suspend fun resolveStreamUrl(watchUrl: String): String? = withContext(Dispatchers.IO) {
        val videoId = extractId(watchUrl) ?: return@withContext null
        val vData = visitorData ?: fetchVisitorData().also { visitorData = it }

        for (client in ARCHIVETUNE_CLIENTS) {
            val url = fetchPlayerStream(videoId, client, vData)
            if (!url.isNullOrBlank()) {
                lastResolvedUserAgent = client.ua
                return@withContext url
            }
        }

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
            put("clientName", c.name); put("clientVersion", c.version)
            put("osName", c.osName); put("osVersion", c.osVer)
            put("deviceMake", c.make); put("deviceModel", c.model)
            put("hl", "en"); put("gl", "US")
            if (c.sdk != null) put("androidSdkVersion", c.sdk)
            if (!vData.isNullOrBlank()) put("visitorData", vData)
        }
        val body = JSONObject().apply {
            put("videoId", videoId); put("contentCheckOk", true); put("racyCheckOk", true)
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
                        if (score > bestScore) { bestScore = score; bestUrl = u }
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
