package com.example.musicapp.features

import com.example.musicapp.data.Song
import com.example.musicapp.youtube.YoutubeMusicSource
import java.net.URLDecoder
import java.util.Locale

data class ImportedTrackQuery(
    val title: String,
    val artists: List<String>,
    val isLocal: Boolean = false
)

object AetherPlaylistImporter {

    private val resolvedCache = linkedMapOf<String, Song>()

    fun buildQuery(track: ImportedTrackQuery): String {
        val title = decodeSafe(track.title).trim()
        val artists = track.artists
            .map { decodeSafe(it).trim() }
            .filter { it.isNotBlank() }
        val base = if (artists.isNotEmpty()) "$title - ${artists.joinToString(" ")}" else title
        return OfficialMusicFilter.enhanceQuery(base)
    }

    suspend fun resolveOfficialSong(
        track: ImportedTrackQuery,
        limit: Int = 6
    ): Song? {
        if (track.isLocal || track.title.isBlank()) return null

        val cacheKey = buildQuery(track).lowercase(Locale.ROOT)
        resolvedCache[cacheKey]?.let { return it }

        val rawResults = runCatching {
            YoutubeMusicSource.searchSongs(buildQuery(track), limit = limit)
        }.getOrDefault(emptyList())
        if (rawResults.isEmpty()) return null

        val officialPool = OfficialMusicFilter.filterOfficialSongs(rawResults)
        val candidates = if (officialPool.isNotEmpty()) officialPool else rawResults

        val targetTitle = normalize(decodeSafe(track.title))
        val targetArtists = track.artists.map { normalize(decodeSafe(it)) }.filter { it.isNotBlank() }

        val best = candidates
            .distinctBy { it.id }
            .map { scoreCandidate(it, targetTitle, targetArtists) to it }
            .filter { (score, _) -> score >= 0.45f }
            .maxByOrNull { (score, _) -> score }
            ?.second

        if (best != null) {
            resolvedCache[cacheKey] = best
        }
        return best
    }
    private fun scoreCandidate(
        song: Song,
        targetTitle: String,
        targetArtists: List<String>
    ): Float {
        val candTitle = normalize(song.title)
        val candArtist = normalize(song.artist)
        var score = 0f

        if (targetTitle.isNotBlank()) {
            score += when {
                candTitle == targetTitle -> 0.65f
                candTitle.contains(targetTitle) || targetTitle.contains(candTitle) -> 0.45f
                else -> 0f
            }
        }
        if (targetArtists.isNotEmpty() && targetArtists.any { candArtist.contains(it) || it.contains(candArtist) }) {
            score += 0.40f
        } else if (candArtist.isNotBlank()) {
            score += 0.15f
        }
        return score.coerceIn(0f, 1f)
    }

    private fun decodeSafe(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
