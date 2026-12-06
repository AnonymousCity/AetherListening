package com.example.musicapp.data

// Nilai default dibutuhkan agar Firestore bisa membaca objek ini
data class Song(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val imageUrl: String = "",
    val audioUrl: String = "",
    val duration: Int = 0
)
