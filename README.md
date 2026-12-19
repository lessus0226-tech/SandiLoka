# SandiLoka — Fase 0: Walking Skeleton & Spike Test

Repositori ini berisi implementasi **Fase 0 (Walking Skeleton & Spike Test)** sesuai *Dokumentasi Arsitektur & Spesifikasi: SandiLoka v2.7 (Final)*.

## Isi Repositori
- `sandiloka-core/` — Workspace Rust (`loka-crypto`, `loka-db` dengan `bundled-sqlcipher`, `loka-parser`, `loka-backup`, `loka-export`, `sandiloka-ffi` via UniFFI).
- `android-app/` — Shell Android Kotlin + Jetpack Compose (`minSdk 29`, `arm64-v8a`, `useLegacyPackaging = false`, hardening OS `FLAG_SECURE`, `HIDE_OVERLAY_WINDOWS`, `network_security_config`, dan `SandboxSpikeActivity` `:sandbox_viewer`).
- `.github/workflows/build-apk.yml` — Pipeline CI GitHub Actions untuk menjalankan `cargo test`, `cargo audit/deny`, kompilasi NDK `arm64-v8a` dengan 16 KB ELF page alignment, verifikasi `readelf -l`, generate binding UniFFI Kotlin, dan mem-build `.apk`.
- `docs/FASE_0_SPIKE_REPORT_TEMPLATE.md` — Template pencatatan hasil empiris 7 Spike Test Fase 0.

## Cara Push ke GitHub & Menjadikannya APK
1. Ekstrak arsip ini, lalu masuk ke folder `sandiloka/`:
   ```bash
   git init -b main
   git add .
   git commit -m "feat: Fase 0 Walking Skeleton & Spike Test"
   git remote add origin https://github.com/<USERNAME_GITHUB>/sandiloka.git
   git push -u origin main
   ```
2. Buka tab **Actions** di repositori GitHub Anda dan tunggu workflow **Build & Verify SandiLoka (Fase 0)** selesai.
3. Unduh artifact **`sandiloka-fase0-arm64-apk`** yang berisi:
   - `app-debug.apk` (siap diinstal langsung di HP Android 10+ `arm64-v8a`)
   - `app-release-unsigned.apk` (verifikasi build R8 full mode)
   - `readelf-16kb-report.txt` (bukti hasil Spike 1: `LOAD` align `0x4000`)
4. Instal `app-debug.apk` di perangkat uji Android 10+ (RAM >= 3 GB), jalankan ketiga pengujian di layar utama aplikasi, dan catat hasilnya di `docs/FASE_0_SPIKE_REPORT_TEMPLATE.md`.
