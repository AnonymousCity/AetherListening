/*
 * SpotifyRepository
 *
 * Bridge between the Spotify metadata module and the app's Song model.
 * - Searches Spotify for tracks/artists/playlists.
 * - Converts each SpotifyTrack into a Song whose audioUrl is resolved
 *   lazily from YouTube Music at play time (Spotify only gives us a 30s
 *   preview_url, which is not enough for full playback).
 *
 * Lifecycle:
 *   1. App startup -> SpotifyAuthenticator.ensureAuthenticated() sets Spotify.accessToken
 *   2. UI calls SpotifyRepository.searchTracks(query)
 *   3. Result Song objects have a placeholder audioUrl = spotify:<trackUri>
 *   4. When PlayerManager is about to play such a Song, it calls
 *      SpotifyRepository.resolveAudioUrl(song) to swap the placeholder for
 *      a real YouTube stream URL.
 */

package com.example.musicapp.spotify.repository

import android.util.Log
import com.example.musicapp.data.Song
import com.example.musicapp.spotify.Spotify
import com.example.musicapp.spotify.SpotifyMapper
import com.example.musicapp.spotify.models.SpotifyTrack
import com.example.musicapp.youtube.YoutubeMusicSource

object SpotifyRepository {

    private const val TAG = "SpotifyRepository"

    /** Marker prefix used on Song.audioUrl to indicate "needs YouTube resolution". */
    private const val PLACEHOLDER_PREFIX = "spotify:"

    /**
     * Searches Spotify for tracks matching [query] and returns them as Song
     * objects ready to feed into PlayerManager.
     *
     * audioUrl is a placeholder ("spotify:<uri>"); call [resolveAudioUrl]
     * before actually playing.
     */
    suspend fun searchTracks(query: String, limit: Int = 20): List<Song> =
        runCatching {
            val result = Spotify.search(query = query, types = listOf("track"), limit = limit)
            result.getOrElse {
                Log.w(TAG, "Spotify.search failed: ${it.message}")
                return emptyList()
            }.tracks?.items?.map(::toSong) ?: emptyList()
        }.getOrElse {
            Log.w(TAG, "searchTracks error: ${it.message}")
            emptyList()
        }

    /**
     * Returns the user's liked songs as Song objects.
     * Requires Spotify.accessToken to be set.
     */
    suspend fun likedSongs(limit: Int = 50): List<Song> =
        runCatching {
            val result = Spotify.likedSongs(limit = limit)
            result.getOrElse {
                Log.w(TAG, "Spotify.likedSongs failed: ${it.message}")
                return emptyList()
            }.items.mapNotNull { it.track?.let(::toSong) }
        }.getOrElse {
            Log.w(TAG, "likedSongs error: ${it.message}")
            emptyList()
        }

    /**
     * Returns the user's top tracks as Song objects.
     * timeRange: "short_term" (~4 weeks), "medium_term" (~6 months), "long_term" (all time)
     */
    suspend fun topTracks(timeRange: String = "medium_term", limit: Int = 50): List<Song> =
        runCatching {
            val result = Spotify.topTracks(timeRange = timeRange, limit = limit)
            result.getOrElse {
                Log.w(TAG, "Spotify.topTracks failed: ${it.message}")
                return emptyList()
            }.items.map(::toSong)
        }.getOrElse {
            Log.w(TAG, "topTracks error: ${it.message}")
            emptyList()
        }

    /**
     * Given a Song whose audioUrl starts with the placeholder prefix,
     * resolves it to a real YouTube stream URL. If the Song's audioUrl is
     * already a real URL (Jamendo direct link, etc.) it is returned unchanged.
     *
     * Returns null on resolution failure (the caller should skip the track).
     */
    suspend fun resolveAudioUrl(song: Song): String? {
        // Already a direct URL (Jamendo, cached YT, etc.) — leave it.
        if (!song.audioUrl.startsWith(PLACEHOLDER_PREFIX)) return song.audioUrl

        val query = SpotifyMapper.buildSearchQuery(toSpotifyTrack(song))
        val watchUrl = YoutubeMusicSource.findFirstWatchUrl(query) ?: return null
        return YoutubeMusicSource.resolveStreamUrl(watchUrl)
    }

    /** True if the Song's audioUrl still needs YouTube resolution. */
    fun needsResolution(song: Song): Boolean = song.audioUrl.startsWith(PLACEHOLDER_PREFIX)

    // ── Mapping ──────────────────────────────────────────────────────────

    private fun toSong(track: SpotifyTrack): Song =
        Song(
            id = "spotify:${track.id}",
            title = track.name,
            artist = track.artists.joinToString(", ") { it.name },
            // Placeholder — resolved lazily via resolveAudioUrl() at play time.
            audioUrl = track.uri?.let { "$PLACEHOLDER_PREFIX$it" } ?: "$PLACEHOLDER_PREFIX${track.id}",
            coverUrl = track.album?.images?.firstOrNull()?.url,
            durationMs = track.durationMs,
            source = Song.Source.SPOTIFY,
        )

    /**
     * Reconstructs a minimal SpotifyTrack from a Song so we can rebuild the
     * YouTube search query via SpotifyMapper. Only the fields used by
     * SpotifyMapper.buildSearchQuery are populated.
     */
    private fun toSpotifyTrack(song: Song): SpotifyTrack {
        val artistName = song.artist.substringBefore(",")
        return SpotifyTrack(
            id = song.id.removePrefix("spotify:"),
            name = song.title,
            artists = listOf(
                com.example.musicapp.spotify.models.SpotifySimpleArtist(name = artistName),
            ),
        )
    }
}
