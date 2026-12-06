package com.example.musicapp.spotify.repository

import com.example.musicapp.data.Song
import com.example.musicapp.youtube.YoutubeMusicSource

object MusicRepository {

    enum class Source { JAMENDO, YOUTUBE }

    data class SearchPage(
        val source: Source,
        val songs: List<Song>,
    )

    suspend fun searchAll(
        query: String,
        jamendoResults: List<Song> = emptyList(),
    ): List<SearchPage> {
        val pages = mutableListOf<SearchPage>()

        if (jamendoResults.isNotEmpty()) {
            pages += SearchPage(Source.JAMENDO, jamendoResults)
        }

        val ytSongs = YoutubeMusicSource.searchSongs(query)
        if (ytSongs.isNotEmpty()) {
            pages += SearchPage(Source.YOUTUBE, ytSongs)
        }

        return pages
    }

    suspend fun searchFlat(
        query: String,
        jamendoResults: List<Song> = emptyList(),
    ): List<Song> = searchAll(query, jamendoResults).flatMap { it.songs }
}
