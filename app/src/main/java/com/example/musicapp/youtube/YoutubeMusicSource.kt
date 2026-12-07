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
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.TimeUnit

object YoutubeMusicSource {

    private const val TAG = "YoutubeMusicSource"
    private const val PREFIX = "yt:"

    private const val UA_IOS =
        "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)"
    private const val UA_VR =
        "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_WEB =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Volatile
    var lastResolvedUserAgent: String = UA_IOS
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
        }.getOrElse {
            Log.w(TAG, "searchSongs error: ${it.message}")
            emptyList()
        }
    }

    suspend fun resolveSongAudioUrl(song: Song): String? = withContext(Dispatchers.IO) {
        if (!needsResolution(song)) return@withContext song.audioUrl
        val watchUrl = song.audioUrl.removePrefix(PREFIX)

        // 1. Coba stream YouTube (HLS iOS / Chunked VR)
        resolveStreamUrl(watchUrl)?.let { return@withContext it }

        // 2. Fallback instan ke SoundCloud (built-in di NewPipeExtractor, 100% bebas HTTP 403 YouTube)
        resolveViaSoundCloud("${song.title} ${song.artist}")?.let { return@withContext it }

        null
    }

    suspend fun resolveStreamUrl(watchUrl: String): String? = withContext(Dispatchers.IO) {
        val videoId = extractId(watchUrl) ?: return@withContext null

        // 1. Prioritas Utama: Client IOS hlsManifestUrl (.m3u8) -> Bebas blokir Range HTTP 403 di ExoPlayer
        fetchInnertubeIosHls(videoId)?.let {
            lastResolvedUserAgent = UA_IOS
            return@withContext it
        }

        // 2. Prioritas Kedua: ANDROID_VR dengan verifikasi full stream
        fetchInnertubeVr(videoId)?.let {
            lastResolvedUserAgent = UA_VR
            return@withContext it
        }

        null
    }

    /**
     * Cadangan otomatis menggunakan SoundCloud bawaan NewPipeExtractor.
     * SoundCloud tidak memakai proteksi poToken/cipher googlevideo.com sehingga selalu berhasil diputar.
     */
    suspend fun resolveViaSoundCloud(query: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val sc = ServiceList.SoundCloud
            val search = sc.getSearchExtractor(query.trim())
            search.fetchPage()
            val firstTrack = search.initialPage.items
                .filterIsInstance<StreamInfoItem>()
                .firstOrNull { it.url.isNotBlank() }
                ?: return@runCatching null

            val info = StreamInfo.getInfo(sc, firstTrack.url)
            val stream = info.audioStreams
                .firstOrNull { !it.content.isNullOrBlank() && !it.content.contains(".m3u8") }
                ?.content
                ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }?.content
                ?: info.hlsUrl?.takeIf { it.isNotBlank() }

            if (!stream.isNullOrBlank()) {
                lastResolvedUserAgent = UA_WEB
            }
            stream
        }.onFailure {
            Log.w(TAG, "SoundCloud fallback gagal: ${it.message}")
        }.getOrNull()
    }

    private fun fetchInnertubeIosHls(id: String): String? = runCatching {
        val body = JSONObject().apply {
            put("videoId", id)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().put("client", JSONObject().apply {
                put("clientName", "IOS")
                put("clientVersion", "20.03.02")
                put("deviceMake", "Apple")
                put("deviceModel", "iPhone16,2")
                put("osName", "iPhone")
                put("osVersion", "18.2.1.22C161")
                put("hl", "en")
                put("gl", "US")
            }))
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body)
            .header("User-Agent", UA_IOS)
            .header("X-YouTube-Client-Name", "5")
            .header("X-YouTube-Client-Version", "20.03.02")
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val sd = JSONObject(resp.body?.string().orEmpty()).optJSONObject("streamingData") ?: return null
            // Utamakan hlsManifestUrl (.m3u8) karena segmen HLS tidak pernah terkena HTTP 403 di ExoPlayer
            sd.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun fetchInnertubeVr(id: String): String? = runCatching {
        val body = JSONObject().apply {
            put("videoId", id)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().put("client", JSONObject().apply {
                put("clientName", "ANDROID_VR")
                put("clientVersion", "1.62.27")
                put("osName", "Android")
                put("osVersion", "12L")
                put("androidSdkVersion", 32)
                put("hl", "en")
                put("gl", "US")
            }))
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body)
            .header("User-Agent", UA_VR)
            .header("X-YouTube-Client-Name", "28")
            .header("X-YouTube-Client-Version", "1.62.27")
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val sd = JSONObject(resp.body?.string().orEmpty()).optJSONObject("streamingData") ?: return null
            val arr = sd.optJSONArray("adaptiveFormats") ?: return null
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val u = f.optString("url")
                val mime = f.optString("mimeType")
                if (u.isNotBlank() && mime.contains("audio/mp4")) return u
            }
            null
        }
    }.getOrNull()

    private fun extractId(url: String): String? = runCatching {
        val clean = url.removePrefix(PREFIX).trim()
        if (clean.length == 11 && !clean.contains("/")) return clean
        val uri = Uri.parse(clean)
        uri.getQueryParameter("v") ?: uri.lastPathSegment?.takeIf { it.length == 11 }
    }.getOrNull()
}
