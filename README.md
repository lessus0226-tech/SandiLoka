# SandiLoka — Fase 1A: Fondasi Vault, Catatan Harian & Ruang Privasi

Repositori ini berisi implementasi **Fase 1A** (*Fondasi Vault, Mode 1 Native, Ruang Umum & Ruang Privasi*) sesuai *Dokumentasi Arsitektur & Spesifikasi: SandiLoka v2.7 (Final)*.

## Komponen Utama
- `sandiloka-core/` — Mesin Inti Rust (kriptografi `loka-crypto`, 24-kata Master Recovery Seed, SQLCipher `loka-db`, parser Markdown `loka-parser`, dan binding `sandiloka-ffi` via UniFFI).
- `android-app/` — Aplikasi Android Kotlin + Jetpack Compose (`minSdk 29`, `arm64-v8a`, `16 KB ELF alignment`).

## Build via GitHub Actions
1. Push kode ke branch `main`.
2. Buka tab **Actions** dan tunggu workflow **Build & Verify SandiLoka (Fase 1A)** selesai.
3. Unduh artifact **`sandiloka-fase1a-arm64-apk`** dan pasang `app-debug.apk` di perangkat Android 10+.
