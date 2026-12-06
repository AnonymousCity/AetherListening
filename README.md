# AetherBeat — Music Player & Auto-Build APK via GitHub Actions

Project ini sudah dilengkapi dengan **GitHub Actions CI/CD** (`.github/workflows/build-apk.yml`) yang secara otomatis merakit aplikasi web **AetherBeat** menjadi file **Android APK (`.apk`)** setiap kali kamu melakukan `git commit` dan `git push` ke GitHub.

---

## Cara Menggunakan & Mendapatkan File APK dari GitHub

1. **Buat Repository Baru di GitHub**
   Buat repository baru di akun GitHub kamu (misalnya `aetherbeat-apk`).

2. **Ekstrak & Push Kode Ini ke GitHub**
   Buka terminal di dalam folder hasil ekstrak ZIP ini, lalu jalankan:
   ```bash
   git init
   git add .
   git commit -m "Initial commit: AetherBeat Music App + Auto APK Workflow"
   git branch -M main
   git remote add origin https://github.com/USERNAME_KAMU/aetherbeat-apk.git
   git push -u origin main
   ```

3. **Download Artifact APK**
   - Buka repository GitHub kamu di browser.
   - Klik tab **Actions** di bagian atas.
   - Klik workflow **Build Android APK (AetherBeat)** yang sedang berjalan / sudah centang hijau.
   - Scroll ke bagian paling bawah (**Artifacts**), lalu klik **`AetherBeat-Android-APK`** untuk mengunduh file `.apk` yang siap di-install di HP Android kamu!
