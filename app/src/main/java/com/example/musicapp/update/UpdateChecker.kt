package com.example.musicapp.update

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.musicapp.BuildConfig
import com.example.musicapp.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class AppUpdateInfo(
    val latestVersion: String,
    val sizeLabel: String,
    val releaseNotes: List<String>,
    val downloadUrl: String
)

object UpdateChecker {

    private const val CHANNEL_ID = "aether_app_updates"
    private val http = OkHttpClient()

    /**
     * Ganti dengan "OWNER/REPO" GitHub kamu, contoh: "AnonymousCity/AetherListening"
     */
    private const val GITHUB_REPO = "AnonymousCity/AetherListening"

    suspend fun checkForUpdate(
        context: Context,
        repoSlug: String = GITHUB_REPO
    ): AppUpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val currentVersion = BuildConfig.VERSION_NAME
                .removePrefix("v")
                .substringBefore("-")
                .trim()

            val url = "https://api.github.com/repos/$repoSlug/releases/latest"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AetherListening/$currentVersion")
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@withContext null

                val json = JSONObject(body)
                val rawTag = json.optString("tag_name", "").trim()
                val latestClean = rawTag.removePrefix("v").substringBefore("-").trim()
                if (latestClean.isBlank() || !isNewerVersion(latestClean, currentVersion)) {
                    return@withContext null
                }

                val htmlUrl = json.optString("html_url", "https://github.com/$repoSlug/releases")
                val assets = json.optJSONArray("assets")
                var apkUrl = htmlUrl
                var sizeBytes = 0L

                if (assets != null && assets.length() > 0) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "").lowercase()
                        if (name.endsWith(".apk")) {
                            apkUrl = asset.optString("browser_download_url", htmlUrl)
                            sizeBytes = asset.optLong("size", 0L)
                            break
                        }
                    }
                    if (sizeBytes == 0L) {
                        sizeBytes = assets.optJSONObject(0)?.optLong("size", 0L) ?: 0L
                    }
                }

                val sizeText = if (sizeBytes > 0L) {
                    val mb = sizeBytes / (1024.0 * 1024.0)
                    "%.1f MB".format(mb).replace(".", ",")
                } else {
                    "Rilis Baru"
                }

                val rawNotes = json.optString("body", "")
                val notes = rawNotes.lines()
                    .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                    .filter { it.isNotBlank() && !it.startsWith("#") }
                    .take(8)
                    .ifEmpty { listOf("Peningkatan stabilitas dan performa.") }

                AppUpdateInfo(
                    latestVersion = latestClean,
                    sizeLabel = sizeText,
                    releaseNotes = notes,
                    downloadUrl = apkUrl
                )
            }
        }.getOrNull()
    }

    fun showUpdateNotification(context: Context, info: AppUpdateInfo) {
        createNotificationChannel(context)

        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            2026,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app_logo)
            .setContentTitle("Pembaruan tersedia · ${info.latestVersion}")
            .setContentText(info.releaseNotes.firstOrNull() ?: "Ketuk untuk mengunduh versi terbaru.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("Versi ${info.latestVersion} (${info.sizeLabel})\n• " + info.releaseNotes.joinToString("\n• "))
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return
            }
        }
        runCatching {
            NotificationManagerCompat.from(context).notify(2026, notification)
        }
    }

    fun showUpdateDialog(
        activity: Activity,
        info: AppUpdateInfo,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val prefs = activity.getSharedPreferences("aether_update_prefs", Context.MODE_PRIVATE)
        val dismissedVersion = prefs.getString("dismissed_version", null)
        if (dismissedVersion == info.latestVersion) return

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 44, 44, 28)
        }

        root.addView(TextView(activity).apply {
            text = "Pembaruan tersedia"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })

        root.addView(TextView(activity).apply {
            text = "${info.latestVersion} · ${info.sizeLabel}"
            setTextColor(mutedColor)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 20)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                height = (activity.resources.displayMetrics.heightPixels * 0.36f).toInt()
            }
        }

        val notesContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        notesContainer.addView(TextView(activity).apply {
            text = "Yang baru:"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 10)
        })

        info.releaseNotes.forEach { bullet ->
            notesContainer.addView(TextView(activity).apply {
                text = "• $bullet"
                setTextColor(Color.parseColor("#E5E2EC"))
                textSize = 13.5f
                setPadding(4, 5, 4, 5)
            })
        }

        notesContainer.addView(TextView(activity).apply {
            text = "Jika server sedang sibuk, unduh versi terbaru"
            setTextColor(mutedColor)
            textSize = 12f
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 18, 0, 8)
        })

        scroll.addView(notesContainer)
        root.addView(scroll)

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 16, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val btnLater = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Nanti"
            setTextColor(accentColor)
            textSize = 14f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnUpdate = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Perbarui"
            setTextColor(accentColor)
            textSize = 14f
            isAllCaps = false
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        buttonRow.addView(btnLater)
        buttonRow.addView(btnUpdate)
        root.addView(buttonRow)

        val dialog = AlertDialog.Builder(activity)
            .setView(root)
            .setCancelable(true)
            .create()

        btnLater.setOnClickListener {
            prefs.edit().putString("dismissed_version", info.latestVersion).apply()
            dialog.dismiss()
        }

        btnUpdate.setOnClickListener {
            dialog.dismiss()
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl))
                activity.startActivity(intent)
            }
        }

        dialog.setOnShowListener {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 56f
                setColor(surfaceColor)
                setStroke(2, accentColor)
            }
            dialog.window?.setBackgroundDrawable(bg)
        }

        dialog.show()
    }

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Pembaruan Aplikasi",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pemberitahuan saat versi terbaru aplikasi tersedia"
            }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.split(".").mapNotNull { it.toIntOrNull() }
        val cParts = current.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rVal = rParts.getOrElse(i) { 0 }
            val cVal = cParts.getOrElse(i) { 0 }
            if (rVal > cVal) return true
            if (rVal < cVal) return false
        }
        return false
    }
}
