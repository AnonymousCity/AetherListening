package com.example.musicapp.data

/**
 * The currently signed-in Google user. Populated by LoginActivity after a
 * successful Credential Manager sign-in and persisted via SessionManager.
 */
data class AppUser(
    val uid: String,
    val displayName: String?,
    val email: String?,
    val photoUrl: String?,
)
