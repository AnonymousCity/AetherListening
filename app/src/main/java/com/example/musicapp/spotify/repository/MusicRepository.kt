/*
 * MusicRepository
 *
 * Unified entry point for the UI to fetch songs, regardless of source.
 * Merges:
 *   - Jamendo (your existing independent-music source) — direct audio URL.
 *   - Spotify + YouTube Music — Spotify metadata, audio resolved lazily
 *     from YouTube at play time (see SpotifyRepository).
 *
 * The UI never needs to know which source a Song came from. The only place
 * that cares is PlayerManager, which calls SpotifyRepository.resolveAudioUrl
 * before playing a Song whose audioUrl starts with "spotify:".
 */

package com.example.musicapp.repository

import com.example.musicapp.data.Song
import com.example.musicapp.spotify.repository.SpotifyRepository

object MusicRepository {

    enum class Source { JAMENDO, SPOTIFY }

    /**
     * A search result that remembers where each Song came from, so the UI
     * can show a source badge ("Indie" vs "Spotify") if it wants to.
     */
    data class SearchPage(
        val source: Source,
        val songs: List<Song>,
    )

    /**
     * Searches both sources concurrently and returns a flat list ordered by
     * source (Jamendo first to keep indie artists prominent, then Spotify).
     *
     * Pass [enableSpotify] = false when Spotify is not authenticated to
     * skip the call entirely (avoids a guaranteed 401).
     */
    suspend fun searchAll(
        query: String,
        enableSpotify: Boolean = true,
        jamendoResults: List<Song> = emptyList(),
    ): List<SearchPage> {
        val pages = mutableListOf<SearchPage>()

        // Jamendo results come from your existing repository/ViewModel —
        // pass them in already fetched so this class stays source-agnostic
        // about how Jamendo auth works in your codebase.
        if (jamendoResults.isNotEmpty()) {
            pages += SearchPage(Source.JAMENDO, jamendoResults)
        }

        if (enableSpotify) {
            val spotifySongs = SpotifyRepository.searchTracks(query)
            if (spotifySongs.isNotEmpty()) {
                pages += SearchPage(Source.SPOTIFY, spotifySongs)
            }
        }

        return pages
    }

    /**
     * Convenience: returns a flat list of all Songs across sources, in order.
     */
    suspend fun searchFlat(
        query: String,
        enableSpotify: Boolean = true,
        jamendoResults: List<Song> = emptyList(),
    ): List<Song> = searchAll(query, enableSpotify, jamendoResults).flatMap { it.songs }
}
