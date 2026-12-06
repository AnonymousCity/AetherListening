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

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    var lastResolvedUserAgent: String =
        "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
        private set

    @Volatile
    var lastErrorReason: String = ""
        private set

    private data class InnertubeClient(
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val osName: String = "",
        val osVersion: String = "",
        val deviceMake: String = "",
        val deviceModel: String = "",
        val androidSdkVersion: Int? = null,
        val isEmbedded: Boolean = false,
    )

    private val CLIENTS = listOf(
        // 1. IOS Client (dengan visitorData) - Paling andal untuk lagu Official seperti The 1975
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
        // 2. ANDROID_VR Client (dengan visitorData)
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
        // 3. ANDROID_MUSIC (YouTube Music Android Client)
        InnertubeClient(
            clientName = "ANDROID_MUSIC",
            clientVersion = "7.27.52",
            clientId = "21",
            userAgent = "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 14; en_US) gzip",
            osName = "Android",
            osVersion = "14",
            androidSdkVersion = 34
        ),
        // 4. TVHTML5_SIMPLY_EMBEDDED_PLAYER (Bebas blokir bot untuk banyak video musik)
        InnertubeClient(
            clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientVersion = "2.0",
            clientId = "85",
            userAgent = "Mozilla/5.0 (PlayStation; PlayStation 4/12.00) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.4 Safari/605.1.15",
            isEmbedded = true
        )
    )

    private val INVIDIOUS_INSTANCES = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yewtu.be"
    )

    suspend fun searchSongs(query: String, limit: Int = 20): List<Song> =
        withContext(Dispatchers.IO) {
            val innertubeResults = runCatching { searchViaInnertube(query.trim(), limit) }
                .getOrNull()
                .orEmpty()
            if (innertubeResults.isNotEmpty()) {
                return@withContext innertubeResults
            }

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
            lastErrorReason = ""
            val videoId = extractVideoId(watchUrl)
            if (videoId.isNullOrBlank()) {
                lastErrorReason = "Invalid videoId"
                return@withContext null
            }

            // 1. Coba NewPipeExtractor terlebih dahulu (jika versi NewPipe mendukung)
            val newPipeUrl = runCatching {
                val fullUrl = "https://www.youtube.com/watch?v=$videoId"
                val info = StreamInfo.getInfo(ServiceList.YouTube, fullUrl)
                val m4a = info.audioStreams
                    .filter { !it.content.isNullOrBlank() && it.format?.suffix?.equals("m4a", true) == true }
                    .maxByOrNull { it.averageBitrate }
                    ?.content
                m4a ?: info.audioStreams
                    .filter { !it.content.isNullOrBlank() }
                    .maxByOrNull { it.averageBitrate }
                    ?.content
            }.onFailure {
                lastErrorReason = "NP: ${it.javaClass.simpleName}"
            }.getOrNull()

            if (!newPipeUrl.isNullOrBlank()) {
                lastResolvedUserAgent =
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
                return@withContext newPipeUrl
            }

            // 2. Ambil visitorData resmi dari YouTube agar Innertube tidak terkena LOGIN_REQUIRED
            val visitorData = getOrFetchVisitorData()

            // 3. Coba berurutan dengan Innertube Clients + visitorData
            for (client in CLIENTS) {
                val streamUrl = runCatching {
                    fetchInnertubeStream(videoId, client, visitorData)
                }.onFailure {
                    Log.w(TAG, "Client ${client.clientName} error: ${it.message}")
                }.getOrNull()

                if (!streamUrl.isNullOrBlank()) {
                    lastResolvedUserAgent = client.userAgent
                    return@withContext streamUrl
                }
            }

            // 4. Jika visitorData kedaluwarsa, refresh visitorData sekali lalu coba IOS lagi
            cachedVisitorData = null
            val freshVisitor = getOrFetchVisitorData()
            if (!freshVisitor.isNullOrBlank()) {
                val retryIos = runCatching {
                    fetchInnertubeStream(videoId, CLIENTS.first(), freshVisitor)
                }.getOrNull()
                if (!retryIos.isNullOrBlank()) {
                    lastResolvedUserAgent = CLIENTS.first().userAgent
                    return@withContext retryIos
                }
            }

            // 5. Fallback ke Invidious API
            for (baseUrl in INVIDIOUS_INSTANCES) {
                val invUrl = fetchFromInvidious(baseUrl, videoId)
                if (!invUrl.isNullOrBlank()) {
                    lastResolvedUserAgent = "Mozilla/5.0"
                    return@withContext invUrl
                }
            }

            null
        }

    /**
     * Mengambil token `visitorData` resmi dari YouTube (`sw.js_data` / `visitor_id`)
     * persis seperti yang dilakukan InnerTune & Metrolist di GitHub.
     */
    private fun getOrFetchVisitorData(): String? {
        cachedVisitorData?.let { return it }

        // Cara 1: Endpoint sw.js_data (sangat ringan & cepat)
        val fromSwJs = runCatching {
            val conn = (URL("https://www.youtube.com/sw.js_data").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                )
            }
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val clean = raw.removePrefix(")]}'\n").removePrefix(")]}'")
                val arr = JSONArray(clean)
                arr.optJSONArray(0)
                    ?.optJSONArray(2)
                    ?.optJSONArray(0)
                    ?.optJSONArray(0)
                    ?.optString(13)
                    ?.takeIf { it.isNotBlank() }
            } else null
        }.getOrNull()

        if (!fromSwJs.isNullOrBlank()) {
            cachedVisitorData = fromSwJs
            return fromSwJs
        }

        // Cara 2: Regex dari halaman YouTube embed
        val fromHtml = runCatching {
            val conn = (URL("https://www.youtube.com/embed").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
        }.getOrNull()

        if (!fromHtml.isNullOrBlank()) {
            cachedVisitorData = fromHtml
        }
        return cachedVisitorData
    }

    private fun fetchInnertubeStream(
        videoId: String,
        client: InnertubeClient,
        visitorData: String?,
    ): String? {
        val url = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
        val clientJson = JSONObject().apply {
            put("clientName", client.clientName)
            put("clientVersion", client.clientVersion)
            put("hl", "en")
            put("gl", "US")
            put("utcOffsetMinutes", 0)
            if (client.osName.isNotEmpty()) put("osName", client.osName)
            if (client.osVersion.isNotEmpty()) put("osVersion", client.osVersion)
            if (client.deviceMake.isNotEmpty()) put("deviceMake", client.deviceMake)
            if (client.deviceModel.isNotEmpty()) put("deviceModel", client.deviceModel)
            if (client.androidSdkVersion != null) put("androidSdkVersion", client.androidSdkVersion)
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }

        val contextJson = JSONObject().apply {
            put("client", clientJson)
            if (client.isEmbedded) {
                put(
                    "thirdParty",
                    JSONObject().apply {
                        put("embedUrl", "https://www.youtube.com/watch?v=$videoId")
                    }
                )
            }
        }

        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", contextJson)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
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
            if (!visitorData.isNullOrBlank()) {
                setRequestProperty("X-Goog-Visitor-Id", visitorData)
            }
        }

        conn.outputStream.use { it.write(payload) }

        val code = conn.responseCode
        if (code !in 200..299) {
            lastErrorReason = "${client.clientName} HTTP $code"
            return null
        }

        val responseText = conn.inputStream.bufferedReader().use { it.readText() }
        val root = JSONObject(responseText)

        // Simpan visitorData baru jika YouTube memberikannya di responseContext
        root.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotBlank() }?.let {
            cachedVisitorData = it
        }

        val playabilityObj = root.optJSONObject("playabilityStatus")
        val status = playabilityObj?.optString("status")
        if (status != null && status != "OK") {
            val reason = playabilityObj.optString("reason", status)
            lastErrorReason = "${client.clientName}: $status ($reason)"
            Log.w(TAG, "Client ${client.clientName} rejected: $status - $reason")
            return null
        }

        val streamingData = root.optJSONObject("streamingData") ?: return null
        val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats")
        val regularFormats = streamingData.optJSONArray("formats")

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
                    score += 500_000
                } else if (isAudioOnly) {
                    score += 200_000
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

    private fun fetchFromInvidious(baseUrl: String, videoId: String): String? =
        runCatching {
            val conn = (URL("$baseUrl/api/v1/videos/$videoId").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val adaptive = json.optJSONArray("adaptiveFormats") ?: return null

            var bestUrl: String? = null
            var bestScore = -1
            for (i in 0 until adaptive.length()) {
                val item = adaptive.optJSONObject(i) ?: continue
                val type = item.optString("type", "")
                val url = item.optString("url", "")
                val bitrate = item.optInt("bitrate", 0)
                if (url.isNotBlank() && type.startsWith("audio/")) {
                    val score = if (type.contains("mp4") || type.contains("m4a")) bitrate + 100_000 else bitrate
                    if (score > bestScore) {
                        bestScore = score
                        bestUrl = url
                    }
                }
            }
            bestUrl
        }.getOrNull()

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
        if (title.isBlank