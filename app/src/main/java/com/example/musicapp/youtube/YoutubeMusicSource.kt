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

    private const val UA_VR =
        "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val UA_IOS =
        "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)"
    private const val UA_ANDROID =
        "com.google.android.youtube/19.47.53 (Linux; U; Android 14; en_US) gzip"
    private const val UA_WEB =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Volatile
    var lastResolvedUserAgent: String = UA_VR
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

        resolveStreamUrl(watchUrl)?.let { return@withContext it }

        val altSongs = searchSongs("${song.title} ${song.artist} audio", 3)
        for (alt in altSongs) {
            val altUrl = alt.audioUrl.removePrefix(PREFIX)
            if (altUrl != watchUrl) {
                resolveStreamUrl(altUrl)?.let { return@withContext it }
            }
        }
        null
    }

    suspend fun resolveStreamUrl(watchUrl: String): String? = withContext(Dispatchers.IO) {
        val videoId = extractId(watchUrl) ?: return@withContext null

        // 1. Utamakan ANDROID_VR & IOS karena bebas blokir poToken (HTTP 403) di googlevideo.com
        fetchInnertube(videoId, "ANDROID_VR", "1.62.27", "28", UA_VR)?.let { return@withContext it }
        fetchInnertube(videoId, "IOS", "20.03.02", "5", UA_IOS)?.let { return@withContext it }

        // 2. Fallback ke NewPipeExtractor v0.24.6 dengan auto-detect User-Agent dari parameter `c=`
        runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val candidates = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .sortedByDescending {
                    it.averageBitrate + if (it.format?.suffix.equals("m4a", true)) 500_000 else 0
                }

            for (stream in candidates) {
                val url = stream.content
                val ua = detectUserAgentForUrl(url)
                if (isStreamReachable(url, ua)) {
                    lastResolvedUserAgent = ua
                    return@withContext url
                }
            }
            info.hlsUrl?.takeIf { it.isNotBlank() }?.also {
                lastResolvedUserAgent = UA_IOS
            }
        }.getOrNull()
    }

    fun detectUserAgentForUrl(streamUrl: String): String {
        val clientParam = runCatching { Uri.parse(streamUrl).getQueryParameter("c") }.getOrNull().orEmpty()
        return when {
            clientParam.contains("IOS", ignoreCase = true) -> UA_IOS
            clientParam.contains("VR", ignoreCase = true) -> UA_VR
            clientParam.contains("ANDROID", ignoreCase = true) -> UA_ANDROID
            else -> UA_WEB
        }
    }

    private fun isStreamReachable(url: String, ua: String): Boolean = runCatching {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", ua)
            .header("Range", "bytes=0-1024")
            .build()
        http.newCall(req).execute().use { resp ->
            resp.code in 200..299
        }
    }.getOrDefault(false)

    private fun fetchInnertube(id: String, name: String, ver: String, cId: String, ua: String): String? =
        runCatching {
            val body = JSONObject().apply {
                put("videoId", id)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put("context", JSONObject().put("client", JSONObject().apply {
                    put("clientName", name)
                    put("clientVersion", ver)
                    put("hl", "en")
                    put("gl", "US")
                }))
            }.toString().toRequestBody("application/json".toMediaType())

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(body)
                .header("User-Agent", ua)
                .header("X-YouTube-Client-Name", cId)
                .header("X-YouTube-Client-Version", ver)
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val sd = JSONObject(resp.body?.string().orEmpty()).optJSONObject("streamingData") ?: return null
                val arr = sd.optJSONArray("adaptiveFormats")
                var bestUrl: String? = null
                var bestRate = -1
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val f = arr.optJSONObject(i) ?: continue
                        val u = f.optString("url")
                        val mime = f.optString("mimeType")
                        val rate = f.optInt("bitrate", 0) + if (mime.contains("mp4")) 500_000 else 0
                        if (u.isNotBlank() && mime.startsWith("audio/") && rate > bestRate) {
                            bestRate = rate
                            bestUrl = u
                        }
                    }
                }
                val candidate = bestUrl ?: sd.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
                if (!candidate.isNullOrBlank() && (candidate.endsWith(".m3u8") || isStreamReachable(candidate, ua))) {
                    lastResolvedUserAgent = ua
                    return candidate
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
