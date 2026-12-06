package com.example.musicapp.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.bumptech.glide.Glide
import com.example.musicapp.R
import com.example.musicapp.data.LikesStore
import com.example.musicapp.databinding.ActivityMainBinding
import com.example.musicapp.player.PlayerManager
import com.google.firebase.auth.FirebaseAuth

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Gerbang login: belum login -> kembali ke halaman login
        if (FirebaseAuth.getInstance().currentUser == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        LikesStore.start()

        listOf(b.nav0, b.nav1, b.nav2, b.nav3).forEachIndexed { i, v ->
            v.setOnClickListener { select(i) }
        }
        if (savedInstanceState == null) select(0)

        PlayerManager.currentSong.observe(this) { song ->
            if (song == null) {
                b.miniPlayer.visibility = View.GONE
            } else {
                b.miniPlayer.visibility = View.VISIBLE
                b.miniTitle.text = song.title
                b.miniArtist.text = song.artist
                Glide.with(this).load(song.imageUrl).into(b.miniCover)
            }
        }
        PlayerManager.isPlaying.observe(this) {
            b.miniPlay.setImageResource(if (it) R.drawable.ic_pause else R.drawable.ic_play)
        }
        b.miniPlayer.setOnClickListener { openPlayer() }
        b.miniPlay.setOnClickListener { PlayerManager.toggle() }
    }

    fun select(index: Int) {
        val f: Fragment = when (index) {
            0 -> HomeFragment()
            1 -> SearchFragment()
            2 -> LibraryFragment()
            else -> ProfileFragment()
        }
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction().replace(R.id.container, f).commit()
        listOf(b.nav0, b.nav1, b.nav2, b.nav3).forEachIndexed { i, v ->
            val on = i == index
            v.setBackgroundResource(if (on) R.drawable.bg_nav_selected else 0)
            v.setColorFilter(if (on) Color.BLACK else Color.parseColor("#9A93A8"))
        }
    }

    fun openPlayer() {
        if (supportFragmentManager.findFragmentById(R.id.overlay) != null) return
        supportFragmentManager.beginTransaction()
            .add(R.id.overlay, PlayerFragment())
            .addToBackStack("player")
            .commit()
    }
}
