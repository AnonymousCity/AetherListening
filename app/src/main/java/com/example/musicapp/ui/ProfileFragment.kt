package com.example.musicapp.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.data.LikesStore
import com.example.musicapp.databinding.FragmentProfileBinding
import com.example.musicapp.player.PlayerManager
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

class ProfileFragment : Fragment() {
    private var _b: FragmentProfileBinding? = null
    private val b get() = _b!!

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentProfileBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val user = FirebaseAuth.getInstance().currentUser
        b.tvName.text = user?.displayName.orEmpty()
        b.tvEmail.text = user?.email.orEmpty()
        Glide.with(this).load(user?.photoUrl).placeholder(R.drawable.bg_placeholder).into(b.avatar)

        b.btnLogout.setOnClickListener {
            val ctx = requireContext().applicationContext
            PlayerManager.player.stop()
            PlayerManager.player.clearMediaItems()
            PlayerManager.currentSong.value = null
            LikesStore.stop()
            FirebaseAuth.getInstance().signOut()
            viewLifecycleOwner.lifecycleScope.launch {
                try { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) }
                catch (_: Exception) {}
                startActivity(Intent(ctx, LoginActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
