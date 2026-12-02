# PocoCam

Aplikasi kamera (Kotlin + CameraX) untuk Poco X3 NFC, dengan fitur ala kamera Xiaomi.

## Fitur
- Foto, video (4K / FHD / HD), kamera depan/belakang, senter, tap untuk fokus, cubit untuk zoom
- **Filter** Alami / Autentik / Vivid / Hangat / Hitam Putih (terinspirasi Leica Authentic & Vibrant), tampil langsung di preview
- **Bingkai watermark** putih berisi "POCO X3 NFC" + info EXIF (focal length, f/, rana, ISO)
- **Mode PRO**: kompensasi EV, ISO manual, kecepatan rana manual, white balance
- **Timer** 3s / 10s, **Grid** 3x3, **Level** (garis horizon)
- Tombol volume sebagai shutter

Catatan: filter + bingkai diterapkan setelah foto diambil (foto diperkecil maks ~20 MP saat diproses).
Hasil foto: Pictures/PocoCam. Hasil video: Movies/PocoCam.

## Cara build
Android Studio (Hedgehog atau lebih baru): buka folder ini, tunggu Gradle sync, Build > Build APK(s).
Atau pakai GitHub Actions: workflow "Build APK" sudah disertakan.
