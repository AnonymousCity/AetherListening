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

        // Inisialisasi setelah super.onCreate() agar Context tidak null
        session = SessionManager.get(this)
        auth = runCatching { FirebaseAuth.getInstance() }.getOrNull()

        // Lewati halaman login jika user sudah pernah login sebelumnya
        if (session.isGoogleLoggedIn()) {
            proceedToMain()
            return
        }

        binding.btnGoogleSignIn.setOnClickListener { launchGoogleSignIn() }
        binding.btnGuestSkip.setOnClickListener {
            // Tombol masuk tanpa login (Guest Mode) diaktifkan
            proceedToMain()
        }
    }

    private fun launchGoogleSignIn() {
        binding.btnGoogleSignIn.isEnabled = false

        val webClientId = runCatching {
            getString(com.example.musicapp.R.string.default_web_client_id)
        }.getOrDefault("")

        if (webClientId.isBlank() || webClientId.contains("dummy", ignoreCase = true)) {
            Toast.makeText(
                this,
                "Firebase menggunakan konfigurasi dummy, masuk sebagai Guest...",
                Toast.LENGTH_SHORT
            ).show()
            proceedToMain()
            return
        }

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(true)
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
        val firebaseAuth = auth
        if (firebaseAuth == null) {
            proceedToMain()
            return
        }
        val firebaseCredential = GoogleAuthProvider.getCredential(credential.idToken, null)
        firebaseAuth.signInWithCredential(firebaseCredential)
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
