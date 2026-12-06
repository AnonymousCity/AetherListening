package com.example.musicapp.youtube

import android.net.Uri
import android.util.Log
import com.example.musicapp.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.HttpURLConnection
import java.net.URL

object YoutubeMusicSource {

    private const val TAG = "YoutubeMusicSource"
    private const val QUERY_SUFFIX = " topic"
    private const val PLACEHOLDER_PREFIX = "yt:"

    /**
     * Daftar konfigurasi Innertube Client yang digunakan oleh aplikasi open-source
     * YouTube Music di GitHub (InnerTune / Metrolist / SimpMusic) untuk mendapatkan
     * direct URL di `adaptiveFormats` tanpa signatureCipher / poToken.
     */
    private data class InnertubeClient(
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val osName: String,
        val osVersion: String,
        val deviceMake: String = "",
        val deviceModel: String = "",
        val androidSdkVersion: Int? = null,
    )

    private val CLIENTS = listOf(
        // 1. ANDROID_VR: Paling stabil, memberikan direct URL tanpa poToken & tanpa cipher
        InnertubeClient(
            clientName = "ANDROID_VR",
            clientVersion = "1.60.19",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32
        ),
        // 2. IOS: Fallback utama kedua untuk lagu official label
        InnertubeClient(
            clientName = "IOS",
            clientVersion = "19.45.4",
            clientId = "5",
            userAgent = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
            osName = "iPhone",
            osVersion = "18.1.0.22B83",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        ),
        // 3. ANDROID_TESTSUITE: Fallback ketiga
        InnertubeClient(
            clientName = "ANDROID_TESTSUITE",
            clientVersion = "1.9",
            clientId = "30",
            userAgent = "com.google.android.youtube/1.9 (Linux; U; Android 14; en_US) gzip",
            osName = "Android",
            osVersion = "14",
            androidSdkVersion = 34
        )
    )

    /**
     * Hasil resolusi yang menyimpan URL audio beserta User-Agent client yang cocok
     * agar server googlevideo.com tidak menolak ExoPlayer (HTTP 403).
     */
    var lastResolvedUserAgent: String =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        private set

    suspend fun searchSongs(query: String, limit: Int = 20): List<Song> =
        withContext(Dispatchers.IO) {
            // 1. Coba cari menggunakan Innertube Search API terlebih dahulu (sangat cepat)
            val innertubeResults = runCatching { searchViaInnertube(query.trim(), limit) }
                .getOrNull()
                .orEmpty()
            if (innertubeResults.isNotEmpty()) {
                return@withContext innertubeResults
            }

            // 2. Fallback ke NewPipeExtractor jika Innertube search gagal
            runCatching {
                val youtube = ServiceList.YouTube
                val search = youtube.getSearchExtractor(query.trim())
                search.fetchPage()

                search.initialPage.items
                    .filterIsInstance<StreamInfoItem>()
                    .filter { it.url.isNotBlank() && it.duration > 0 }
                    .take(limit)
                    .map { item ->
                        val bestThumb = item.thumbnails
                            .maxByOrNull { it.height * it.width }
                            ?.url

                        Song(
                            id = "yt:${item.url}",
                            title = item.name,
                            artist = item.uploaderName?.removeSuffix(" - Topic")?.trim()
                                ?: "Unknown Artist",
                            audioUrl = "$PLACEHOLDER_PREFIX${item.url}",
                            coverUrl = bestThumb,
                            durationMs = (item.duration * 1000L).toInt(),
                            source = Song.Source.YOUTUBE,
                        )
                    }
            }.getOrElse { error ->
                Log.w(TAG, "searchSongs failed for '$query': ${error.message}")
                emptyList()
            }
        }

    fun needsResolution(song: Song): Boolean =
        song.audioUrl.startsWith(PLACEHOLDER_PREFIX)

    suspend fun resolveSongAudioUrl(song: Song): String? {
        if (!needsResolution(song)) return song.audioUrl
        val watchUrl = song.audioUrl.removePrefix(PLACEHOLDER_PREFIX)
        return resolveStreamUrl(watchUrl)
    }

    suspend fun findFirstWatchUrl(query: String): String? =
        withContext(Dispatchers.IO) {
            val songs = searchSongs("$query$QUERY_SUFFIX", limit = 1)
            songs.firstOrNull()?.audioUrl?.removePrefix(PLACEHOLDER_PREFIX)
        }

    suspend fun resolveStreamUrl(watchUrl: String): String? =
        withContext(Dispatchers.IO) {
            val videoId = extractVideoId(watchUrl)
            if (videoId.isNullOrBlank()) {
                Log.w(TAG, "Gagal membaca videoId dari: $watchUrl")
                return@withContext null
            }

            // 1. Coba berurutan dengan Innertube Clients (ANDROID_VR -> IOS -> ANDROID_TESTSUITE)
            for (client in CLIENTS) {
                val streamUrl = runCatching {
                    fetchInnertubeStream(videoId, client)
                }.onFailure {
                    Log.w(TAG, "Client ${client.clientName} gagal untuk $videoId: ${it.message}")
                }.getOrNull()

                if (!streamUrl.isNullOrBlank()) {
                    lastResolvedUserAgent = client.userAgent
                    Log.d(TAG, "Stream berhasil didapat via ${client.clientName} untuk $videoId")
                    return@withContext streamUrl
                }
            }

            // 2. Fallback terakhir ke NewPipeExtractor jika semua client di atas gagal
            runCatching {
                val fullUrl = if (watchUrl.startsWith("http")) watchUrl
                else "https://www.youtube.com/watch?v=$videoId"
                val info = StreamInfo.getInfo(ServiceList.YouTube, fullUrl)
                info.audioStreams
                    .filter { !it.content.isNullOrBlank() }
                    .maxByOrNull { it.averageBitrate }
                    ?.content
            }.getOrNull()
        }

    /**
     * Memanggil endpoint internal YouTube `/youtubei/v1/player` seperti aplikasi InnerTune/Metrolist.
     */
    private fun fetchInnertubeStream(videoId: String, client: InnertubeClient): String? {
        val url = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put(
                "context",
                JSONObject().apply {
                    put(
                        "client",
                        JSONObject().apply {
                            put("clientName", client.clientName)
                            put("clientVersion", client.clientVersion)
                            put("hl", "en")
                            put("gl", "US")
                            put("osName", client.osName)
                            put("osVersion", client.osVersion)
                            if (client.deviceMake.isNotEmpty()) put("deviceMake", client.deviceMake)
                            if (client.deviceModel.isNotEmpty()) put("deviceModel", client.deviceModel)
                            if (client.androidSdkVersion != null) {
                                put("androidSdkVersion", client.androidSdkVersion)
                            }
                        }
                    )
                }
            )
        }.toString().toByteArray(Charsets.UTF_8)

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 12_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", client.userAgent)
            setRequestProperty("X-Goog-Api-Format-Version", "2")
            setRequestProperty("X-YouTube-Client-Name", client.clientId)
            setRequestProperty("X-YouTube-Client-Version", client.clientVersion)
            setRequestProperty("Origin", "https://www.youtube.com")
        }

        conn.outputStream.use { it.write(payload) }

        val code = conn.responseCode
        if (code !in 200..299) return null

        val responseText = conn.inputStream.bufferedReader().use { it.readText() }
        val root = JSONObject(responseText)

        val playability = root.optJSONObject("playabilityStatus")?.optString("status")
        if (playability != null && playability != "OK") {
            Log.w(TAG, "Client ${client.clientName} playabilityStatus=$playability")
            return null
        }

        val streamingData = root.optJSONObject("streamingData") ?: return null
        val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats")
        val regularFormats = streamingData.optJSONArray("formats")

        // Cari stream audio terbaik (prioritaskan audio/mp4 itag 140 karena paling cepat & kompatibel di ExoPlayer)
        var bestUrl: String? = null
        var bestScore = -1

        fun scanFormats(arr: JSONArray?, isAdaptive: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val fmt = arr.optJSONObject(i) ?: continue
                val directUrl = fmt.optString("url", "")
                if (directUrl.isBlank()) continue

                val mime = fmt.optString("mimeType", "")
                val bitrate = fmt.optInt("bitrate", 0)
                val itag = fmt.optInt("itag", 0)

                val isAudioOnly = mime.startsWith("audio/")
                if (isAdaptive && !isAudioOnly) continue

                var score = bitrate
                if (itag == 140 || mime.contains("audio/mp4")) {
                    score += 500_000 // Prioritas utama: M4A (AAC)
                } else if (isAudioOnly) {
                    score += 200_000 // Prioritas kedua: WebM/Opus audio
                }

                if (score > bestScore) {
                    bestScore = score
                    bestUrl = directUrl
                }
            }
        }

        scanFormats(adaptiveFormats, isAdaptive = true)
        if (bestUrl.isNullOrBlank()) {
            scanFormats(regularFormats, isAdaptive = false)
        }

        return bestUrl
    }

    /**
     * Pencarian lagu langsung lewat Innertube `/youtubei/v1/search` (WEB_REMIX / YouTube Music).
     */
    private fun searchViaInnertube(query: String, limit: Int): List<Song> {
        val url = URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
        val payload = JSONObject().apply {
            put("query", query)
            put(
                "context",
                JSONObject().apply {
                    put(
                        "client",
                        JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20241126.01.00")
                            put("hl", "en")
                            put("gl", "US")
                        }
                    )
                }
            )
        }.toString().toByteArray(Charsets.UTF_8)

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 12_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
        }

        conn.outputStream.use { it.write(payload) }
        if (conn.responseCode !in 200..299) return emptyList()

        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val results = mutableListOf<Song>()
        extractVideoRenderers(JSONObject(body), results, limit)
        return results
    }

    private fun extractVideoRenderers(node: Any?, out: MutableList<Song>, limit: Int) {
        if (out.size >= limit || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    parseVideoRenderer(vr)?.let { out.add(it) }
                    if (out.size >= limit) return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    extractVideoRenderers(node.opt(keys.next()), out, limit)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    extractVideoRenderers(node.opt(i), out, limit)
                }
            }
        }
    }

    private fun parseVideoRenderer(vr: JSONObject): Song? {
        val videoId = vr.optString("videoId", "")
        if (videoId.isBlank()) return null

        val title = vr.optJSONObject("title")
            ?.optJSONArray("runs")
            ?.optJSONObject(0)
            ?.optString("text", "")
            .orEmpty()
        if (title.isBlank()) return null

        val artist = vr.optJSONObject("ownerText")
            ?.optJSONArray("runs")
            ?.optJSONObject(0)
            ?.optString("text", "")
            ?.removeSuffix(" - Topic")
            ?.trim()
            .orEmpty()
            .ifEmpty { "YouTube Music" }

        val lengthText = vr.optJSONObject("lengthText")?.optString("simpleText", "").orEmpty()
        if (lengthText.isBlank()) return null // Lewati live stream tanpa durasi
        val durationMs = parseDurationMs(lengthText)

        val thumbs = vr.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val coverUrl = if (thumbs != null && thumbs.length() > 0) {
            thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
        } else {
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        return Song(
            id = "yt:$watchUrl",
            title = title,
            artist = artist,
            audioUrl = "$PLACEHOLDER_PREFIX$watchUrl",
            coverUrl = coverUrl,
            durationMs = durationMs,
            source = Song.Source.YOUTUBE,
        )
    }

    private fun parseDurationMs(text: String): Int {
        val parts = text.split(":").mapNotNull { it.trim().toIntOrNull() }
        val seconds = when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
        return seconds * 1000
    }

    private fun extractVideoId(watchUrl: String): String? =
        runCatching {
            val cleaned = watchUrl.removePrefix(PLACEHOLDER_PREFIX).trim()
            if (cleaned.length == 11 && !cleaned.contains("/") && !cleaned.contains("?")) {
                return@runCatching cleaned
            }
            val uri = Uri.parse(cleaned)
            uri.getQueryParameter("v")
                ?: uri.lastPathSegment?.takeIf { it.length == 11 }
        }.getOrNull()
}
