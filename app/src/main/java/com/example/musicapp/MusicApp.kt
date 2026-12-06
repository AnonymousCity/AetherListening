package com.example.musicapp

import android.app.Application
import com.example.musicapp.player.PlayerManager

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PlayerManager.init(this)
    }
}
