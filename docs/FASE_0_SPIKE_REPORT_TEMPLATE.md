# Laporan Hasil Empiris 7 Spike Test — Fase 0 SandiLoka

Isi angka dan hasil nyata setelah APK dari GitHub Actions dijalankan pada perangkat uji Android 10+ (RAM >= 3 GB).

| No | Spike Test | Hasil yang Diharapkan | Hasil Empiris / Angka Riil | Status |
|---|---|---|---|---|
| 1 | `readelf -l` 16 KB ELF Page Alignment (`libsandiloka_core.so`) | Seluruh segmen `LOAD` rata `0x4000` (16 KB) | *(lihat `readelf-16kb-report.txt` dari CI)* | [ ] |
| 2 | Ukuran riil aset penampil offline (KaTeX `.woff2`, Mermaid UMD, Draw.io minimal, Three.js UMD+ESM, Chart.js, D3) | Terukur dalam MB untuk estimasi APK 35–50 MB | `___ MB` | [ ] |
| 3 | Uji Draw.io `viewer-static.min.js` tanpa `'unsafe-eval'` di CSP | Merender `.drawio/.xml` tanpa error `EvalError` | | [ ] |
| 4 | Uji virtual origin `.invalid` (`https://<uuid>.sandiloka.invalid/`) via `shouldInterceptRequest` | `window.location.origin` valid & header CSP aktif | | [ ] |
| 5 | Uji empiris WebRTC/STUN (`RTCPeerConnection`) & `isolatedProcess` di WebView | Tercatat apakah `RTCPeerConnection` tersedia atau terblokir | | [ ] |
| 6 | Uji `KeyInfo` (`STRONGBOX`/`TEE`/`SOFTWARE_ONLY`) & `setUnlockedDeviceRequired(true)` di Android 10+ | `setUnlockedDeviceRequired(true)` diterima tanpa crash | | [ ] |
| 7 | Evaluasi kebutuhan ABI `armeabi-v7a` (32-bit) | Dikonfirmasi perlu/tidaknya oleh perangkat uji nyata | | [ ] |
