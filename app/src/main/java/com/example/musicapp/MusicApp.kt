package com.example.musicapp

import android.app.Application
import android.util.Log
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.spotify.Spotify
import com.example.musicapp.youtube.YoutubeMusicSource

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Initialize ExoPlayer once for the whole process lifetime.
        PlayerManager.init(this)

        // Route Spotify module logs into Logcat so auth / hash-rotation issues
        // are visible during development.
        Spotify.logger = { level, message ->
            when (level) {
                "E" -> Log.e("Spotify", message)
                "W" -> Log.w("Spotify", message)
                else -> Log.d("Spotify", message)
            }
        }

        // When Spotify rotates a GQL persisted-query hash, this fires. For a
        // personal app, logging is enough — the hardcoded defaults in
        // SpotifyHashProvider keep things working until the next app update.
        Spotify.onHashExpired = { op ->
            Log.w("Spotify", "GQL hash expired for operation: $op")
        }
    }
}
