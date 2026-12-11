package com.example.musicapp.announcement

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.musicapp.R
import com.example.musicapp.ui.main.MainActivity
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AppAnnouncement(
    val id: String,
    val title: String,
    val message: String,
    val dateLabel: String,
    val active: Boolean
)

object AnnouncementManager {

    private const val CHANNEL_ID = "aether_announcements"
    private const val COLLECTION = "aether_app_config"
    private const val DOC_ID = "global_announcement"
    const val ADMIN_EMAIL = "rakanalfiansyah2008@gmail.com"

    fun isCurrentUserAdmin(context: Context): Boolean {
        val fbEmail = runCatching { FirebaseAuth.getInstance().currentUser?.email }.getOrNull()
        val prefEmail = context.getSharedPreferences("aether_user_prefs", Context.MODE_PRIVATE)
            .getString("email", null)
        val activeEmail = (fbEmail ?: prefEmail).orEmpty().trim()
        return activeEmail.equals(ADMIN_EMAIL, ignoreCase = true)
    }

    suspend fun fetchActiveAnnouncement(): AppAnnouncement? = withContext(Dispatchers.IO) {
        runCatching {
            val doc = Tasks.await(
                FirebaseFirestore.getInstance()
                    .collection(COLLECTION)
                    .document(DOC_ID)
                    .get(),
                8,
                TimeUnit.SECONDS
            )
            if (doc == null || !doc.exists()) return@withContext null

            val active = doc.getBoolean("active") ?: false
            val id = doc.getString("id").orEmpty().trim()
            val title = doc.getString("title").orEmpty().trim()
            val message = doc.getString("message").orEmpty().trim()
            val dateLabel = doc.getString("date_label").orEmpty().trim()

            if (!active || id.isBlank() || title.isBlank() || message.isBlank()) {
                return@withContext null
            }

            AppAnnouncement(
                id = id,
                title = title,
                message = message,
                dateLabel = dateLabel.ifBlank { "Info Terbaru" },
                active = true
            )
        }.getOrNull()
    }

    fun showAnnouncementNotification(context: Context, item: AppAnnouncement) {
        val prefs = context.getSharedPreferences("aether_announcement_prefs", Context.MODE_PRIVATE)
        if (prefs.getString("notified_id", null) == item.id) return

        createNotificationChannel(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            3030,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app_logo)
            .setContentTitle(item.title)
            .setContentText(item.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.message))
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
            NotificationManagerCompat.from(context).notify(3030, notification)
            prefs.edit().putString("notified_id", item.id).apply()
        }
    }
    fun showAnnouncementDialog(
        activity: Activity,
        item: AppAnnouncement,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int,
        forceShow: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val prefs = activity.getSharedPreferences("aether_announcement_prefs", Context.MODE_PRIVATE)
        if (!forceShow && prefs.getString("dismissed_id", null) == item.id) return

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 36, 44, 28)
        }

        val topHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val badgeTv = TextView(activity).apply {
            text = "◈ PENGUMUMAN RESMI"
            setTextColor(accentColor)
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val dialogHolder = arrayOfNulls<AlertDialog>(1)

        val btnCloseX = TextView(activity).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(24, 8, 12, 8)
            setOnClickListener {
                prefs.edit().putString("dismissed_id", item.id).apply()
                dialogHolder[0]?.dismiss()
            }
        }

        topHeader.addView(badgeTv)
        topHeader.addView(btnCloseX)
        root.addView(topHeader)

        root.addView(TextView(activity).apply {
            text = item.title
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 4)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })

        root.addView(TextView(activity).apply {
            text = item.dateLabel
            setTextColor(mutedColor)
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(0, 2, 0, 18)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                height = (activity.resources.displayMetrics.heightPixels * 0.28f).toInt()
            }
        }

        val bodyTv = TextView(activity).apply {
            text = item.message
            setTextColor(Color.parseColor("#ECE9F2"))
            textSize = 14f
            setLineSpacing(6f, 1.15f)
            setPadding(8, 4, 8, 8)
        }
        scroll.addView(bodyTv)
        root.addView(scroll)

        val btnOk = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Mengerti"
            setTextColor(accentColor)
            textSize = 14.5f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 18, 0, 4)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(btnOk)

        val dialog = AlertDialog.Builder(activity)
            .setView(root)
            .setCancelable(true)
            .create()
        dialogHolder[0] = dialog

        btnOk.setOnClickListener {
            prefs.edit().putString("dismissed_id", item.id).apply()
            dialog.dismiss()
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

    fun showAdminComposerDialog(
        activity: Activity,
        bgColor: Int,
        surfaceColor: Int,
        accentColor: Int,
        mutedColor: Int
    ) {
        if (!isCurrentUserAdmin(activity)) {
            Toast.makeText(activity, "Akses ditolak: khusus admin.", Toast.LENGTH_SHORT).show()
            return
        }

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 36, 44, 24)
        }

        container.addView(TextView(activity).apply {
            text = "◈ PANEL PENGUMUMAN ADMIN"
            setTextColor(accentColor)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 12)
        })

        val inputBg = GradientDrawable().apply {
            cornerRadius = 28f
            setColor(bgColor)
            setStroke(2, accentColor)
        }

        val etTitle = EditText(activity).apply {
            hint = "Judul pengumuman (contoh: Maintenance Server)"
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            background = inputBg
            setPadding(32, 26, 32, 26)
        }
        container.addView(etTitle)

        val etMessage = EditText(activity).apply {
            hint = "Tulis isi pesan pengumuman untuk semua pengguna..."
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(bgColor)
                setStroke(2, accentColor)
            }
            setPadding(32, 26, 32, 26)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 24 }
        }
        container.addView(etMessage)

        val dialog = AlertDialog.Builder(activity)
            .setView(container)
            .setPositiveButton("Kirim ke Semua") { _, _ ->
                val title = etTitle.text.toString().trim()
                val msg = etMessage.text.toString().trim()
                if (title.isBlank() || msg.isBlank()) {
                    Toast.makeText(activity, "Judul dan isi pengumuman wajib diisi!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                publishAnnouncement(activity, title, msg)
            }
            .setNeutralButton("Nonaktifkan Info") { _, _ ->
                disableAnnouncement(activity)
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
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(Color.parseColor("#FF7A7A"))
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(mutedColor)
        }

        dialog.show()
    }

    private fun publishAnnouncement(context: Context, title: String, message: String) {
        val fbUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        if (fbUser == null) {
            Toast.makeText(
                context,
                "Sesi Firebase Auth belum aktif. Login ulang memakai akun ${ADMIN_EMAIL} via Firebase Auth.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val now = System.currentTimeMillis()
        val dateStr = SimpleDateFormat("dd MMM yyyy · HH:mm", Locale("id", "ID")).format(Date(now))
        val payload = mapOf(
            "id" to "ann_$now",
            "title" to title,
            "message" to message,
            "date_label" to dateStr,
            "active" to true,
            "author" to (fbUser.email ?: ADMIN_EMAIL)
        )
        FirebaseFirestore.getInstance()
            .collection(COLLECTION)
            .document(DOC_ID)
            .set(payload, SetOptions.merge())
            .addOnSuccessListener {
                Toast.makeText(context, "Pengumuman berhasil dikirim ke semua pengguna!", Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener { e ->
                Toast.makeText(
                    context,
                    "Gagal kirim: ${e.localizedMessage ?: "Cek rules Firestore & login Firebase Auth"}",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun disableAnnouncement(context: Context) {
        val fbUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        if (fbUser == null) {
            Toast.makeText(context, "Login Firebase Auth dulu sebagai admin.", Toast.LENGTH_SHORT).show()
            return
        }
        FirebaseFirestore.getInstance()
            .collection(COLLECTION)
            .document(DOC_ID)
            .set(mapOf("active" to false), SetOptions.merge())
            .addOnSuccessListener {
                Toast.makeText(context, "Pengumuman aktif telah dimatikan.", Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener { e ->
                Toast.makeText(context, "Gagal menonaktifkan: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            }
    }

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Pengumuman Aplikasi",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Pemberitahuan pengumuman resmi dari admin"
            }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }
}
