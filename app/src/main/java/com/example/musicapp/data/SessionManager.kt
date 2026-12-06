package com.example.musicapp.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Persists the Google sign-in session and the optional Spotify sp_dc cookie
 * across app launches. LoginActivity reads [googleUid] to decide whether to
 * skip the login screen; MainActivity calls [spDc] to restore the Spotify
 * session without making the user log in again.
 *
 * Uses SharedPreferences for simplicity — no encryption. For a personal app
 * this is fine; for anything stronger swap to EncryptedSharedPreferences.
 */
class SessionManager private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ── Google session ───────────────────────────────────────────────────

    var googleUid: String?
        get() = prefs.getString(KEY_GOOGLE_UID, null)
        set(value) = prefs.edit { putString(KEY_GOOGLE_UID, value) }

    var googleDisplayName: String?
        get() = prefs.getString(KEY_GOOGLE_NAME, null)
        set(value) = prefs.edit { putString(KEY_GOOGLE_NAME, value) }

    var googleEmail: String?
        get() = prefs.getString(KEY_GOOGLE_EMAIL, null)
        set(value) = prefs.edit { putString(KEY_GOOGLE_EMAIL, value) }

    var googlePhotoUrl: String?
        get() = prefs.getString(KEY_GOOGLE_PHOTO, null)
        set(value) = prefs.edit { putString(KEY_GOOGLE_PHOTO, value) }

    /** Convenience: is there a Google session stored on this device? */
    fun isGoogleLoggedIn(): Boolean = !googleUid.isNullOrBlank()

    /** The currently signed-in user, or null if not signed in. */
    fun currentUser(): AppUser? {
        val uid = googleUid ?: return null
        return AppUser(
            uid = uid,
            displayName = googleDisplayName,
            email = googleEmail,
            photoUrl = googlePhotoUrl,
        )
    }

    fun saveGoogleUser(user: AppUser) {
        prefs.edit {
            putString(KEY_GOOGLE_UID, user.uid)
            putString(KEY_GOOGLE_NAME, user.displayName)
            putString(KEY_GOOGLE_EMAIL, user.email)
            putString(KEY_GOOGLE_PHOTO, user.photoUrl)
        }
    }

    fun clearGoogle() {
        prefs.edit {
            remove(KEY_GOOGLE_UID)
            remove(KEY_GOOGLE_NAME)
            remove(KEY_GOOGLE_EMAIL)
            remove(KEY_GOOGLE_PHOTO)
        }
    }

    // ── Spotify session ──────────────────────────────────────────────────

    /** The sp_dc cookie extracted from the Spotify WebView login. */
    var spDc: String?
        get() = prefs.getString(KEY_SP_DC, null)
        set(value) = prefs.edit { putString(KEY_SP_DC, value) }

    fun clearSpotify() {
        prefs.edit { remove(KEY_SP_DC) }
    }

    fun clearAll() {
        clearGoogle()
        clearSpotify()
    }

    companion object {
        private const val PREFS_NAME = "musicapp_session"
        private const val KEY_GOOGLE_UID = "google_uid"
        private const val KEY_GOOGLE_NAME = "google_name"
        private const val KEY_GOOGLE_EMAIL = "google_email"
        private const val KEY_GOOGLE_PHOTO = "google_photo"
        private const val KEY_SP_DC = "sp_dc"

        @Volatile private var instance: SessionManager? = null

        fun get(context: Context): SessionManager =
            instance ?: synchronized(this) {
                instance ?: SessionManager(context).also { instance = it }
            }
    }
}
