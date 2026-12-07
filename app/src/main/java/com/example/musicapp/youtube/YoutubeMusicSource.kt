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

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    var lastResolvedUserAgent: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
        private set

    @Volatile
    var lastErrorReason: String = ""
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

        // 1. Coba video utama yang diklik
        resolveStreamUrl(watchUrl)?.let { return@withContext it }

        // 2. Jika video Official MV diblokir label, otomatis cari versi Audio / Lyrics
        val altSongs = searchSongs("${song.title} ${song.artist} lyrics audio", 4)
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
        val fullUrl = "https://www.youtube.com/watch?v=$videoId"

        // 1. Ekstrak melalui NewPipeExtractor v0.24.6 (paling akurat)
        val npUrl = runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, fullUrl)
            val m4a = info.audioStreams
                .filter { !it.content.isNullOrBlank() && it.format?.suffix.equals("m4a", true) }
                .maxByOrNull { it.averageBitrate }?.content
            m4a ?: info.audioStreams.filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }?.content
                ?: info.hlsUrl?.takeIf { it.isNotBlank() }
        }.onFailure {
            lastErrorReason = "NP:${it.javaClass.simpleName}"
        }.getOrNull()

        if (!npUrl.isNullOrBlank()) {
            lastResolvedUserAgent =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
            return@withContext npUrl
        }

        // 2. Fallback ke Innertube ANDROID_VR & IOS
        fetchInnertube(videoId, "ANDROID_VR", "1.62.27", "28",
            "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L) gzip"
        )?.let { return@withContext it }

        fetchInnertube(videoId, "IOS", "20.03.02", "5",
            "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)"
        )
    }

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
                val json = JSONObject(resp.body?.string().orEmpty())
                val sd = json.optJSONObject("streamingData") ?: return null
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
                val finalUrl = bestUrl ?: sd.optString("hlsManifestUrl").takeIf { it.isNotBlank() }
                if (!finalUrl.isNullOrBlank()) lastResolvedUserAgent = ua
                finalUrl
            }
        }.getOrNull()

    private fun extractId(url: String): String? = runCatching {
        val clean = url.removePrefix(PREFIX).trim()
        if (clean.length == 11 && !clean.contains("/")) return clean
        val uri = Uri.parse(clean)
        uri.getQueryParameter("v") ?: uri.lastPathSegment?.takeIf { it.length == 11 }
    }.getOrNull()
}
