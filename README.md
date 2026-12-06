# MusicApp

Aplikasi musik Android — indie + artis terkenal (Billie Eilish, The 1975, musik Indonesia, dll).

**Arsitektur (Spotube-style):**
```
LoginActivity (Google Sign-In — gerbang wajib)
    │
    ▼
MainActivity (search + RecyclerView + mini-player)
    │
    ├─ Musik indie    ← Jamendo API (opsional, sediakan sendiri)
    └─ Artis terkenal ← Spotify (metadata) + YouTube Music (audio)
                            │
                            ▼
                    PlayerManager (ExoPlayer + Media3 Service)
                            │
                            ▼
                    PlaybackService (background playback + MediaSession)
```

> ⚠️ **Penggunaan pribadi.** Streaming musik komersial via YouTube tanpa
> lisensi melanggar ToS Spotify & YouTube. Jangan publikasikan ke Play Store.

---

## 1. Buka project di Android Studio

1. **Download** folder `MusicApp/` (ini adalah root project Gradle).
2. Buka **Android Studio → File → Open → pilih folder `MusicApp/`**.
3. Android Studio akan:
   - Download Gradle wrapper (file `gradle-wrapper.jar` belum ada — Studio generate otomatis saat pertama sync).
   - Download semua dependency dari Maven Central + JitPack.
4. Tunggu Gradle Sync selesai.

> Jika Android Studio tidak generate `gradle-wrapper.jar` otomatis:
> buka terminal di root project, jalankan `gradle wrapper --gradle-version 8.9`
> (butuh Gradle terpasang di sistem), lalu sync ulang.

---

## 2. Setup Firebase (wajib untuk Google Sign-In)

1. Buka [Firebase Console](https://console.firebase.google.com/) → buat project baru (mis. `MusicApp`).
2. Tambah **Android app** dengan package name `com.example.musicapp`.
   - SHA-1: di Android Studio, jalankan task `signingReport` (`./gradlew signingReport`), copy SHA-1 dari variant `debug`.
3. Download `google-services.json`, taruh di `app/google-services.json`.
4. Di Firebase Console → **Authentication → Sign-in method → Google → Enable**.
5. Catat **Web Client ID** (auto-created by Google Service) — tampilkan di halaman Authentication sign-in-provider Google.

---

## 3. Isi Web Client ID

Edit `app/src/main/res/values/strings.xml`:

```xml
<string name="default_web_client_id">XXXXXXXX.apps.googleusercontent.com</string>
```

Ganti `YOUR_WEB_CLIENT_ID_HERE` dengan Web Client ID dari langkah sebelumnya.

---

## 4. (Opsional) Setup Spotify

Aplikasi sudah bisa dipakai tanpa Spotify (cuma Jamendo / offline), tapi untuk
akses artis terkenal perlu login Spotify:

1. Di `MainActivity`, tombol "Connect Spotify" saat ini cuma mencoba restore
   cookie `sp_dc` yang sudah ada di SessionManager.
2. **Cara ambil sp_dc** (sekali saja):
   - Buka `https://open.spotify.com` di browser desktop, login Spotify.
   - DevTools → Application → Cookies → `https://open.spotify.com` → copy value cookie `sp_dc`.
3. Masukkan ke aplikasi: buat screen sederhana yang memanggil
   `SessionManager.get(ctx).spDc = "<value>"`, atau buka WebView ke halaman
   login Spotify dan ambil cookie via `CookieManager`.
4. Setelah sp_dc tersimpan, `MainActivity` akan otomatis restore via
   `SpotifyAuthenticator.tryRestore(spDc)` saat dibuka.

> Untuk MVP ini, aku tidak membuatkan layar WebView Spotify — cukup paste
> `sp_dc` via debugger / halaman settings sederhana. Lihat
> `SpotifyAuthenticator.kt` untuk detail flow.

---

## 5. (Opsional) Tambah Jamendo

Edit `MainViewModel.search()` — ganti `jamendoResults = emptyList()` dengan
hasil dari Jamendo API-mu (kode lama kamu). `MusicRepository` otomatis
menggabungkan Jamendo + Spotify.

---

## 6. Build & Run

```bash
./gradlew :app:assembleDebug
./gradlew :app:installDebug   # install ke device/emulator
```

Atau klik **Run** di Android Studio.

**Flow:**
1. LoginActivity muncul → "Masuk dengan Google" → pilih akun Google.
2. Setelah Firebase auth sukses → lanjut ke MainActivity.
3. Ketik "Billie Eilish" di search bar → hasil Spotify muncul (dengan badge "Spotify").
4. Tap lagu → mini-player muncul di bawah, audio mulai (resolve YouTube Music otomatis).
5. Tap mini-player → buka PlayerActivity (full-screen player + seekbar).

---

## 7. Customize UI (karena kamu tidak bisa upload desain asli)

Semua UI pakai **Material 3 DayNight** dengan warna brand hijau-hijauan
(bisa diganti sesukamu):

| File | Fungsi |
|------|--------|
| `res/values/colors.xml` | Palette utama (brand_primary, bg_dark, text_*) |
| `res/values/themes.xml` | Theme global + varian Login + Player |
| `res/values-night/themes.xml` | Override dark mode |
| `res/layout/activity_login.xml` | Layar login Google |
| `res/layout/activity_main.xml` | Search bar + RecyclerView + mini-player |
| `res/layout/mini_player.xml` | Mini-player di bawah MainActivity |
| `res/layout/item_song.xml` | Row item di RecyclerView hasil search |
| `res/layout/activity_player.xml` | Full-screen player (cover, seekbar, controls) |
| `res/drawable/*.xml` | circle_brand, edittext_rounded, badge_source, ic_* |

**Ganti warna brand** → edit `colors.xml`:
```xml
<color name="brand_primary">#FFKamu</color>
<color name="brand_primary_dark">#E0Kamu</color>
```

**Ganti font** → tambah file font di `res/font/`, set `android:fontFamily`
di themes.xml.

**Ganti layout** → edit file XML di `res/layout/`. ViewBinding sudah aktif,
jadi ID view otomatis jadi properti `binding.xxx` di Activity.

---

## 8. Struktur project

```
MusicApp/
├── build.gradle.kts                  ← root (plugin declarations)
├── settings.gradle.kts               ← include :app + JitPack repo
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts              ← module-level (dependencies)
    ├── google-services.json          ← kamu taruh dari Firebase Console
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/example/musicapp/
        │   ├── MusicApp.kt           ← Application (init PlayerManager + Spotify logger)
        │   ├── data/
        │   │   ├── Song.kt           ← model lagu (Parcelable)
        │   │   ├── AppUser.kt
        │   │   └── SessionManager.kt ← persist Google + Spotify session
        │   ├── player/
        │   │   ├── PlayerManager.kt  ← ExoPlayer singleton + lazy YT resolve
        │   │   └── PlaybackService.kt← MediaSessionService (background play)
        │   ├── ui/
        │   │   ├── login/LoginActivity.kt    ← Google Sign-In gate
        │   │   ├── main/MainActivity.kt
        │   │   ├── main/MainViewModel.kt
        │   │   ├── main/SongAdapter.kt
        │   │   └── player/PlayerActivity.kt  ← full-screen player
        │   ├── spotify/              ← 15 file modul Spotify (repackaged)
        │   │   ├── Spotify.kt, SpotifyAuth.kt, SpotifyMapper.kt, SpotifyHashProvider.kt
        │   │   ├── auth/SpotifyAuthenticator.kt
        │   │   ├── repository/{SpotifyRepository,MusicRepository}.kt
        │   │   └── models/ (9 file data class)
        │   └── youtube/YoutubeMusicSource.kt ← NewPipeExtractor wrapper
        └── res/
            ├── values/{strings,colors,themes}.xml
            ├── values-night/{colors,themes}.xml
            ├── drawable/ (circle_brand, edittext_rounded, badge_source, ic_*)
            ├── layout/ (activity_login, activity_main, mini_player, item_song, activity_player)
            ├── mipmap-anydpi-v26/ (adaptive launcher icon)
            ├── mipmap/ (pre-26 launcher fallback)
            └── xml/backup_rules.xml
```

---

## 9. Troubleshooting

| Gejala | Penyebab | Fix |
|--------|---------|-----|
| Build error: `Unresolved reference: google-services` | `google-services.json` belum ada | Step 2 — download dari Firebase Console |
| Build error: `default_web_client_id` placeholder | Belum edit strings.xml | Step 3 |
| LoginActivity: bottom sheet tidak muncul | SHA-1 belum terdaftar di Firebase | Step 2 — ulang SHA-1 dari `./gradlew signingReport` |
| Search Spotify: `emptyList()` + log "Not authenticated" | sp_dc belum diset | Step 4 |
| Search Spotify: log "anonymous token" | sp_dc expired | Ambil cookie baru dari browser |
| Audio Spotify tidak bunyi + log "resolveStreamUrl failed" | YouTube rate-limit / video blocked region | Tunggu / coba lagu lain |
| Audio berhenti saat app di-background | Foreground service belum jalan | Cek logcat `PlaybackService`; pastikan battery optimization dimatikan untuk app |
| `MediaSession` not visible di notification | `POST_NOTIFICATIONS` belum granted (Android 13+) | Request permission runtime, atau grant manual di Settings |

---

## 10. Yang TIDAK aku buat (perlu kamu tambah)

- **WebView Spotify login screen** — saat ini kamu paste `sp_dc` manual. Bisa ditambah Activity dengan WebView + CookieManager.
- **Jamendo API client** — kode lama kamu bisa di-port; panggil di `MainViewModel.search()`.
- **Library / playlist Spotify UI** — `SpotifyRepository` sudah punya method `likedSongs()`, `topTracks()`; tinggal sambung ke UI.
- **Album art loading di notification** — Media3 handle otomatis via `MediaMetadata.artworkUri`, pastikan coverUrl terisi.
- **Error toast / retry UI** — saat ini error cuma ke logcat.
