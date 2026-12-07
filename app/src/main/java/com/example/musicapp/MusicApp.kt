package com.example.musicapp

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.example.musicapp.player.PlayerManager
import com.example.musicapp.spotify.Spotify
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.concurrent.TimeUnit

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
            val okHttp = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

            NewPipe.init(
                object : Downloader() {
                    override fun execute(request: Request): Response {
                        val httpMethod = request.httpMethod()
                        val url = request.url()
                        val headers = request.headers()
                        val dataToSend = request.dataToSend()

                        val requestBody = when {
                            dataToSend != null -> dataToSend.toRequestBody(null)
                            httpMethod == "POST" || httpMethod == "PUT" -> ByteArray(0).toRequestBody(null)
                            else -> null
                        }

                        val builder = okhttp3.Request.Builder()
                            .url(url)
                            .method(httpMethod, requestBody)
                            .header(
                                "User-Agent",
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
                            )
                            .header(
                                "Cookie",
                                "CONSENT=YES+cb; SOCS=CAISEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg"
                            )

                        for ((headerName, headerValueList) in headers) {
                            if (headerValueList.isNotEmpty()) {
                                builder.removeHeader(headerName)
                                for (headerValue in headerValueList) {
                                    builder.addHeader(headerName, headerValue)
                                }
                            }
                        }

                        okHttp.newCall(builder.build()).execute().use { response ->
                            if (response.code == 429) {
                                throw ReCaptchaException("reCAPTCHA Challenge requested", url)
                            }
                            val bodyString = response.body?.string().orEmpty()
                            val latestUrl = response.request.url.toString()
                            return Response(
                                response.code,
                                response.message,
                                response.headers.toMultimap(),
                                bodyString,
                                latestUrl
                            )
                        }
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
