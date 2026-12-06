package com.example.musicapp.data

import com.example.musicapp.BuildConfig
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

object Repository {
    private val api: JamendoApi = Retrofit.Builder()
        .baseUrl("https://api.jamendo.com/v3.0/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(JamendoApi::class.java)

    suspend fun tracks(order: String? = "popularity_week", search: String? = null): List<Song> {
        return api.tracks(BuildConfig.JAMENDO_CLIENT_ID, order = order, search = search)
            .results
            .filter { !it.id.isNullOrBlank() && !it.audio.isNullOrBlank() }
            .map {
                Song(
                    id = it.id!!,
                    title = it.name.orEmpty(),
                    artist = it.artist_name.orEmpty(),
                    imageUrl = it.image.orEmpty(),
                    audioUrl = it.audio!!,
                    duration = it.duration ?: 0
                )
            }
    }
}
