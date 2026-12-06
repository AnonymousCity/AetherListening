package com.example.musicapp.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicapp.data.Song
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

    fun search(query: String) {
        if (query.isBlank()) {
            _results.value = emptyList()
            currentResults = emptyList()
            return
        }
        _loading.value = true
        viewModelScope.launch {
            val songs = MusicRepository.searchFlat(
                query = query,
                jamendoResults = emptyList(),
            )
            currentResults = songs
            _results.value = songs
            _loading.value = false
        }
    }
}
