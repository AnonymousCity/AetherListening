package com.example.musicapp.ui.login

import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var session: SessionManager
    private var auth: FirebaseAuth? = null

    private val accountPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        binding.btnGoogleSignIn.isEnabled = true
        if (result.resultCode == Activity.RESULT_OK) {
            val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
                ?: "rakanalfiansyah2008@gmail.com"
            val nameFromEmail = email.substringBefore("@")
                .replace(".", " ")
                .replaceFirstChar { it.uppercase() }

            val pickedUser = AppUser(
                uid = auth?.currentUser?.uid ?: email,
                displayName = nameFromEmail,
                email = email,
                photoUrl = auth?.currentUser?.photoUrl?.toString(),
            )
            saveUserAndProceed(pickedUser)
        } else {
            Toast.makeText(this, "Pemilihan akun Google dibatalkan", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        session = SessionManager.get(this)
        auth = runCatching { FirebaseAuth.getInstance() }.getOrNull()

        val forceLogin = intent.getBooleanExtra("force_login", false)
        if (!forceLogin && session.isGoogleLoggedIn()) {
            proceedToMain()
            return
        }

        binding.btnGoogleSignIn.setOnClickListener { launchGoogleSignIn() }
        binding.btnGuestSkip.setOnClickListener {
            val guestUser = AppUser(
                uid = "guest_user",
                displayName = "Tamu",
                email = "guest@aether.app",
                photoUrl = null,
            )
            saveUserAndProceed(guestUser)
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
            openSystemGoogleAccountPicker()
            return
        }

        val credentialManager = CredentialManager.create(this)

        lifecycleScope.launch {
            try {
                runCatching {
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                }

                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(webClientId)
                    .setAutoSelectEnabled(false)
                    .build()

                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()

                val result = withContext(Dispatchers.IO) {
                    credentialManager.getCredential(
                        request = request,
                        context = this@LoginActivity,
                    )
                }
                handleCredential(result.credential)
            } catch (e: GetCredentialException) {
                Log.w(TAG, "CredentialManager gagal (${e.type}), membuka pemilih akun sistem: ${e.errorMessage}")
                openSystemGoogleAccountPicker()
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected sign-in error", e)
                openSystemGoogleAccountPicker()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openSystemGoogleAccountPicker() {
        runCatching {
            val intent = AccountManager.newChooseAccountIntent(
                null,
                null,
                arrayOf("com.google"),
                false,
                null,
                null,
                null,
                null
            )
            accountPickerLauncher.launch(intent)
        }.onFailure {
            binding.btnGoogleSignIn.isEnabled = true
            Toast.makeText(this, "Tidak dapat membuka pemilih akun", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleCredential(credential: Credential) {
        if (credential !is GoogleIdTokenCredential) {
            openSystemGoogleAccountPicker()
            return
        }

        val email = credential.id
        val user = AppUser(
            uid = email,
            displayName = credential.displayName ?: email.substringBefore("@"),
            email = email,
            photoUrl = credential.profilePictureUri?.toString(),
        )

        val firebaseAuth = auth
        if (firebaseAuth == null) {
            saveUserAndProceed(user)
            return
        }

        val firebaseCredential = GoogleAuthProvider.getCredential(credential.idToken, null)
        firebaseAuth.signInWithCredential(firebaseCredential)
            .addOnCompleteListener { task ->
                binding.btnGoogleSignIn.isEnabled = true
                if (task.isSuccessful) {
                    val signedInUser = user.copy(
                        uid = firebaseAuth.currentUser?.uid ?: user.uid,
                        photoUrl = firebaseAuth.currentUser?.photoUrl?.toString() ?: user.photoUrl
                    )
                    saveUserAndProceed(signedInUser)
                } else {
                    Log.w(TAG, "Firebase signInWithCredential gagal", task.exception)
                    Toast.makeText(
                        this,
                        "Login Firebase Auth gagal: ${task.exception?.localizedMessage ?: "Cek SHA-1 & Google Sign-In"}",
                        Toast.LENGTH_LONG
                    ).show()
                    saveUserAndProceed(user)
                }
            }
    }

    private fun saveUserAndProceed(user: AppUser) {
        session.saveGoogleUser(user)
        getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE).edit()
            .putString("display_name", user.displayName)
            .putString("email", user.email)
            .putString("photo_url", user.photoUrl)
            .apply()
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
