package com.example.musicapp.youtube

import android.net.Uri
import android.util.Log
import com.example.musicapp.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    private val PIPED_INSTANCES = listOf(
        "https://pipedapi.kavin.rocks",
        "https://pipedapi.tokhmi.xyz",
        "https://pipedapi.moomoo.me",
        "https://piped-api.garudalinux.org"
    )

    suspend fun searchSongs(query: String, limit: Int = 20): List<Song> =
        withContext(Dispatchers.IO) {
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
            runCatching {
                val youtube = ServiceList.YouTube
                val search = youtube.getSearchExtractor("$query$QUERY_SUFFIX")
                search.fetchPage()
                val infoItems = search.initialPage.items
                val first = infoItems.firstOrNull() ?: return@runCatching null
                first.url
            }.getOrElse { error ->
                Log.w(TAG, "findFirstWatchUrl failed for '$query': ${error.message}")
                null
            }
        }

    suspend fun resolveStreamUrl(watchUrl: String): String? =
        withContext(Dispatchers.IO) {
            // 1. Coba melalui NewPipeExtractor terlebih dahulu
            val newPipeUrl = runCatching {
                val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)

                // Utamakan format m4a karena paling stabil di ExoPlayer Android
                val m4aStream = info.audioStreams
                    .filter { !it.content.isNullOrBlank() && it.format?.suffix?.equals("m4a", true) == true }
                    .maxByOrNull { it.averageBitrate }
                    ?.content

                if (!m4aStream.isNullOrBlank()) return@runCatching m4aStream

                val anyAudio = info.audioStreams
                    .filter { !it.content.isNullOrBlank() }
                    .maxByOrNull { it.averageBitrate }
                    ?.content

                if (!anyAudio.isNullOrBlank()) return@runCatching anyAudio

                info.videoStreams
                    .firstOrNull { !it.content.isNullOrBlank() }
                    ?.content
            }.onFailure {
                Log.w(TAG, "NewPipe StreamInfo failed for '$watchUrl': ${it.message}")
            }.getOrNull()

            if (!newPipeUrl.isNullOrBlank()) {
                return@withContext newPipeUrl
            }

            // 2. Fallback ke Piped Audio API jika NewPipe gagal mengekstrak signature YouTube
            val videoId = extractVideoId(watchUrl)
            if (!videoId.isNullOrBlank()) {
                for (baseUrl in PIPED_INSTANCES) {
                    val fallbackUrl = fetchFromPiped(baseUrl, videoId)
                    if (!fallbackUrl.isNullOrBlank()) {
                        Log.d(TAG, "Berhasil mendapatkan stream dari fallback: $baseUrl")
                        return@withContext fallbackUrl
                    }
                }
            }

            null
        }

    private fun extractVideoId(watchUrl: String): String? =
        runCatching {
            val uri = Uri.parse(watchUrl)
            uri.getQueryParameter("v")
                ?: uri.lastPathSegment?.takeIf { it.length == 11 }
        }.getOrNull()

    private fun fetchFromPiped(baseUrl: String, videoId: String): String? =
        runCatching {
            val conn = (URL("$baseUrl/streams/$videoId").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val audioStreams = json.optJSONArray("audioStreams") ?: return null

            var bestUrl: String? = null
            var bestBitrate = -1
            for (i in 0 until audioStreams.length()) {
                val item = audioStreams.getJSONObject(i)
                val url = item.optString("url")
                val bitrate = item.optInt("bitrate", 0)
                val mime = item.optString("mimeType", "")
                if (url.isNotBlank()) {
                    val score = if (mime.contains("mp4") || mime.contains("m4a")) bitrate + 100_000 else bitrate
                    if (score > bestBitrate) {
                        bestBitrate = score
                        bestUrl = url
                    }
                }
            }
            bestUrl
        }.getOrNull()
}
