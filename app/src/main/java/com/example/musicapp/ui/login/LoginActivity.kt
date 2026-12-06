package com.example.musicapp.ui.login

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.lifecycle.lifecycleScope
import com.example.musicapp.data.AppUser
import com.example.musicapp.data.SessionManager
import com.example.musicapp.databinding.ActivityLoginBinding
import com.example.musicapp.ui.main.MainActivity
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mandatory gate: the user must sign in with Google before reaching
 * [MainActivity]. Uses the modern Credential Manager (replaces the
 * deprecated GoogleSignInClient) and Firebase Auth as the backend identity.
 *
 * Flow:
 *   1. If a Google session is already cached in [SessionManager], skip
 *      straight to MainActivity.
 *   2. Otherwise show the "Continue with Google" button; on tap, launch the
 *      Credential Manager bottom sheet.
 *   3. Exchange the returned Google ID token for a Firebase credential and
 *      sign in to Firebase.
 *   4. Persist the user via [SessionManager.saveGoogleUser] and start
 *      MainActivity.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private val auth = FirebaseAuth.getInstance()
    private val session = SessionManager.get(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Skip the gate if the user already signed in previously.
        if (session.isGoogleLoggedIn() && auth.currentUser != null) {
            proceedToMain()
            return
        }

        binding.btnGoogleSignIn.setOnClickListener { launchGoogleSignIn() }
        binding.btnGuestSkip.setOnClickListener {
            // Optional: allow a guest mode that bypasses Google. Comment out
            // the body (or delete the button in XML) to force Google sign-in.
            // proceedToMain()
        }
    }

    private fun launchGoogleSignIn() {
        binding.btnGoogleSignIn.isEnabled = false

        // The web client ID is the OAuth client you created in the Firebase
        // Console (Project Settings → "Web client ID"). Put it in a string
        // resource so it can be overridden per build flavor.
        val webClientId = getString(com.example.musicapp.R.string.default_web_client_id)

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(true)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialProvider(googleIdOption)
            .build()

        val credentialManager = CredentialManager.create(this)

        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    credentialManager.getCredential(
                        request = request,
                        context = this@LoginActivity,
                    )
                }
                handleCredential(result.credential)
            } catch (e: GetCredentialException) {
                Log.w(TAG, "Google sign-in cancelled/failed: ${e.errorMessage}")
                binding.btnGoogleSignIn.isEnabled = true
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected sign-in error", e)
                binding.btnGoogleSignIn.isEnabled = true
            }
        }
    }

    private fun handleCredential(credential: Credential) {
        if (credential !is GoogleIdTokenCredential) {
            Log.w(TAG, "Unexpected credential type: ${credential.type}")
            binding.btnGoogleSignIn.isEnabled = true
            return
        }
        // Hand the ID token to Firebase.
        val firebaseCredential = GoogleAuthProvider.getCredential(credential.idToken, null)
        auth.signInWithCredential(firebaseCredential)
            .addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    Log.e(TAG, "Firebase signInWithCredential failed", task.exception)
                    binding.btnGoogleSignIn.isEnabled = true
                    return@addOnCompleteListener
                }
                val user = AppUser(
                    uid = credential.id,
                    displayName = credential.displayName,
                    email = credential.id,
                    photoUrl = credential.profilePictureUri?.toString(),
                )
                session.saveGoogleUser(user)
                proceedToMain()
            }
    }

    private fun proceedToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    companion object {
        private const val TAG = "LoginActivity"
    }
}
