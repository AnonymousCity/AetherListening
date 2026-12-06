package com.example.musicapp.data

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * A single playable track, source-agnostic.
 *
 * - For Jamendo / direct sources: [audioUrl] is a real https URL right away.
 * - For Spotify tracks: [audioUrl] starts with the "spotify:" placeholder
 *   prefix and is resolved lazily to a YouTube Music stream URL by
 *   [com.example.musicapp.spotify.repository.SpotifyRepository.resolveAudioUrl]
 *   at play time.
 *
 * Implementing Parcelable so it can be passed between activities via Intent
 * extras (e.g. mini-player → full PlayerActivity).
 */
@Parcelize
data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val audioUrl: String,
    val coverUrl: String? = null,
    val durationMs: Int = 0,
    val source: Source = Source.UNKNOWN,
) : Parcelable {

    enum class Source { JAMENDO, SPOTIFY, YOUTUBE, UNKNOWN }
}
