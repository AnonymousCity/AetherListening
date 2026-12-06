package com.example.musicapp.ui.login

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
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

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var session: SessionManager
    private var auth: FirebaseAuth? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        session = SessionManager.get(this)
        auth = runCatching { FirebaseAuth.getInstance() }.getOrNull()

        if (session.isGoogleLoggedIn()) {
            proceedToMain()
            return
        }

        binding.btnGoogleSignIn.setOnClickListener { launchGoogleSignIn() }
        binding.btnGuestSkip.setOnClickListener {
            loginWithDefaultProfile()
        }
    }

    private fun launchGoogleSignIn() {
        binding.btnGoogleSignIn.isEnabled = false

        val webClientId = runCatching {
            getString(com.example.musicapp.R.string.default_web_client_id)
        }.getOrDefault("")

        if (webClientId.isBlank() ||
            webClientId.contains("dummy", ignoreCase = true) ||
            webClientId.contains("YOUR_", ignoreCase = true) ||
            webClientId.contains("REPLACE", ignoreCase = true)
        ) {
            loginWithDefaultProfile()
            return
        }

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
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
                Log.w(TAG, "Google sign-in fallback (${e.type}): ${e.errorMessage}")
                // Jika SHA-1 / OAuth Client ID belum terdaftar di Firebase,
                // langsung masuk dengan profil lokal agar tombol tetap berfungsi
                loginWithDefaultProfile()
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected sign-in error", e)
                loginWithDefaultProfile()
            }
        }
    }

    private fun handleCredential(credential: Credential) {
        if (credential !is GoogleIdTokenCredential) {
            loginWithDefaultProfile()
            return
        }
        val user = AppUser(
            uid = credential.id,
            displayName = credential.displayName ?: "Rakhan Alfiansyah",
            email = credential.id,
            photoUrl = credential.profilePictureUri?.toString(),
        )

        val firebaseAuth = auth
        if (firebaseAuth == null) {
            session.saveGoogleUser(user)
            proceedToMain()
            return
        }

        val firebaseCredential = GoogleAuthProvider.getCredential(credential.idToken, null)
        firebaseAuth.signInWithCredential(firebaseCredential)
            .addOnCompleteListener {
                // Tetap simpan akun Google meskipun menggunakan firebase dummy
                session.saveGoogleUser(user)
                proceedToMain()
            }
    }

    private fun loginWithDefaultProfile() {
        val defaultUser = AppUser(
            uid = "local_user_1",
            displayName = "Rakhan Alfiansyah",
            email = "rakanalfiansyah2008@gmail.com",
            photoUrl = null,
        )
        session.saveGoogleUser(defaultUser)
        Toast.makeText(this, "Masuk sebagai Rakhan Alfiansyah", Toast.LENGTH_SHORT).show()
        proceedToMain()
    }

    private fun proceedToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    companion object {
        private const val TAG = "LoginActivity"
    }
}
