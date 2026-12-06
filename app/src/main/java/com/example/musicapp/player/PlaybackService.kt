package com.example.musicapp.player

import android.app.Notification
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Foreground service that hosts the [MediaSession] owned by [PlayerManager].
 *
 * This is what lets audio keep playing when the user backgrounds the app, and
 * what surfaces playback controls in the system notification, lock screen,
 * Android Auto, and the Assistant.
 *
 * The service does not create its own player — it just exposes the singleton
 * one from PlayerManager via [onGetSession].
 */
class PlaybackService : MediaSessionService() {

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        PlayerManager.mediaSession()

    /**
     * Started by PlayerManager when playback begins. The default
     * MediaSessionService handles posting the foreground notification itself
     * (via MediaNotificationProvider), so we do not need to override
     * onStartCommand.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Stop playback (and release the foreground service) when the user
        // swipes the app away from recents.
        val player = PlayerManager.player
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }
}
