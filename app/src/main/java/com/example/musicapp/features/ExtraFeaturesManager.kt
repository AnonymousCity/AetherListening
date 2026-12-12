package com.example.musicapp.features

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.example.musicapp.BuildConfig
import com.example.musicapp.R
import com.example.musicapp.data.Song
import com.example.musicapp.player.PlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object ExtraFeaturesManager {

    private val http = OkHttpClient.Builder()
        .callTimeout(Duration.ofSeconds(12))
        .build()

    private data class ScrapedSpotifyPlaylist(
        val playlistName: String,
        val tracks: List<String>
    )

    fun showSpotifyImportDialog(
        activity: Activity,
        bgColor: Int,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int,
        onImported: (List<Song>, String) -> Unit
    ) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 36, 44, 24)
        }

        container.addView(TextView(activity).apply {
            text = "◈ IMPORT LAGU DARI SPOTIFY (OFFICIAL MUSIC)"
            setTextColor(accentColor)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, 8)
        })

        container.addView(TextView(activity).apply {
            text = "Tempel link Spotify (playlist/track/album) atau daftar lagu (Judul - Artis per baris):"
            setTextColor(mutedColor)
            textSize = 12.5f
            setPadding(0, 0, 0, 14)
        })

        val etInput = EditText(activity).apply {
            hint = "https://open.spotify.com/playlist/...\natau:\nAbout You - The 1975\nHujan - Tedjo"
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(bgColor)
                setStroke(2, accentColor)
            }
            setPadding(30, 24, 30, 24)
        }
        container.addView(etInput)

        val dialog = AlertDialog.Builder(activity)
            .setView(container)
            .setPositiveButton("Import Sekarang") { _, _ ->
                val raw = etInput.text.toString().trim()
                if (raw.isBlank()) {
                    Toast.makeText(activity, "Masukkan link atau daftar lagu Spotify dulu.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                startSpotifyImport(activity, raw, onImported)
            }
            .setNegativeButton("Batal", null)
            .create()

        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 56f
                setColor(surfaceColor)
                setStroke(2, accentColor)
            }
            dialog.window?.setBackgroundDrawable(bg)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accentColor)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(mutedColor)
        }
        dialog.show()
    }

    private fun startSpotifyImport(
        activity: Activity,
        rawInput: String,
        onImported: (List<Song>, String) -> Unit
    ) {
        val hasSpotifyLink = rawInput.lines().any { isSpotifyUrlOrUri(it.trim()) }
        val hasManualLines = rawInput.lines().any { line ->
            val t = line.trim()
            t.isNotBlank() && !isSpotifyUrlOrUri(t)
        }

        Toast.makeText(activity, "Mengambil & mencocokkan lagu Official...", Toast.LENGTH_SHORT).show()
        CoroutineScope(Dispatchers.Main).launch {
            val scraped = withContext(Dispatchers.IO) { extractSpotifyData(rawInput) }
            if (scraped.tracks.isEmpty()) {
                val msg = if (hasSpotifyLink && !hasManualLines) {
                    "Link playlist Spotify tidak bisa dibaca otomatis (pastikan playlist Public). Tempel daftar lagu (Judul - Artis per baris) ya."
                } else {
                    "Tidak ada judul lagu yang terbaca dari input."
                }
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                return@launch
            }

            val playlistName = scraped.playlistName.ifBlank { "Spotify Import" }
            PlayerManager.createCustomPlaylist(playlistName)
            val matchedSongs = mutableListOf<Song>()

            for (rawLine in scraped.tracks.take(100)) {
                val parts = rawLine.split(" - ", " – ", " — ", limit = 2)
                val trackQuery = if (parts.size == 2) {
                    val title = parts[0].trim()
                    val artists = parts[1].split(",", "&", " feat. ", " ft. ")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    ImportedTrackQuery(title = title, artists = artists)
                } else {
                    ImportedTrackQuery(title = rawLine.trim(), artists = emptyList())
                }

                val chosen = AetherPlaylistImporter.resolveOfficialSong(trackQuery, limit = 8)
                if (chosen != null && matchedSongs.none { it.id == chosen.id }) {
                    matchedSongs.add(chosen)
                    PlayerManager.addSongToNamedPlaylist(playlistName, chosen)
                }
            }

            if (matchedSongs.isNotEmpty()) {
                Toast.makeText(
                    activity,
                    "Berhasil import ${matchedSongs.size} lagu Official ke \"$playlistName\"!",
                    Toast.LENGTH_LONG
                ).show()
                onImported(matchedSongs, playlistName)
            } else {
                Toast.makeText(activity, "Lagu Official Spotify tidak ditemukan.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isSpotifyUrlOrUri(text: String): Boolean {
        return text.contains("spotify.com", ignoreCase = true) ||
            text.contains("spotify.link", ignoreCase = true) ||
            text.contains("spoti.fi", ignoreCase = true) ||
            text.startsWith("spotify:", ignoreCase = true)
    }

    private fun extractSpotifyData(raw: String): ScrapedSpotifyPlaylist {
        val result = linkedSetOf<String>()
        var detectedName = "Spotify Import"
        val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }

        for (line in lines) {
            if (isSpotifyUrlOrUri(line)) {
                val scraped = scrapeSpotifyPlaylistRobust(line)
                if (scraped.playlistName.isNotBlank() && detectedName == "Spotify Import") {
                    detectedName = scraped.playlistName
                }
                result.addAll(scraped.tracks)
            } else {
                result.add(line)
            }
        }
        return ScrapedSpotifyPlaylist(detectedName, result.toList())
    }

    private fun scrapeSpotifyPlaylistRobust(spotifyUrl: String): ScrapedSpotifyPlaylist {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        val resolvedUrl = runCatching {
            val cleanInput = spotifyUrl.trim().substringBefore(" ")
            if (cleanInput.startsWith("http", ignoreCase = true)) {
                val req = Request.Builder().url(cleanInput).header("User-Agent", ua).build()
                http.newCall(req).execute().use { it.request.url.toString() }
            } else {
                cleanInput
            }
        }.getOrDefault(spotifyUrl)

        val singleTrackId = Regex("(?:track[:/])([A-Za-z0-9]{15,30})")
            .find(resolvedUrl)?.groupValues?.getOrNull(1)
        if (!singleTrackId.isNullOrBlank() && !resolvedUrl.contains("playlist", ignoreCase = true)) {
            val singleTitle = fetchTrackTitleViaOembed(singleTrackId, ua)
            return if (!singleTitle.isNullOrBlank()) {
                ScrapedSpotifyPlaylist("Spotify Import", listOf(singleTitle))
            } else {
                ScrapedSpotifyPlaylist("Spotify Import", emptyList())
            }
        }

        val playlistId = Regex("(?:playlist[:/])([A-Za-z0-9]{15,30})")
            .find(resolvedUrl)?.groupValues?.getOrNull(1)
            ?: return ScrapedSpotifyPlaylist("Spotify Import", emptyList())

        val tokens = listOfNotNull(
            fetchSpotifyTotpToken(ua),
            fetchSpotifyHtmlToken(ua)
        ).distinct()

        for (token in tokens) {
            val pathfinderResult = querySpotifyPathfinder(playlistId, token, ua)
            if (pathfinderResult != null && pathfinderResult.tracks.isNotEmpty()) {
                return pathfinderResult
            }
        }

        val embedResult = scrapeSpotifyEmbed(playlistId, ua)
        if (embedResult != null && embedResult.tracks.isNotEmpty()) {
            return embedResult
        }

        return scrapeSpotifyPublicHtml(playlistId, ua)
    }

    private fun fetchSpotifyTotpToken(ua: String): String? = runCatching {
        val serverTime = runCatching {
            val req = Request.Builder()
                .url("https://open.spotify.com/api/server-time")
                .header("User-Agent", ua)
                .build()
            http.newCall(req).execute().use { resp ->
                JSONObject(resp.body?.string().orEmpty()).optLong("serverTime", 0L)
            }
        }.getOrDefault(0L)

        val nowSec = if (serverTime > 0L) serverTime else System.currentTimeMillis() / 1000L
        val counter = nowSec / 30L

        val secrets = listOf(
            8 to byteArrayOf(37, 84, 32, 76, 87, 90, 52, 82, 55, 67, 88, 69, 49, 89, 51, 80, 72, 54, 75, 50),
            5 to byteArrayOf(53, 53, 48, 55, 49, 52, 53, 56, 53, 51, 52, 56, 55, 52, 57, 57, 53, 57, 50, 50, 52, 56, 54, 51, 48, 51, 50, 57, 51, 52, 55)
        )

        for ((ver, secret) in secrets) {
            val otp = generateHotp(secret, counter)
            val url = "https://open.spotify.com/api/token?reason=init&productType=web-player" +
                "&totp=$otp&totpServer=$otp&totpVer=$ver&sTime=$nowSec&cTime=${nowSec * 1000L}"

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Referer", "https://open.spotify.com/")
                .build()

            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val token = JSONObject(resp.body?.string().orEmpty()).optString("accessToken")
                    if (token.isNotBlank()) return@runCatching token
                }
            }
        }
        null
    }.getOrNull()

    private fun generateHotp(secret: ByteArray, counter: Long): String {
        val msg = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(msg)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return (binary % 1_000_000).toString().padStart(6, '0')
    }

    private fun fetchSpotifyHtmlToken(ua: String): String? = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            Regex("\"accessToken\"\s*:\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
        }
    }.getOrNull()

    private fun querySpotifyPathfinder(playlistId: String, token: String, ua: String): ScrapedSpotifyPlaylist? = runCatching {
        val variables = "{\"uri\":\"spotify:playlist:$playlistId\",\"offset\":0,\"limit\":100}"
        val extensions = "{\"persistedQuery\":{\"version\":1,\"sha256Hash\":\"7982b11e21535cd2594badc40030b745671b61a1fa66766e569d45e6364f3422\"}}"
        val apiUrl = "https://api-partner.spotify.com/pathfinder/v1/query" +
            "?operationName=fetchPlaylist" +
            "&variables=${URLEncoder.encode(variables, "UTF-8")}" +
            "&extensions=${URLEncoder.encode(extensions, "UTF-8")}"

        val req = Request.Builder()
            .url(apiUrl)
            .header("Authorization", "Bearer $token")
            .header("App-Platform", "WebPlayer")
            .header("User-Agent", ua)
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val json = JSONObject(resp.body?.string().orEmpty())
            val playlistV2 = json.optJSONObject("data")?.optJSONObject("playlistV2") ?: return@runCatching null
            val name = playlistV2.optString("name").trim().ifBlank { "Spotify Import" }
            val items = playlistV2.optJSONObject("content")?.optJSONArray("items") ?: return@runCatching null

            val tracks = linkedSetOf<String>()
            for (i in 0 until items.length()) {
                val trackData = items.optJSONObject(i)
                    ?.optJSONObject("itemV2")
                    ?.optJSONObject("data") ?: continue
                val title = trackData.optString("name").trim()
                val artistItems = trackData.optJSONObject("artists")?.optJSONArray("items")
                val artists = mutableListOf<String>()
                if (artistItems != null) {
                    for (j in 0 until artistItems.length()) {
                        val aName = artistItems.optJSONObject(j)
                            ?.optJSONObject("profile")
                            ?.optString("name")
                            ?.trim()
                        if (!aName.isNullOrEmpty()) artists.add(aName)
                    }
                }
                if (title.isNotEmpty()) {
                    tracks.add(if (artists.isNotEmpty()) "$title - ${artists.joinToString(", ")}" else title)
                }
            }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrNull()

    private fun scrapeSpotifyEmbed(playlistId: String, ua: String): ScrapedSpotifyPlaylist? = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$playlistId")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val html = resp.body?.string().orEmpty()
            val jsonStr = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1) ?: return@runCatching null
            val entity = JSONObject(jsonStr)
                .optJSONObject("props")?.optJSONObject("pageProps")
                ?.optJSONObject("state")?.optJSONObject("data")
                ?.optJSONObject("entity") ?: return@runCatching null

            val name = entity.optString("name").trim().ifBlank { "Spotify Import" }
            val trackList = entity.optJSONArray("trackList") ?: return@runCatching null
            val tracks = linkedSetOf<String>()
            for (i in 0 until trackList.length()) {
                val item = trackList.optJSONObject(i) ?: continue
                val title = item.optString("title").trim()
                val artist = item.optString("subtitle").replace("\u00A0", " ").trim()
                if (title.isNotEmpty()) {
                    tracks.add(if (artist.isNotEmpty()) "$title - $artist" else title)
                }
            }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrNull()

    private fun scrapeSpotifyPublicHtml(playlistId: String, ua: String): ScrapedSpotifyPlaylist = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/playlist/$playlistId")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            val rawTitle = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1).orEmpty()
            val name = rawTitle.substringBefore(" - playlist by").substringBefore(" | Spotify").trim()
                .ifBlank { "Spotify Import" }

            val tracks = linkedSetOf<String>()
            Regex("<meta name=\"music:song\" content=\"https://open\.spotify\.com/track/([A-Za-z0-9]+)\"")
                .findAll(html)
                .take(40)
                .forEach { m ->
                    val trackId = m.groupValues[1]
                    val title = fetchTrackTitleViaOembed(trackId, ua)
                    if (!title.isNullOrBlank()) tracks.add(title)
                }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrDefault(ScrapedSpotifyPlaylist("Spotify Import", emptyList()))

    private fun fetchTrackTitleViaOembed(trackId: String, ua: String): String? = runCatching {
        val oembedUrl = "https://open.spotify.com/oembed?url=https://open.spotify.com/track/$trackId"
        val req = Request.Builder().url(oembedUrl).header("User-Agent", ua).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            JSONObject(resp.body?.string().orEmpty()).optString("title").trim().ifBlank { null }
        }
    }.getOrNull()

    fun showPcXapkDialog(
        activity: Activity,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int
    ) {
        val msg = "Paket XAPK Khusus PC (AetherListening v${BuildConfig.VERSION_NAME})\n\n" +
            "Isi paket:\n" +
            "• manifest.json (metadata paket PC)\n" +
            "• icon.png (ikon aplikasi)\n" +
            "• install_xapk_pc.bat & install_xapk_pc.sh (skrip pasang otomatis lewat ADB di PC)\n\n" +
            "Unduh file .xapk ke folder Downloads sekarang?"

        val dialog = AlertDialog.Builder(activity)
            .setTitle("◈ XAPK Khusus PC")
            .setMessage(msg)
            .setPositiveButton("Download .XAPK") { _, _ ->
                downloadPcXapkPackage(activity)
            }
            .setNegativeButton("Batal", null)
            .create()

        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 56f
                setColor(surfaceColor)
                setStroke(2, accentColor)
            }
            dialog.window?.setBackgroundDrawable(bg)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accentColor)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(mutedColor)
        }
        dialog.show()
    }

    private fun startSpotifyImport(
        activity: Activity,
        rawInput: String,
        onImported: (List<Song>, String) -> Unit
    ) {
        val hasSpotifyLink = rawInput.lines().any { isSpotifyUrlOrUri(it.trim()) }
        val hasManualLines = rawInput.lines().any { line ->
            val t = line.trim()
            t.isNotBlank() && !isSpotifyUrlOrUri(t)
        }

        Toast.makeText(activity, "Mengambil & mencocokkan lagu Official...", Toast.LENGTH_SHORT).show()
        CoroutineScope(Dispatchers.Main).launch {
            val scraped = withContext(Dispatchers.IO) { extractSpotifyData(rawInput) }
            if (scraped.tracks.isEmpty()) {
                val msg = if (hasSpotifyLink && !hasManualLines) {
                    "Link playlist Spotify tidak bisa dibaca otomatis (pastikan playlist Public). Tempel daftar lagu (Judul - Artis per baris) ya."
                } else {
                    "Tidak ada judul lagu yang terbaca dari input."
                }
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                return@launch
            }

            val playlistName = scraped.playlistName.ifBlank { "Spotify Import" }
            PlayerManager.createCustomPlaylist(playlistName)
            val matchedSongs = mutableListOf<Song>()

            for (rawLine in scraped.tracks.take(100)) {
                val parts = rawLine.split(" - ", " – ", " — ", limit = 2)
                val trackQuery = if (parts.size == 2) {
                    val title = parts[0].trim()
                    val artists = parts[1].split(",", "&", " feat. ", " ft. ")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    ImportedTrackQuery(title = title, artists = artists)
                } else {
                    ImportedTrackQuery(title = rawLine.trim(), artists = emptyList())
                }

                val chosen = AetherPlaylistImporter.resolveOfficialSong(trackQuery, limit = 8)
                if (chosen != null && matchedSongs.none { it.id == chosen.id }) {
                    matchedSongs.add(chosen)
                    PlayerManager.addSongToNamedPlaylist(playlistName, chosen)
                }
            }

            if (matchedSongs.isNotEmpty()) {
                Toast.makeText(
                    activity,
                    "Berhasil import ${matchedSongs.size} lagu Official ke \"$playlistName\"!",
                    Toast.LENGTH_LONG
                ).show()
                onImported(matchedSongs, playlistName)
            } else {
                Toast.makeText(activity, "Lagu Official Spotify tidak ditemukan.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isSpotifyUrlOrUri(text: String): Boolean {
        return text.contains("spotify.com", ignoreCase = true) ||
            text.contains("spotify.link", ignoreCase = true) ||
            text.contains("spoti.fi", ignoreCase = true) ||
            text.startsWith("spotify:", ignoreCase = true)
    }

    private fun extractSpotifyData(raw: String): ScrapedSpotifyPlaylist {
        val result = linkedSetOf<String>()
        var detectedName = "Spotify Import"
        val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }

        for (line in lines) {
            if (isSpotifyUrlOrUri(line)) {
                val scraped = scrapeSpotifyPlaylistRobust(line)
                if (scraped.playlistName.isNotBlank() && detectedName == "Spotify Import") {
                    detectedName = scraped.playlistName
                }
                result.addAll(scraped.tracks)
            } else {
                result.add(line)
            }
        }
        return ScrapedSpotifyPlaylist(detectedName, result.toList())
    }

    private fun scrapeSpotifyPlaylistRobust(spotifyUrl: String): ScrapedSpotifyPlaylist {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        val resolvedUrl = runCatching {
            val cleanInput = spotifyUrl.trim().substringBefore(" ")
            if (cleanInput.startsWith("http", ignoreCase = true)) {
                val req = Request.Builder().url(cleanInput).header("User-Agent", ua).build()
                http.newCall(req).execute().use { it.request.url.toString() }
            } else {
                cleanInput
            }
        }.getOrDefault(spotifyUrl)

        val singleTrackId = Regex("(?:track[:/])([A-Za-z0-9]{15,30})")
            .find(resolvedUrl)?.groupValues?.getOrNull(1)
        if (!singleTrackId.isNullOrBlank() && !resolvedUrl.contains("playlist", ignoreCase = true)) {
            val singleTitle = fetchTrackTitleViaOembed(singleTrackId, ua)
            return if (!singleTitle.isNullOrBlank()) {
                ScrapedSpotifyPlaylist("Spotify Import", listOf(singleTitle))
            } else {
                ScrapedSpotifyPlaylist("Spotify Import", emptyList())
            }
        }

        val playlistId = Regex("(?:playlist[:/])([A-Za-z0-9]{15,30})")
            .find(resolvedUrl)?.groupValues?.getOrNull(1)
            ?: return ScrapedSpotifyPlaylist("Spotify Import", emptyList())

        val tokens = listOfNotNull(
            fetchSpotifyTotpToken(ua),
            fetchSpotifyHtmlToken(ua)
        ).distinct()

        for (token in tokens) {
            val pathfinderResult = querySpotifyPathfinder(playlistId, token, ua)
            if (pathfinderResult != null && pathfinderResult.tracks.isNotEmpty()) {
                return pathfinderResult
            }
        }

        val embedResult = scrapeSpotifyEmbed(playlistId, ua)
        if (embedResult != null && embedResult.tracks.isNotEmpty()) {
            return embedResult
        }

        return scrapeSpotifyPublicHtml(playlistId, ua)
    }

    private fun fetchSpotifyTotpToken(ua: String): String? = runCatching {
        val serverTime = runCatching {
            val req = Request.Builder()
                .url("https://open.spotify.com/api/server-time")
                .header("User-Agent", ua)
                .build()
            http.newCall(req).execute().use { resp ->
                JSONObject(resp.body?.string().orEmpty()).optLong("serverTime", 0L)
            }
        }.getOrDefault(0L)

        val nowSec = if (serverTime > 0L) serverTime else System.currentTimeMillis() / 1000L
        val counter = nowSec / 30L

        val secrets = listOf(
            8 to byteArrayOf(37, 84, 32, 76, 87, 90, 52, 82, 55, 67, 88, 69, 49, 89, 51, 80, 72, 54, 75, 50),
            5 to byteArrayOf(53, 53, 48, 55, 49, 52, 53, 56, 53, 51, 52, 56, 55, 52, 57, 57, 53, 57, 50, 50, 52, 56, 54, 51, 48, 51, 50, 57, 51, 52, 55)
        )

        for ((ver, secret) in secrets) {
            val otp = generateHotp(secret, counter)
            val url = "https://open.spotify.com/api/token?reason=init&productType=web-player" +
                "&totp=$otp&totpServer=$otp&totpVer=$ver&sTime=$nowSec&cTime=${nowSec * 1000L}"

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Referer", "https://open.spotify.com/")
                .build()

            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val token = JSONObject(resp.body?.string().orEmpty()).optString("accessToken")
                    if (token.isNotBlank()) return@runCatching token
                }
            }
        }
        null
    }.getOrNull()

    private fun generateHotp(secret: ByteArray, counter: Long): String {
        val msg = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(msg)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return (binary % 1_000_000).toString().padStart(6, '0')
    }

    private fun fetchSpotifyHtmlToken(ua: String): String? = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            Regex("\"accessToken\"\s*:\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
        }
    }.getOrNull()

    private fun querySpotifyPathfinder(playlistId: String, token: String, ua: String): ScrapedSpotifyPlaylist? = runCatching {
        val variables = "{\"uri\":\"spotify:playlist:$playlistId\",\"offset\":0,\"limit\":100}"
        val extensions = "{\"persistedQuery\":{\"version\":1,\"sha256Hash\":\"7982b11e21535cd2594badc40030b745671b61a1fa66766e569d45e6364f3422\"}}"
        val apiUrl = "https://api-partner.spotify.com/pathfinder/v1/query" +
            "?operationName=fetchPlaylist" +
            "&variables=${URLEncoder.encode(variables, "UTF-8")}" +
            "&extensions=${URLEncoder.encode(extensions, "UTF-8")}"

        val req = Request.Builder()
            .url(apiUrl)
            .header("Authorization", "Bearer $token")
            .header("App-Platform", "WebPlayer")
            .header("User-Agent", ua)
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val json = JSONObject(resp.body?.string().orEmpty())
            val playlistV2 = json.optJSONObject("data")?.optJSONObject("playlistV2") ?: return@runCatching null
            val name = playlistV2.optString("name").trim().ifBlank { "Spotify Import" }
            val items = playlistV2.optJSONObject("content")?.optJSONArray("items") ?: return@runCatching null

            val tracks = linkedSetOf<String>()
            for (i in 0 until items.length()) {
                val trackData = items.optJSONObject(i)
                    ?.optJSONObject("itemV2")
                    ?.optJSONObject("data") ?: continue
                val title = trackData.optString("name").trim()
                val artistItems = trackData.optJSONObject("artists")?.optJSONArray("items")
                val artists = mutableListOf<String>()
                if (artistItems != null) {
                    for (j in 0 until artistItems.length()) {
                        val aName = artistItems.optJSONObject(j)
                            ?.optJSONObject("profile")
                            ?.optString("name")
                            ?.trim()
                        if (!aName.isNullOrEmpty()) artists.add(aName)
                    }
                }
                if (title.isNotEmpty()) {
                    tracks.add(if (artists.isNotEmpty()) "$title - ${artists.joinToString(", ")}" else title)
                }
            }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrNull()

    private fun scrapeSpotifyEmbed(playlistId: String, ua: String): ScrapedSpotifyPlaylist? = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$playlistId")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            val html = resp.body?.string().orEmpty()
            val jsonStr = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1) ?: return@runCatching null
            val entity = JSONObject(jsonStr)
                .optJSONObject("props")?.optJSONObject("pageProps")
                ?.optJSONObject("state")?.optJSONObject("data")
                ?.optJSONObject("entity") ?: return@runCatching null

            val name = entity.optString("name").trim().ifBlank { "Spotify Import" }
            val trackList = entity.optJSONArray("trackList") ?: return@runCatching null
            val tracks = linkedSetOf<String>()
            for (i in 0 until trackList.length()) {
                val item = trackList.optJSONObject(i) ?: continue
                val title = item.optString("title").trim()
                val artist = item.optString("subtitle").replace("\u00A0", " ").trim()
                if (title.isNotEmpty()) {
                    tracks.add(if (artist.isNotEmpty()) "$title - $artist" else title)
                }
            }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrNull()

    private fun scrapeSpotifyPublicHtml(playlistId: String, ua: String): ScrapedSpotifyPlaylist = runCatching {
        val req = Request.Builder()
            .url("https://open.spotify.com/playlist/$playlistId")
            .header("User-Agent", ua)
            .build()
        http.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            val rawTitle = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1).orEmpty()
            val name = rawTitle.substringBefore(" - playlist by").substringBefore(" | Spotify").trim()
                .ifBlank { "Spotify Import" }

            val tracks = linkedSetOf<String>()
            Regex("<meta name=\"music:song\" content=\"https://open\.spotify\.com/track/([A-Za-z0-9]+)\"")
                .findAll(html)
                .take(40)
                .forEach { m ->
                    val trackId = m.groupValues[1]
                    val title = fetchTrackTitleViaOembed(trackId, ua)
                    if (!title.isNullOrBlank()) tracks.add(title)
                }
            ScrapedSpotifyPlaylist(name, tracks.toList())
        }
    }.getOrDefault(ScrapedSpotifyPlaylist("Spotify Import", emptyList()))

    private fun fetchTrackTitleViaOembed(trackId: String, ua: String): String? = runCatching {
        val oembedUrl = "https://open.spotify.com/oembed?url=https://open.spotify.com/track/$trackId"
        val req = Request.Builder().url(oembedUrl).header("User-Agent", ua).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            JSONObject(resp.body?.string().orEmpty()).optString("title").trim().ifBlank { null }
        }
    }.getOrNull()

    fun showPcXapkDialog(
        activity: Activity,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int
    ) {
        val msg = "Paket XAPK Khusus PC (AetherListening v${BuildConfig.VERSION_NAME})\n\n" +
            "Isi paket:\n" +
            "• manifest.json (metadata paket PC)\n" +
            "• icon.png (ikon aplikasi)\n" +
            "• install_xapk_pc.bat & install_xapk_pc.sh (skrip pasang otomatis lewat ADB di PC)\n\n" +
            "Unduh file .xapk ke folder Downloads sekarang?"

        val dialog = AlertDialog.Builder(activity)
            .setTitle("◈ XAPK Khusus PC")
            .setMessage(msg)
            .setPositiveButton("Download .XAPK") { _, _ ->
                downloadPcXapkPackage(activity)
            }
            .setNegativeButton("Batal", null)
            .create()

        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 56f
                setColor(surfaceColor)
                setStroke(2, accentColor)
            }
            dialog.window?.setBackgroundDrawable(bg)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accentColor)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(mutedColor)
        }
        dialog.show()
    }

    private fun downloadPcXapkPackage(activity: Activity) {
        CoroutineScope(Dispatchers.Main).launch {
            val filePath = withContext(Dispatchers.IO) {
                buildAndSavePcXapkFile(activity)
            }
            if (filePath != null) {
                Toast.makeText(
                    activity,
                    "XAPK Khusus PC berhasil diunduh: $filePath",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(activity, "Gagal membuat file XAPK.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildAndSavePcXapkFile(context: Context): String? {
        return runCatching {
            val fileName = "AetherListening_PC_v${BuildConfig.VERSION_NAME}.xapk"
            val tempZip = File(context.cacheDir, fileName)

            val manifestJson = JSONObject().apply {
                put("xapk_version", 2)
                put("target_platform", "PC")
                put("package_name", context.packageName)
                put("name", "AetherListening")
                put("version_name", BuildConfig.VERSION_NAME)
                put("version_code", BuildConfig.VERSION_CODE)
                put("min_sdk_version", 24)
                put("pc_installer_windows", "install_xapk_pc.bat")
                put("pc_installer_unix", "install_xapk_pc.sh")
            }.toString(2)

            val batScript = "@echo off\r\n" +
                "echo Menginstal AetherListening ke perangkat/emulator PC via ADB...\r\n" +
                "where adb >nul 2>nul\r\n" +
                "if %errorlevel% neq 0 (\r\n" +
                "  echo ADB tidak ditemukan. Pasang Android Platform Tools di PC terlebih dahulu.\r\n" +
                "  pause\r\n" +
                "  exit /b 1\r\n" +
                ")\r\n" +
                "adb devices\r\n" +
                "if exist base.apk (\r\n" +
                "  adb install -r base.apk\r\n" +
                ") else (\r\n" +
                "  echo Letakkan file base.apk di folder yang sama untuk menginstal.\r\n" +
                ")\r\n" +
                "pause\r\n"

            val shScript = "#!/usr/bin/env bash\n" +
                "set -e\n" +
                "echo \"Menginstal AetherListening ke perangkat/emulator PC via ADB...\"\n" +
                "adb devices\n" +
                "if [ -f \"base.apk\" ]; then\n" +
                "  adb install -r base.apk\n" +
                "else\n" +
                "  echo \"Letakkan file base.apk di direktori yang sama untuk menginstal.\"\n" +
                "fi\n"

            val readmePc = "AetherListening PC XAPK Package\n" +
                "1. Ekstrak file .xapk ini di PC.\n" +
                "2. Pastikan ADB / emulator PC (LDPlayer, BlueStacks, WSA) aktif.\n" +
                "3. Jalankan install_xapk_pc.bat (Windows) atau install_xapk_pc.sh (macOS/Linux).\n"

            val iconPngBytes = renderAppIconBytes(context)

            ZipOutputStream(FileOutputStream(tempZip)).use { zos ->
                fun writeEntry(name: String, bytes: ByteArray) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
                writeEntry("manifest.json", manifestJson.toByteArray(Charsets.UTF_8))
                writeEntry("install_xapk_pc.bat", batScript.toByteArray(Charsets.UTF_8))
                writeEntry("install_xapk_pc.sh", shScript.toByteArray(Charsets.UTF_8))
                writeEntry("README_PC.txt", readmePc.toByteArray(Charsets.UTF_8))
                if (iconPngBytes.isNotEmpty()) {
                    writeEntry("icon.png", iconPngBytes)
                }
            }

            saveZipToDownloads(context, tempZip, fileName)
        }.getOrNull()
    }

    private fun renderAppIconBytes(context: Context): ByteArray {
        return runCatching {
            val drawable = ContextCompat.getDrawable(context, R.drawable.ic_app_logo) ?: return ByteArray(0)
val bmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            out.toByteArray()
        }.getOrDefault(ByteArray(0))
    }

    private fun saveZipToDownloads(context: Context, sourceFile: File, fileName: String): String? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AetherListening")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Downloads/AetherListening/$fileName"
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "AetherListening"
                ).apply { if (!exists()) mkdirs() }
                val dest = File(dir, fileName)
                sourceFile.inputStream().use { input ->
                    FileOutputStream(dest).use { out -> input.copyTo(out) }
                }
                dest.absolutePath
            }
        }.getOrNull()
    }
}
     