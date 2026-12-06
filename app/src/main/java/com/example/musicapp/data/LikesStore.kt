package com.example.musicapp.data

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/** Lagu favorit tersimpan di Firestore: users/{uid}/favorites/{songId} */
object LikesStore {
    private val _liked = MutableLiveData<List<Song>>(emptyList())
    val liked: LiveData<List<Song>> = _liked
    private var reg: ListenerRegistration? = null

    private fun col() = FirebaseAuth.getInstance().currentUser?.uid?.let {
        FirebaseFirestore.getInstance().collection("users").document(it).collection("favorites")
    }

    fun start() {
        reg?.remove()
        reg = col()?.addSnapshotListener { snap, _ ->
            _liked.postValue(snap?.toObjects(Song::class.java) ?: emptyList())
        }
    }

    fun stop() {
        reg?.remove(); reg = null
        _liked.postValue(emptyList())
    }

    fun isLiked(id: String) = _liked.value.orEmpty().any { it.id == id }

    fun toggle(song: Song) {
        val doc = col()?.document(song.id) ?: return
        if (isLiked(song.id)) doc.delete() else doc.set(song)
    }
}
