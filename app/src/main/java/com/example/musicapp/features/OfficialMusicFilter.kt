package com.example.musicapp.features

import com.example.musicapp.data.Song
import java.util.Locale

object OfficialMusicFilter {

    private val blockedKeywords = listOf(
        "cover", "covered by",
        "remix", "rework", "bootleg", "mashup", "edit",
        "sped up", "spedup", "nightcore",
        "slowed", "slowed + reverb", "slowed down", "reverb",
        "live", "concert", "acoustic version", "unplugged", "session",
        "karaoke", "instrumental", "minus one", "backing track",
        "reaction", "review", "tutorial", "chords", "drum", "bass boosted",
        "ringtone", "tiktok", "shorts", "snippet", "teaser",
        "fanmade", "fan made", "ai cover", "parody",
        "jadul", "lawas", "nostalgia", "tembang kenangan"
    )

    private val preferredOfficialMarkers = listOf(
        "official audio",
        "official music video",
        "official video",
        "provided to youtube",
        "topic",
        "vevo",
        "records",
        "music"
    )

    fun enhanceQuery(baseQuery: String): String {
        val clean = baseQuery.trim()
        if (clean.isBlank()) return "official audio music"
        val lower = clean.lowercase(Locale.ROOT)
        return if (lower.contains("official") || lower.contains("audio")) {
            clean
        } else {
            "$clean official audio"
        }
    }

    fun isOfficialMusic(song: Song, allowChineseCharacters: Boolean = false): Boolean {
        val title = song.title.trim()
        val artist = song.artist.trim()
        val combined = "$title$artist".lowercase(Locale.ROOT)

        if (title.isBlank()) return false

        if (!allowChineseCharacters && Regex("[\u4e00-\u9fff]").containsMatchIn(combined)) {
            return false
        }

        val hasBlockedWord = blockedKeywords.any { word ->
            Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(combined) ||
                combined.contains(word)
        }
        if (hasBlockedWord) return false

        val mentionsLyricOnly = combined.contains("lyric") &&
            !combined.contains("official audio") &&
            !combined.contains("official music video")
        if (mentionsLyricOnly) return false

        return true
    }

    fun filterOfficialSongs(
        songs: List<Song>,
        allowChineseCharacters: Boolean = false
    ): List<Song> {
        val strictOfficial = songs.filter { isOfficialMusic(it, allowChineseCharacters) }
        if (strictOfficial.isNotEmpty()) {
            return strictOfficial.sortedByDescending { song ->
                val text = "${song.title}${song.artist}".lowercase(Locale.ROOT)
                if (preferredOfficialMarkers.any { text.contains(it) }) 1 else 0
            }
        }
        return emptyList()
    }
}
