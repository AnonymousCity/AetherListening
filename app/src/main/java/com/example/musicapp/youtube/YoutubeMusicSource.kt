package com.example.musicapp.youtube

import android.util.Log
import com.example.musicapp.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

object YoutubeMusicSource {

    private const val TAG = "YoutubeMusicSource"
    private const val QUERY_SUFFIX = " topic"
    private const val PLACEHOLDER_PREFIX = "yt:"

    /**
     * Mencari daftar lagu langsung dari YouTube menggunakan NewPipeExtractor
     * dan mengubahnya menjadi daftar [Song] dengan audioUrl placeholder "yt:<watchUrl>".
     */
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

    /** Mengecek apakah Song membutuhkan resolusi URL stream YouTube sebelum diputar. */
    fun needsResolution(song: Song): Boolean =
        song.audioUrl.startsWith(PLACEHOLDER_PREFIX)

    /** Mengubah audioUrl placeholder "yt:<watchUrl>" menjadi direct audio stream URL. */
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
            runCatching {
                val info = StreamInfo.getInfo(NewPipe.getService(0), watchUrl)
                val audioOnly =
                    info.audioStreams
                        .sortedByDescending { it.bitrate }
                        .firstOrNull()
                if (audioOnly != null) return@runCatching audioOnly.content

                info.videoOnlyStreams
                    .sortedByDescending { it.bitrate }
                    .firstOrNull()
                    ?.content
                    ?: info.muxedStreams
                        .sortedByDescending { it.bitrate }
                        .firstOrNull()
                        ?.content
            }.getOrElse { error ->
                Log.w(TAG, "resolveStreamUrl failed for '$watchUrl': ${error.message}")
                null
            }
        }
}
