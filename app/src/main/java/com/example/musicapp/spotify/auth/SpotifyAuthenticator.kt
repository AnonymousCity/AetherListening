/*
 * SpotifyAuthenticator
 *
 * Orchestrates Spotify authentication for the app.
 *
 * Flow:
 *   1. User logs in to open.spotify.com inside a WebView (LoginActivity).
 *   2. We extract the sp_dc cookie from the WebView's CookieManager.
 *   3. SpotifyAuth.fetchAccessToken(spDc) returns an internal token.
 *   4. We set Spotify.accessToken = token.accessToken so all subsequent
 *      Spotify.* calls are authenticated.
 *
 * Token expiry: Spotify internal web tokens last ~1 hour. We proactively
 * refresh when a call returns 401, or you can call refresh() yourself on
 * a timer.
 */

package com.example.musicapp.spotify.auth

import android.util.Log
import com.example.musicapp.spotify.Spotify
import com.example.musicapp.spotify.SpotifyAuth
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object SpotifyAuthenticator {

    private const val TAG = "SpotifyAuthenticator"

    /**
     * Cached sp_dc cookie. Persist this in SharedPreferences / DataStore on
     * the app side so the user does not have to log in again every launch.
     * The cookie typically lasts months.
     */
    @Volatile
    private var cachedSpDc: String? = null

    private val refreshMutex = Mutex()

    /**
     * Tries to authenticate using a previously-cached sp_dc cookie.
     * Returns true on success. Safe to call on every app start.
     */
    suspend fun tryRestore(spDc: String): Boolean = refreshMutex.withLock {
        runCatching {
            val token = SpotifyAuth.fetchAccessToken(spDc).getOrThrow()
            if (token.isAnonymous || token.accessToken.isBlank()) {
                Log.w(TAG, "Restored sp_dc yielded anonymous token — login expired")
                return@withLock false
            }
            cachedSpDc = spDc
            Spotify.accessToken = token.accessToken
            Log.i(TAG, "Spotify token restored, expires at ${token.accessTokenExpirationTimestampMs}")
            true
        }.getOrElse {
            Log.w(TAG, "tryRestore failed: ${it.message}")
            false
        }
    }

    /**
     * Called from LoginActivity after the WebView finishes Spotify login and
     * we have extracted the sp_dc cookie. Persists the cookie (caller's job)
     * and primes Spotify.accessToken.
     */
    suspend fun onLoginComplete(spDc: String): Boolean = tryRestore(spDc)

    /**
     * Refreshes the access token using the cached sp_dc.
     * Call this when Spotify returns 401 (token expired) or proactively
     * before the 1-hour expiry.
     *
     * Returns false if the sp_dc itself has expired (user must re-login).
     */
    suspend fun refresh(): Boolean {
        val spDc = cachedSpDc ?: return false
        return tryRestore(spDc)
    }

    /** True if Spotify.accessToken is currently set. */
    fun isAuthenticated(): Boolean = !Spotify.accessToken.isNullOrBlank()
}
