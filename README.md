# MusicApp

Aplikasi musik Android (Kotlin + XML) dengan login Google (Firebase), musik dari Jamendo, favorit di Firestore, dan build APK otomatis lewat GitHub Actions.

## Setup sekali saja

### 1. Firebase
1. Buat project di https://console.firebase.google.com
2. Tambah app Android dengan package name `com.example.musicapp`
3. Aktifkan **Authentication -> Sign-in method -> Google**
4. Buat database **Firestore**, lalu isi Rules:
```
rules_version = '2';
service cloud.firestore {
  match /databases/{db}/documents {
    match /users/{uid}/{document=**} {
      allow read, write: if request.auth != null && request.auth.uid == uid;
    }
  }
}
```

### 2. Keystore tetap (supaya login Google tidak error di APK hasil GitHub)
```
keytool -genkeypair -v -keystore ci-debug.keystore -storepass android \
  -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
  -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
keytool -list -v -keystore ci-debug.keystore -storepass android | grep SHA1
base64 -w0 ci-debug.keystore      # hasilnya untuk secret CI_KEYSTORE_BASE64
```
Masukkan **SHA-1** tadi di Firebase: Project settings -> app Android -> Add fingerprint.
Setelah itu **unduh ulang `google-services.json`**.

### 3. Jamendo
Daftar gratis di https://devportal.jamendo.com untuk mendapat **client_id**.

### 4. GitHub Secrets
Repo -> Settings -> Secrets and variables -> Actions -> New repository secret:

| Nama | Isi |
|---|---|
| `GOOGLE_SERVICES_JSON` | hasil `base64 -w0 google-services.json` |
| `CI_KEYSTORE_BASE64` | hasil `base64 -w0 ci-debug.keystore` |
| `JAMENDO_CLIENT_ID` | client_id Jamendo |

### 5. Build
Commit dan push ke branch `main`. Buka tab **Actions**, lalu unduh APK dari bagian **Artifacts**.

## Build lokal (Android Studio)
- Taruh `google-services.json` di folder `app/`
- Tambahkan `JAMENDO_CLIENT_ID=xxxx` ke `local.properties`
- Untuk SHA-1 debug lokal, tambahkan juga ke Firebase (`./gradlew signingReport`)
