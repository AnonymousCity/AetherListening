package com.example.musicapp

fun formatTime(ms: Long): String {
    val s = (if (ms < 0) 0 else ms) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
