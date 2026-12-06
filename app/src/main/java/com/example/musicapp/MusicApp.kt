package com.example.musicapp

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.spotify.Spotify
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.net.HttpURLConnection
import java.net.URL

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()

        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

        initNewPipe()
        PlayerManager.init(this)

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
            NewPipe.init(
                object : Downloader() {
                    override fun execute(request: Request): Response {
                        val url = request.url()
                        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                            requestMethod = request.httpMethod()
                            instanceFollowRedirects = true
                            connectTimeout = 20_000
                            readTimeout = 20_000
                            setRequestProperty(
                                "User-Agent",
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
                            )
                            setRequestProperty("Accept-Language", "en-US,en;q=0.9")

                            for ((k, vList) in request.headers()) {
                                if (vList.isNotEmpty()) {
                                    setRequestProperty(k, vList.joinToString(", "))
                                }
                            }

                            val data = request.dataToSend()
                            if (data != null && data.isNotEmpty()) {
                                doOutput = true
                                setRequestProperty("Content-Length", data.size.toString())
                                outputStream.use { it.write(data) }
                            }
                        }

                        val code = conn.responseCode
                        if (code == 429) {
                            conn.disconnect()
                            throw ReCaptchaException("reCAPTCHA Challenge requested", url)
                        }

                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                        val headers = conn.headerFields.filterKeys { it != null }

                        return Response(
                            code,
                            conn.responseMessage.orEmpty(),
                            headers,
                            body,
                            conn.url.toString()
                        )
                    }
                },
                Localization("en", "US"),
                ContentCountry("US")
            )
        }.onFailure {
            Log.e("MusicApp", "Gagal inisialisasi NewPipe", it)
        }
    }
}
