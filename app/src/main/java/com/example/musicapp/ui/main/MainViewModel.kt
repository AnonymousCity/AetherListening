package com.example.musicapp.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicapp.data.Song
import com.example.musicapp.spotify.auth.SpotifyAuthenticator
import com.example.musicapp.spotify.repository.MusicRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel : ViewModel() {

    private val _results = MutableStateFlow<List<Song>>(emptyList())
    val results: StateFlow<List<Song>> = _results.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Snapshot of the most recent successful search — used to feed the player. */
    var currentResults: List<Song> = emptyList()
        private set

    private var spotifyEnabled: Boolean = false

    fun setSpotifyEnabled(enabled: Boolean) {
        spotifyEnabled = enabled
    }

    fun search(query: String) {
        if (query.isBlank()) {
            _results.value = emptyList()
            currentResults = emptyList()
            return
        }
        _loading.value = true
        viewModelScope.launch {
            // For this MVP we have no Jamendo client wired in; pass empty list
            // and rely purely on Spotify. See MusicRepository if you want to
            // merge your existing Jamendo results.
            val songs = MusicRepository.searchFlat(
                query = query,
                enableSpotify = spotifyEnabled || SpotifyAuthenticator.isAuthenticated(),
                jamendoResults = emptyList(),
            )
            currentResults = songs
            _results.value = songs
            _loading.value = false
        }
    }
}
