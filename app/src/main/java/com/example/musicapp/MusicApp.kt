package com.example.musicapp

import android.app.Application
import android.util.Log
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.spotify.Spotify
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.net.HttpURLConnection
import java.net.URL

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // 1. Inisialisasi ExoPlayer
        PlayerManager.init(this)

        // 2. Inisialisasi NewPipeExtractor Downloader untuk YouTube Music
        initNewPipe()

        Spotify.logger = { level, message ->
            when (level) {
                "E" -> Log.e("Spotify", message)
                "W" -> Log.w("Spotify", message)
                else -> Log.d("Spotify", message)
            }
        }

        Spotify.onHashExpired = { op ->
            Log.w("Spotify", "GQL hash expired for operation: $op")
        }
    }

    private fun initNewPipe() {
        runCatching {
            NewPipe.init(object : Downloader() {
                override fun execute(request: Request): Response {
                    val conn = (URL(request.url()).openConnection() as HttpURLConnection).apply {
                        requestMethod = request.httpMethod()
                        connectTimeout = 15_000
                        readTimeout = 15_000
                        setRequestProperty(
                            "User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                        )
                        for ((k, vList) in request.headers()) {
                            for (v in vList) addRequestProperty(k, v)
                        }
                        val data = request.dataToSend()
                        if (data != null && data.isNotEmpty()) {
                            doOutput = true
                            outputStream.use { it.write(data) }
                        }
                    }

                    val code = conn.responseCode
                    if (code == 429) throw ReCaptchaException("reCAPTCHA Challenge requested", request.url())

                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    val headers = conn.headerFields.filterKeys { it != null }

                    return Response(code, conn.responseMessage.orEmpty(), headers, body, conn.url.toString())
                }
            })
        }.onFailure {
            Log.e("MusicApp", "Gagal inisialisasi NewPipe", it)
        }
    }
}
