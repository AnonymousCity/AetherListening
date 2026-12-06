package com.example.musicapp.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.musicapp.data.Repository
import com.example.musicapp.databinding.FragmentSearchBinding
import com.example.musicapp.player.PlayerManager
import kotlinx.coroutines.launch

class SearchFragment : Fragment() {
    private var _b: FragmentSearchBinding? = null
    private val b get() = _b!!
    private val adapter = SongAdapter { list, i ->
        PlayerManager.play(list, i)
        (activity as MainActivity).openPlayer()
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentSearchBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.rv.adapter = adapter
        b.etSearch.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) { search(b.etSearch.text.toString()); true } else false
        }
    }

    private fun search(q: String) {
        if (q.isBlank()) return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = Repository.tracks(order = null, search = q.trim())
                adapter.submit(res)
                b.tvEmpty.visibility = if (res.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Gagal mencari: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
