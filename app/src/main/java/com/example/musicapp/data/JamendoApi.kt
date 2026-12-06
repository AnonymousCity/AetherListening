package com.example.musicapp.data

import retrofit2.http.GET
import retrofit2.http.Query

data class JamendoResponse(val results: List<JamendoTrack> = emptyList())

data class JamendoTrack(
    val id: String?,
    val name: String?,
    val artist_name: String?,
    val image: String?,
    val audio: String?,
    val duration: Int?
)

interface JamendoApi {
    @GET("tracks/")
    suspend fun tracks(
        @Query("client_id") clientId: String,
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 30,
        @Query("order") order: String? = null,
        @Query("search") search: String? = null,
        @Query("imagesize") imageSize: Int = 400,
        @Query("audioformat") audioFormat: String = "mp32"
    ): JamendoResponse
}
