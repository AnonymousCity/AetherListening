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
import com.example.musicapp.youtube.YoutubeMusicSource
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ExtraFeaturesManager {

    private val http = OkHttpClient()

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
        Toast.makeText(activity, "Mengambil & mencocokkan lagu Official dari Spotify...", Toast.LENGTH_SHORT).show()
        CoroutineScope(Dispatchers.Main).launch {
            val queries = withContext(Dispatchers.IO) { extractQueriesFromSpotifyInput(rawInput) }
            if (queries.isEmpty()) {
                Toast.makeText(activity, "Tidak ada judul lagu yang terbaca dari input.", Toast.LENGTH_SHORT).show()
                return@launch
            }

            val playlistName = "Spotify Import"
            PlayerManager.createCustomPlaylist(playlistName)
            val matchedSongs = mutableListOf<Song>()

            for (q in queries.take(25)) {
                val found = YoutubeMusicSource.searchSongs(
                    OfficialMusicFilter.enhanceQuery(q),
                    limit = 6
                )
                val first = OfficialMusicFilter.filterOfficialSongs(found).firstOrNull()
                if (first != null && matchedSongs.none { it.id == first.id }) {
                    matchedSongs.add(first)
                    PlayerManager.addSongToNamedPlaylist(playlistName, first)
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

    private fun extractQueriesFromSpotifyInput(raw: String): List<String> {
        val result = linkedSetOf<String>()
        val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }

        for (line in lines) {
            if (line.contains("open.spotify.com", ignoreCase = true)) {
                val scraped = scrapeSpotifyPageTracks(line)
                result.addAll(scraped)
            } else {
                result.add(line)
            }
        }
        return result.toList()
    }

    private fun scrapeSpotifyPageTracks(spotifyUrl: String): List<String> {
        val tracks = linkedSetOf<String>()
        runCatching {
            val cleanUrl = spotifyUrl.substringBefore("?")
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val html = resp.body?.string().orEmpty()

                val titleMatch = Regex("<meta\\s+property=\"og:title\"\\s+content=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.getOrNull(1).orEmpty()
                val descMatch = Regex("<meta\\s+property=\"og:description\"\\s+content=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.getOrNull(1).orEmpty()

                if (descMatch.isNotBlank()) {
                    descMatch.split("·", "•", "|", ",")
                        .map { it.trim() }
                        .filter { it.length in 3..90 && !it.contains("Listen to", ignoreCase = true) }
                        .forEach { tracks.add(it) }
                }

                if (titleMatch.isNotBlank() && tracks.isEmpty()) {
                    tracks.add(titleMatch.removeSuffix("- song and lyrics by").trim())
                }

                Regex("\"name\":\"([^\"]{2,70})\",\"type\":\"track\"").findAll(html).forEach { m ->
                    val t = m.groupValues[1].trim()
                    if (t.isNotBlank()) tracks.add(t)
                }
            }
        }
        return tracks.toList()
    }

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
