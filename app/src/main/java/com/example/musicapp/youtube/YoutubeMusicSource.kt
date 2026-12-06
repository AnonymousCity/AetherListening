/*
 * YoutubeMusicSource
 *
 * Resolves a YouTube/YouTube Music search query to a playable audio stream URL
 * using NewPipeExtractor. Designed to be called from a coroutine on Dispatchers.IO.
 *
 * This is the audio backend for Spotify tracks: Spotify gives us metadata,
 * this class turns the (artist + title) query into a streamable ExoPlayer URL.
 *
 * Personal-use only. Streaming commercial music via YouTube without a license
 * violates YouTube ToS — keep this app private.
 */

package com.example.musicapp.youtube

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

object YoutubeMusicSource {

    private const val TAG = "YoutubeMusicSource"

    // YouTube Music queries work best when we hint at "topic" or official audio
    // channels. We add a small suffix that biases the search toward audio-only
    // uploads ("official audio", "topic") and away from live performances /
    // covers, so the duration matching in SpotifyMapper has cleaner candidates.
    private const val QUERY_SUFFIX = " topic"

    /**
     * Searches YouTube for [query] and returns the watch URL of the first
     * result, or null if nothing was found.
     *
     * Does NOT fetch the stream URL yet — that is a heavier network call and
     * is deferred until [resolveStreamUrl] is invoked at play time.
     */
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

    /**
     * Resolves a YouTube watch URL to a direct audio stream URL that ExoPlayer
     * can play. Picks the highest-bitrate audio-only format when available;
     * falls back to muxed (audio+video) format otherwise.
     *
     * Returns null on failure (video unavailable, region-blocked, etc.).
     */
    suspend fun resolveStreamUrl(watchUrl: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val info = StreamInfo.getInfo(NewPipe.getService(0), watchUrl)
                // Prefer audio-only streams (smaller, higher quality audio).
                val audioOnly =
                    info.audioStreams
                        .sortedByDescending { it.bitrate }
                        .firstOrNull()
                if (audioOnly != null) return@runCatching audioOnly.content
                // Fallback: muxed stream (has video, but ExoPlayer can play audio-only).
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
